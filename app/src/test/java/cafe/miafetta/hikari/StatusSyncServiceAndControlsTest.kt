package cafe.miafetta.hikari

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.testing.WorkManagerTestInitHelper
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class StatusSyncServiceAndControlsTest {

    private lateinit var context: Context
    private val servers = mutableListOf<MockWebServer>()
    private val workerExecutor = Executors.newSingleThreadExecutor()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettings.resetForTesting(context)

        val config = Configuration.Builder()
            .setExecutor(workerExecutor)
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
    }

    @After
    fun tearDown() {
        val manager = WorkManager.getInstance(context) as WorkManagerImpl
        manager.cancelAllWork().result.get(2, TimeUnit.SECONDS)
        workerExecutor.shutdownNow()
        workerExecutor.awaitTermination(3, TimeUnit.SECONDS)
        // Work 2.8.1 has no closeWorkDatabase helper and keeps Room off the compile classpath.
        val database: Any = manager.workDatabase
        database.javaClass.getMethod("close").invoke(database)
        WorkManagerImpl.setDelegate(null)
        servers.forEach { server ->
            runCatching { server.shutdown() }
        }
        servers.clear()
        StatusSyncService.resetForTesting()
        StatusSyncPowerKeeper.resetForTesting()
        StatusUploader.resetForTesting()
        ShizukuShell.resetForTesting()
        DeviceStatusCollector.resetForTesting()
        MainActivity.resetForTesting()
    }

    @Test
    fun powerKeeper_deduplicatesWithinCooldown_andStopsEarlyWhenCancelled() {
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        var fakeClock = 10_000L
        StatusSyncPowerKeeper.clockMillis = { fakeClock }

        val shellCalls = AtomicInteger(0)
        ShizukuShell.commandExecutor = { _, _, _ ->
            shellCalls.incrementAndGet()
            "ok"
        }

        StatusSyncPowerKeeper.applyBestEffort(context)
        assertEquals(6, shellCalls.get())

        fakeClock = 20_000L
        StatusSyncPowerKeeper.applyBestEffort(context)
        assertEquals(6, shellCalls.get())

        fakeClock = 75_000L
        StatusSyncPowerKeeper.applyBestEffort(context)
        assertEquals(12, shellCalls.get())

        fakeClock = 140_000L
        val cancelToken = UploadCancellationToken()
        val cancelledCalls = AtomicInteger(0)
        ShizukuShell.commandExecutor = { _, _, _ ->
            if (cancelledCalls.incrementAndGet() == 2) {
                cancelToken.cancel()
            }
            "ok"
        }
        StatusSyncPowerKeeper.applyBestEffort(context, cancelToken)
        assertEquals(2, cancelledCalls.get())
    }

    @Test
    fun syncService_actionStop_cancelsInFlightUpload_releasesWakeLock_andPreventsZombieNotification() {
        val server = startServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(5, TimeUnit.SECONDS)
        )

        val requestStarted = CountDownLatch(1)
        val callEnded = CountDownLatch(1)
        StatusUploader.clientOverride = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .eventListener(object : EventListener() {
                override fun requestBodyEnd(call: Call, byteCount: Long) {
                    requestStarted.countDown()
                }

                override fun callFailed(call: Call, ioe: java.io.IOException) {
                    callEnded.countDown()
                }

                override fun callEnd(call: Call) {
                    callEnded.countDown()
                }
            })
            .build()

        AppSettings.saveConnection(context, server.url("/hikari/upload").toString(), "example-token")
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        ShizukuShell.commandExecutor = { _, _, _ -> "ok" }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val serviceController = Robolectric.buildService(StatusSyncService::class.java).create()
        try {
            val service = serviceController.get()
            AppSettings.setAutoSyncEnabled(context, true)
            service.onStartCommand(
                Intent(context, StatusSyncService::class.java)
                    .setAction(StatusSyncService.ACTION_START),
                0,
                1
            )

            assertTrue(StatusSyncService.isRunning())
            assertTrue(requestStarted.await(3, TimeUnit.SECONDS))

            val stopResult = service.onStartCommand(
                Intent(context, StatusSyncService::class.java)
                    .setAction(StatusSyncService.ACTION_STOP),
                0,
                2
            )

            assertEquals(Service.START_NOT_STICKY, stopResult)
            assertFalse(StatusSyncService.isRunning())
            assertFalse(AppSettings.isAutoSyncEnabled(context))
            assertTrue(callEnded.await(3, TimeUnit.SECONDS))

            awaitCondition {
                ShadowPowerManager.getLatestWakeLock()?.isHeld != true
            }
            assertFalse(ShadowPowerManager.getLatestWakeLock()?.isHeld == true)

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            assertNull(
                Shadows.shadowOf(notificationManager)
                    .getNotification(StatusSyncService.NOTIFICATION_ID)
            )
        } finally {
            serviceController.destroy()
        }
    }

    @Test
    fun homeStop_beforeHeaders_cancelsWithoutWaitingForDestroy_andPreservesManualWork() {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(200))
        AppSettings.saveConnection(context, server.url("/").toString(), "")
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        ShizukuShell.commandExecutor = { _, _, _ -> "ok" }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }
        val connected = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val ended = CountDownLatch(1)
        StatusUploader.clientOverride = OkHttpClient.Builder()
            .addNetworkInterceptor { chain ->
                connected.countDown()
                check(resume.await(10, TimeUnit.SECONDS))
                chain.proceed(chain.request())
            }
            .eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: java.io.IOException) = ended.countDown()
                override fun callEnd(call: Call) = ended.countDown()
            })
            .build()
        val service = Robolectric.buildService(StatusSyncService::class.java).create()
        AppSettings.setAutoSyncEnabled(context, true)
        service.get().onStartCommand(Intent(StatusSyncService.ACTION_START), 0, 1)
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            assertTrue(connected.await(3, TimeUnit.SECONDS))
            screen.get().findViewById<Button>(R.id.btnUploadNow).performClick()
            awaitCondition { manualUploadState() == WorkInfo.State.ENQUEUED }
            screen.get().findViewById<Button>(R.id.btnStop).performClick()
            resume.countDown()
            assertTrue(ended.await(3, TimeUnit.SECONDS))
            assertEquals(0, server.requestCount)
            assertFalse(StatusSyncService.isRunning())
            assertFalse(AppSettings.isAutoSyncEnabled(context))
            assertEquals(WorkInfo.State.ENQUEUED, manualUploadState())
            assertFalse(ShadowPowerManager.getLatestWakeLock()?.isHeld == true)
            assertEquals(Service.START_NOT_STICKY,
                service.get().onStartCommand(Intent(StatusSyncService.ACTION_START), 0, 2))
            assertFalse(StatusSyncService.isRunning())
        } finally {
            resume.countDown()
            service.destroy()
            screen.pause().stop().destroy()
        }
    }

    @Test
    fun syncService_callTimeout_doesNotStopNextCycle() {
        val server = startServer()
        server.enqueue(MockResponse().setHeadersDelay(2, TimeUnit.SECONDS))
        server.enqueue(MockResponse().setResponseCode(200))
        AppSettings.saveConnection(context, server.url("/").toString(), "")
        AppSettings.saveUploadInterval(context, 1)
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        ShizukuShell.commandExecutor = { _, _, _ -> "ok" }
        val cycles = AtomicInteger()
        DeviceStatusCollector.collectOverride = { _, _ ->
            if (cycles.incrementAndGet() == 1) ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
            sampleSnapshot()
        }
        StatusUploader.clientOverride = OkHttpClient.Builder()
            .callTimeout(500, TimeUnit.MILLISECONDS).build()
        val controller = Robolectric.buildService(StatusSyncService::class.java).create()
        try {
            AppSettings.setAutoSyncEnabled(context, true)
            controller.get().onStartCommand(Intent(StatusSyncService.ACTION_START), 0, 1)
            awaitCondition { server.requestCount == 2 }
            assertTrue(StatusSyncService.isRunning())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun syncService_nullIntentRestart_stopsImmediatelyWhenAutoSyncDisabled() {
        AppSettings.setAutoSyncEnabled(context, false)
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ ->
            error("Collector must not run when auto-sync is disabled")
        }

        val serviceController = Robolectric.buildService(StatusSyncService::class.java).create()
        try {
            val service = serviceController.get()
            val startResult = service.onStartCommand(null, 0, 1)

            assertEquals(Service.START_NOT_STICKY, startResult)
            assertFalse(StatusSyncService.isRunning())
            assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
            assertFalse(ShadowPowerManager.getLatestWakeLock()?.isHeld == true)
        } finally {
            serviceController.destroy()
        }
    }

    @Test
    fun mainActivitySyncControls_blankUrlBlocksStartAndUpload_andNeverRunsPowerKeeperDirectly() {
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }
        val shellCalls = AtomicInteger(0)
        ShizukuShell.commandExecutor = { _, _, _ ->
            shellCalls.incrementAndGet()
            "ok"
        }
        Shadows.shadowOf(context as Application).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val btnStart = activity.findViewById<Button>(R.id.btnStart)
            val btnUploadNow = activity.findViewById<Button>(R.id.btnUploadNow)

            btnStart.performClick()
            assertFalse(StatusSyncService.isRunning())
            assertFalse(AppSettings.isAutoSyncEnabled(context))
            assertEquals(0, shellCalls.get())

            btnUploadNow.performClick()
            val workInfosBefore = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(StatusWorker.UPLOAD_NOW_WORK_NAME)
                .get(2, TimeUnit.SECONDS)
            assertTrue(workInfosBefore.isEmpty())

            AppSettings.saveConnection(
                context,
                "https://server-a.example/hikari/upload",
                "example-token"
            )
            btnStart.performClick()

            assertTrue(StatusSyncService.isRunning())
            assertTrue(AppSettings.isAutoSyncEnabled(context))
            assertEquals(0, shellCalls.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun firstRunningWorker_isNotShownAsSecondAttempt() {
        val server = startServer()
        server.enqueue(MockResponse().setHeadersDelay(2, TimeUnit.SECONDS))
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }
        AppSettings.saveConnection(context, server.url("/").toString(), "")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val status = activity.findViewById<TextView>(R.id.tvManualUploadStatus)
            activity.findViewById<Button>(R.id.btnUploadNow).performClick()
            val work = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(StatusWorker.UPLOAD_NOW_WORK_NAME).get().single()
            WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(work.id)
            awaitCondition {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                server.requestCount == 1 && status.text == activity.getString(R.string.manual_upload_status_running)
            }
            awaitCondition { manualUploadState() == WorkInfo.State.SUCCEEDED }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun mainActivitySyncControls_decouplesAutoSyncAndManualUpload_andReactsToRunningState() {
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }
        AppSettings.saveConnection(
            context,
            "https://server-a.example/hikari/upload",
            "example-token"
        )
        Shadows.shadowOf(context as Application).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val btnStart = activity.findViewById<Button>(R.id.btnStart)
            val btnStop = activity.findViewById<Button>(R.id.btnStop)
            val btnUploadNow = activity.findViewById<Button>(R.id.btnUploadNow)
            val btnCancelUpload = activity.findViewById<Button>(R.id.btnCancelUpload)
            val tvManualUploadStatus = activity.findViewById<TextView>(R.id.tvManualUploadStatus)

            btnStart.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(StatusSyncService.isRunning())
            assertEquals(View.VISIBLE, btnStop.visibility)

            btnUploadNow.performClick()
            awaitCondition {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                btnCancelUpload.visibility == View.VISIBLE
            }
            assertEquals(View.VISIBLE, tvManualUploadStatus.visibility)
            assertEquals(WorkInfo.State.ENQUEUED, manualUploadState())

            btnStop.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(StatusSyncService.isRunning())
            assertEquals(WorkInfo.State.ENQUEUED, manualUploadState())

            btnStart.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(StatusSyncService.isRunning())

            btnCancelUpload.performClick()
            awaitCondition {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                manualUploadState() == WorkInfo.State.CANCELLED &&
                    btnCancelUpload.visibility == View.GONE
            }
            assertTrue(StatusSyncService.isRunning())
            assertTrue(tvManualUploadStatus.text.toString().contains("已取消"))

            StatusSyncService.stop(context)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.VISIBLE, btnStart.visibility)
            assertTrue(btnStart.isEnabled)
            assertFalse(btnStop.isEnabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun manualUploadState(): WorkInfo.State? {
        return WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(StatusWorker.UPLOAD_NOW_WORK_NAME)
            .get(2, TimeUnit.SECONDS)
            .firstOrNull()
            ?.state
    }

    private fun startServer(): MockWebServer {
        return MockWebServer().also { server ->
            server.start()
            servers.add(server)
        }
    }

    private fun sampleSnapshot(): DeviceStatusSnapshot {
        return DeviceStatusSnapshot(
            model = "EXAMPLE_MODEL",
            batteryRaw = "level: 85\nstatus: 2",
            windowRaw = "mCurrentFocus=Window{1234567 u0 com.example.demo/com.example.demo.MainActivity}",
            wifiRaw = "Wifi is connected to ExampleWiFi",
            networkRaw = "LTE,NR",
            locationRaw = "0.000000,0.000000"
        )
    }

    private fun awaitCondition(timeoutMillis: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (System.nanoTime() < deadline) {
            if (condition()) {
                return
            }
            Thread.sleep(5)
        }
        assertTrue("Condition was not satisfied within ${timeoutMillis}ms", condition())
    }

    companion object {
        private const val PREFS_NAME = "hikari_settings"
    }
}
