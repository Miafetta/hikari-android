package cafe.miafetta.hikari

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

data class DeviceStatusSnapshot(
    val model: String,
    val batteryRaw: String,
    val windowRaw: String,
    val wifiRaw: String,
    val networkRaw: String,
    val locationRaw: String,
    val currentAppPackage: String? = null,
    val currentAppName: String? = null
) {
    fun toUploadJson(context: Context): JSONObject {
        return toUploadJson(AppSettings.snapshot(context)) { packageName ->
            resolveAppLabel(context, packageName)
        }
    }

    fun toUploadJson(
        settings: SettingsSnapshot,
        appLabelResolver: (String) -> String?
    ): JSONObject {
        val uploadSnapshot = toUploadPreview(settings, appLabelResolver)

        return JSONObject().apply {
            put("model", uploadSnapshot.model)
            put("battery_raw", uploadSnapshot.batteryRaw)
            put("wifi_raw", uploadSnapshot.wifiRaw)
            put("net_raw", uploadSnapshot.networkRaw)
            put("location_raw", uploadSnapshot.locationRaw)
            uploadSnapshot.currentAppPackage?.let { put("current_app_package", it) }
            uploadSnapshot.currentAppName?.let { put("current_app_name", it) }
        }
    }

    fun toUploadPreview(context: Context): DeviceStatusSnapshot {
        return toUploadPreview(AppSettings.snapshot(context)) { packageName ->
            resolveAppLabel(context, packageName)
        }
    }

    fun toUploadPreview(
        settings: SettingsSnapshot,
        appLabelResolver: (String) -> String?
    ): DeviceStatusSnapshot {
        if (settings.privateMode) {
            return privateSnapshot()
        }

        val filteredWindowRaw = filteredWindowRaw(settings)
        if (filteredWindowRaw == AppSettings.PRIVATE_STATUS_MESSAGE) {
            return copy(
                windowRaw = filteredWindowRaw,
                currentAppPackage = AppSettings.PRIVATE_STATUS_MESSAGE,
                currentAppName = AppSettings.PRIVATE_STATUS_MESSAGE
            )
        }

        val foregroundPackage = extractForegroundPackage(filteredWindowRaw)
        return copy(
            windowRaw = filteredWindowRaw,
            currentAppPackage = foregroundPackage,
            currentAppName = foregroundPackage?.let { packageName ->
                appLabelResolver(packageName)?.takeIf { it.isNotBlank() }
            }
        )
    }

    private fun filteredWindowRaw(settings: SettingsSnapshot): String {
        val mode = settings.foregroundFilterMode
        if (mode == AppSettings.FOREGROUND_FILTER_NONE) {
            return windowRaw
        }

        val packages = settings.foregroundFilterPackages
        if (packages.isEmpty()) {
            return windowRaw
        }

        val foregroundPackage = extractForegroundPackage(windowRaw)
        val shouldHide = when (mode) {
            AppSettings.FOREGROUND_FILTER_BLACKLIST ->
                foregroundPackage != null && foregroundPackage in packages
            AppSettings.FOREGROUND_FILTER_WHITELIST ->
                foregroundPackage == null || foregroundPackage !in packages
            else -> false
        }

        return if (shouldHide) AppSettings.PRIVATE_STATUS_MESSAGE else windowRaw
    }

    private fun extractForegroundPackage(raw: String): String? {
        return packageNameRegex.find(raw)?.groupValues?.getOrNull(1)
    }

    companion object {
        private val packageNameRegex =
            Regex("""\b([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+)(?=[/\s}]|$)""")

        fun privateSnapshot(): DeviceStatusSnapshot {
            return DeviceStatusSnapshot(
                model = AppSettings.PRIVATE_STATUS_MESSAGE,
                batteryRaw = AppSettings.PRIVATE_STATUS_MESSAGE,
                windowRaw = AppSettings.PRIVATE_STATUS_MESSAGE,
                wifiRaw = AppSettings.PRIVATE_STATUS_MESSAGE,
                networkRaw = AppSettings.PRIVATE_STATUS_MESSAGE,
                locationRaw = AppSettings.PRIVATE_STATUS_MESSAGE,
                currentAppPackage = AppSettings.PRIVATE_STATUS_MESSAGE,
                currentAppName = AppSettings.PRIVATE_STATUS_MESSAGE
            )
        }

        fun resolveAppLabel(context: Context, packageName: String): String? {
            return runCatching {
                val packageManager = context.packageManager
                val appInfo = packageManager.getApplicationInfo(packageName, 0)
                packageManager.getApplicationLabel(appInfo).toString().takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    }
}

object DeviceStatusCollector {
    private const val COMMAND_RESULT_TIMEOUT_SECONDS = 12L

    @Volatile
    internal var collectOverride: ((SettingsSnapshot?, UploadCancellationToken?) -> DeviceStatusSnapshot)? =
        null

    @Volatile
    internal var totalTimeoutMillis: Long = TimeUnit.SECONDS.toMillis(COMMAND_RESULT_TIMEOUT_SECONDS)

    fun collect(
        settings: SettingsSnapshot? = null,
        cancellationToken: UploadCancellationToken? = null
    ): DeviceStatusSnapshot {
        if (cancellationToken?.isCancelled == true) {
            throw UploadCancelledException()
        }
        if (settings?.privateMode == true) {
            return DeviceStatusSnapshot.privateSnapshot()
        }
        collectOverride?.let { override ->
            return override(settings, cancellationToken)
        }

        val executor = Executors.newFixedThreadPool(statusCommands.size)
        val unregisterCancel = cancellationToken?.onCancel {
            executor.shutdownNow()
        }
        return try {
            val timeoutMillis = totalTimeoutMillis.coerceAtLeast(1L)
            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            val perCommandTimeoutSeconds = maxOf(1L, TimeUnit.MILLISECONDS.toSeconds(timeoutMillis))
            val futures = statusCommands.mapValues { (_, command) ->
                executor.submit<String> {
                    ShizukuShell.run(
                        command = command,
                        timeoutSeconds = perCommandTimeoutSeconds,
                        cancellationToken = cancellationToken
                    )
                }
            }

            val snapshot = DeviceStatusSnapshot(
                model = futures.valueFor("model", deadlineNanos, cancellationToken),
                batteryRaw = futures.valueFor("battery", deadlineNanos, cancellationToken),
                windowRaw = futures.valueFor("window", deadlineNanos, cancellationToken),
                wifiRaw = futures.valueFor("wifi", deadlineNanos, cancellationToken),
                networkRaw = futures.valueFor("network", deadlineNanos, cancellationToken),
                locationRaw = futures.valueFor("location", deadlineNanos, cancellationToken)
            )
            if (cancellationToken?.isCancelled == true) {
                throw UploadCancelledException()
            }
            snapshot
        } catch (error: RejectedExecutionException) {
            if (cancellationToken?.isCancelled == true) {
                throw UploadCancelledException()
            }
            throw error
        } finally {
            unregisterCancel?.invoke()
            executor.shutdownNow()
        }
    }

    internal fun resetForTesting() {
        collectOverride = null
        totalTimeoutMillis = TimeUnit.SECONDS.toMillis(COMMAND_RESULT_TIMEOUT_SECONDS)
    }

    private fun Map<String, Future<String>>.valueFor(
        key: String,
        deadlineNanos: Long,
        cancellationToken: UploadCancellationToken?
    ): String {
        if (cancellationToken?.isCancelled == true) {
            throw UploadCancelledException()
        }
        val remainingNanos = (deadlineNanos - System.nanoTime()).coerceAtLeast(0L)
        return try {
            getValue(key).get(remainingNanos, TimeUnit.NANOSECONDS)
        } catch (error: ExecutionException) {
            if (error.cause is UploadCancelledException || cancellationToken?.isCancelled == true) {
                throw UploadCancelledException()
            }
            "读取失败：${error.javaClass.simpleName}"
        } catch (error: CancellationException) {
            if (cancellationToken?.isCancelled == true) {
                throw UploadCancelledException()
            }
            "读取失败：${error.javaClass.simpleName}"
        } catch (error: InterruptedException) {
            if (cancellationToken?.isCancelled == true) {
                throw UploadCancelledException()
            }
            Thread.currentThread().interrupt()
            "读取失败：${error.javaClass.simpleName}"
        } catch (error: Exception) {
            if (cancellationToken?.isCancelled == true) {
                throw UploadCancelledException()
            }
            "读取失败：${error.javaClass.simpleName}"
        }
    }

    private val statusCommands = linkedMapOf(
        "model" to "getprop ro.product.model",
        "battery" to "dumpsys battery",
        "window" to "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|mFocusedWindow'",
        "wifi" to "cmd wifi status | grep -E 'Wifi is connected|WifiInfo'",
        "network" to "getprop gsm.network.type",
        "location" to "dumpsys location | grep -A 1 'last location'"
    )
}
