package cafe.miafetta.hikari

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class MainActivityPreviewTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettings.resetForTesting(context)
        installApp(DEMO_PACKAGE, DEMO_APP_LABEL)
    }

    @After
    fun tearDown() {
        ShizukuShell.resetForTesting()
        DeviceStatusCollector.resetForTesting()
        MainActivity.resetForTesting()
    }

    @Test
    fun returningFromSettingsWithPrivateModeOn_immediatelyReplacesSensitiveFieldsWithNoneWithoutShellCalls() {
        val collectCalls = AtomicInteger(0)
        val shellCalls = AtomicInteger(0)
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        ShizukuShell.commandExecutor = { _, _, _ ->
            shellCalls.incrementAndGet()
            error("Should not invoke shell directly")
        }
        DeviceStatusCollector.collectOverride = { _, _ ->
            collectCalls.incrementAndGet()
            sampleSnapshot()
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            awaitMainCondition {
                activity.findViewById<TextView>(R.id.tvModelValue).text.toString() == SAMPLE_MODEL
            }
            assertEquals(1, collectCalls.get())
            assertEquals(DEMO_PACKAGE, activity.findViewById<TextView>(R.id.tvCurrentAppPackageValue).text.toString())
            assertEquals(DEMO_APP_LABEL, activity.findViewById<TextView>(R.id.tvCurrentAppNameValue).text.toString())
            assertEquals(SAMPLE_WIFI, activity.findViewById<TextView>(R.id.tvWifiValue).text.toString())
            assertEquals(SAMPLE_LOCATION, activity.findViewById<TextView>(R.id.tvLocationValue).text.toString())

            controller.pause()
            AppSettings.savePrivateMode(context, true)
            controller.resume()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, collectCalls.get())
            assertEquals(0, shellCalls.get())
            assertAllPreviewValuesEqual(activity, AppSettings.PRIVATE_STATUS_MESSAGE)
            assertTrue(
                activity.findViewById<TextView>(R.id.tvLastUpdated)
                    .text
                    .toString()
                    .contains("不公开展示已开启")
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun returningFromSettingsWithBlacklistAdded_immediatelyHidesForegroundAppWithUpdatedNote() {
        val collectCalls = AtomicInteger(0)
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ ->
            collectCalls.incrementAndGet()
            sampleSnapshot()
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            awaitMainCondition {
                activity.findViewById<TextView>(R.id.tvCurrentAppNameValue).text.toString() == DEMO_APP_LABEL
            }
            assertEquals(1, collectCalls.get())

            controller.pause()
            AppSettings.saveForegroundFilter(
                context,
                AppSettings.FOREGROUND_FILTER_BLACKLIST,
                setOf(DEMO_PACKAGE)
            )
            controller.resume()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, collectCalls.get())
            assertEquals(
                AppSettings.PRIVATE_STATUS_MESSAGE,
                activity.findViewById<TextView>(R.id.tvCurrentAppPackageValue).text.toString()
            )
            assertEquals(
                AppSettings.PRIVATE_STATUS_MESSAGE,
                activity.findViewById<TextView>(R.id.tvCurrentAppNameValue).text.toString()
            )
            assertEquals(SAMPLE_MODEL, activity.findViewById<TextView>(R.id.tvModelValue).text.toString())
            assertEquals(SAMPLE_WIFI, activity.findViewById<TextView>(R.id.tvWifiValue).text.toString())
            assertEquals(SAMPLE_LOCATION, activity.findViewById<TextView>(R.id.tvLocationValue).text.toString())
            val lastUpdated = activity.findViewById<TextView>(R.id.tvLastUpdated).text.toString()
            assertTrue("Expected updated-from-settings note, got: $lastUpdated", lastUpdated.contains("已按当前设置更新"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun firstTimeShizukuAuthorizationOnResume_automaticallyLoadsPreview() {
        val collectCalls = AtomicInteger(0)
        var currentStatus = ShizukuStatus.NEEDS_PERMISSION
        ShizukuShell.statusProvider = { currentStatus }
        DeviceStatusCollector.collectOverride = { _, _ ->
            collectCalls.incrementAndGet()
            sampleSnapshot()
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertEquals(0, collectCalls.get())
            assertAllPreviewValuesEqual(activity, context.getString(R.string.preview_waiting))

            controller.pause()
            currentStatus = ShizukuStatus.AUTHORIZED
            controller.resume()

            awaitMainCondition {
                activity.findViewById<TextView>(R.id.tvModelValue).text.toString() == SAMPLE_MODEL
            }
            assertEquals(1, collectCalls.get())
            assertEquals(DEMO_APP_LABEL, activity.findViewById<TextView>(R.id.tvCurrentAppNameValue).text.toString())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun shizukuRevokedOrStoppedOnResume_immediatelyClearsSensitivePreview() {
        var currentStatus = ShizukuStatus.AUTHORIZED
        ShizukuShell.statusProvider = { currentStatus }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            awaitMainCondition {
                activity.findViewById<TextView>(R.id.tvWifiValue).text.toString() == SAMPLE_WIFI
            }

            controller.pause()
            currentStatus = ShizukuStatus.UNAVAILABLE
            controller.resume()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val expectedUnavailable = context.getString(R.string.preview_unavailable)
            assertEquals(expectedUnavailable, activity.findViewById<TextView>(R.id.tvLastUpdated).text.toString())
            assertAllPreviewValuesEqual(activity, expectedUnavailable)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun statusAndPreviewFollowPermissionChangesWithoutLeavingHome() {
        var status = ShizukuStatus.AUTHORIZED
        ShizukuShell.statusProvider = { status }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val card = activity.findViewById<TextView>(R.id.tvStatus)
            val refresh = activity.findViewById<TextView>(R.id.btnRefresh)
            fun hasSample() = activity.findViewById<TextView>(R.id.tvModelValue).text.toString() == SAMPLE_MODEL
            awaitMainCondition { hasSample() }
            for (id in listOf(R.id.btnRefresh, R.id.btnStart, R.id.btnUploadNow)) {
                status = ShizukuStatus.UNAVAILABLE
                activity.findViewById<TextView>(id).performClick()
                assertEquals(activity.getString(R.string.status_unavailable), card.text)
                assertAllPreviewValuesEqual(activity, activity.getString(R.string.preview_unavailable))
                status = ShizukuStatus.NEEDS_PERMISSION
                activity.findViewById<TextView>(id).performClick()
                assertEquals(activity.getString(R.string.status_needs_permission), card.text)
                assertAllPreviewValuesEqual(activity, activity.getString(R.string.preview_waiting))
                status = ShizukuStatus.AUTHORIZED
                refresh.performClick()
                awaitMainCondition { hasSample() }
                assertEquals(activity.getString(R.string.status_authorized), card.text)
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun recoveredPermissionOnSyncActionsOffersRefreshWithoutCollecting() {
        var status = ShizukuStatus.UNAVAILABLE
        val collectCalls = AtomicInteger(0)
        ShizukuShell.statusProvider = { status }
        DeviceStatusCollector.collectOverride = { _, _ ->
            collectCalls.incrementAndGet()
            sampleSnapshot()
        }
        assertTrue(AppSettings.snapshot(context).serverUrl.isBlank())
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val card = activity.findViewById<TextView>(R.id.tvStatus)
            val lastUpdated = activity.findViewById<TextView>(R.id.tvLastUpdated)
            val ready = activity.getString(R.string.preview_ready)
            for (id in listOf(R.id.btnStart, R.id.btnUploadNow)) {
                val button = activity.findViewById<TextView>(id)
                for (initial in listOf(ShizukuStatus.UNAVAILABLE, ShizukuStatus.NEEDS_PERMISSION)) {
                    status = initial
                    button.performClick()
                    status = ShizukuStatus.AUTHORIZED
                    button.performClick()
                    assertEquals(activity.getString(R.string.status_authorized), card.text)
                    assertEquals(ready, lastUpdated.text)
                    assertAllPreviewValuesEqual(activity, ready)
                }
            }
            assertEquals(0, collectCalls.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun permissionLostDuringCollectionClearsCardAndDiscardsCompletedSnapshot() {
        val status = AtomicReference(ShizukuStatus.AUTHORIZED)
        ShizukuShell.statusProvider = { status.get() }
        DeviceStatusCollector.collectOverride = { _, _ ->
            status.set(ShizukuStatus.NEEDS_PERMISSION)
            sampleSnapshot()
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val card = activity.findViewById<TextView>(R.id.tvStatus)
            awaitMainCondition { card.text == activity.getString(R.string.status_needs_permission) }
            assertAllPreviewValuesEqual(activity, activity.getString(R.string.preview_waiting))
            assertTrue(activity.findViewById<TextView>(R.id.btnRefresh).isEnabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun overlappingRefreshCompletingOutOfOrder_neverOverwritesNewerResult() {
        val req1Started = CountDownLatch(1)
        val req1Release = CountDownLatch(1)
        val req1TaskFinished = CountDownLatch(1)
        val invocation = AtomicInteger(0)

        MainActivity.previewExecutorFactory = {
            CompletionTrackingExecutor(Executors.newFixedThreadPool(2)) { taskIndex ->
                if (taskIndex == 1) {
                    req1TaskFinished.countDown()
                }
            }
        }
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ ->
            if (invocation.incrementAndGet() == 1) {
                req1Started.countDown()
                req1Release.await(5, TimeUnit.SECONDS)
                sampleSnapshot(model = "STALE_MODEL")
            } else {
                sampleSnapshot(model = "FRESH_MODEL")
            }
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertTrue(req1Started.await(3, TimeUnit.SECONDS))

            activity.loadStatusPreview()
            awaitMainCondition {
                activity.findViewById<TextView>(R.id.tvModelValue).text.toString() == "FRESH_MODEL"
            }

            req1Release.countDown()
            assertTrue(req1TaskFinished.await(3, TimeUnit.SECONDS))
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals("FRESH_MODEL", activity.findViewById<TextView>(R.id.tvModelValue).text.toString())
        } finally {
            req1Release.countDown()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun midFlightPrivateModeToggle_preventsLateCollectionFromOverwritingNone() {
        val reqStarted = CountDownLatch(1)
        val reqRelease = CountDownLatch(1)
        val reqTaskFinished = CountDownLatch(1)

        MainActivity.previewExecutorFactory = {
            CompletionTrackingExecutor(Executors.newSingleThreadExecutor()) { taskIndex ->
                if (taskIndex == 1) {
                    reqTaskFinished.countDown()
                }
            }
        }
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ ->
            reqStarted.countDown()
            reqRelease.await(5, TimeUnit.SECONDS)
            sampleSnapshot()
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertTrue(reqStarted.await(3, TimeUnit.SECONDS))

            controller.pause()
            AppSettings.savePrivateMode(context, true)
            controller.resume()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertAllPreviewValuesEqual(activity, AppSettings.PRIVATE_STATUS_MESSAGE)

            reqRelease.countDown()
            assertTrue(reqTaskFinished.await(3, TimeUnit.SECONDS))
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertAllPreviewValuesEqual(activity, AppSettings.PRIVATE_STATUS_MESSAGE)
        } finally {
            reqRelease.countDown()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun previewRendering_formatsBatteryTruncationDelaySuffixAndOmittedForegroundFields() {
        AppSettings.saveDisplayDelay(context, 5L)
        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        val longWifi = "W".repeat(400)
        DeviceStatusCollector.collectOverride = { _, _ ->
            DeviceStatusSnapshot(
                model = SAMPLE_MODEL,
                batteryRaw = """
                    Current Battery Service state:
                      AC powered: false
                      USB powered: true
                      Wireless powered: false
                      status: 2
                      level: 85
                      temperature: 315
                """.trimIndent(),
                windowRaw = "无输出",
                wifiRaw = longWifi,
                networkRaw = SAMPLE_NETWORK,
                locationRaw = SAMPLE_LOCATION
            )
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            awaitMainCondition {
                activity.findViewById<TextView>(R.id.tvModelValue).text.toString() == SAMPLE_MODEL
            }

            val batteryText = activity.findViewById<TextView>(R.id.tvBatteryValue).text.toString()
            assertTrue(batteryText.contains("电量 85%"))
            assertTrue(batteryText.contains("状态 充电中"))
            assertTrue(batteryText.contains("温度 31.5 C"))
            assertTrue(batteryText.contains("供电 AC=false / USB=true / 无线充电=false"))

            val wifiText = activity.findViewById<TextView>(R.id.tvWifiValue).text.toString()
            assertEquals("W".repeat(360) + "\n...", wifiText)

            val lastUpdated = activity.findViewById<TextView>(R.id.tvLastUpdated).text.toString()
            assertTrue("Expected delay suffix, got: $lastUpdated", lastUpdated.contains("延迟 5 分钟"))

            val omittedText = context.getString(R.string.preview_omitted_field)
            assertEquals(
                omittedText,
                activity.findViewById<TextView>(R.id.tvCurrentAppPackageValue).text.toString()
            )
            assertEquals(
                omittedText,
                activity.findViewById<TextView>(R.id.tvCurrentAppNameValue).text.toString()
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun sampleSnapshot(model: String = SAMPLE_MODEL): DeviceStatusSnapshot {
        return DeviceStatusSnapshot(
            model = model,
            batteryRaw = "level: 85\nstatus: 2",
            windowRaw = "mCurrentFocus=Window{1234567 u0 $DEMO_PACKAGE/$DEMO_PACKAGE.MainActivity}",
            wifiRaw = SAMPLE_WIFI,
            networkRaw = SAMPLE_NETWORK,
            locationRaw = SAMPLE_LOCATION
        )
    }

    private fun installApp(packageName: String, label: String) {
        val appInfo = ApplicationInfo().apply {
            this.packageName = packageName
            nonLocalizedLabel = label
        }
        val packageInfo = PackageInfo().apply {
            this.packageName = packageName
            applicationInfo = appInfo
        }
        Shadows.shadowOf(context.packageManager).installPackage(packageInfo)
    }

    private fun assertAllPreviewValuesEqual(activity: MainActivity, expected: String) {
        val ids = listOf(
            R.id.tvModelValue,
            R.id.tvBatteryValue,
            R.id.tvCurrentAppPackageValue,
            R.id.tvCurrentAppNameValue,
            R.id.tvWifiValue,
            R.id.tvNetworkValue,
            R.id.tvLocationValue
        )
        for (id in ids) {
            assertEquals(expected, activity.findViewById<TextView>(id).text.toString())
        }
    }

    private fun awaitMainCondition(timeoutMillis: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) {
                return
            }
            Thread.sleep(5)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition was not satisfied within ${timeoutMillis}ms", condition())
    }

    private class CompletionTrackingExecutor(
        private val delegate: ExecutorService,
        private val onTaskCompleted: (Int) -> Unit
    ) : AbstractExecutorService() {
        private val counter = AtomicInteger(0)

        override fun execute(command: Runnable) {
            val taskIndex = counter.incrementAndGet()
            delegate.execute {
                try {
                    command.run()
                } finally {
                    onTaskCompleted(taskIndex)
                }
            }
        }

        override fun shutdown() = delegate.shutdown()
        override fun shutdownNow(): MutableList<Runnable> = delegate.shutdownNow()
        override fun isShutdown(): Boolean = delegate.isShutdown
        override fun isTerminated(): Boolean = delegate.isTerminated
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean =
            delegate.awaitTermination(timeout, unit)
    }

    companion object {
        private const val PREFS_NAME = "hikari_settings"
        private const val SAMPLE_MODEL = "EXAMPLE_MODEL"
        private const val SAMPLE_WIFI = "Wifi is connected to ExampleWiFi"
        private const val SAMPLE_NETWORK = "LTE,NR"
        private const val SAMPLE_LOCATION = "0.000000,0.000000"
        private const val DEMO_PACKAGE = "com.example.demo"
        private const val DEMO_APP_LABEL = "Example App"
    }
}
