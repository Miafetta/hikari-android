package cafe.miafetta.hikari

import android.content.Context
import android.os.SystemClock

object StatusSyncPowerKeeper {
    private const val MIN_REAPPLY_INTERVAL_MILLIS = 60_000L

    private val lock = Any()
    private var inProgress = false
    private var lastAppliedAtMillis: Long = Long.MIN_VALUE

    @Volatile
    internal var clockMillis: () -> Long = { SystemClock.elapsedRealtime() }

    fun applyBestEffort(
        context: Context,
        cancellationToken: UploadCancellationToken? = null
    ) {
        if (cancellationToken?.isCancelled == true || !ShizukuShell.hasPermission()) {
            return
        }

        val now = clockMillis()
        synchronized(lock) {
            if (inProgress) {
                return
            }
            if (lastAppliedAtMillis != Long.MIN_VALUE &&
                now - lastAppliedAtMillis < MIN_REAPPLY_INTERVAL_MILLIS
            ) {
                return
            }
            inProgress = true
        }

        var completedAll = false
        try {
            val packageName = context.packageName
            val commands = listOf(
                "cmd deviceidle whitelist +$packageName",
                "dumpsys deviceidle whitelist +$packageName",
                "cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow",
                "cmd appops set $packageName RUN_IN_BACKGROUND allow",
                "cmd appops set $packageName START_FOREGROUND allow",
                "cmd appops set $packageName WAKE_LOCK allow"
            )

            for (command in commands) {
                if (cancellationToken?.isCancelled == true) {
                    return
                }
                runCatching {
                    ShizukuShell.run(
                        command = command,
                        timeoutSeconds = 5,
                        cancellationToken = cancellationToken
                    )
                }.onFailure { error ->
                    if (error is UploadCancelledException) {
                        return
                    }
                }
            }
            completedAll = cancellationToken?.isCancelled != true
        } finally {
            synchronized(lock) {
                if (completedAll) {
                    lastAppliedAtMillis = clockMillis()
                }
                inProgress = false
            }
        }
    }

    internal fun resetForTesting() {
        synchronized(lock) {
            inProgress = false
            lastAppliedAtMillis = Long.MIN_VALUE
        }
        clockMillis = { SystemClock.elapsedRealtime() }
    }
}
