package cafe.miafetta.hikari

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class TokenStatus {
    EMPTY,
    READY,
    LEGACY_PLAINTEXT,
    UNREADABLE
}

data class SettingsSnapshot(
    val serverUrl: String,
    val uploadToken: String,
    val uploadIntervalMinutes: Long,
    val displayDelayMinutes: Long,
    val privateMode: Boolean,
    val foregroundFilterMode: String,
    val foregroundFilterPackages: Set<String>,
    val configVersion: Long,
    val connectionVersion: Long,
    val privacyVersion: Long,
    val tokenStatus: TokenStatus = TokenStatus.EMPTY
)

object AppSettings {
    const val DEFAULT_SERVER_URL = ""
    const val DEFAULT_UPLOAD_TOKEN = ""
    const val DEFAULT_UPLOAD_INTERVAL_MINUTES = 15L
    const val DEFAULT_DISPLAY_DELAY_MINUTES = 0L
    const val MIN_UPLOAD_INTERVAL_MINUTES = 1L
    const val MAX_UPLOAD_INTERVAL_MINUTES = 10_080L
    const val MIN_DISPLAY_DELAY_MINUTES = 0L
    const val MAX_DISPLAY_DELAY_MINUTES = 10_080L
    const val PRIVATE_STATUS_MESSAGE = "none"
    const val FOREGROUND_FILTER_NONE = "none"
    const val FOREGROUND_FILTER_BLACKLIST = "blacklist"
    const val FOREGROUND_FILTER_WHITELIST = "whitelist"

    private const val PREFS_NAME = "hikari_settings"
    internal const val CONNECTION_PREFS_NAME = "hikari_connection"

    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_UPLOAD_TOKEN = "upload_token"
    private const val KEY_UPLOAD_INTERVAL = "upload_interval_minutes"
    private const val KEY_DISPLAY_DELAY = "display_delay_minutes"
    private const val KEY_PRIVATE_MODE = "private_mode"
    private const val KEY_FOREGROUND_FILTER_MODE = "foreground_filter_mode"
    private const val KEY_FOREGROUND_FILTER_PACKAGES = "foreground_filter_packages"
    private const val KEY_CONFIG_VERSION = "config_version"
    private const val KEY_CONNECTION_VERSION = "connection_version"
    private const val KEY_PRIVACY_VERSION = "privacy_version"
    private const val KEY_AUTO_SYNC_ENABLED = "auto_sync_enabled"

    internal const val KEY_TOKEN_CONFIGURED = "token_configured"
    internal const val KEY_TOKEN_STORAGE_MODE = "token_storage_mode"
    internal const val KEY_UPLOAD_TOKEN_ENC = "upload_token_enc"
    internal const val KEY_UPLOAD_TOKEN_PLAIN = "upload_token_plain"
    internal const val KEY_LEGACY_MIGRATED = "legacy_migrated"

    internal const val TOKEN_MODE_EMPTY = "empty"
    internal const val TOKEN_MODE_KEYSTORE_V1 = "keystore_v1"
    internal const val TOKEN_MODE_PLAINTEXT_FALLBACK = "plaintext_fallback"

    private val lock = Any()
    private val validUrlSchemes = setOf("http", "https")
    private val foregroundFilterModes = setOf(
        FOREGROUND_FILTER_NONE,
        FOREGROUND_FILTER_BLACKLIST,
        FOREGROUND_FILTER_WHITELIST
    )

    @Volatile
    internal var tokenCipher: TokenCipher = AndroidKeystoreTokenCipher()

    fun snapshot(context: Context): SettingsSnapshot {
        return synchronized(lock) {
            val settingsPrefs = prefs(context)
            val connPrefs = connectionPrefs(context)
            migrateLegacyConnectionIfNeededLocked(settingsPrefs, connPrefs)
            readSnapshotLocked(settingsPrefs, connPrefs)
        }
    }

    fun serverUrl(context: Context): String = snapshot(context).serverUrl

    fun uploadToken(context: Context): String = snapshot(context).uploadToken

