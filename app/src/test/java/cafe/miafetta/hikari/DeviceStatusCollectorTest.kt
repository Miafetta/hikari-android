package cafe.miafetta.hikari

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class DeviceStatusCollectorTest {

    @After
    fun tearDown() {
        ShizukuShell.resetForTesting()
        DeviceStatusCollector.resetForTesting()
    }

    @Test
    fun privateModeSnapshot_skipsAllShellCommandsAndReturnsAllNoneJson() {
        val shellCalls = AtomicInteger(0)
        ShizukuShell.commandExecutor = { _, _, _ ->
            shellCalls.incrementAndGet()
            error("Shell commands must not run when private mode is enabled")
        }

        val privateSettings = sampleSettings(privateMode = true)
        val snapshot = DeviceStatusCollector.collect(settings = privateSettings)

        assertEquals(0, shellCalls.get())
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, snapshot.model)
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, snapshot.batteryRaw)
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, snapshot.windowRaw)
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, snapshot.wifiRaw)
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, snapshot.networkRaw)
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, snapshot.locationRaw)
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, snapshot.currentAppPackage)
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, snapshot.currentAppName)

        val json = snapshot.toUploadJson(privateSettings) {
            error("App label resolver must not run in private mode")
        }
        assertEquals(SEVEN_KEYS, json.keySet())
        for (key in SEVEN_KEYS) {
            assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, json.getString(key))
            assertFalse(json.isNull(key))
        }
        assertFalse(json.has("window_raw"))
    }

    @Test
    fun normalMode_executesAllSixExpectedCommandsAndBuildsConsistentSnapshot() {
        val executedCommands = Collections.synchronizedList(mutableListOf<String>())
        val expectedResponses = mapOf(
            "getprop ro.product.model" to "EXAMPLE_MODEL",
            "dumpsys battery" to "level: 85\nstatus: 2",
            "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|mFocusedWindow'" to
                "mCurrentFocus=Window{1234567 u0 com.example.demo/com.example.demo.MainActivity}",
            "cmd wifi status | grep -E 'Wifi is connected|WifiInfo'" to
                "Wifi is connected to ExampleWiFi",
            "getprop gsm.network.type" to "LTE,NR",
            "dumpsys location | grep -A 1 'last location'" to "0.000000,0.000000"
        )

        ShizukuShell.commandExecutor = { command, _, _ ->
            executedCommands.add(command)
            expectedResponses.getValue(command)
        }

        val snapshot = DeviceStatusCollector.collect(settings = sampleSettings(privateMode = false))

        assertEquals(expectedResponses.keys, executedCommands.toSet())
        assertEquals(6, executedCommands.size)
        assertEquals("EXAMPLE_MODEL", snapshot.model)
        assertEquals("level: 85\nstatus: 2", snapshot.batteryRaw)
        assertEquals(
            "mCurrentFocus=Window{1234567 u0 com.example.demo/com.example.demo.MainActivity}",
            snapshot.windowRaw
        )
        assertEquals("Wifi is connected to ExampleWiFi", snapshot.wifiRaw)
        assertEquals("LTE,NR", snapshot.networkRaw)
        assertEquals("0.000000,0.000000", snapshot.locationRaw)
    }

    @Test
    fun sharedTotalDeadline_boundsSlowCommandsWithoutMultiplyingPerCommand() {
        DeviceStatusCollector.totalTimeoutMillis = 250L
        val releaseSlow = CountDownLatch(1)

        ShizukuShell.commandExecutor = { command, _, _ ->
            when {
                command.contains("gsm.network.type") || command.contains("dumpsys location") -> {
                    try {
                        releaseSlow.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    "LATE_OUTPUT"
                }

                command.contains("ro.product.model") -> "EXAMPLE_MODEL"
                command.contains("dumpsys battery") -> "level: 80"
                command.contains("dumpsys window") -> "mCurrentFocus=com.example.demo"
                else -> "Wifi is connected to ExampleWiFi"
            }
        }

        val startNanos = System.nanoTime()
        val snapshot = try {
            DeviceStatusCollector.collect(settings = sampleSettings(privateMode = false))
        } finally {
            releaseSlow.countDown()
        }
        val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertTrue(
            "Expected shared deadline (<1000ms), but took ${elapsedMillis}ms",
            elapsedMillis < 1_000L
        )
        assertEquals("EXAMPLE_MODEL", snapshot.model)
        assertEquals("level: 80", snapshot.batteryRaw)
        assertEquals("mCurrentFocus=com.example.demo", snapshot.windowRaw)
        assertEquals("Wifi is connected to ExampleWiFi", snapshot.wifiRaw)
        assertEquals("读取失败：TimeoutException", snapshot.networkRaw)
        assertEquals("读取失败：TimeoutException", snapshot.locationRaw)
    }

    @Test
    fun cancellationToken_cancelsBeforeAndDuringCollection() {
        val shellCalls = AtomicInteger(0)
        ShizukuShell.commandExecutor = { _, _, _ ->
            shellCalls.incrementAndGet()
            "EXAMPLE_MODEL"
        }

        val preCancelledToken = UploadCancellationToken().apply { cancel() }
        try {
            DeviceStatusCollector.collect(
                settings = sampleSettings(privateMode = false),
                cancellationToken = preCancelledToken
            )
            fail("Expected UploadCancelledException for pre-cancelled token")
        } catch (_: UploadCancelledException) {
            assertEquals(0, shellCalls.get())
        }

        val startedLatch = CountDownLatch(1)
        val blockLatch = CountDownLatch(1)
        val inFlightToken = UploadCancellationToken()
        inFlightToken.onCancel { blockLatch.countDown() }

        ShizukuShell.commandExecutor = { _, _, token ->
            startedLatch.countDown()
            try {
                blockLatch.await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                throw UploadCancelledException()
            }
            if (token?.isCancelled == true) {
                throw UploadCancelledException()
            }
            "UNEXPECTED"
        }

        val canceller = Thread {
            if (startedLatch.await(3, TimeUnit.SECONDS)) {
                inFlightToken.cancel()
            }
        }
        canceller.start()

        try {
            DeviceStatusCollector.collect(
                settings = sampleSettings(privateMode = false),
                cancellationToken = inFlightToken
            )
            fail("Expected UploadCancelledException during in-flight cancellation")
        } catch (_: UploadCancelledException) {
            assertTrue(inFlightToken.isCancelled)
        } finally {
            blockLatch.countDown()
            canceller.join(2_000L)
        }
    }

    @Test
    fun toUploadPreviewAndJson_withSettingsSnapshot_extractsEndOfLinePackageWithoutFabricatingLabel() {
        val normalSettings = sampleSettings(privateMode = false)
        val resolvedSnapshot = DeviceStatusSnapshot(
            model = "EXAMPLE_MODEL",
            batteryRaw = "level: 85",
            windowRaw = "mCurrentFocus=com.example.demo",
            wifiRaw = "Wifi is connected to ExampleWiFi",
            networkRaw = "LTE,NR",
            locationRaw = "0.000000,0.000000"
        )

        val resolvedJson = resolvedSnapshot.toUploadJson(normalSettings) { pkg ->
            if (pkg == "com.example.demo") "Example App" else null
        }
        assertEquals(SEVEN_KEYS, resolvedJson.keySet())
        assertEquals("com.example.demo", resolvedJson.getString("current_app_package"))
        assertEquals("Example App", resolvedJson.getString("current_app_name"))

        val blankLabelJson = resolvedSnapshot.toUploadJson(normalSettings) { "   " }
        assertEquals(SIX_KEYS, blankLabelJson.keySet())
        assertEquals("com.example.demo", blankLabelJson.getString("current_app_package"))
        assertFalse(blankLabelJson.has("current_app_name"))

        val uninstalledSnapshot = resolvedSnapshot.copy(
            windowRaw = "mCurrentFocus=com.example.uninstalled"
        )
        val uninstalledJson = uninstalledSnapshot.toUploadJson(normalSettings) { null }
        assertEquals(SIX_KEYS, uninstalledJson.keySet())
        assertEquals("com.example.uninstalled", uninstalledJson.getString("current_app_package"))
        assertFalse(uninstalledJson.has("current_app_name"))

        val blacklistedSettings = sampleSettings(
            privateMode = false,
            foregroundFilterMode = AppSettings.FOREGROUND_FILTER_BLACKLIST,
            foregroundFilterPackages = setOf("com.example.demo")
        )
        val blacklistedJson = resolvedSnapshot.toUploadJson(blacklistedSettings) { "Example App" }
        assertEquals(SEVEN_KEYS, blacklistedJson.keySet())
        assertEquals("EXAMPLE_MODEL", blacklistedJson.getString("model"))
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, blacklistedJson.getString("current_app_package"))
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, blacklistedJson.getString("current_app_name"))
    }

    private fun sampleSettings(
        privateMode: Boolean = false,
        foregroundFilterMode: String = AppSettings.FOREGROUND_FILTER_NONE,
        foregroundFilterPackages: Set<String> = emptySet()
    ): SettingsSnapshot {
        return SettingsSnapshot(
            serverUrl = "https://server-a.example/hikari/upload",
            uploadToken = "token-a",
            uploadIntervalMinutes = 15L,
            displayDelayMinutes = 0L,
            privateMode = privateMode,
            foregroundFilterMode = foregroundFilterMode,
            foregroundFilterPackages = foregroundFilterPackages,
            configVersion = 1L,
            connectionVersion = 1L,
            privacyVersion = 1L
        )
    }

    private fun JSONObject.keySet(): Set<String> = keys().asSequence().toSet()

    companion object {
        private val FIVE_KEYS = setOf(
            "model",
            "battery_raw",
            "wifi_raw",
            "net_raw",
            "location_raw"
        )
        private val SIX_KEYS = FIVE_KEYS + "current_app_package"
        private val SEVEN_KEYS = SIX_KEYS + "current_app_name"
    }
}
