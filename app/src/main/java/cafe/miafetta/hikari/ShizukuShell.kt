package cafe.miafetta.hikari

import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.InputStreamReader
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

enum class ShizukuStatus {
    AUTHORIZED,
    NEEDS_PERMISSION,
    UNAVAILABLE
}

object ShizukuShell {
    @Volatile
    internal var statusProvider: (() -> ShizukuStatus)? = null

    @Volatile
    internal var commandExecutor: ((String, Long, UploadCancellationToken?) -> String)? = null

    fun status(): ShizukuStatus {
        statusProvider?.let { return it() }
        return runCatching {
            if (!Shizuku.pingBinder()) {
                ShizukuStatus.UNAVAILABLE
            } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ShizukuStatus.AUTHORIZED
            } else {
                ShizukuStatus.NEEDS_PERMISSION
            }
        }.getOrDefault(ShizukuStatus.UNAVAILABLE)
    }

    fun hasPermission(): Boolean = status() == ShizukuStatus.AUTHORIZED

    fun run(
        command: String,
        timeoutSeconds: Long = 8,
        cancellationToken: UploadCancellationToken? = null
    ): String {
        if (cancellationToken?.isCancelled == true) {
            throw UploadCancelledException()
        }
        commandExecutor?.let { executor ->
            return executor(command, timeoutSeconds, cancellationToken)
        }

        val service = runCatching {
            IShizukuService.Stub.asInterface(Shizuku.getBinder())
        }.getOrElse { error ->
            return "执行失败：${error.javaClass.simpleName}"
        } ?: return "Shizuku 未连接"

        val process = try {
            service.newProcess(arrayOf("sh", "-c", command), null, null)
        } catch (error: Exception) {
            if (cancellationToken?.isCancelled == true) {
                throw UploadCancelledException()
            }
            return "执行失败：${error.javaClass.simpleName}"
        }

        val readerExecutor = Executors.newFixedThreadPool(2)
        var stdoutPfd: ParcelFileDescriptor? = null
        var stderrPfd: ParcelFileDescriptor? = null
        var stdoutFuture: Future<String>? = null
        var stderrFuture: Future<String>? = null
        var finished = false
        val unregisterCancel = cancellationToken?.onCancel {
            runCatching { process.destroy() }
        }

        return try {
            runCatching { process.getOutputStream()?.close() }
            stdoutPfd = process.getInputStream()
            stderrPfd = process.getErrorStream()

            stdoutFuture = stdoutPfd?.let { pfd ->
                readerExecutor.submit<String> { pfd.readBoundedTextFromDescriptor() }
            }
            stderrFuture = stderrPfd?.let { pfd ->
                readerExecutor.submit<String> { pfd.readBoundedTextFromDescriptor() }
            }

            if (cancellationToken?.isCancelled == true) {
                runCatching { process.destroy() }
                throw UploadCancelledException()
            }

            finished = process.waitForTimeout(timeoutSeconds, TimeUnit.SECONDS.name)
            if (cancellationToken?.isCancelled == true) {
                runCatching { process.destroy() }
                throw UploadCancelledException()
            }
            if (!finished) {
                runCatching { process.destroy() }
                return "执行超时"
            }

            val output = stdoutFuture?.awaitBounded().orEmpty()
            val error = stderrFuture?.awaitBounded().orEmpty()
            output.ifBlank { error }.ifBlank { "无输出" }
        } catch (cancelled: UploadCancelledException) {
            throw cancelled
        } catch (error: Exception) {
            if (cancellationToken?.isCancelled == true) {
                throw UploadCancelledException()
            }
            "执行失败：${error.javaClass.simpleName}"
        } finally {
            unregisterCancel?.invoke()
            if (!finished || cancellationToken?.isCancelled == true) {
                runCatching { process.destroy() }
            }
            runCatching { stdoutPfd?.close() }
            runCatching { stderrPfd?.close() }
            stdoutFuture?.cancel(true)
            stderrFuture?.cancel(true)
            readerExecutor.shutdownNow()
        }
    }

    internal fun resetForTesting() {
        statusProvider = null
        commandExecutor = null
    }

    private fun Future<String>.awaitBounded(): String {
        return runCatching {
            get(READER_JOIN_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        }.getOrDefault("")
    }

    private fun ParcelFileDescriptor.readBoundedTextFromDescriptor(): String {
        return ParcelFileDescriptor.AutoCloseInputStream(this).use { inputStream ->
            InputStreamReader(inputStream, Charsets.UTF_8).use { reader ->
                val output = StringBuilder()
                val buffer = CharArray(READ_BUFFER_SIZE)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) {
                        break
                    }
                    val remaining = MAX_OUTPUT_CHARS - output.length
                    if (remaining > 0) {
                        output.append(buffer, 0, minOf(count, remaining))
                    }
                }
                output.toString().trim()
            }
        }
    }

    private const val MAX_OUTPUT_CHARS = 131_072
    private const val READ_BUFFER_SIZE = 4_096
    private const val READER_JOIN_TIMEOUT_MILLIS = 1_500L
}