    fun uploadIntervalMinutes(context: Context): Long = snapshot(context).uploadIntervalMinutes

    fun displayDelayMinutes(context: Context): Long = snapshot(context).displayDelayMinutes

    fun privateMode(context: Context): Boolean = snapshot(context).privateMode

    fun foregroundFilterMode(context: Context): String = snapshot(context).foregroundFilterMode

    fun foregroundFilterPackages(context: Context): Set<String> =
        snapshot(context).foregroundFilterPackages

    fun isAutoSyncEnabled(context: Context): Boolean {
        return synchronized(lock) {
            prefs(context).getBoolean(KEY_AUTO_SYNC_ENABLED, false)
        }
    }

    fun setAutoSyncEnabled(context: Context, enabled: Boolean) {
        synchronized(lock) {
            prefs(context).edit(commit = true) {
                putBoolean(KEY_AUTO_SYNC_ENABLED, enabled)
            }
        }
    }

    fun saveConnection(
        context: Context,
        serverUrl: String,
        uploadToken: String
    ): SettingsSnapshot {
        return synchronized(lock) {
            val settingsPrefs = prefs(context)
            val connPrefs = connectionPrefs(context)
            migrateLegacyConnectionIfNeededLocked(settingsPrefs, connPrefs)
            val current = readSnapshotLocked(settingsPrefs, connPrefs)
            writeConnectionLocked(connPrefs, serverUrl, uploadToken)
            settingsPrefs.edit(commit = true) {
                remove(KEY_SERVER_URL)
                remove(KEY_UPLOAD_TOKEN)
                putLong(KEY_CONNECTION_VERSION, current.connectionVersion + 1L)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(settingsPrefs, connPrefs)
        }
    }

    fun saveUploadInterval(
        context: Context,
        uploadIntervalMinutes: Long
    ): SettingsSnapshot {
        return synchronized(lock) {
            val settingsPrefs = prefs(context)
            val connPrefs = connectionPrefs(context)
            migrateLegacyConnectionIfNeededLocked(settingsPrefs, connPrefs)
            val current = readSnapshotLocked(settingsPrefs, connPrefs)
            val normalizedInterval = uploadIntervalMinutes.coerceIn(
                MIN_UPLOAD_INTERVAL_MINUTES,
                MAX_UPLOAD_INTERVAL_MINUTES
            )
            settingsPrefs.edit(commit = true) {
                putLong(KEY_UPLOAD_INTERVAL, normalizedInterval)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(settingsPrefs, connPrefs)
        }
    }

    fun saveDisplayDelay(
        context: Context,
        displayDelayMinutes: Long
    ): SettingsSnapshot {
        return synchronized(lock) {
            val settingsPrefs = prefs(context)
            val connPrefs = connectionPrefs(context)
            migrateLegacyConnectionIfNeededLocked(settingsPrefs, connPrefs)
            val current = readSnapshotLocked(settingsPrefs, connPrefs)
            val normalizedDelay = displayDelayMinutes.coerceIn(
                MIN_DISPLAY_DELAY_MINUTES,
                MAX_DISPLAY_DELAY_MINUTES
            )
            settingsPrefs.edit(commit = true) {
                putLong(KEY_DISPLAY_DELAY, normalizedDelay)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(settingsPrefs, connPrefs)
        }
    }

    fun savePrivateMode(
        context: Context,
        privateMode: Boolean
    ): SettingsSnapshot {
        return synchronized(lock) {
            val settingsPrefs = prefs(context)
            val connPrefs = connectionPrefs(context)
            migrateLegacyConnectionIfNeededLocked(settingsPrefs, connPrefs)
            val current = readSnapshotLocked(settingsPrefs, connPrefs)
            settingsPrefs.edit(commit = true) {
                putBoolean(KEY_PRIVATE_MODE, privateMode)
                putLong(KEY_PRIVACY_VERSION, current.privacyVersion + 1L)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(settingsPrefs, connPrefs)
        }
    }

    fun saveForegroundFilter(
        context: Context,
        mode: String,
        packages: Set<String>
    ): SettingsSnapshot {
        return synchronized(lock) {
            val settingsPrefs = prefs(context)
            val connPrefs = connectionPrefs(context)
            migrateLegacyConnectionIfNeededLocked(settingsPrefs, connPrefs)
            val current = readSnapshotLocked(settingsPrefs, connPrefs)
            val normalizedMode = normalizeForegroundFilterMode(mode)
            val normalizedPackages = normalizePackages(packages)
            settingsPrefs.edit(commit = true) {
                putString(KEY_FOREGROUND_FILTER_MODE, normalizedMode)
                putStringSet(KEY_FOREGROUND_FILTER_PACKAGES, normalizedPackages)
                putLong(KEY_PRIVACY_VERSION, current.privacyVersion + 1L)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(settingsPrefs, connPrefs)
        }
    }

    fun save(
        context: Context,
        serverUrl: String,
        uploadToken: String,
        uploadIntervalMinutes: Long,
        displayDelayMinutes: Long,
        privateMode: Boolean,
        foregroundFilterMode: String,
        foregroundFilterPackages: Set<String>
    ) {
        synchronized(lock) {
            val settingsPrefs = prefs(context)
            val connPrefs = connectionPrefs(context)
            migrateLegacyConnectionIfNeededLocked(settingsPrefs, connPrefs)
            val current = readSnapshotLocked(settingsPrefs, connPrefs)
            val normalizedUrl = serverUrl.trim()
            val normalizedToken = uploadToken.trim()
            val normalizedInterval = uploadIntervalMinutes.coerceIn(
                MIN_UPLOAD_INTERVAL_MINUTES,
                MAX_UPLOAD_INTERVAL_MINUTES
            )
            val normalizedDelay = displayDelayMinutes.coerceIn(
                MIN_DISPLAY_DELAY_MINUTES,
                MAX_DISPLAY_DELAY_MINUTES
            )
            val normalizedMode = normalizeForegroundFilterMode(foregroundFilterMode)
            val normalizedPackages = normalizePackages(foregroundFilterPackages)
            val connectionChanged = normalizedUrl != current.serverUrl ||
                normalizedToken != current.uploadToken ||
                current.tokenStatus == TokenStatus.UNREADABLE
            val privacyChanged = privateMode != current.privateMode ||
                normalizedMode != current.foregroundFilterMode ||
                normalizedPackages != current.foregroundFilterPackages

            writeConnectionLocked(connPrefs, normalizedUrl, normalizedToken)
            settingsPrefs.edit(commit = true) {
                remove(KEY_SERVER_URL)
                remove(KEY_UPLOAD_TOKEN)
                putLong(KEY_UPLOAD_INTERVAL, normalizedInterval)
                putLong(KEY_DISPLAY_DELAY, normalizedDelay)
                putBoolean(KEY_PRIVATE_MODE, privateMode)
                putString(KEY_FOREGROUND_FILTER_MODE, normalizedMode)
                putStringSet(KEY_FOREGROUND_FILTER_PACKAGES, normalizedPackages)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
                if (connectionChanged) {
                    putLong(KEY_CONNECTION_VERSION, current.connectionVersion + 1L)
                }
                if (privacyChanged) {
                    putLong(KEY_PRIVACY_VERSION, current.privacyVersion + 1L)
                }
            }
        }
    }

    fun isValidServerUrl(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            return true
        }
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return false
        }
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        return parsed.scheme in validUrlSchemes && parsed.host.isNotBlank()
    }

    fun isCleartextHttpUrl(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return false
        }
        return trimmed.toHttpUrlOrNull()?.scheme == "http"
    }

    internal fun resetForTesting(context: Context? = null) {
        synchronized(lock) {
            tokenCipher = AndroidKeystoreTokenCipher()
            if (context != null) {
                prefs(context).edit().clear().commit()
                connectionPrefs(context).edit().clear().commit()
            }
        }
    }

    private fun migrateLegacyConnectionIfNeededLocked(
        settingsPrefs: SharedPreferences,
        connPrefs: SharedPreferences
    ) {
        val hasLegacyUrl = settingsPrefs.contains(KEY_SERVER_URL)
        val hasLegacyToken = settingsPrefs.contains(KEY_UPLOAD_TOKEN)
        if (!hasLegacyUrl && !hasLegacyToken) {
            return
        }

        if (connPrefs.getBoolean(KEY_LEGACY_MIGRATED, false)) {
            settingsPrefs.edit()
                .remove(KEY_SERVER_URL)
                .remove(KEY_UPLOAD_TOKEN)
                .commit()
            return
        }

        val legacyUrl = settingsPrefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL)
            ?.trim()
            .orEmpty()
        val legacyToken = settingsPrefs.getString(KEY_UPLOAD_TOKEN, DEFAULT_UPLOAD_TOKEN)
            ?.trim()
            .orEmpty()

        val committed = writeConnectionLocked(connPrefs, legacyUrl, legacyToken)
        if (committed) {
            settingsPrefs.edit()
                .remove(KEY_SERVER_URL)
                .remove(KEY_UPLOAD_TOKEN)
                .commit()
        }
    }

    private fun writeConnectionLocked(
        connPrefs: SharedPreferences,
        serverUrl: String,
        uploadToken: String
    ): Boolean {
        val normalizedUrl = serverUrl.trim()
        val normalizedToken = uploadToken.trim()
        val editor = connPrefs.edit()
        editor.putString(KEY_SERVER_URL, normalizedUrl)
        editor.putBoolean(KEY_LEGACY_MIGRATED, true)

        if (normalizedToken.isEmpty()) {
            editor.putBoolean(KEY_TOKEN_CONFIGURED, false)
            editor.putString(KEY_TOKEN_STORAGE_MODE, TOKEN_MODE_EMPTY)
            editor.remove(KEY_UPLOAD_TOKEN_ENC)
            editor.remove(KEY_UPLOAD_TOKEN_PLAIN)
        } else {
            val encrypted = encryptAndVerifyLocked(normalizedToken)
            if (encrypted != null) {
                editor.putBoolean(KEY_TOKEN_CONFIGURED, true)
                editor.putString(KEY_TOKEN_STORAGE_MODE, TOKEN_MODE_KEYSTORE_V1)
                editor.putString(KEY_UPLOAD_TOKEN_ENC, encrypted)
                editor.remove(KEY_UPLOAD_TOKEN_PLAIN)
            } else {
                editor.putBoolean(KEY_TOKEN_CONFIGURED, true)
                editor.putString(KEY_TOKEN_STORAGE_MODE, TOKEN_MODE_PLAINTEXT_FALLBACK)
                editor.putString(KEY_UPLOAD_TOKEN_PLAIN, normalizedToken)
                editor.remove(KEY_UPLOAD_TOKEN_ENC)
            }
        }
        return editor.commit()
    }

    private fun encryptAndVerifyLocked(plaintext: String): String? {
        return runCatching {
            val encrypted = tokenCipher.encrypt(plaintext)
            val verified = tokenCipher.decrypt(encrypted)
            encrypted.takeIf { verified == plaintext }
        }.getOrNull()
    }

    private fun readTokenLocked(connPrefs: SharedPreferences): Pair<String, TokenStatus> {
        val configured = connPrefs.getBoolean(KEY_TOKEN_CONFIGURED, false)
        val mode = connPrefs.getString(KEY_TOKEN_STORAGE_MODE, TOKEN_MODE_EMPTY)
            ?: TOKEN_MODE_EMPTY

        if (!configured) {
            return DEFAULT_UPLOAD_TOKEN to TokenStatus.EMPTY
        }
        if (mode == TOKEN_MODE_EMPTY) {
            return DEFAULT_UPLOAD_TOKEN to TokenStatus.UNREADABLE
        }

        return when (mode) {
            TOKEN_MODE_KEYSTORE_V1 -> {
                val encrypted = connPrefs.getString(KEY_UPLOAD_TOKEN_ENC, null)
                    ?.takeIf { it.isNotBlank() }
                    ?: return DEFAULT_UPLOAD_TOKEN to TokenStatus.UNREADABLE
                val decrypted = runCatching { tokenCipher.decrypt(encrypted) }
                    .getOrNull()
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                if (decrypted != null) {
                    decrypted to TokenStatus.READY
                } else {
                    DEFAULT_UPLOAD_TOKEN to TokenStatus.UNREADABLE
                }
            }

            TOKEN_MODE_PLAINTEXT_FALLBACK -> {
                val plain = connPrefs.getString(KEY_UPLOAD_TOKEN_PLAIN, null)
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: return DEFAULT_UPLOAD_TOKEN to TokenStatus.UNREADABLE
                val upgraded = encryptAndVerifyLocked(plain)
                if (upgraded != null) {
                    val committed = connPrefs.edit()
                        .putBoolean(KEY_TOKEN_CONFIGURED, true)
                        .putString(KEY_TOKEN_STORAGE_MODE, TOKEN_MODE_KEYSTORE_V1)
                        .putString(KEY_UPLOAD_TOKEN_ENC, upgraded)
                        .remove(KEY_UPLOAD_TOKEN_PLAIN)
                        .commit()
                    if (committed) {
                        return plain to TokenStatus.READY
                    }
                }
                plain to TokenStatus.LEGACY_PLAINTEXT
            }

            else -> DEFAULT_UPLOAD_TOKEN to TokenStatus.UNREADABLE
        }
    }

    private fun readSnapshotLocked(
        settingsPrefs: SharedPreferences,
        connPrefs: SharedPreferences
    ): SettingsSnapshot {
        val serverUrl = connPrefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_SERVER_URL
        val (uploadToken, tokenStatus) = readTokenLocked(connPrefs)
        val uploadIntervalMinutes = settingsPrefs.getLong(
            KEY_UPLOAD_INTERVAL,
            DEFAULT_UPLOAD_INTERVAL_MINUTES
        ).coerceAtLeast(MIN_UPLOAD_INTERVAL_MINUTES)
        val displayDelayMinutes = settingsPrefs.getLong(
            KEY_DISPLAY_DELAY,
            DEFAULT_DISPLAY_DELAY_MINUTES
        ).coerceAtLeast(MIN_DISPLAY_DELAY_MINUTES)
        val privateMode = settingsPrefs.getBoolean(KEY_PRIVATE_MODE, false)
        val foregroundFilterMode = normalizeForegroundFilterMode(
            settingsPrefs.getString(KEY_FOREGROUND_FILTER_MODE, FOREGROUND_FILTER_NONE)
        )
        val foregroundFilterPackages = normalizePackages(
            settingsPrefs.getStringSet(KEY_FOREGROUND_FILTER_PACKAGES, emptySet()).orEmpty()
        )
        val configVersion = settingsPrefs.getLong(KEY_CONFIG_VERSION, 0L).coerceAtLeast(0L)
        val connectionVersion = settingsPrefs.getLong(KEY_CONNECTION_VERSION, 0L).coerceAtLeast(0L)
        val privacyVersion = settingsPrefs.getLong(KEY_PRIVACY_VERSION, 0L).coerceAtLeast(0L)

        return SettingsSnapshot(
            serverUrl = serverUrl,
            uploadToken = uploadToken,
            uploadIntervalMinutes = uploadIntervalMinutes,
            displayDelayMinutes = displayDelayMinutes,
            privateMode = privateMode,
            foregroundFilterMode = foregroundFilterMode,
            foregroundFilterPackages = foregroundFilterPackages,
            configVersion = configVersion,
            connectionVersion = connectionVersion,
            privacyVersion = privacyVersion,
            tokenStatus = tokenStatus
        )
    }

    private fun normalizeForegroundFilterMode(mode: String?): String {
        return mode?.takeIf { it in foregroundFilterModes } ?: FOREGROUND_FILTER_NONE
    }

    private fun normalizePackages(packages: Collection<String>): LinkedHashSet<String> {
        return packages.asSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .sorted()
            .toCollection(LinkedHashSet())
    }

    private fun prefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun connectionPrefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context)
            .getSharedPreferences(CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
}
