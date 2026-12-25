package cafe.miafetta.hikari

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.android.material.color.MaterialColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvLastUpdated: TextView
    private lateinit var tvManualUploadStatus: TextView
    private lateinit var tvModelValue: TextView
    private lateinit var tvBatteryValue: TextView
    private lateinit var tvCurrentAppPackageValue: TextView
    private lateinit var tvCurrentAppNameValue: TextView
    private lateinit var tvWifiValue: TextView
    private lateinit var tvNetworkValue: TextView
    private lateinit var tvLocationValue: TextView
    private lateinit var ivStatusIcon: ImageView
    private lateinit var btnRefresh: Button
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnCancelUpload: Button

    private var syncControlsInitialized = false
    private var syncControlsShowingStop = false
    private val syncControlInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    private var previewExecutor: ExecutorService? = null
    private var lastRawSnapshot: DeviceStatusSnapshot? = null
    private var lastCollectedAtMillis: Long? = null
    private var lastRenderedPrivacyVersion: Long = -1L
    private var lastRenderedConfigVersion: Long = -1L
    private var previewRequestSeq: Long = 0L
    private var activePreviewToken: UploadCancellationToken? = null
    private var isPreviewLoading: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBarStyle()
        setContentView(R.layout.activity_main)
        applyContentInsets()
        setupTopBarScrollBehavior()
        previewExecutor = previewExecutorFactory()

        tvStatus = findViewById(R.id.tvStatus)
        ivStatusIcon = findViewById(R.id.ivStatusIcon)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        val btnUploadNow = findViewById<Button>(R.id.btnUploadNow)
        tvManualUploadStatus = findViewById(R.id.tvManualUploadStatus)
        btnCancelUpload = findViewById(R.id.btnCancelUpload)
        val btnSettings = findViewById<Button>(R.id.btnSettings)
        btnRefresh = findViewById(R.id.btnRefresh)
        tvLastUpdated = findViewById(R.id.tvLastUpdated)
        tvModelValue = findViewById(R.id.tvModelValue)
        tvBatteryValue = findViewById(R.id.tvBatteryValue)
        tvCurrentAppPackageValue = findViewById(R.id.tvCurrentAppPackageValue)
        tvCurrentAppNameValue = findViewById(R.id.tvCurrentAppNameValue)
        tvWifiValue = findViewById(R.id.tvWifiValue)
        tvNetworkValue = findViewById(R.id.tvNetworkValue)
        tvLocationValue = findViewById(R.id.tvLocationValue)

        updateStatus()
        setPreviewForUnauthorized(ShizukuShell.status())

        btnStart.setOnClickListener {
            when (ShizukuShell.status()) {
                ShizukuStatus.AUTHORIZED -> {
                    startForegroundSync()
                }

                ShizukuStatus.NEEDS_PERMISSION -> {
                    AppToast.show(this, R.string.toast_request_permission_first)
                }

                ShizukuStatus.UNAVAILABLE -> {
                    AppToast.show(this, R.string.toast_shizuku_not_running)
                    updateStatus()
                }
            }
        }

        btnStop.setOnClickListener {
            StatusSyncService.stop(this)
            updateSyncControls()
            AppToast.show(this, R.string.toast_sync_stopped)
        }

        btnUploadNow.setOnClickListener {
            when (ShizukuShell.status()) {
                ShizukuStatus.AUTHORIZED -> {
                    val settings = AppSettings.snapshot(this)
                    if (!hasValidConfiguredServerUrl(settings)) {
                        AppToast.show(this, R.string.toast_server_url_required)
                        return@setOnClickListener
                    }
                    if (settings.tokenStatus == TokenStatus.UNREADABLE) {
                        AppToast.show(this, R.string.toast_upload_token_unreadable)
                        return@setOnClickListener
                    }
                    enqueueImmediateUpload(settings)
                    AppToast.show(this, R.string.toast_upload_once_enqueued)
                }

                ShizukuStatus.NEEDS_PERMISSION -> {
                    AppToast.show(this, R.string.toast_request_permission_first)
                }

                ShizukuStatus.UNAVAILABLE -> {
                    AppToast.show(this, R.string.toast_shizuku_not_running)
                    updateStatus()
                }
            }
        }

        btnCancelUpload.setOnClickListener {
            WorkManager.getInstance(this).cancelUniqueWork(StatusWorker.UPLOAD_NOW_WORK_NAME)
            AppToast.show(this, R.string.toast_upload_cancelled)
        }

        btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        btnRefresh.setOnClickListener {
            when (val status = ShizukuShell.status()) {
                ShizukuStatus.AUTHORIZED -> loadStatusPreview()
                ShizukuStatus.NEEDS_PERMISSION -> {
                    clearPreviewForUnauthorized(status)
                    AppToast.show(this, R.string.toast_request_permission_first)
                }

                ShizukuStatus.UNAVAILABLE -> {
                    clearPreviewForUnauthorized(status)
                    AppToast.show(this, R.string.toast_shizuku_not_running)
                }
            }
        }

        StatusSyncService.runningState.observe(this) {
            updateSyncControls()
        }
        runCatching {
            WorkManager.getInstance(this)
                .getWorkInfosForUniqueWorkLiveData(StatusWorker.UPLOAD_NOW_WORK_NAME)
                .observe(this) { workInfos ->
                    renderManualUploadStatus(workInfos)
                }
        }
        updateSyncControls()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        updateSyncControls()
        syncPreviewOnResume()
    }

    override fun onDestroy() {
        ++previewRequestSeq
        activePreviewToken?.cancel()
        activePreviewToken = null
        previewExecutor?.shutdownNow()
        previewExecutor = null
        btnStart.animate().cancel()
        btnStop.animate().cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_POST_NOTIFICATIONS) {
            return
        }

        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startForegroundSyncService()
        } else {
            AppToast.show(this, R.string.toast_notification_permission_required)
        }
    }

    private fun syncPreviewOnResume() {
        val status = ShizukuShell.status()
        if (status != ShizukuStatus.AUTHORIZED) {
            clearPreviewForUnauthorized(status)
            return
        }

        val settings = AppSettings.snapshot(this)
        if (settings.privateMode) {
            ++previewRequestSeq
            activePreviewToken?.cancel()
            activePreviewToken = null
            lastRawSnapshot = null
            lastCollectedAtMillis = null
            isPreviewLoading = false
            btnRefresh.isEnabled = true
            showPrivateModePreview(settings)
            return
        }

        val cachedSnapshot = lastRawSnapshot
        if (cachedSnapshot == null && !isPreviewLoading) {
            loadStatusPreview()
            return
        }

        if (cachedSnapshot != null &&
            (settings.privacyVersion != lastRenderedPrivacyVersion ||
                settings.configVersion != lastRenderedConfigVersion)
        ) {
            showStatusPreview(
                rawSnapshot = cachedSnapshot,
                settings = settings,
                collectedAtMillis = lastCollectedAtMillis ?: System.currentTimeMillis(),
                updatedFromSettings = true
            )
        }
    }

    private fun renderManualUploadStatus(workInfos: List<WorkInfo>?) {
        val info = workInfos?.firstOrNull()
        if (info == null) {
            tvManualUploadStatus.visibility = View.GONE
            btnCancelUpload.visibility = View.GONE
            return
        }

        val isActive = info.state == WorkInfo.State.ENQUEUED ||
            info.state == WorkInfo.State.RUNNING ||
            info.state == WorkInfo.State.BLOCKED
        btnCancelUpload.visibility = if (isActive) View.VISIBLE else View.GONE

        val maxAttempts = StatusWorker.MAX_RETRY_ATTEMPTS + 1
        val statusText = when (info.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                if (info.runAttemptCount > 0) {
                    val nextAttempt = (info.runAttemptCount + 1).coerceAtMost(maxAttempts)
                    getString(R.string.manual_upload_status_retrying, nextAttempt, maxAttempts)
                } else {
                    getString(R.string.manual_upload_status_enqueued)
                }
            }

            WorkInfo.State.RUNNING -> {
                if (info.runAttemptCount > 0) {
                    val currentAttempt = (info.runAttemptCount + 1).coerceAtMost(maxAttempts)
                    getString(R.string.manual_upload_status_retrying, currentAttempt, maxAttempts)
                } else {
                    getString(R.string.manual_upload_status_running)
                }
            }

            WorkInfo.State.SUCCEEDED -> {
                val finishedAt = info.outputData.getLong(StatusWorker.KEY_FINISHED_AT_MILLIS, 0L)
                val timestamp = formatTimeMillis(
                    if (finishedAt > 0L) finishedAt else System.currentTimeMillis()
                )
                getString(R.string.manual_upload_status_succeeded, timestamp)
            }

            WorkInfo.State.FAILED -> {
                val reason = info.outputData.getString(StatusWorker.KEY_RESULT_MESSAGE)
                    ?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.preview_failed)
                val finishedAt = info.outputData.getLong(StatusWorker.KEY_FINISHED_AT_MILLIS, 0L)
                if (finishedAt > 0L) {
                    getString(
                        R.string.manual_upload_status_failed,
                        formatTimeMillis(finishedAt),
                        reason
                    )
                } else {
                    getString(R.string.manual_upload_status_failed_no_time, reason)
                }
            }

            WorkInfo.State.CANCELLED -> {
                getString(R.string.manual_upload_status_cancelled)
            }
        }
        tvManualUploadStatus.text = statusText
        tvManualUploadStatus.visibility = View.VISIBLE
    }

    private fun applyContentInsets() {
        val mainRoot = findViewById<View>(R.id.mainRoot)
        val mainTopBar = findViewById<View>(R.id.mainTopBar)
        val rootScroll = findViewById<ScrollView>(R.id.rootScroll)
        ViewCompat.setOnApplyWindowInsetsListener(mainRoot) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            mainTopBar.setPadding(
                mainTopBar.paddingLeft,
                systemBars.top,
                mainTopBar.paddingRight,
                mainTopBar.paddingBottom
            )
            rootScroll.setPadding(
                rootScroll.paddingLeft,
                rootScroll.paddingTop,
                rootScroll.paddingRight,
                systemBars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(mainRoot)
    }

    private fun setupTopBarScrollBehavior() {
        val mainTopBar = findViewById<View>(R.id.mainTopBar)
        val rootScroll = findViewById<ScrollView>(R.id.rootScroll)
        val topColor = MaterialColors.getColor(
            mainTopBar,
            com.google.android.material.R.attr.colorSurface
        )
        val scrolledColor = MaterialColors.getColor(
            mainTopBar,
            com.google.android.material.R.attr.colorSurfaceContainer
        )

        fun updateTopBar(scrolled: Boolean) {
            mainTopBar.setBackgroundColor(if (scrolled) scrolledColor else topColor)
            mainTopBar.elevation = 0f
        }

        updateTopBar(rootScroll.scrollY > 0)
        rootScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            updateTopBar(scrollY > 0)
        }
    }

    private fun applySystemBarStyle() {
        val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val isNightMode = nightMode == Configuration.UI_MODE_NIGHT_YES

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNightMode
            isAppearanceLightNavigationBars = !isNightMode
        }
    }

    private fun updateStatus() {
        val status = ShizukuShell.status()
        val statusText = when (status) {
            ShizukuStatus.AUTHORIZED -> R.string.status_authorized
            ShizukuStatus.NEEDS_PERMISSION -> R.string.status_needs_permission
            ShizukuStatus.UNAVAILABLE -> R.string.status_unavailable
        }

        val iconRes = if (status == ShizukuStatus.AUTHORIZED) {
            R.drawable.ic_verified_24
        } else {
            R.drawable.ic_warning_24
        }
        tvStatus.setText(statusText)
        ivStatusIcon.setImageResource(iconRes)
    }

    private fun updateSyncControls() {
        val showStop = StatusSyncService.isRunning()
        if (!syncControlsInitialized) {
            setSyncControlState(showStop)
            syncControlsInitialized = true
            return
        }
        if (showStop == syncControlsShowingStop) {
            return
        }
        animateSyncControlSwitch(showStop)
    }

    private fun setSyncControlState(showStop: Boolean) {
        val visibleButton = if (showStop) btnStop else btnStart
        val hiddenButton = if (showStop) btnStart else btnStop

        visibleButton.animate().cancel()
        hiddenButton.animate().cancel()
        visibleButton.alpha = 1f
        visibleButton.scaleX = 1f
        visibleButton.scaleY = 1f
        visibleButton.isEnabled = true
        visibleButton.visibility = View.VISIBLE
        hiddenButton.alpha = 0f
        hiddenButton.scaleX = SYNC_CONTROL_HIDDEN_SCALE
        hiddenButton.scaleY = SYNC_CONTROL_HIDDEN_SCALE
        hiddenButton.isEnabled = false
        hiddenButton.visibility = View.GONE
        syncControlsShowingStop = showStop
    }

    private fun animateSyncControlSwitch(showStop: Boolean) {
        val incomingButton = if (showStop) btnStop else btnStart
        val outgoingButton = if (showStop) btnStart else btnStop

        incomingButton.animate().cancel()
        outgoingButton.animate().cancel()
        incomingButton.alpha = 0f
        incomingButton.scaleX = SYNC_CONTROL_HIDDEN_SCALE
        incomingButton.scaleY = SYNC_CONTROL_HIDDEN_SCALE
        incomingButton.isEnabled = true
        incomingButton.visibility = View.VISIBLE
        outgoingButton.isEnabled = false

        outgoingButton.animate()
            .alpha(0f)
            .scaleX(SYNC_CONTROL_HIDDEN_SCALE)
            .scaleY(SYNC_CONTROL_HIDDEN_SCALE)
            .setDuration(SYNC_CONTROL_ANIMATION_DURATION_MS)
            .setInterpolator(syncControlInterpolator)
            .withEndAction {
                outgoingButton.visibility = View.GONE
                outgoingButton.scaleX = SYNC_CONTROL_HIDDEN_SCALE
                outgoingButton.scaleY = SYNC_CONTROL_HIDDEN_SCALE
            }
            .start()
        incomingButton.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(SYNC_CONTROL_ANIMATION_DURATION_MS)
            .setInterpolator(syncControlInterpolator)
            .start()
        syncControlsShowingStop = showStop
    }

    private fun previewValueViews(): List<TextView> {
        return listOf(
            tvModelValue,
            tvBatteryValue,
            tvCurrentAppPackageValue,
            tvCurrentAppNameValue,
            tvWifiValue,
            tvNetworkValue,
            tvLocationValue
        )
    }

    private fun clearPreviewForUnauthorized(status: ShizukuStatus) {
        ++previewRequestSeq
        activePreviewToken?.cancel()
        activePreviewToken = null
        lastRawSnapshot = null
        lastCollectedAtMillis = null
        isPreviewLoading = false
        btnRefresh.isEnabled = true
        setPreviewForUnauthorized(status)
    }

    private fun setPreviewForUnauthorized(status: ShizukuStatus) {
        val messageRes = if (status == ShizukuStatus.UNAVAILABLE) {
            R.string.preview_unavailable
        } else {
            R.string.preview_waiting
        }
        tvLastUpdated.setText(messageRes)
        previewValueViews().forEach { it.setText(messageRes) }
    }

    private fun setPreviewLoading() {
        tvLastUpdated.setText(R.string.preview_loading)
        previewValueViews().forEach { it.setText(R.string.preview_loading) }
    }

    private fun setPreviewFailed() {
        tvLastUpdated.setText(R.string.preview_failed)
        previewValueViews().forEach { it.setText(R.string.preview_failed) }
    }

    internal fun loadStatusPreview() {
        val requestId = ++previewRequestSeq
        activePreviewToken?.cancel()

        val status = ShizukuShell.status()
        if (status != ShizukuStatus.AUTHORIZED) {
            clearPreviewForUnauthorized(status)
            return
        }

        val startSettings = AppSettings.snapshot(this)
        if (startSettings.privateMode) {
            activePreviewToken = null
            lastRawSnapshot = null
            lastCollectedAtMillis = null
            isPreviewLoading = false
            btnRefresh.isEnabled = true
            showPrivateModePreview(startSettings)
            return
        }

        val token = UploadCancellationToken()
        activePreviewToken = token
        isPreviewLoading = true
        setPreviewLoading()
        btnRefresh.isEnabled = false

        val executor = previewExecutor
        if (executor == null || executor.isShutdown) {
            isPreviewLoading = false
            btnRefresh.isEnabled = true
            return
        }

        runCatching {
            executor.execute {
                val result = runCatching {
                    DeviceStatusCollector.collect(
                        settings = startSettings,
                        cancellationToken = token
                    )
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || requestId != previewRequestSeq) {
                        return@runOnUiThread
                    }
                    if (activePreviewToken === token) {
                        activePreviewToken = null
                    }
                    isPreviewLoading = false
                    btnRefresh.isEnabled = true

                    val currentStatus = ShizukuShell.status()
                    if (currentStatus != ShizukuStatus.AUTHORIZED) {
                        clearPreviewForUnauthorized(currentStatus)
                        return@runOnUiThread
                    }

                    val latestSettings = AppSettings.snapshot(this)
                    if (latestSettings.privateMode) {
                        lastRawSnapshot = null
                        lastCollectedAtMillis = null
                        showPrivateModePreview(latestSettings)
                        return@runOnUiThread
                    }

                    result
                        .onSuccess { rawSnapshot ->
                            val collectedAt = System.currentTimeMillis()
                            lastRawSnapshot = rawSnapshot
                            lastCollectedAtMillis = collectedAt
                            showStatusPreview(
                                rawSnapshot = rawSnapshot,
                                settings = latestSettings,
                                collectedAtMillis = collectedAt,
                                updatedFromSettings = false
                            )
                        }
                        .onFailure { error ->
                            if (error is UploadCancelledException) {
                                return@onFailure
                            }
                            lastRawSnapshot = null
                            lastCollectedAtMillis = null
                            setPreviewFailed()
                        }
                }
            }
        }.onFailure {
            if (requestId == previewRequestSeq) {
                isPreviewLoading = false
                btnRefresh.isEnabled = true
            }
        }
    }

    private fun showPrivateModePreview(settings: SettingsSnapshot) {
        val baseStatus = getString(R.string.preview_private_mode_active)
        tvLastUpdated.text = appendDelaySuffix(baseStatus, settings.displayDelayMinutes)
        renderPreviewFields(DeviceStatusSnapshot.privateSnapshot())
        lastRenderedPrivacyVersion = settings.privacyVersion
        lastRenderedConfigVersion = settings.configVersion
    }

    private fun showStatusPreview(
        rawSnapshot: DeviceStatusSnapshot,
        settings: SettingsSnapshot,
        collectedAtMillis: Long,
        updatedFromSettings: Boolean
    ) {
        val uploadPreview = rawSnapshot.toUploadPreview(settings) { packageName ->
            DeviceStatusSnapshot.resolveAppLabel(this, packageName)
        }
        val timeText = formatTimeMillis(collectedAtMillis)
        val baseStatus = if (updatedFromSettings) {
            getString(R.string.preview_updated_with_settings, timeText)
        } else {
            "$timeText ${getString(R.string.preview_updated)}"
        }
        tvLastUpdated.text = appendDelaySuffix(baseStatus, settings.displayDelayMinutes)
        renderPreviewFields(uploadPreview)
        lastRenderedPrivacyVersion = settings.privacyVersion
        lastRenderedConfigVersion = settings.configVersion
    }

    private fun formatTimeMillis(millis: Long): String {
        return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
    }

    private fun appendDelaySuffix(baseStatus: String, delayMinutes: Long): String {
        return if (delayMinutes > 0) {
            baseStatus + "，" + getString(R.string.preview_delay_suffix, delayMinutes)
        } else {
            baseStatus
        }
    }

    private fun renderPreviewFields(uploadPreview: DeviceStatusSnapshot) {
        tvModelValue.text = displayValue(uploadPreview.model)
        tvBatteryValue.text = summarizeBattery(uploadPreview.batteryRaw)
        tvCurrentAppPackageValue.text = displayOptionalForegroundValue(
            uploadPreview.currentAppPackage
        )
        tvCurrentAppNameValue.text = displayOptionalForegroundValue(
            uploadPreview.currentAppName
        )
        tvWifiValue.text = displayValue(uploadPreview.wifiRaw)
        tvNetworkValue.text = displayValue(uploadPreview.networkRaw)
        tvLocationValue.text = displayValue(uploadPreview.locationRaw)
    }

    private fun displayOptionalForegroundValue(value: String?): String {
        if (value == null) {
            return getString(R.string.preview_omitted_field)
        }
        return displayValue(value)
    }

    private fun summarizeBattery(raw: String): String {
        val status = batteryStatusLabel(raw.valueAfter("status"))
        val level = raw.valueAfter("level")?.let { "$it%" }
        val temperature = raw.valueAfter("temperature")?.toIntOrNull()?.let { "${it / 10.0} C" }
        val powered = listOfNotNull(
            raw.valueAfter("AC powered")?.let { "AC=$it" },
            raw.valueAfter("USB powered")?.let { "USB=$it" },
            raw.valueAfter("Wireless powered")?.let { "无线充电=$it" }
        ).joinToString(" / ").ifBlank { null }

        return listOfNotNull(
            level?.let { "电量 $it" },
            status?.let { "状态 $it" },
            temperature?.let { "温度 $it" },
            powered?.let { "供电 $it" }
        ).joinToString("\n").ifBlank { displayValue(raw) }
    }

    private fun batteryStatusLabel(statusCode: String?): String? {
        return when (statusCode) {
            "1" -> "未知"
            "2" -> "充电中"
            "3" -> "放电中"
            "4" -> "未充电"
            "5" -> "已充满"
            else -> statusCode
        }
    }

    private fun String.valueAfter(key: String): String? {
        return lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("$key:") }
            ?.substringAfter(':')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    private fun displayValue(value: String): String {
        return value.trim()
            .ifBlank { "暂无输出" }
            .let { if (it.length > 360) it.take(360) + "\n..." else it }
    }

    private fun hasValidConfiguredServerUrl(settings: SettingsSnapshot): Boolean {
        return settings.serverUrl.isNotBlank() && AppSettings.isValidServerUrl(settings.serverUrl)
    }

    private fun startForegroundSync() {
        val settings = AppSettings.snapshot(this)
        if (!hasValidConfiguredServerUrl(settings)) {
            AppToast.show(this, R.string.toast_server_url_required)
            return
        }
        if (settings.tokenStatus == TokenStatus.UNREADABLE) {
            AppToast.show(this, R.string.toast_upload_token_unreadable)
            return
        }
        if (!ensureNotificationPermission()) {
            return
        }
        startForegroundSyncService()
    }

    private fun startForegroundSyncService() {
        val settings = AppSettings.snapshot(this)
        if (!hasValidConfiguredServerUrl(settings)) {
            AppToast.show(this, R.string.toast_server_url_required)
            return
        }
        if (settings.tokenStatus == TokenStatus.UNREADABLE) {
            AppToast.show(this, R.string.toast_upload_token_unreadable)
            return
        }
        runCatching {
            WorkManager.getInstance(this).cancelUniqueWork(StatusWorker.RECURRING_WORK_NAME)
        }
        val started = StatusSyncService.start(this)
        updateSyncControls()
        if (started) {
            AppToast.show(
                this,
                getString(R.string.toast_sync_started, settings.uploadIntervalMinutes),
                android.widget.Toast.LENGTH_LONG
            )
        } else {
            AppToast.show(this, R.string.toast_sync_start_failed)
        }
    }

    private fun ensureNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return true
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            return true
        }

        requestPermissions(
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_POST_NOTIFICATIONS
        )
        return false
    }

    private fun enqueueImmediateUpload(settings: SettingsSnapshot) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = OneTimeWorkRequestBuilder<StatusWorker>()
            .setConstraints(constraints)
            .setInputData(
                workDataOf(
                    StatusWorker.KEY_ENQUEUED_CONNECTION_VERSION to settings.connectionVersion
                )
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                StatusWorker.INITIAL_BACKOFF_SECONDS,
                TimeUnit.SECONDS
            )
            .build()

        WorkManager.getInstance(this).enqueueUniqueWork(
            StatusWorker.UPLOAD_NOW_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            workRequest
        )
    }

    companion object {
        private const val REQUEST_POST_NOTIFICATIONS = 1001
        private const val SYNC_CONTROL_ANIMATION_DURATION_MS = 220L
        private const val SYNC_CONTROL_HIDDEN_SCALE = 0.96f

        @Volatile
        internal var previewExecutorFactory: () -> ExecutorService = {
            Executors.newSingleThreadExecutor()
        }

        internal fun resetForTesting() {
            previewExecutorFactory = { Executors.newSingleThreadExecutor() }
        }
    }
}
