package cafe.miafetta.hikari

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.util.Base64
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.xmlpull.v1.XmlPullParser
import java.security.GeneralSecurityException
import java.security.KeyStoreException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@RunWith(RobolectricTestRunner::class)
class TokenStorageMigrationTest {

    private lateinit var context: Context
    private val servers = mutableListOf<MockWebServer>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettings.resetForTesting(context)
    }

    @After
    fun tearDown() {
        servers.forEach { server ->
            runCatching { server.shutdown() }
        }
        servers.clear()
        AppSettings.resetForTesting(context)
        StatusUploader.resetForTesting()
        ShizukuShell.resetForTesting()
        DeviceStatusCollector.resetForTesting()
    }

    @Test
    fun freshInstall_hasEmptyTokenStatusAndNoLegacyKeys() {
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()

        val snapshot = AppSettings.snapshot(context)

        assertEquals("", snapshot.serverUrl)
        assertEquals("", snapshot.uploadToken)
        assertEquals(TokenStatus.EMPTY, snapshot.tokenStatus)
        val legacyPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        assertFalse(legacyPrefs.contains("server_url"))
        assertFalse(legacyPrefs.contains("upload_token"))
    }

    @Test
    fun legacyV202Migration_withNonBlankToken_encryptsAndDeletesLegacyKeys() {
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        val legacyPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        legacyPrefs.edit()
            .putString("server_url", SERVER_A)
            .putString("upload_token", "legacy-secret-token")
            .putLong("upload_interval_minutes", 30L)
            .putBoolean("private_mode", true)
            .commit()

        val snapshot = AppSettings.snapshot(context)

        assertEquals(SERVER_A, snapshot.serverUrl)
        assertEquals("legacy-secret-token", snapshot.uploadToken)
        assertEquals(TokenStatus.READY, snapshot.tokenStatus)
        assertEquals(30L, snapshot.uploadIntervalMinutes)
        assertTrue(snapshot.privateMode)

        assertFalse(legacyPrefs.contains("server_url"))
        assertFalse(legacyPrefs.contains("upload_token"))
        assertEquals(30L, legacyPrefs.getLong("upload_interval_minutes", 0L))

        val connPrefs = context.getSharedPreferences(AppSettings.CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
        assertTrue(connPrefs.getBoolean(AppSettings.KEY_TOKEN_CONFIGURED, false))
        assertEquals(
            AppSettings.TOKEN_MODE_KEYSTORE_V1,
            connPrefs.getString(AppSettings.KEY_TOKEN_STORAGE_MODE, null)
        )
        assertTrue(connPrefs.getBoolean(AppSettings.KEY_LEGACY_MIGRATED, false))
        assertFalse(connPrefs.contains(AppSettings.KEY_UPLOAD_TOKEN_PLAIN))

        val encrypted = connPrefs.getString(AppSettings.KEY_UPLOAD_TOKEN_ENC, null)
        assertNotNull(encrypted)
        assertTrue(encrypted!!.startsWith("v1:"))
        assertFalse(encrypted.contains("legacy-secret-token"))
        for (value in connPrefs.all.values) {
            assertFalse("Plaintext token leaked in hikari_connection", value.toString().contains("legacy-secret-token"))
        }
    }

    @Test
    fun legacyV202Migration_withBlankToken_preservesUrlAndMarksTokenEmpty() {
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        val legacyPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        legacyPrefs.edit()
            .putString("server_url", SERVER_A)
            .putString("upload_token", "")
            .commit()

        val snapshot = AppSettings.snapshot(context)

        assertEquals(SERVER_A, snapshot.serverUrl)
        assertEquals("", snapshot.uploadToken)
        assertEquals(TokenStatus.EMPTY, snapshot.tokenStatus)
        assertFalse(legacyPrefs.contains("server_url"))
        assertFalse(legacyPrefs.contains("upload_token"))

        val connPrefs = context.getSharedPreferences(AppSettings.CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
        assertFalse(connPrefs.getBoolean(AppSettings.KEY_TOKEN_CONFIGURED, true))
        assertEquals(
            AppSettings.TOKEN_MODE_EMPTY,
            connPrefs.getString(AppSettings.KEY_TOKEN_STORAGE_MODE, null)
        )
    }

    @Test
    fun keystoreUnavailableDuringMigration_preservesTokenAsFallbackThenAutoUpgrades() {
        AppSettings.tokenCipher = FailingTokenCipher()
        val legacyPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        legacyPrefs.edit()
            .putString("server_url", SERVER_A)
            .putString("upload_token", "fallback-secret-token")
            .commit()

        val fallbackSnapshot = AppSettings.snapshot(context)
        assertEquals(SERVER_A, fallbackSnapshot.serverUrl)
        assertEquals("fallback-secret-token", fallbackSnapshot.uploadToken)
        assertEquals(TokenStatus.LEGACY_PLAINTEXT, fallbackSnapshot.tokenStatus)
        assertFalse(legacyPrefs.contains("server_url"))
        assertFalse(legacyPrefs.contains("upload_token"))

        val connPrefs = context.getSharedPreferences(AppSettings.CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(
            AppSettings.TOKEN_MODE_PLAINTEXT_FALLBACK,
            connPrefs.getString(AppSettings.KEY_TOKEN_STORAGE_MODE, null)
        )

        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        val upgradedSnapshot = AppSettings.snapshot(context)
        assertEquals("fallback-secret-token", upgradedSnapshot.uploadToken)
        assertEquals(TokenStatus.READY, upgradedSnapshot.tokenStatus)
        assertEquals(
            AppSettings.TOKEN_MODE_KEYSTORE_V1,
            connPrefs.getString(AppSettings.KEY_TOKEN_STORAGE_MODE, null)
        )
        assertFalse(connPrefs.contains(AppSettings.KEY_UPLOAD_TOKEN_PLAIN))
        val encrypted = connPrefs.getString(AppSettings.KEY_UPLOAD_TOKEN_ENC, null)
        assertNotNull(encrypted)
        assertTrue(encrypted!!.startsWith("v1:"))
        assertFalse(encrypted.contains("fallback-secret-token"))
    }

    @Test
    fun keystoreUnavailableDuringSaveConnection_preservesTokenWithoutDataLoss() {
        AppSettings.tokenCipher = FailingTokenCipher()

        val saved = checkNotNull(AppSettings.saveConnection(context, SERVER_A, "saved-fallback-token"))
        assertEquals(SERVER_A, saved.serverUrl)
        assertEquals("saved-fallback-token", saved.uploadToken)
        assertEquals(TokenStatus.LEGACY_PLAINTEXT, saved.tokenStatus)

        val reread = AppSettings.snapshot(context)
        assertEquals("saved-fallback-token", reread.uploadToken)
        assertEquals(TokenStatus.LEGACY_PLAINTEXT, reread.tokenStatus)

        val legacyPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        assertFalse(legacyPrefs.contains("upload_token"))
    }

    @Test
    fun failedConnectionCommit_neverClearsLegacyOrPublishesUncommittedState() {
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        val legacy = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        legacy.edit().putString("server_url", SERVER_A).putString("upload_token", "original").commit()
        val failing = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val prefs = super.getSharedPreferences(name, mode)
                if (name != AppSettings.CONNECTION_PREFS_NAME) return prefs
                return object : SharedPreferences by prefs {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = prefs.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun commit(): Boolean {
                                // Android updates the in-memory map even if the disk write fails.
                                editor.apply()
                                return false
                            }
                        }
                    }
                }
            }
        }
        repeat(2) {
            assertEquals(TokenStatus.UNREADABLE, AppSettings.snapshot(failing).tokenStatus)
            assertEquals("original", legacy.getString("upload_token", null))
        }
        val recovered = AppSettings.snapshot(context)
        assertEquals("original", recovered.uploadToken)
        assertFalse(legacy.contains("upload_token"))
        assertNull(AppSettings.saveConnection(failing, SERVER_B, "replacement"))
        assertEquals(recovered, AppSettings.snapshot(context))
    }

    @Test
    fun connectionVersion_isStoredWithCredentialsAndOnlyOrdinarySettingsAreRestored() {
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        val legacy = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        legacy.edit().putBoolean("private_mode", true).putLong("upload_interval_minutes", 42)
            .putString("server_url", SERVER_A).putString("upload_token", "original").commit()
        val original = AppSettings.snapshot(context)
        AppSettings.saveConnection(context, SERVER_B, "replacement")
        val changed = AppSettings.snapshot(context)
        assertEquals(original.connectionVersion + 1, changed.connectionVersion)
        val conn = context.getSharedPreferences(AppSettings.CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(changed.connectionVersion, conn.getLong("connection_version", -1))
        val ordinary = context.getSharedPreferences("hikari_preferences", Context.MODE_PRIVATE)
        assertTrue(ordinary.getBoolean("private_mode", false))
        assertFalse(ordinary.contains("server_url") || ordinary.contains("upload_token"))
        legacy.edit().clear().commit()
        assertEquals(changed, AppSettings.snapshot(context))
        conn.edit().clear().commit()
        val restored = AppSettings.snapshot(context)
        assertEquals("", restored.serverUrl)
        assertEquals(TokenStatus.EMPTY, restored.tokenStatus)
        assertTrue(restored.privateMode)
        assertEquals(42L, restored.uploadIntervalMinutes)
    }

    @Test
    fun missingConfiguredFlag_neverConvertsStoredTokenToAnonymous() {
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        AppSettings.saveConnection(context, SERVER_A, "original")
        context.getSharedPreferences(AppSettings.CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(AppSettings.KEY_TOKEN_CONFIGURED).commit()
        assertEquals(TokenStatus.UNREADABLE, AppSettings.snapshot(context).tokenStatus)
    }

    @Test
    fun interruptedAndRepeatedMigration_isIdempotentAndPreservesNewConnection() {
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        AppSettings.saveConnection(context, SERVER_B, "new-token")

        // An earlier build committed the new connection but kept its version in the legacy file.
        context.getSharedPreferences(AppSettings.CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove("connection_version").commit()
        val legacyPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        legacyPrefs.edit()
            .putLong("connection_version", 7L)
            .putString("server_url", SERVER_A)
            .putString("upload_token", "stale-legacy-token")
            .commit()

        val firstRead = AppSettings.snapshot(context)
        val secondRead = AppSettings.snapshot(context)

        assertEquals(SERVER_B, firstRead.serverUrl)
        assertEquals(7L, firstRead.connectionVersion)
        assertEquals("new-token", firstRead.uploadToken)
        assertEquals(TokenStatus.READY, firstRead.tokenStatus)
        assertEquals(firstRead, secondRead)
        assertFalse(legacyPrefs.contains("server_url"))
        assertFalse(legacyPrefs.contains("upload_token"))
    }

    @Test
    fun corruptedCiphertextAndRotatedKey_failClosedBlockAnonymousUploadAndShowSettingsError() {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(200))
        val serverUrl = server.url("/hikari/upload").toString()

        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        val cipher1 = InMemoryAesGcmTokenCipher()
        AppSettings.tokenCipher = cipher1
        AppSettings.saveConnection(context, serverUrl, "secret-token")

        val connPrefs = context.getSharedPreferences(AppSettings.CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
        connPrefs.edit()
            .putString(AppSettings.KEY_UPLOAD_TOKEN_ENC, "v1:not-valid-iv:corrupted")
            .commit()

        val corruptedSnapshot = AppSettings.snapshot(context)
        assertEquals(TokenStatus.UNREADABLE, corruptedSnapshot.tokenStatus)
        assertEquals("", corruptedSnapshot.uploadToken)

        val corruptedUploadResult = StatusUploader.upload(context)
        assertFalse(corruptedUploadResult.success)
        assertFalse(corruptedUploadResult.retryable)
        assertEquals(UploadFailureCategory.AUTH_ERROR, corruptedUploadResult.category)
        assertEquals(0, server.requestCount)

        AppSettings.tokenCipher = cipher1
        AppSettings.saveConnection(context, serverUrl, "secret-token")
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()

        val rotatedSnapshot = AppSettings.snapshot(context)
        assertEquals(TokenStatus.UNREADABLE, rotatedSnapshot.tokenStatus)
        assertEquals("", rotatedSnapshot.uploadToken)

        val rotatedUploadResult = StatusUploader.upload(context)
        assertFalse(rotatedUploadResult.success)
        assertFalse(rotatedUploadResult.retryable)
        assertEquals(UploadFailureCategory.AUTH_ERROR, rotatedUploadResult.category)
        assertEquals(0, server.requestCount)

        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val layoutUploadToken = activity.findViewById<TextInputLayout>(R.id.layoutUploadToken)
            val tvConnectionStatus = activity.findViewById<TextView>(R.id.tvConnectionStatus)
            val btnSaveConnection = activity.findViewById<Button>(R.id.btnSaveConnection)

            assertNotNull(layoutUploadToken.error)
            assertTrue(btnSaveConnection.isEnabled)
            assertTrue(tvConnectionStatus.text.toString().contains("不可读"))
            val address = activity.findViewById<TextInputEditText>(R.id.inputServerUrl)
            address.setText("http://example.invalid/preview")
            assertTrue(tvConnectionStatus.text.toString().contains("明文 HTTP"))
            assertNotNull(layoutUploadToken.error)
            address.setText("https://example.invalid/preview")
            assertEquals(activity.getString(R.string.settings_connection_status_token_unreadable), tvConnectionStatus.text)
            assertNotNull(layoutUploadToken.error)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun recoveryViaSettingsActivity_canReplaceTokenOrExplicitlyClearToEmpty() {
        val server = startServer()
        server.enqueue(MockResponse().setResponseCode(200))
        val serverUrl = server.url("/hikari/upload").toString()

        ShizukuShell.statusProvider = { ShizukuStatus.AUTHORIZED }
        DeviceStatusCollector.collectOverride = { _, _ -> sampleSnapshot() }

        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        AppSettings.saveConnection(context, serverUrl, "old-secret")
        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        assertEquals(TokenStatus.UNREADABLE, AppSettings.snapshot(context).tokenStatus)

        val replaceController = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = replaceController.get()
            val layoutUploadToken = activity.findViewById<TextInputLayout>(R.id.layoutUploadToken)
            val inputUploadToken = activity.findViewById<TextInputEditText>(R.id.inputUploadToken)
            val btnSaveConnection = activity.findViewById<Button>(R.id.btnSaveConnection)

            assertNotNull(layoutUploadToken.error)
            inputUploadToken.setText("recovered-token")
            btnSaveConnection.performClick()

            assertNull(layoutUploadToken.error)
            val recovered = AppSettings.snapshot(context)
            assertEquals(TokenStatus.READY, recovered.tokenStatus)
            assertEquals("recovered-token", recovered.uploadToken)
        } finally {
            replaceController.pause().stop().destroy()
        }

        val uploadResult = StatusUploader.upload(context)
        assertTrue(uploadResult.success)
        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(recorded)
        assertEquals("Bearer recovered-token", recorded!!.getHeader("Authorization"))

        AppSettings.tokenCipher = InMemoryAesGcmTokenCipher()
        assertEquals(TokenStatus.UNREADABLE, AppSettings.snapshot(context).tokenStatus)

        val clearController = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = clearController.get()
            val layoutUploadToken = activity.findViewById<TextInputLayout>(R.id.layoutUploadToken)
            val inputUploadToken = activity.findViewById<TextInputEditText>(R.id.inputUploadToken)
            val btnSaveConnection = activity.findViewById<Button>(R.id.btnSaveConnection)

            assertEquals("", inputUploadToken.text?.toString().orEmpty())
            assertTrue(btnSaveConnection.isEnabled)
            btnSaveConnection.performClick()

            assertNull(layoutUploadToken.error)
            val cleared = AppSettings.snapshot(context)
            assertEquals(TokenStatus.EMPTY, cleared.tokenStatus)
            assertEquals("", cleared.uploadToken)
            assertFalse(btnSaveConnection.isEnabled)
        } finally {
            clearController.pause().stop().destroy()
        }
    }

    @Test
    fun backupRules_excludeLegacyAndConnectionFilesIncludingInterruptedWrites() {
        val cloudExcludes = mutableListOf<Pair<String?, String?>>()
        val transferExcludes = mutableListOf<Pair<String?, String?>>()
        context.resources.getXml(R.xml.data_extraction_rules).use { parser ->
            var section: String? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "cloud-backup", "device-transfer" -> section = parser.name
                        "exclude" -> {
                            val pair = parser.getAttributeValue(null, "domain") to
                                parser.getAttributeValue(null, "path")
                            when (section) {
                                "cloud-backup" -> cloudExcludes.add(pair)
                                "device-transfer" -> transferExcludes.add(pair)
                            }
                        }
                    }
                } else if (event == XmlPullParser.END_TAG &&
                    (parser.name == "cloud-backup" || parser.name == "device-transfer")
                ) {
                    section = null
                }
                event = parser.next()
            }
        }

        val backupExcludes = mutableListOf<Pair<String?, String?>>()
        context.resources.getXml(R.xml.backup_rules).use { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "exclude") {
                    backupExcludes.add(
                        parser.getAttributeValue(null, "domain") to
                            parser.getAttributeValue(null, "path")
                    )
                }
                event = parser.next()
            }
        }

        for (rules in listOf(cloudExcludes, transferExcludes, backupExcludes)) {
            for (file in listOf("hikari_connection.xml", "hikari_settings.xml")) {
                assertTrue(("sharedpref" to file) in rules)
                assertTrue(("sharedpref" to "$file.bak") in rules)
            }
            assertFalse(("sharedpref" to "hikari_preferences.xml") in rules)
        }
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

    private class InMemoryAesGcmTokenCipher : TokenCipher {
        private val random = SecureRandom()
        private val secretKey: SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256)
        }.generateKey()

        @Throws(GeneralSecurityException::class)
        override fun encrypt(plaintext: String): String {
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            return "v1:${Base64.encodeToString(iv, Base64.NO_WRAP)}:" +
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
        }

        @Throws(GeneralSecurityException::class)
        override fun decrypt(ciphertext: String): String {
            val parts = ciphertext.split(':')
            if (parts.size != 3 || parts[0] != "v1" || parts[1].isEmpty() || parts[2].isEmpty()) {
                throw GeneralSecurityException("Malformed ciphertext")
            }
            val iv = try {
                Base64.decode(parts[1], Base64.NO_WRAP)
            } catch (e: IllegalArgumentException) {
                throw GeneralSecurityException("Invalid IV", e)
            }
            val encrypted = try {
                Base64.decode(parts[2], Base64.NO_WRAP)
            } catch (e: IllegalArgumentException) {
                throw GeneralSecurityException("Invalid ciphertext", e)
            }
            if (iv.size != 12 || encrypted.size <= 16) {
                throw GeneralSecurityException("Invalid payload length")
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            return String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }
    }

    private class FailingTokenCipher : TokenCipher {
        override fun encrypt(plaintext: String): String {
            throw KeyStoreException("Simulated unavailable AndroidKeyStore")
        }

        override fun decrypt(ciphertext: String): String {
            throw KeyStoreException("Simulated unavailable AndroidKeyStore")
        }
    }

    companion object {
        private const val LEGACY_PREFS_NAME = "hikari_settings"
        private const val SERVER_A = "https://server-a.example/hikari/upload"
        private const val SERVER_B = "https://server-b.example/hikari/upload"
    }
}
