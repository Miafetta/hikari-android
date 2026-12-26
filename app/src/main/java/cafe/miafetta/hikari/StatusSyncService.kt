package cafe.miafetta.hikari

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class StatusSyncService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    private val syncGeneration = AtomicLong(0L)
    private val activeToken = AtomicReference<UploadCancellationToken?>(null)
    private val wakeLockGuard = Any()
    private val notificationLock = Any()
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        instance = WeakReference(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSyncService()
            return START_NOT_STICKY
        }

        // A previously queued start can arrive after the user tapped Stop.
        if (!AppSettings.isAutoSyncEnabled(applicationContext)) {
            setServiceActive(false)
            stopSelf()
            return START_NOT_STICKY
        }

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(getString(R.string.notification_sync_starting)),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )
        setServiceActive(true)

        if (running.compareAndSet(false, true)) {
            val generation = syncGeneration.incrementAndGet()
            executor.execute {
                try {
                    runSyncLoop(generation)
                } finally {
                    if (syncGeneration.get() == generation) {
                        running.set(false)
                        stopSelf()
                    }
                }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        if (instance?.get() === this) instance = null
        cancelActiveSync()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun cancelActiveSync() {
        syncGeneration.incrementAndGet()
        running.set(false)
        activeToken.getAndSet(null)?.cancel()
        setServiceActive(false)
        releaseWakeLock()
        cancelNotification()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun isGenerationActive(generation: Long): Boolean {
        return running.get() && syncGeneration.get() == generation
    }

    private fun runSyncLoop(generation: Long) {
        val powerKeeperToken = UploadCancellationToken()
        activeToken.set(powerKeeperToken)
        if (isGenerationActive(generation)) {
            withBoundedWakeLock {
                StatusSyncPowerKeeper.applyBestEffort(applicationContext, powerKeeperToken)
            }
        }
        activeToken.compareAndSet(powerKeeperToken, null)

        while (isGenerationActive(generation)) {
            val token = UploadCancellationToken()
            activeToken.set(token)
            if (!isGenerationActive(generation)) {
                token.cancel()
                activeToken.compareAndSet(token, null)
                break
            }

            val startedAt = SystemClock.elapsedRealtime()
            val result = withBoundedWakeLock {
                StatusUploader.upload(
                    context = applicationContext,
                    cancellationToken = token
                )
            }
            activeToken.compareAndSet(token, null)

            if (!isGenerationActive(generation) || token.isCancelled) {
                break
            }

            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            val message = if (result.success) {
                getString(R.string.notification_sync_last_success, time)
            } else {
                getString(R.string.notification_sync_last_failed, result.message, time)
            }

            if (!isGenerationActive(generation) || token.isCancelled) {
                break
            }
            updateNotification(generation, message)
            sleepUntilNextUpload(generation, startedAt)
        }
    }

    private fun sleepUntilNextUpload(generation: Long, uploadStartedAt: Long) {
        while (isGenerationActive(generation)) {
            val intervalMinutes = AppSettings.uploadIntervalMinutes(applicationContext)
                .coerceAtLeast(AppSettings.MIN_UPLOAD_INTERVAL_MINUTES)
            val nextUploadAt = uploadStartedAt + TimeUnit.MINUTES.toMillis(intervalMinutes)
            val remainingMillis = nextUploadAt - SystemClock.elapsedRealtime()
            if (remainingMillis <= 0) {
                return
            }
            val sleepMillis = minOf(remainingMillis, SLEEP_CHUNK_MILLIS)
            try {
                Thread.sleep(sleepMillis)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                if (syncGeneration.get() == generation) {
                    running.set(false)
                }
                return
            }
        }
    }

    private inline fun <T> withBoundedWakeLock(block: () -> T): T {
        acquireWakeLock()
        return try {
            block()
        } finally {
            releaseWakeLock()
        }
    }

    private fun acquireWakeLock() {
        synchronized(wakeLockGuard) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val current = wakeLock ?: powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "$packageName:hikari-sync"
            ).apply {
                setReferenceCounted(false)
            }.also { wakeLock = it }
            current.acquire(UPLOAD_WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        synchronized(wakeLockGuard) {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
    }

    private fun stopSyncService() {
        cancelActiveSync()
        AppSettings.setAutoSyncEnabled(applicationContext, false)
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun updateNotification(generation: Long, content: String) {
        synchronized(notificationLock) {
            if (!isGenerationActive(generation) || !serviceActive.get()) {
                return
            }
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.notify(NOTIFICATION_ID, buildNotification(content))
        }
    }

    private fun cancelNotification() {
        synchronized(notificationLock) {
            runCatching {
                getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            }
        }
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, StatusSyncService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hikari_status)
            .setContentTitle(getString(R.string.notification_sync_title))
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_stop_24, getString(R.string.notification_sync_stop), stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }

        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_sync_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    companion object {
        // Service callbacks and the home button run on the main thread.
        private var instance: WeakReference<StatusSyncService>? = null
        private val serviceActive = AtomicBoolean(false)
        private val _runningState = MutableLiveData(false)
        val runningState: LiveData<Boolean> = _runningState

        internal const val ACTION_START = "cafe.miafetta.hikari.action.START_SYNC"
        internal const val ACTION_STOP = "cafe.miafetta.hikari.action.STOP_SYNC"
        private const val NOTIFICATION_CHANNEL_ID = "hikari_foreground"
        internal const val NOTIFICATION_ID = 2001
        private const val SLEEP_CHUNK_MILLIS = 5_000L
        private const val UPLOAD_WAKE_LOCK_TIMEOUT_MS = 120_000L

        fun start(context: Context): Boolean {
            val appContext = context.applicationContext ?: context
            AppSettings.setAutoSyncEnabled(appContext, true)
            setServiceActive(true)
            val intent = Intent(appContext, StatusSyncService::class.java).setAction(ACTION_START)
            return runCatching {
                ContextCompat.startForegroundService(appContext, intent)
                true
            }.getOrElse {
                AppSettings.setAutoSyncEnabled(appContext, false)
                setServiceActive(false)
                false
            }
        }

        fun stop(context: Context) {
            instance?.get()?.let {
                it.stopSyncService()
                return
            }
            val appContext = context.applicationContext ?: context
            AppSettings.setAutoSyncEnabled(appContext, false)
            setServiceActive(false)
            runCatching {
                appContext.stopService(Intent(appContext, StatusSyncService::class.java))
            }
        }

        fun isRunning(): Boolean = serviceActive.get()

        internal fun resetForTesting() {
            setServiceActive(false)
        }

        private fun setServiceActive(active: Boolean) {
            serviceActive.set(active)
            if (Looper.myLooper() == Looper.getMainLooper()) {
                _runningState.value = active
            } else {
                _runningState.postValue(active)
            }
        }
    }
}
