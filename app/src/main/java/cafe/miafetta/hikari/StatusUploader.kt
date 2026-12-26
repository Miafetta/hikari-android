package cafe.miafetta.hikari

import android.content.Context
import androidx.work.ListenableWorker
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

enum class UploadFailureCategory {
    NONE,
    SHIZUKU_UNAVAILABLE,
    INVALID_CONFIG,
    AUTH_ERROR,
    CLIENT_ERROR,
    REDIRECT_BLOCKED,
    RATE_LIMITED,
    SERVER_ERROR,
    NETWORK_ERROR,
    TLS_ERROR,
    RETRY_EXHAUSTED,
    CANCELLED,
    SUPERSEDED
}

data class StatusUploadResult(
    val success: Boolean,
    val retryable: Boolean,
    val message: String,
    val category: UploadFailureCategory = UploadFailureCategory.NONE
) {
    fun toWorkResult(): ListenableWorker.Result {
        return when {
            success -> ListenableWorker.Result.success()
            retryable -> ListenableWorker.Result.retry()
            else -> ListenableWorker.Result.failure()
        }
    }
}

object StatusUploader {
    private val defaultClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private class SupersededUpload : IOException()

    @Volatile
    internal var clientOverride: OkHttpClient? = null

    fun upload(
        context: Context,
        expectedConnectionVersion: Long? = null,
        cancellationToken: UploadCancellationToken? = null
    ): StatusUploadResult {
        if (cancellationToken?.isCancelled == true) {
            return cancelledResult()
        }

        if (!ShizukuShell.hasPermission()) {
            return StatusUploadResult(
                success = false,
                retryable = false,
                message = "Shizuku 未授权或未运行",
                category = UploadFailureCategory.SHIZUKU_UNAVAILABLE
            )
        }

        val startSettings = AppSettings.snapshot(context)
        if (startSettings.privacyPending) return privacyPendingResult(context)
        if (expectedConnectionVersion != null &&
            startSettings.connectionVersion != expectedConnectionVersion
        ) {
            return StatusUploadResult(
                success = false,
                retryable = false,
                message = "连接配置已变更，旧上传任务已失效",
                category = UploadFailureCategory.SUPERSEDED
            )
        }
        if (startSettings.serverUrl.isBlank()) {
            return StatusUploadResult(
                success = false,
                retryable = false,
                message = "服务器 API 地址为空",
                category = UploadFailureCategory.INVALID_CONFIG
            )
        }
        if (!AppSettings.isValidServerUrl(startSettings.serverUrl)) {
            return StatusUploadResult(
                success = false,
                retryable = false,
                message = "服务器 API 地址无效",
                category = UploadFailureCategory.INVALID_CONFIG
            )
        }
        if (startSettings.tokenStatus == TokenStatus.UNREADABLE) {
            return unreadableTokenResult()
        }

        return try {
            val rawSnapshot = DeviceStatusCollector.collect(
                settings = startSettings,
                cancellationToken = cancellationToken
            )

            if (cancellationToken?.isCancelled == true) {
                return cancelledResult()
            }

            val latestSettings = AppSettings.snapshot(context)
            if (latestSettings.privacyPending) return privacyPendingResult(context)
            if ((expectedConnectionVersion != null &&
                    latestSettings.connectionVersion != expectedConnectionVersion) ||
                latestSettings.connectionVersion != startSettings.connectionVersion
            ) {
                return StatusUploadResult(
                    success = false,
                    retryable = false,
                    message = "连接配置已变更，已取消本次发送",
                    category = UploadFailureCategory.SUPERSEDED
                )
            }
            if (latestSettings.serverUrl.isBlank()) {
                return StatusUploadResult(
                    success = false,
                    retryable = false,
                    message = "服务器 API 地址为空",
                    category = UploadFailureCategory.INVALID_CONFIG
                )
            }
            if (!AppSettings.isValidServerUrl(latestSettings.serverUrl)) {
                return StatusUploadResult(
                    success = false,
                    retryable = false,
                    message = "服务器 API 地址无效",
                    category = UploadFailureCategory.INVALID_CONFIG
                )
            }
            if (latestSettings.tokenStatus == TokenStatus.UNREADABLE) {
                return unreadableTokenResult()
            }

            val jsonBody = rawSnapshot.toUploadJson(latestSettings) { packageName ->
                DeviceStatusSnapshot.resolveAppLabel(context, packageName)
            }

            val payload = jsonBody.toString().toByteArray()
            val body = object : RequestBody() {
                override fun contentType() = jsonMediaType
                override fun contentLength() = payload.size.toLong()
                // OkHttp can otherwise replay a POST on 503 with Retry-After: 0.
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) {
                    sink.write(payload)
                }
            }
            val requestBuilder = Request.Builder().url(latestSettings.serverUrl).post(body)

            if (latestSettings.uploadToken.isNotBlank()) {
                requestBuilder.addHeader("Authorization", "Bearer ${latestSettings.uploadToken}")
            }

            val client = (clientOverride ?: defaultClient).newBuilder()
                .addNetworkInterceptor { chain ->
                    // DNS, connection setup and TLS can outlive the settings used to serialize the body.
                    val current = AppSettings.snapshot(context)
                    if (cancellationToken?.isCancelled == true ||
                        current.privacyPending ||
                        current.connectionVersion != latestSettings.connectionVersion ||
                        current.privacyVersion != latestSettings.privacyVersion ||
                        current.tokenStatus == TokenStatus.UNREADABLE ||
                        current.uploadToken != latestSettings.uploadToken ||
                        current.serverUrl != latestSettings.serverUrl ||
                        !ShizukuShell.hasPermission()
                    ) {
                        throw SupersededUpload()
                    }
                    chain.proceed(chain.request())
                }
                .build()
            val call = client.newCall(requestBuilder.build())
            val unregisterCancel = cancellationToken?.onCancel { call.cancel() }
            try {
                if (cancellationToken?.isCancelled == true) {
                    call.cancel()
                    return cancelledResult()
                }
                call.execute().use { response ->
                    classifyResponse(response.code)
                }
            } catch (error: IOException) {
                if (cancellationToken?.isCancelled == true) {
                    cancelledResult()
                } else if (error is SupersededUpload) {
                    StatusUploadResult(false, false, "配置或授权已变更，已取消本次发送", UploadFailureCategory.SUPERSEDED)
                } else {
                    classifyException(error)
                }
            } finally {
                unregisterCancel?.invoke()
            }
        } catch (error: Exception) {
            if (cancellationToken?.isCancelled == true || error is UploadCancelledException) {
                cancelledResult()
            } else {
                classifyException(error)
            }
        }
    }

    internal fun resetForTesting() {
        clientOverride = null
    }

    private fun cancelledResult(): StatusUploadResult {
        return StatusUploadResult(
            success = false,
            retryable = false,
            message = "上传已取消",
            category = UploadFailureCategory.CANCELLED
        )
    }

    private fun privacyPendingResult(context: Context) = StatusUploadResult(
        success = false,
        retryable = false,
        message = context.getString(R.string.privacy_save_pending),
        category = UploadFailureCategory.INVALID_CONFIG
    )

    private fun unreadableTokenResult(): StatusUploadResult {
        return StatusUploadResult(
            success = false,
            retryable = false,
            message = "已保存的上传密钥不可读，已阻止匿名上传，请在设置中重新保存",
            category = UploadFailureCategory.AUTH_ERROR
        )
    }

    private fun classifyResponse(code: Int): StatusUploadResult {
        return when (code) {
            in 200..299 -> StatusUploadResult(
                success = true,
                retryable = false,
                message = "上传成功",
                category = UploadFailureCategory.NONE
            )

            in 300..399 -> StatusUploadResult(
                success = false,
                retryable = false,
                message = "服务器返回重定向 (HTTP $code)，已阻止自动转发",
                category = UploadFailureCategory.REDIRECT_BLOCKED
            )

            401, 403 -> StatusUploadResult(
                success = false,
                retryable = false,
                message = "鉴权失败 (HTTP $code)",
                category = UploadFailureCategory.AUTH_ERROR
            )

            408 -> StatusUploadResult(
                success = false,
                retryable = true,
                message = "请求超时 (HTTP 408)",
                category = UploadFailureCategory.NETWORK_ERROR
            )

            429 -> StatusUploadResult(
                success = false,
                retryable = true,
                message = "请求受限 (HTTP 429)",
                category = UploadFailureCategory.RATE_LIMITED
            )

            in 400..499 -> StatusUploadResult(
                success = false,
                retryable = false,
                message = "请求被拒绝 (HTTP $code)",
                category = UploadFailureCategory.CLIENT_ERROR
            )

            in 500..599 -> StatusUploadResult(
                success = false,
                retryable = true,
                message = "服务器故障 (HTTP $code)",
                category = UploadFailureCategory.SERVER_ERROR
            )

            else -> StatusUploadResult(
                success = false,
                retryable = false,
                message = "未知响应 (HTTP $code)",
                category = UploadFailureCategory.CLIENT_ERROR
            )
        }
    }

    private fun classifyException(error: Exception): StatusUploadResult {
        return when (error) {
            is UploadCancelledException -> cancelledResult()
            is SSLException -> StatusUploadResult(
                success = false,
                retryable = false,
                message = "TLS 证书校验失败",
                category = UploadFailureCategory.TLS_ERROR
            )

            is IllegalArgumentException -> StatusUploadResult(
                success = false,
                retryable = false,
                message = "服务器 API 地址无效",
                category = UploadFailureCategory.INVALID_CONFIG
            )

            is SocketTimeoutException, is InterruptedIOException -> StatusUploadResult(
                success = false,
                retryable = true,
                message = "请求超时",
                category = UploadFailureCategory.NETWORK_ERROR
            )

            is UnknownHostException -> StatusUploadResult(
                success = false,
                retryable = true,
                message = "无法解析服务器地址",
                category = UploadFailureCategory.NETWORK_ERROR
            )

            is ConnectException -> StatusUploadResult(
                success = false,
                retryable = true,
                message = "无法连接服务器",
                category = UploadFailureCategory.NETWORK_ERROR
            )

            is IOException -> StatusUploadResult(
                success = false,
                retryable = true,
                message = "网络通信失败",
                category = UploadFailureCategory.NETWORK_ERROR
            )

            else -> StatusUploadResult(
                success = false,
                retryable = false,
                message = "内部错误 (${error.javaClass.simpleName})",
                category = UploadFailureCategory.CLIENT_ERROR
            )
        }
    }
}
