package cafe.miafetta.hikari

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class DeviceStatusSnapshotTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        installApp(DEMO_PACKAGE, DEMO_APP_LABEL)
        installApp(PRIVATE_PACKAGE, PRIVATE_APP_LABEL)
    }

    @Test
    fun normalMode_withResolvedApp_outputsExactlySevenKeysWithoutWindowRawOrNulls() {
        configureSettings()
        val snapshot = createSnapshot(windowRaw = windowDumpFor(DEMO_PACKAGE))

        val json = snapshot.toUploadJson(context)

        assertEquals(SEVEN_KEYS, json.keySet())
        assertBaseFieldsUnchanged(json)
        assertEquals(DEMO_PACKAGE, json.getString("current_app_package"))
        assertEquals(DEMO_APP_LABEL, json.getString("current_app_name"))
        assertNoWindowRawOrJsonNulls(json)
        assertFalse(json.toString().contains("mCurrentFocus"))
        assertFalse(json.toString().contains("MainActivity"))
    }

    @Test
    fun normalMode_withUnresolvedAppLabel_outputsSixKeysAndOmitsCurrentAppName() {
        configureSettings()
        val snapshot = createSnapshot(windowRaw = windowDumpFor(UNINSTALLED_PACKAGE))

        val preview = snapshot.toUploadPreview(context)
        val json = snapshot.toUploadJson(context)

        assertEquals(UNINSTALLED_PACKAGE, preview.currentAppPackage)
        assertNull(preview.currentAppName)
        assertEquals(SIX_KEYS, json.keySet())
        assertBaseFieldsUnchanged(json)
        assertEquals(UNINSTALLED_PACKAGE, json.getString("current_app_package"))
        assertFalse(json.has("current_app_name"))
        assertNoWindowRawOrJsonNulls(json)
    }

    @Test
    fun normalMode_whenPackageExtractionFails_outputsFiveKeysAndOmitsForegroundFields() {
        configureSettings()
        val failureOutputs = listOf(
            "",
            "无输出",
            "执行超时",
            "读取失败：TimeoutException"
        )

        for (rawOutput in failureOutputs) {
            val snapshot = createSnapshot(windowRaw = rawOutput)
            val preview = snapshot.toUploadPreview(context)
            val json = snapshot.toUploadJson(context)

            assertNull("Expected null package for '$rawOutput'", preview.currentAppPackage)
            assertNull("Expected null label for '$rawOutput'", preview.currentAppName)
            assertEquals("Expected 5 keys for '$rawOutput'", FIVE_KEYS, json.keySet())
            assertBaseFieldsUnchanged(json)
            assertFalse(json.has("current_app_package"))
            assertFalse(json.has("current_app_name"))
            assertNoWindowRawOrJsonNulls(json)
        }
    }

    @Test
    fun privateModeOn_outputsAllSevenKeysAsNone_overridingFilterAndMissingPackage() {
        configureSettings(
            privateMode = true,
            foregroundFilterMode = AppSettings.FOREGROUND_FILTER_WHITELIST,
            foregroundFilterPackages = setOf(DEMO_PACKAGE)
        )
        val resolvedJson = createSnapshot(windowRaw = windowDumpFor(DEMO_PACKAGE))
            .toUploadJson(context)
        assertAllSevenKeysAreNone(resolvedJson)

        configureSettings(
            privateMode = true,
            foregroundFilterMode = AppSettings.FOREGROUND_FILTER_BLACKLIST,
            foregroundFilterPackages = setOf(PRIVATE_PACKAGE)
        )
        val missingPackageJson = createSnapshot(windowRaw = "")
            .toUploadJson(context)
        assertAllSevenKeysAreNone(missingPackageJson)
    }

    @Test
    fun filterOff_behavesAsNormalModeEvenWhenPackagesExistInSettings() {
        configureSettings(
            privateMode = false,
            foregroundFilterMode = AppSettings.FOREGROUND_FILTER_NONE,
            foregroundFilterPackages = setOf(DEMO_PACKAGE, PRIVATE_PACKAGE)
        )

        val resolvedJson = createSnapshot(windowRaw = windowDumpFor(DEMO_PACKAGE))
            .toUploadJson(context)
        assertEquals(SEVEN_KEYS, resolvedJson.keySet())
        assertBaseFieldsUnchanged(resolvedJson)
        assertEquals(DEMO_PACKAGE, resolvedJson.getString("current_app_package"))
        assertEquals(DEMO_APP_LABEL, resolvedJson.getString("current_app_name"))
        assertNoWindowRawOrJsonNulls(resolvedJson)

        val unresolvedJson = createSnapshot(windowRaw = windowDumpFor(UNINSTALLED_PACKAGE))
            .toUploadJson(context)
        assertEquals(SIX_KEYS, unresolvedJson.keySet())
        assertBaseFieldsUnchanged(unresolvedJson)
        assertEquals(UNINSTALLED_PACKAGE, unresolvedJson.getString("current_app_package"))
        assertFalse(unresolvedJson.has("current_app_name"))
        assertNoWindowRawOrJsonNulls(unresolvedJson)

        val unextractedJson = createSnapshot(windowRaw = "")
            .toUploadJson(context)
        assertEquals(FIVE_KEYS, unextractedJson.keySet())
        assertBaseFieldsUnchanged(unextractedJson)
        assertNoWindowRawOrJsonNulls(unextractedJson)
    }

    @Test
    fun blacklistNonEmpty_hidesMatchingPackageAndKeepsNonMatchingOrUnextractedNormal() {
        configureSettings(
            privateMode = false,
            foregroundFilterMode = AppSettings.FOREGROUND_FILTER_BLACKLIST,
            foregroundFilterPackages = setOf(PRIVATE_PACKAGE)
        )

        val hiddenJson = createSnapshot(windowRaw = windowDumpFor(PRIVATE_PACKAGE))
            .toUploadJson(context)
        assertForegroundHiddenOnly(hiddenJson)

        val allowedResolvedJson = createSnapshot(windowRaw = windowDumpFor(DEMO_PACKAGE))
            .toUploadJson(context)
        assertEquals(SEVEN_KEYS, allowedResolvedJson.keySet())
        assertBaseFieldsUnchanged(allowedResolvedJson)
        assertEquals(DEMO_PACKAGE, allowedResolvedJson.getString("current_app_package"))
        assertEquals(DEMO_APP_LABEL, allowedResolvedJson.getString("current_app_name"))
        assertNoWindowRawOrJsonNulls(allowedResolvedJson)

        val allowedUnresolvedJson = createSnapshot(windowRaw = windowDumpFor(UNINSTALLED_PACKAGE))
            .toUploadJson(context)
        assertEquals(SIX_KEYS, allowedUnresolvedJson.keySet())
        assertBaseFieldsUnchanged(allowedUnresolvedJson)
        assertEquals(UNINSTALLED_PACKAGE, allowedUnresolvedJson.getString("current_app_package"))
        assertFalse(allowedUnresolvedJson.has("current_app_name"))
        assertNoWindowRawOrJsonNulls(allowedUnresolvedJson)

        val unextractedJson = createSnapshot(windowRaw = "无输出")
            .toUploadJson(context)
        assertEquals(FIVE_KEYS, unextractedJson.keySet())
        assertBaseFieldsUnchanged(unextractedJson)
        assertFalse(unextractedJson.has("current_app_package"))
        assertFalse(unextractedJson.has("current_app_name"))
        assertNoWindowRawOrJsonNulls(unextractedJson)
    }

    @Test
    fun whitelistNonEmpty_allowsMatchingPackagesAndHidesNonMatchingOrUnextracted() {
        configureSettings(
            privateMode = false,
            foregroundFilterMode = AppSettings.FOREGROUND_FILTER_WHITELIST,
            foregroundFilterPackages = setOf(DEMO_PACKAGE, UNINSTALLED_PACKAGE)
        )

        val allowedResolvedJson = createSnapshot(windowRaw = windowDumpFor(DEMO_PACKAGE))
            .toUploadJson(context)
        assertEquals(SEVEN_KEYS, allowedResolvedJson.keySet())
        assertBaseFieldsUnchanged(allowedResolvedJson)
        assertEquals(DEMO_PACKAGE, allowedResolvedJson.getString("current_app_package"))
        assertEquals(DEMO_APP_LABEL, allowedResolvedJson.getString("current_app_name"))
        assertNoWindowRawOrJsonNulls(allowedResolvedJson)

        val allowedUnresolvedJson = createSnapshot(windowRaw = windowDumpFor(UNINSTALLED_PACKAGE))
            .toUploadJson(context)
        assertEquals(SIX_KEYS, allowedUnresolvedJson.keySet())
        assertBaseFieldsUnchanged(allowedUnresolvedJson)
        assertEquals(UNINSTALLED_PACKAGE, allowedUnresolvedJson.getString("current_app_package"))
        assertFalse(allowedUnresolvedJson.has("current_app_name"))
        assertNoWindowRawOrJsonNulls(allowedUnresolvedJson)

        val nonMatchingJson = createSnapshot(windowRaw = windowDumpFor(PRIVATE_PACKAGE))
            .toUploadJson(context)
        assertForegroundHiddenOnly(nonMatchingJson)

        val unextractedJson = createSnapshot(windowRaw = "无输出")
            .toUploadJson(context)
        assertForegroundHiddenOnly(unextractedJson)
    }

    @Test
    fun emptyBlacklistAndEmptyWhitelist_doNotHideForegroundApp() {
        val modes = listOf(
            AppSettings.FOREGROUND_FILTER_BLACKLIST,
            AppSettings.FOREGROUND_FILTER_WHITELIST
        )

        for (mode in modes) {
            configureSettings(
                privateMode = false,
                foregroundFilterMode = mode,
                foregroundFilterPackages = emptySet()
            )

            val resolvedJson = createSnapshot(windowRaw = windowDumpFor(DEMO_PACKAGE))
                .toUploadJson(context)
            assertEquals("Expected 7 keys for empty $mode", SEVEN_KEYS, resolvedJson.keySet())
            assertBaseFieldsUnchanged(resolvedJson)
            assertEquals(DEMO_PACKAGE, resolvedJson.getString("current_app_package"))
            assertEquals(DEMO_APP_LABEL, resolvedJson.getString("current_app_name"))
            assertNoWindowRawOrJsonNulls(resolvedJson)

            val unresolvedJson = createSnapshot(windowRaw = windowDumpFor(UNINSTALLED_PACKAGE))
                .toUploadJson(context)
            assertEquals("Expected 6 keys for empty $mode", SIX_KEYS, unresolvedJson.keySet())
            assertBaseFieldsUnchanged(unresolvedJson)
            assertEquals(UNINSTALLED_PACKAGE, unresolvedJson.getString("current_app_package"))
            assertFalse(unresolvedJson.has("current_app_name"))
            assertNoWindowRawOrJsonNulls(unresolvedJson)

            val unextractedJson = createSnapshot(windowRaw = "")
                .toUploadJson(context)
            assertEquals("Expected 5 keys for empty $mode", FIVE_KEYS, unextractedJson.keySet())
            assertBaseFieldsUnchanged(unextractedJson)
            assertFalse(unextractedJson.has("current_app_package"))
            assertFalse(unextractedJson.has("current_app_name"))
            assertNoWindowRawOrJsonNulls(unextractedJson)
        }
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

    private fun configureSettings(
        privateMode: Boolean = false,
        foregroundFilterMode: String = AppSettings.FOREGROUND_FILTER_NONE,
        foregroundFilterPackages: Set<String> = emptySet()
    ) {
        AppSettings.save(
            context = context,
            serverUrl = AppSettings.DEFAULT_SERVER_URL,
            uploadToken = AppSettings.DEFAULT_UPLOAD_TOKEN,
            uploadIntervalMinutes = AppSettings.DEFAULT_UPLOAD_INTERVAL_MINUTES,
            displayDelayMinutes = AppSettings.DEFAULT_DISPLAY_DELAY_MINUTES,
            privateMode = privateMode,
            foregroundFilterMode = foregroundFilterMode,
            foregroundFilterPackages = foregroundFilterPackages
        )
    }

    private fun createSnapshot(windowRaw: String): DeviceStatusSnapshot {
        return DeviceStatusSnapshot(
            model = SAMPLE_MODEL,
            batteryRaw = SAMPLE_BATTERY_RAW,
            windowRaw = windowRaw,
            wifiRaw = SAMPLE_WIFI_RAW,
            networkRaw = SAMPLE_NETWORK_RAW,
            locationRaw = SAMPLE_LOCATION_RAW
        )
    }

    private fun windowDumpFor(packageName: String): String {
        return "mCurrentFocus=Window{1234567 u0 $packageName/$packageName.MainActivity}"
    }

    private fun assertBaseFieldsUnchanged(json: JSONObject) {
        assertEquals(SAMPLE_MODEL, json.getString("model"))
        assertEquals(SAMPLE_BATTERY_RAW, json.getString("battery_raw"))
        assertEquals(SAMPLE_WIFI_RAW, json.getString("wifi_raw"))
        assertEquals(SAMPLE_NETWORK_RAW, json.getString("net_raw"))
        assertEquals(SAMPLE_LOCATION_RAW, json.getString("location_raw"))
    }

    private fun assertForegroundHiddenOnly(json: JSONObject) {
        assertEquals(SEVEN_KEYS, json.keySet())
        assertBaseFieldsUnchanged(json)
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, json.getString("current_app_package"))
        assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, json.getString("current_app_name"))
        assertNoWindowRawOrJsonNulls(json)
    }

    private fun assertAllSevenKeysAreNone(json: JSONObject) {
        assertEquals(SEVEN_KEYS, json.keySet())
        for (key in SEVEN_KEYS) {
            assertEquals(AppSettings.PRIVATE_STATUS_MESSAGE, json.getString(key))
        }
        assertNoWindowRawOrJsonNulls(json)
    }

    private fun assertNoWindowRawOrJsonNulls(json: JSONObject) {
        assertFalse("window_raw must not appear in upload JSON", json.has("window_raw"))
        for (key in json.keySet()) {
            assertFalse("JSON key '$key' must not have a null value", json.isNull(key))
        }
    }

    private fun JSONObject.keySet(): Set<String> = keys().asSequence().toSet()

    companion object {
        private const val PREFS_NAME = "hikari_settings"

        private const val SAMPLE_MODEL = "EXAMPLE_MODEL"
        private const val SAMPLE_BATTERY_RAW = "level: 85\nstatus: 2"
        private const val SAMPLE_WIFI_RAW = "Wifi is connected to ExampleWiFi"
        private const val SAMPLE_NETWORK_RAW = "LTE,NR"
        private const val SAMPLE_LOCATION_RAW = "0.000000,0.000000"

        private const val DEMO_PACKAGE = "com.example.demo"
        private const val DEMO_APP_LABEL = "Example App"
        private const val PRIVATE_PACKAGE = "com.example.privateapp"
        private const val PRIVATE_APP_LABEL = "Private Example App"
        private const val UNINSTALLED_PACKAGE = "com.example.uninstalled"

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
