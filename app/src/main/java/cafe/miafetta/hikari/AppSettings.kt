package cafe.miafetta.hikari

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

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
    val privacyVersion: Long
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

    private val lock = Any()
    private val validUrlSchemes = setOf("http", "https")
    private val foregroundFilterModes = setOf(
        FOREGROUND_FILTER_NONE,
        FOREGROUND_FILTER_BLACKLIST,
        FOREGROUND_FILTER_WHITELIST
    )

    fun snapshot(context: Context): SettingsSnapshot {
        return synchronized(lock) {
            readSnapshotLocked(prefs(context))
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
            val prefs = prefs(context)
            val current = readSnapshotLocked(prefs)
            prefs.edit(commit = true) {
                putString(KEY_SERVER_URL, serverUrl.trim())
                putString(KEY_UPLOAD_TOKEN, uploadToken.trim())
                putLong(KEY_CONNECTION_VERSION, current.connectionVersion + 1L)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(prefs)
        }
    }

    fun saveUploadInterval(
        context: Context,
        uploadIntervalMinutes: Long
    ): SettingsSnapshot {
        return synchronized(lock) {
            val prefs = prefs(context)
            val current = readSnapshotLocked(prefs)
            val normalizedInterval = uploadIntervalMinutes.coerceIn(
                MIN_UPLOAD_INTERVAL_MINUTES,
                MAX_UPLOAD_INTERVAL_MINUTES
            )
            prefs.edit(commit = true) {
                putLong(KEY_UPLOAD_INTERVAL, normalizedInterval)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(prefs)
        }
    }

    fun saveDisplayDelay(
        context: Context,
        displayDelayMinutes: Long
    ): SettingsSnapshot {
        return synchronized(lock) {
            val prefs = prefs(context)
            val current = readSnapshotLocked(prefs)
            val normalizedDelay = displayDelayMinutes.coerceIn(
                MIN_DISPLAY_DELAY_MINUTES,
                MAX_DISPLAY_DELAY_MINUTES
            )
            prefs.edit(commit = true) {
                putLong(KEY_DISPLAY_DELAY, normalizedDelay)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(prefs)
        }
    }

    fun savePrivateMode(
        context: Context,
        privateMode: Boolean
    ): SettingsSnapshot {
        return synchronized(lock) {
            val prefs = prefs(context)
            val current = readSnapshotLocked(prefs)
            prefs.edit(commit = true) {
                putBoolean(KEY_PRIVATE_MODE, privateMode)
                putLong(KEY_PRIVACY_VERSION, current.privacyVersion + 1L)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(prefs)
        }
    }

    fun saveForegroundFilter(
        context: Context,
        mode: String,
        packages: Set<String>
    ): SettingsSnapshot {
        return synchronized(lock) {
            val prefs = prefs(context)
            val current = readSnapshotLocked(prefs)
            val normalizedMode = normalizeForegroundFilterMode(mode)
            val normalizedPackages = normalizePackages(packages)
            prefs.edit(commit = true) {
                putString(KEY_FOREGROUND_FILTER_MODE, normalizedMode)
                putStringSet(KEY_FOREGROUND_FILTER_PACKAGES, normalizedPackages)
                putLong(KEY_PRIVACY_VERSION, current.privacyVersion + 1L)
                putLong(KEY_CONFIG_VERSION, current.configVersion + 1L)
            }
            readSnapshotLocked(prefs)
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
            val prefs = prefs(context)
            val current = readSnapshotLocked(prefs)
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
                normalizedToken != current.uploadToken
            val privacyChanged = privateMode != current.privateMode ||
                normalizedMode != current.foregroundFilterMode ||
                normalizedPackages != current.foregroundFilterPackages

            prefs.edit(commit = true) {
                putString(KEY_SERVER_URL, normalizedUrl)
                putString(KEY_UPLOAD_TOKEN, normalizedToken)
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

    private fun readSnapshotLocked(prefs: SharedPreferences): SettingsSnapshot {
        val serverUrl = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_SERVER_URL
        val uploadToken = prefs.getString(KEY_UPLOAD_TOKEN, DEFAULT_UPLOAD_TOKEN)
            ?.trim()
            .orEmpty()
        val uploadIntervalMinutes = prefs.getLong(
            KEY_UPLOAD_INTERVAL,
            DEFAULT_UPLOAD_INTERVAL_MINUTES
        ).coerceAtLeast(MIN_UPLOAD_INTERVAL_MINUTES)
        val displayDelayMinutes = prefs.getLong(
            KEY_DISPLAY_DELAY,
            DEFAULT_DISPLAY_DELAY_MINUTES
        ).coerceAtLeast(MIN_DISPLAY_DELAY_MINUTES)
        val privateMode = prefs.getBoolean(KEY_PRIVATE_MODE, false)
        val foregroundFilterMode = normalizeForegroundFilterMode(
            prefs.getString(KEY_FOREGROUND_FILTER_MODE, FOREGROUND_FILTER_NONE)
        )
        val foregroundFilterPackages = normalizePackages(
            prefs.getStringSet(KEY_FOREGROUND_FILTER_PACKAGES, emptySet()).orEmpty()
        )
        val configVersion = prefs.getLong(KEY_CONFIG_VERSION, 0L).coerceAtLeast(0L)
        val connectionVersion = prefs.getLong(KEY_CONNECTION_VERSION, 0L).coerceAtLeast(0L)
        val privacyVersion = prefs.getLong(KEY_PRIVACY_VERSION, 0L).coerceAtLeast(0L)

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
            privacyVersion = privacyVersion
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
}
