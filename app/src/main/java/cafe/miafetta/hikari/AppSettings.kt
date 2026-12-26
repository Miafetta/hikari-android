package cafe.miafetta.hikari

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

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
    val tokenStatus: TokenStatus = TokenStatus.EMPTY,
    val privacyPending: Boolean = false
) {
    val hideStatus: Boolean get() = privateMode || privacyPending
}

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

    private const val LEGACY_PREFS_NAME = "hikari_settings"
    private const val PREFS_NAME = "hikari_preferences"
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
    private var privacyWriteFailed = false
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
            val legacy = legacyPrefs(context)
            val migrated = migrateLegacyConnectionIfNeededLocked(legacy, connPrefs)
            val snapshot = readSnapshotLocked(context, settingsPrefs, connPrefs)
            if (migrated) snapshot else snapshot.copy(
                serverUrl = legacy.getString(KEY_SERVER_URL, null).orEmpty().trim(),
                uploadToken = "",
                tokenStatus = TokenStatus.UNREADABLE
            )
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
    ): SettingsSnapshot? = synchronized(lock) {
        val current = snapshot(context)
        val committed = writeConnectionLocked(
            connectionPrefs(context), serverUrl, uploadToken, current.connectionVersion + 1
        )
        if (committed) snapshot(context) else null
    }

    fun saveUploadInterval(context: Context, uploadIntervalMinutes: Long): SettingsSnapshot =
        updateSettings(context) {
            putLong(KEY_UPLOAD_INTERVAL, uploadIntervalMinutes.coerceIn(
                MIN_UPLOAD_INTERVAL_MINUTES, MAX_UPLOAD_INTERVAL_MINUTES
            ))
        }

    fun saveDisplayDelay(context: Context, displayDelayMinutes: Long): SettingsSnapshot =
        updateSettings(context) {
            putLong(KEY_DISPLAY_DELAY, displayDelayMinutes.coerceIn(
                MIN_DISPLAY_DELAY_MINUTES, MAX_DISPLAY_DELAY_MINUTES
            ))
        }

    fun savePrivateMode(context: Context, privateMode: Boolean): SettingsSnapshot =
        updatePrivacy(context) {
            putBoolean(KEY_PRIVATE_MODE, privateMode)
        }

    fun saveForegroundFilter(
        context: Context,
        mode: String,
        packages: Set<String>
    ): SettingsSnapshot = updatePrivacy(context) {
        putString(KEY_FOREGROUND_FILTER_MODE, normalizeForegroundFilterMode(mode))
        putStringSet(KEY_FOREGROUND_FILTER_PACKAGES, normalizePackages(packages))
    }

    fun confirmPrivacy(
        context: Context, privateMode: Boolean, mode: String, packages: Set<String>
    ): SettingsSnapshot = updatePrivacy(context, confirm = true) {
        putBoolean(KEY_PRIVATE_MODE, privateMode)
        putString(KEY_FOREGROUND_FILTER_MODE, normalizeForegroundFilterMode(mode))
        putStringSet(KEY_FOREGROUND_FILTER_PACKAGES, normalizePackages(packages))
    }

    // Initialize once on install or upgrade. A missing approval in an existing directory survives restart.
    private fun privacyApproval(context: Context): File? = runCatching {
        val directory = File(requireNotNull(context.noBackupFilesDir), "privacy")
        val approval = File(directory, "saved")
        if (!directory.exists() && directory.mkdir()) approval.createNewFile()
        approval
    }.getOrNull()

    private inline fun updatePrivacy(
        context: Context,
        confirm: Boolean = false,
        change: SharedPreferences.Editor.() -> Unit
    ): SettingsSnapshot = synchronized(lock) {
        val settings = prefs(context)
        val approval = privacyApproval(context)
        val wasPending = privacyWriteFailed || approval?.isFile != true
        privacyWriteFailed = true
        // Revoke before commit: SharedPreferences can publish a failed edit to memory.
        if (approval == null || !runCatching { !approval.exists() || approval.delete() }.getOrDefault(false)) {
            return snapshot(context)
        }
        val editor = settings.edit()
        editor.change()
        editor.putLong(KEY_CONFIG_VERSION, settings.getLong(KEY_CONFIG_VERSION, 0L) + 1)
        editor.putLong(KEY_PRIVACY_VERSION, settings.getLong(KEY_PRIVACY_VERSION, 0L) + 1)
        if (editor.commit() && (!wasPending || confirm)) {
            privacyWriteFailed = !runCatching { approval.createNewFile() }.getOrDefault(false)
        }
        snapshot(context)
    }

    private inline fun updateSettings(
        context: Context,
        change: SharedPreferences.Editor.() -> Unit
    ): SettingsSnapshot = synchronized(lock) {
        val settings = prefs(context)
        settings.edit(commit = true) {
            change()
            putLong(KEY_CONFIG_VERSION, settings.getLong(KEY_CONFIG_VERSION, 0L) + 1)
        }
        snapshot(context)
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
            privacyWriteFailed = false
            if (context != null) {
                privacyApproval(context)?.createNewFile()
                legacyPrefs(context).edit(commit = true) { clear() }
                prefs(context).edit(commit = true) { clear() }
                connectionPrefs(context).edit(commit = true) { clear() }
            }
        }
    }

    private fun migrateLegacyConnectionIfNeededLocked(
        legacy: SharedPreferences,
        connPrefs: SharedPreferences
    ): Boolean {
        val oldVersion = legacy.getLong(KEY_CONNECTION_VERSION, 0L)
        val migrated = connPrefs.getBoolean(KEY_LEGACY_MIGRATED, false)
        if (migrated && oldVersion > 0 && !connPrefs.contains(KEY_CONNECTION_VERSION)) {
            val editor = connPrefs.edit().putLong(KEY_CONNECTION_VERSION, oldVersion)
            if (!commitConnection(connPrefs, editor)) return false
        }
        if (!legacy.contains(KEY_SERVER_URL) && !legacy.contains(KEY_UPLOAD_TOKEN)) return true

        if (!migrated) {
            val committed = writeConnectionLocked(
                connPrefs,
                legacy.getString(KEY_SERVER_URL, null).orEmpty(),
                legacy.getString(KEY_UPLOAD_TOKEN, null).orEmpty(),
                oldVersion
            )
            if (!committed) return false
        }
        // The durable migration marker makes interrupted cleanup safe to repeat.
        legacy.edit(commit = true) {
            remove(KEY_SERVER_URL)
            remove(KEY_UPLOAD_TOKEN)
        }
        return true
    }

    private fun writeConnectionLocked(
        connPrefs: SharedPreferences,
        serverUrl: String,
        uploadToken: String,
        connectionVersion: Long
    ): Boolean {
        val normalizedUrl = serverUrl.trim()
        val normalizedToken = uploadToken.trim()
        val editor = connPrefs.edit()
        editor.putString(KEY_SERVER_URL, normalizedUrl)
        editor.putLong(KEY_CONNECTION_VERSION, connectionVersion)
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
        return commitConnection(connPrefs, editor)
    }

    private fun commitConnection(
        prefs: SharedPreferences,
        editor: SharedPreferences.Editor
    ): Boolean {
        val previous = prefs.all
        if (editor.commit()) return true
        // A failed commit still changes Android's in-memory map, including the migration marker.
        prefs.edit(commit = true) {
            clear()
            putValues(previous)
        }
        return false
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
            val inconsistent = mode != TOKEN_MODE_EMPTY || connPrefs.contains(KEY_UPLOAD_TOKEN_ENC) ||
                connPrefs.contains(KEY_UPLOAD_TOKEN_PLAIN) ||
                (connPrefs.contains(KEY_SERVER_URL) && !connPrefs.contains(KEY_TOKEN_CONFIGURED))
            return DEFAULT_UPLOAD_TOKEN to if (inconsistent) TokenStatus.UNREADABLE else TokenStatus.EMPTY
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
                    val editor = connPrefs.edit()
                        .putBoolean(KEY_TOKEN_CONFIGURED, true)
                        .putString(KEY_TOKEN_STORAGE_MODE, TOKEN_MODE_KEYSTORE_V1)
                        .putString(KEY_UPLOAD_TOKEN_ENC, upgraded)
                        .remove(KEY_UPLOAD_TOKEN_PLAIN)
                    if (commitConnection(connPrefs, editor)) {
                        return plain to TokenStatus.READY
                    }
                }
                plain to TokenStatus.LEGACY_PLAINTEXT
            }

            else -> DEFAULT_UPLOAD_TOKEN to TokenStatus.UNREADABLE
        }
    }

    private fun readSnapshotLocked(
        context: Context,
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
        val connectionVersion = connPrefs.getLong(KEY_CONNECTION_VERSION, 0L).coerceAtLeast(0L)
        val privacyVersion = settingsPrefs.getLong(KEY_PRIVACY_VERSION, 0L).coerceAtLeast(0L)

        return SettingsSnapshot(
            serverUrl = serverUrl,
            uploadToken = uploadToken,
            uploadIntervalMinutes = uploadIntervalMinutes,
            displayDelayMinutes = displayDelayMinutes,
            privateMode = privateMode,
            foregroundFilterMode = foregroundFilterMode,
            foregroundFilterPackages = foregroundFilterPackages,
            configVersion = configVersion + connectionVersion,
            connectionVersion = connectionVersion,
            privacyVersion = privacyVersion,
            tokenStatus = tokenStatus,
            privacyPending = privacyWriteFailed || privacyApproval(context)?.isFile != true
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

    private fun SharedPreferences.Editor.putValues(values: Map<String, *>) {
        for ((key, value) in values) {
            when (value) {
                is String -> putString(key, value)
                is Boolean -> putBoolean(key, value)
                is Long -> putLong(key, value)
                is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
    }

    private fun prefs(context: Context): SharedPreferences {
        val settings = (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (settings.all.isNotEmpty()) return settings

        val legacy = legacyPrefs(context)
        val ordinary = legacy.all.filterKeys {
            it == KEY_UPLOAD_INTERVAL || it == KEY_DISPLAY_DELAY || it == KEY_PRIVATE_MODE ||
                it == KEY_FOREGROUND_FILTER_MODE || it == KEY_FOREGROUND_FILTER_PACKAGES ||
                it == KEY_CONFIG_VERSION || it == KEY_PRIVACY_VERSION || it == KEY_AUTO_SYNC_ENABLED
        }
        if (ordinary.isNotEmpty() && !settings.edit().apply { putValues(ordinary) }.commit()) {
            settings.edit(commit = true) { clear() }
            return legacy
        }
        return settings
    }

    private fun legacyPrefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context)
            .getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)

    private fun connectionPrefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context)
            .getSharedPreferences(CONNECTION_PREFS_NAME, Context.MODE_PRIVATE)
}
