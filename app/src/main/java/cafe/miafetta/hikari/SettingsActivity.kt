package cafe.miafetta.hikari

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import rikka.shizuku.Shizuku
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class SettingsActivity : AppCompatActivity() {

    private lateinit var tvPermissionStatus: TextView
    private lateinit var ivPermissionIcon: ImageView
    private lateinit var layoutServerUrl: TextInputLayout
    private lateinit var layoutUploadToken: TextInputLayout
    private lateinit var layoutUploadInterval: TextInputLayout
    private lateinit var layoutDisplayDelay: TextInputLayout
    private lateinit var inputServerUrl: TextInputEditText
    private lateinit var inputUploadToken: TextInputEditText
    private lateinit var tvConnectionStatus: TextView
    private lateinit var btnSaveConnection: Button
    private lateinit var inputUploadInterval: TextInputEditText
    private lateinit var inputDisplayDelay: TextInputEditText
    private lateinit var switchPrivateMode: MaterialSwitch
    private lateinit var btnConfirmPrivacy: Button
    private lateinit var foregroundFilterSegmentControl: FrameLayout
    private lateinit var foregroundFilterSegmentIndicator: View
    private lateinit var btnForegroundFilterNone: TextView
    private lateinit var btnForegroundFilterBlacklist: TextView
    private lateinit var btnForegroundFilterWhitelist: TextView
    private lateinit var tvForegroundFilterHint: TextView
    private lateinit var foregroundPackageControls: View
    private lateinit var tvForegroundPackages: TextView

    private var isBindingState = false
    private var currentForegroundFilterMode = AppSettings.FOREGROUND_FILTER_NONE
    private val foregroundPackages = linkedSetOf<String>()
    private var savedServerUrl = AppSettings.DEFAULT_SERVER_URL
    private var savedUploadToken = AppSettings.DEFAULT_UPLOAD_TOKEN
    private var savedTokenUnreadable = false
    private var savedTokenFallback = false
    private val activeAnimators = mutableListOf<ValueAnimator>()
    private var labelExecutor: ExecutorService? = null
    private var labelLoadGeneration = 0L
    private var discardDialog: AlertDialog? = null

    private val packagePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) {
                return@registerForActivityResult
            }
            val selectedPackages = result.data
                ?.getStringArrayListExtra(AppPickerActivity.EXTRA_SELECTED_PACKAGES)
                .orEmpty()
            applyForegroundPackages(selectedPackages)
        }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            updatePermissionStatus()
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                AppToast.show(this, R.string.toast_permission_granted)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBarStyle()
        setContentView(R.layout.activity_settings)
        applyContentInsets()
        setupTopBarScrollBehavior()
        labelExecutor = Executors.newSingleThreadExecutor()

        tvPermissionStatus = findViewById(R.id.tvPermissionStatus)
        ivPermissionIcon = findViewById(R.id.ivPermissionIcon)
        layoutServerUrl = findViewById(R.id.layoutServerUrl)
        layoutUploadToken = findViewById(R.id.layoutUploadToken)
        layoutUploadInterval = findViewById(R.id.layoutUploadInterval)
        layoutDisplayDelay = findViewById(R.id.layoutDisplayDelay)
        inputServerUrl = findViewById(R.id.inputServerUrl)
        inputUploadToken = findViewById(R.id.inputUploadToken)
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        btnSaveConnection = findViewById(R.id.btnSaveConnection)
        inputUploadInterval = findViewById(R.id.inputUploadInterval)
        inputDisplayDelay = findViewById(R.id.inputDisplayDelay)
        switchPrivateMode = findViewById(R.id.switchPrivateMode)
        btnConfirmPrivacy = findViewById(R.id.btnConfirmPrivacy)
        foregroundFilterSegmentControl = findViewById(R.id.foregroundFilterSegmentControl)
        foregroundFilterSegmentIndicator = findViewById(R.id.foregroundFilterSegmentIndicator)
        btnForegroundFilterNone = findViewById(R.id.btnForegroundFilterNone)
        btnForegroundFilterBlacklist = findViewById(R.id.btnForegroundFilterBlacklist)
        btnForegroundFilterWhitelist = findViewById(R.id.btnForegroundFilterWhitelist)
        tvForegroundFilterHint = findViewById(R.id.tvForegroundFilterHint)
        foregroundPackageControls = findViewById(R.id.foregroundPackageControls)
        tvForegroundPackages = findViewById(R.id.tvForegroundPackages)
        val btnRequestPermission = findViewById<Button>(R.id.btnRequestPermission)
        val btnBack = findViewById<Button>(R.id.btnBack)
        val btnAddForegroundPackage = findViewById<Button>(R.id.btnAddForegroundPackage)
        val btnClearForegroundPackages = findViewById<Button>(R.id.btnClearForegroundPackages)

        updatePermissionStatus()
        bindInitialState(savedInstanceState)
        setupInputListeners()

        runCatching {
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }

        btnBack.setOnClickListener { handleNavigateBack() }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleNavigateBack()
                }
            }
        )
        btnRequestPermission.setOnClickListener { handlePermissionRequest() }
        btnSaveConnection.setOnClickListener { saveConnection() }
        btnConfirmPrivacy.setOnClickListener {
            val saved = AppSettings.confirmPrivacy(
                this, switchPrivateMode.isChecked, currentForegroundFilterMode, foregroundPackages
            )
            showPrivacySaveState(saved)
            if (!saved.privacyPending) AppToast.show(this, R.string.privacy_save_confirmed)
        }
        btnAddForegroundPackage.setOnClickListener { showPackagePicker() }
        btnClearForegroundPackages.setOnClickListener {
            applyForegroundPackages(emptyList())
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStatus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_DRAFT_SERVER_URL, inputServerUrl.text?.toString().orEmpty())
        outState.putString(STATE_DRAFT_UPLOAD_TOKEN, inputUploadToken.text?.toString().orEmpty())
        outState.putString(
            STATE_DRAFT_UPLOAD_INTERVAL,
            inputUploadInterval.text?.toString().orEmpty()
        )
        outState.putString(
            STATE_DRAFT_DISPLAY_DELAY,
            inputDisplayDelay.text?.toString().orEmpty()
        )
        outState.putString(STATE_FOREGROUND_FILTER_MODE, currentForegroundFilterMode)
        outState.putStringArrayList(STATE_FOREGROUND_PACKAGES, ArrayList(foregroundPackages))
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        isBindingState = true
        try {
            super.onRestoreInstanceState(savedInstanceState)
            val snapshot = AppSettings.snapshot(this)
            savedServerUrl = snapshot.serverUrl
            savedUploadToken = snapshot.uploadToken
            savedTokenUnreadable = snapshot.tokenStatus == TokenStatus.UNREADABLE
            savedTokenFallback = snapshot.tokenStatus == TokenStatus.LEGACY_PLAINTEXT

            savedInstanceState.getString(STATE_DRAFT_SERVER_URL)?.let { draft ->
                if (inputServerUrl.text?.toString() != draft) {
                    inputServerUrl.setText(draft)
                }
            }
            savedInstanceState.getString(STATE_DRAFT_UPLOAD_TOKEN)?.let { draft ->
                if (inputUploadToken.text?.toString() != draft) {
                    inputUploadToken.setText(draft)
                }
            }
            savedInstanceState.getString(STATE_DRAFT_UPLOAD_INTERVAL)?.let { draft ->
                if (inputUploadInterval.text?.toString() != draft) {
                    inputUploadInterval.setText(draft)
                }
            }
            savedInstanceState.getString(STATE_DRAFT_DISPLAY_DELAY)?.let { draft ->
                if (inputDisplayDelay.text?.toString() != draft) {
                    inputDisplayDelay.setText(draft)
                }
            }
            switchPrivateMode.isChecked = snapshot.privateMode

            foregroundPackages.clear()
            val restoredPackages = savedInstanceState
                .getStringArrayList(STATE_FOREGROUND_PACKAGES)
                ?: snapshot.foregroundFilterPackages
            foregroundPackages.addAll(restoredPackages)

            currentForegroundFilterMode = savedInstanceState
                .getString(STATE_FOREGROUND_FILTER_MODE)
                ?.takeIf { it in validFilterModes }
                ?: snapshot.foregroundFilterMode

            updateForegroundPackagesText()
            updateForegroundFilterUi(snapshot)
            updateForegroundFilterSegment(false)
            refreshValidationAndConnectionUi()
        } finally {
            isBindingState = false
        }
    }

    override fun onDestroy() {
        cancelActiveAnimators()
        discardDialog?.dismiss()
        discardDialog = null
        labelExecutor?.shutdownNow()
        labelExecutor = null
        runCatching {
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        }
        super.onDestroy()
    }

    private fun bindInitialState(savedInstanceState: Bundle?) {
        isBindingState = true
        try {
            val snapshot = AppSettings.snapshot(this)
            savedServerUrl = snapshot.serverUrl
            savedUploadToken = snapshot.uploadToken
            savedTokenUnreadable = snapshot.tokenStatus == TokenStatus.UNREADABLE
            savedTokenFallback = snapshot.tokenStatus == TokenStatus.LEGACY_PLAINTEXT

            inputServerUrl.setText(
                savedInstanceState?.getString(STATE_DRAFT_SERVER_URL) ?: snapshot.serverUrl
            )
            inputUploadToken.setText(
                savedInstanceState?.getString(STATE_DRAFT_UPLOAD_TOKEN) ?: snapshot.uploadToken
            )
            inputUploadInterval.setText(
                savedInstanceState?.getString(STATE_DRAFT_UPLOAD_INTERVAL)
                    ?: snapshot.uploadIntervalMinutes.toString()
            )
            inputDisplayDelay.setText(
                savedInstanceState?.getString(STATE_DRAFT_DISPLAY_DELAY)
                    ?: snapshot.displayDelayMinutes.toString()
            )
            switchPrivateMode.isChecked = snapshot.privateMode

            foregroundPackages.clear()
            val initialPackages = savedInstanceState
                ?.getStringArrayList(STATE_FOREGROUND_PACKAGES)
                ?: snapshot.foregroundFilterPackages
            foregroundPackages.addAll(initialPackages)

            currentForegroundFilterMode = savedInstanceState
                ?.getString(STATE_FOREGROUND_FILTER_MODE)
                ?.takeIf { it in validFilterModes }
                ?: snapshot.foregroundFilterMode

            updateForegroundPackagesText()
            showPrivacySaveState(snapshot)
            updateForegroundFilterSegment(false)
            refreshValidationAndConnectionUi()
        } finally {
            isBindingState = false
        }
    }

    private fun applyContentInsets() {
        val root = findViewById<View>(R.id.settingsRoot)
        val topBar = findViewById<View>(R.id.settingsTopBar)
        val rootScroll = findViewById<ScrollView>(R.id.settingsRootScroll)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            root.updatePadding(left = systemBars.left, right = systemBars.right)
            topBar.updatePadding(top = systemBars.top)
            rootScroll.updatePadding(bottom = maxOf(systemBars.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun setupTopBarScrollBehavior() {
        val topBar = findViewById<View>(R.id.settingsTopBar)
        val rootScroll = findViewById<ScrollView>(R.id.settingsRootScroll)
        val topColor = MaterialColors.getColor(
            topBar,
            com.google.android.material.R.attr.colorSurface
        )
        val scrolledColor = MaterialColors.getColor(
            topBar,
            com.google.android.material.R.attr.colorSurfaceContainer
        )

        fun updateTopBar(scrolled: Boolean) {
            topBar.setBackgroundColor(if (scrolled) scrolledColor else topColor)
            topBar.elevation = 0f
        }

        updateTopBar(rootScroll.scrollY > 0)
        rootScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            updateTopBar(scrollY > 0)
        }
    }

    private fun applySystemBarStyle() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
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

    private fun setupInputListeners() {
        val connectionWatcher = simpleAfterTextChanged {
            if (!isBindingState) {
                updateConnectionStatusUi()
            }
        }
        inputServerUrl.addTextChangedListener(connectionWatcher)
        inputUploadToken.addTextChangedListener(connectionWatcher)

        inputUploadInterval.addTextChangedListener(
            simpleAfterTextChanged { handleUploadIntervalChanged() }
        )
        inputDisplayDelay.addTextChangedListener(
            simpleAfterTextChanged { handleDisplayDelayChanged() }
        )

        switchPrivateMode.setOnCheckedChangeListener { _, isChecked ->
            if (!isBindingState) {
                showPrivacySaveState(AppSettings.savePrivateMode(this, isChecked))
            }
        }

        btnForegroundFilterNone.setOnClickListener {
            setForegroundFilterMode(AppSettings.FOREGROUND_FILTER_NONE, true)
        }
        btnForegroundFilterBlacklist.setOnClickListener {
            setForegroundFilterMode(AppSettings.FOREGROUND_FILTER_BLACKLIST, true)
        }
        btnForegroundFilterWhitelist.setOnClickListener {
            setForegroundFilterMode(AppSettings.FOREGROUND_FILTER_WHITELIST, true)
        }
    }

    private fun simpleAfterTextChanged(action: () -> Unit): TextWatcher {
        return object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) =
                Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
                Unit

            override fun afterTextChanged(s: Editable?) {
                action()
            }
        }
    }

    private fun currentDraftServerUrl(): String =
        inputServerUrl.text?.toString()?.trim().orEmpty()

    private fun currentDraftUploadToken(): String =
        inputUploadToken.text?.toString()?.trim().orEmpty()

    private fun hasUnsavedConnectionDraft(): Boolean {
        return currentDraftServerUrl() != savedServerUrl ||
            currentDraftUploadToken() != savedUploadToken
    }

    private fun parseUploadIntervalDraft(): Long? {
        val text = inputUploadInterval.text?.toString()?.trim().orEmpty()
        val value = text.toLongOrNull() ?: return null
        return value.takeIf {
            it in AppSettings.MIN_UPLOAD_INTERVAL_MINUTES..AppSettings.MAX_UPLOAD_INTERVAL_MINUTES
        }
    }

    private fun parseDisplayDelayDraft(): Long? {
        val text = inputDisplayDelay.text?.toString()?.trim().orEmpty()
        val value = text.toLongOrNull() ?: return null
        return value.takeIf {
            it in AppSettings.MIN_DISPLAY_DELAY_MINUTES..AppSettings.MAX_DISPLAY_DELAY_MINUTES
        }
    }

    private fun handleUploadIntervalChanged() {
        if (isBindingState) {
            return
        }
        val parsed = parseUploadIntervalDraft()
        if (parsed == null) {
            layoutUploadInterval.error = getString(R.string.settings_error_upload_interval)
            return
        }
        layoutUploadInterval.error = null
        if (parsed != AppSettings.uploadIntervalMinutes(this)) {
            AppSettings.saveUploadInterval(this, parsed)
        }
    }

    private fun handleDisplayDelayChanged() {
        if (isBindingState) {
            return
        }
        val parsed = parseDisplayDelayDraft()
        if (parsed == null) {
            layoutDisplayDelay.error = getString(R.string.settings_error_display_delay)
            return
        }
        layoutDisplayDelay.error = null
        if (parsed != AppSettings.displayDelayMinutes(this)) {
            AppSettings.saveDisplayDelay(this, parsed)
        }
    }

    private fun refreshValidationAndConnectionUi() {
        layoutUploadInterval.error = if (parseUploadIntervalDraft() == null) {
            getString(R.string.settings_error_upload_interval)
        } else {
            null
        }
        layoutDisplayDelay.error = if (parseDisplayDelayDraft() == null) {
            getString(R.string.settings_error_display_delay)
        } else {
            null
        }
        updateConnectionStatusUi()
    }

    private fun updateConnectionStatusUi() {
        val draftUrl = currentDraftServerUrl()
        val isValidUrl = AppSettings.isValidServerUrl(draftUrl)
        val isDirty = hasUnsavedConnectionDraft()

        if (!isValidUrl) {
            layoutServerUrl.error = getString(R.string.settings_error_server_url)
            layoutUploadToken.error = if (savedTokenUnreadable) {
                getString(R.string.settings_error_upload_token_unreadable)
            } else {
                null
            }
            tvConnectionStatus.setText(
                if (savedServerUrl.isBlank() || !AppSettings.isValidServerUrl(savedServerUrl)) {
                    R.string.settings_connection_status_invalid_empty
                } else {
                    R.string.settings_connection_status_invalid
                }
            )
            updateConnectionStatusTextColor(isWarning = true)
            btnSaveConnection.isEnabled = true
            return
        }

        layoutServerUrl.error = null
        if (savedTokenUnreadable) {
            layoutUploadToken.error = getString(R.string.settings_error_upload_token_unreadable)
            tvConnectionStatus.setText(
                if (AppSettings.isCleartextHttpUrl(draftUrl)) {
                    R.string.settings_connection_status_token_unreadable_http
                } else {
                    R.string.settings_connection_status_token_unreadable
                }
            )
            updateConnectionStatusTextColor(isWarning = true)
            btnSaveConnection.isEnabled = true
            return
        }

        layoutUploadToken.error = null
        if (isDirty) {
            val isCleartext = AppSettings.isCleartextHttpUrl(draftUrl)
            tvConnectionStatus.setText(
                if (isCleartext) {
                    R.string.settings_connection_status_unsaved_http
                } else {
                    R.string.settings_connection_status_unsaved
                }
            )
            updateConnectionStatusTextColor(isWarning = isCleartext)
            btnSaveConnection.isEnabled = true
            return
        }

        when {
            savedServerUrl.isEmpty() -> {
                tvConnectionStatus.setText(R.string.settings_connection_status_empty)
                updateConnectionStatusTextColor(isWarning = false)
            }

            AppSettings.isCleartextHttpUrl(savedServerUrl) -> {
                tvConnectionStatus.setText(
                    if (savedTokenFallback) {
                        R.string.settings_connection_status_saved_http_fallback
                    } else {
                        R.string.settings_connection_status_saved_http
                    }
                )
                updateConnectionStatusTextColor(isWarning = true)
            }

            else -> {
                tvConnectionStatus.setText(
                    if (savedTokenFallback) {
                        R.string.settings_connection_status_saved_https_fallback
                    } else {
                        R.string.settings_connection_status_saved_https
                    }
                )
                updateConnectionStatusTextColor(isWarning = false)
            }
        }
        btnSaveConnection.isEnabled = false
    }

    private fun updateConnectionStatusTextColor(isWarning: Boolean) {
        val colorAttr = if (isWarning) {
            androidx.appcompat.R.attr.colorError
        } else {
            com.google.android.material.R.attr.colorOnSurfaceVariant
        }
        tvConnectionStatus.setTextColor(MaterialColors.getColor(tvConnectionStatus, colorAttr))
    }

    private fun saveConnection() {
        val draftUrl = currentDraftServerUrl()
        val draftToken = currentDraftUploadToken()
        if (!AppSettings.isValidServerUrl(draftUrl)) {
            updateConnectionStatusUi()
            inputServerUrl.requestFocus()
            return
        }

        val snapshot = AppSettings.saveConnection(this, draftUrl, draftToken)
        if (snapshot == null) {
            updateConnectionStatusUi()
            tvConnectionStatus.text = listOf(
                getString(R.string.settings_connection_save_failed), tvConnectionStatus.text
            ).joinToString("\n")
            updateConnectionStatusTextColor(isWarning = true)
            return
        }
        savedServerUrl = snapshot.serverUrl
        savedUploadToken = snapshot.uploadToken
        savedTokenUnreadable = snapshot.tokenStatus == TokenStatus.UNREADABLE
        savedTokenFallback = snapshot.tokenStatus == TokenStatus.LEGACY_PLAINTEXT

        isBindingState = true
        try {
            if (inputServerUrl.text?.toString() != savedServerUrl) {
                inputServerUrl.setText(savedServerUrl)
            }
            if (inputUploadToken.text?.toString() != savedUploadToken) {
                inputUploadToken.setText(savedUploadToken)
            }
        } finally {
            isBindingState = false
        }

        updateConnectionStatusUi()
        AppToast.show(this, R.string.toast_connection_saved)
    }

    private fun hasUnsavedOrInvalidDrafts(): Boolean {
        return hasUnsavedConnectionDraft() ||
            parseUploadIntervalDraft() == null ||
            parseDisplayDelayDraft() == null
    }

    private fun handleNavigateBack() {
        if (!hasUnsavedOrInvalidDrafts()) {
            finish()
            return
        }
        if (discardDialog?.isShowing == true) {
            return
        }
        discardDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_discard_changes_title)
            .setMessage(
                if (btnConfirmPrivacy.isVisible) R.string.discard_with_privacy_pending
                else R.string.settings_discard_changes_message
            )
            .setNegativeButton(R.string.action_continue_editing, null)
            .setPositiveButton(R.string.action_discard_changes) { _, _ ->
                finish()
            }
            .setOnDismissListener {
                discardDialog = null
            }
            .show()
    }

    private fun showPackagePicker() {
        val intent = Intent(this, AppPickerActivity::class.java)
            .putStringArrayListExtra(
                AppPickerActivity.EXTRA_SELECTED_PACKAGES,
                ArrayList(foregroundPackages)
            )
        packagePickerLauncher.launch(intent)
    }

    private fun showPrivacySaveState(snapshot: SettingsSnapshot) {
        updateForegroundFilterUi(snapshot)
        btnConfirmPrivacy.isVisible = snapshot.privacyPending
        if (snapshot.privacyPending) {
            AppToast.show(this, R.string.privacy_save_pending, android.widget.Toast.LENGTH_LONG)
        }
    }

    private fun applyForegroundPackages(packages: Collection<String>) {
        val normalized = packages.map { it.trim() }
            .filter { it.isNotBlank() }
            .sorted()
            .toCollection(LinkedHashSet())
        val snapshot = AppSettings.saveForegroundFilter(
            this,
            currentForegroundFilterMode,
            normalized
        )
        foregroundPackages.clear()
        foregroundPackages.addAll(normalized)
        showPrivacySaveState(snapshot)
        updateForegroundPackagesText()
    }

    private fun updateForegroundFilterUi(snapshot: SettingsSnapshot) {
        foregroundPackageControls.isVisible = currentForegroundFilterMode != AppSettings.FOREGROUND_FILTER_NONE
        val hint = when {
            snapshot.privacyPending -> R.string.privacy_save_pending
            snapshot.privateMode -> R.string.settings_foreground_filter_private_hint
            currentForegroundFilterMode == AppSettings.FOREGROUND_FILTER_BLACKLIST ->
                if (foregroundPackages.isEmpty()) R.string.settings_foreground_filter_blacklist_empty_hint
                else R.string.settings_foreground_filter_blacklist_hint
            currentForegroundFilterMode == AppSettings.FOREGROUND_FILTER_WHITELIST ->
                if (foregroundPackages.isEmpty()) R.string.settings_foreground_filter_whitelist_empty_hint
                else R.string.settings_foreground_filter_whitelist_hint
            else -> R.string.settings_foreground_filter_none_hint
        }
        tvForegroundFilterHint.setText(hint)
    }

    private fun setForegroundFilterMode(mode: String, animated: Boolean) {
        if (currentForegroundFilterMode == mode) {
            return
        }
        currentForegroundFilterMode = mode
        updateForegroundFilterSegment(animated)
        showPrivacySaveState(AppSettings.saveForegroundFilter(this, currentForegroundFilterMode, foregroundPackages))
    }

    private fun updateForegroundFilterSegment(animated: Boolean) {
        val selectedIndex = when (currentForegroundFilterMode) {
            AppSettings.FOREGROUND_FILTER_BLACKLIST -> 1
            AppSettings.FOREGROUND_FILTER_WHITELIST -> 2
            else -> 0
        }
        val activeTextColor = MaterialColors.getColor(
            foregroundFilterSegmentControl,
            com.google.android.material.R.attr.colorOnPrimary
        )
        val inactiveTextColor = MaterialColors.getColor(
            foregroundFilterSegmentControl,
            com.google.android.material.R.attr.colorOnPrimaryContainer
        )
        cancelActiveAnimators()
        val segments = listOf(
            btnForegroundFilterNone,
            btnForegroundFilterBlacklist,
            btnForegroundFilterWhitelist
        )
        segments.forEachIndexed { index, textView ->
            val isSelectedSegment = index == selectedIndex
            textView.isSelected = isSelectedSegment
            val targetColor = if (isSelectedSegment) activeTextColor else inactiveTextColor
            if (animated) {
                animateTextColor(textView, textView.currentTextColor, targetColor)
            } else {
                textView.setTextColor(targetColor)
            }
        }

        foregroundFilterSegmentControl.post {
            val selected = segments[selectedIndex]
            if (selected.width == 0) return@post
            foregroundFilterSegmentIndicator.layoutParams =
                foregroundFilterSegmentIndicator.layoutParams.apply {
                    width = selected.width
                }
            val targetTranslation = if (foregroundFilterSegmentControl.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                (selected.right - btnForegroundFilterNone.right).toFloat()
            } else {
                selected.left.toFloat()
            }
            foregroundFilterSegmentIndicator.animate().cancel()
            if (animated) {
                foregroundFilterSegmentIndicator.animate()
                    .translationX(targetTranslation)
                    .setDuration(FOREGROUND_FILTER_ANIMATION_DURATION_MS)
                    .start()
            } else {
                foregroundFilterSegmentIndicator.translationX = targetTranslation
            }
        }
    }

    private fun animateTextColor(textView: TextView, fromColor: Int, toColor: Int) {
        if (fromColor == toColor) {
            return
        }
        val animator = ValueAnimator.ofObject(ArgbEvaluator(), fromColor, toColor).apply {
            duration = FOREGROUND_FILTER_ANIMATION_DURATION_MS
            addUpdateListener { valueAnimator ->
                textView.setTextColor(valueAnimator.animatedValue as Int)
            }
        }
        activeAnimators.add(animator)
        animator.start()
    }

    private fun cancelActiveAnimators() {
        activeAnimators.forEach { it.cancel() }
        activeAnimators.clear()
        foregroundFilterSegmentIndicator.animate().cancel()
    }

    private fun updateForegroundPackagesText() {
        val generation = ++labelLoadGeneration
        if (foregroundPackages.isEmpty()) {
            tvForegroundPackages.setText(R.string.settings_foreground_filter_empty)
            return
        }

        val snapshotPackages = foregroundPackages.toList()
        tvForegroundPackages.text = snapshotPackages.joinToString("\n\n")

        val executor = labelExecutor ?: return
        val appContext = applicationContext
        runCatching {
            executor.execute {
                val formatted = snapshotPackages.joinToString("\n\n") { packageName ->
                    val label = resolvePackageLabel(appContext, packageName)
                    if (label.isNullOrBlank()) packageName else "$label\n$packageName"
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != labelLoadGeneration) {
                        return@runOnUiThread
                    }
                    tvForegroundPackages.text = formatted
                }
            }
        }
    }

    private fun resolvePackageLabel(context: Context, packageName: String): String? {
        return runCatching {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(
                    packageName,
                    PackageManager.ApplicationInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            appInfo.loadLabel(pm)?.toString()
        }.getOrNull()
    }

    private fun handlePermissionRequest() {
        when (ShizukuShell.status()) {
            ShizukuStatus.AUTHORIZED -> {
                AppToast.show(this, R.string.toast_permission_already_granted)
            }

            ShizukuStatus.NEEDS_PERMISSION -> requestShizukuPermission()
            ShizukuStatus.UNAVAILABLE -> {
                AppToast.show(this, R.string.toast_shizuku_not_running)
                updatePermissionStatus()
            }
        }
    }

    private fun requestShizukuPermission() {
        runCatching {
            Shizuku.requestPermission(0)
        }.onFailure {
            tvPermissionStatus.setText(R.string.status_shizuku_temporarily_unavailable)
            AppToast.show(this, R.string.toast_request_permission_failed)
        }
    }

    private fun updatePermissionStatus() {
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
        tvPermissionStatus.setText(statusText)
        ivPermissionIcon.setImageResource(iconRes)
    }

    companion object {
        private const val FOREGROUND_FILTER_ANIMATION_DURATION_MS = 180L
        private const val STATE_DRAFT_SERVER_URL = "state_draft_server_url"
        private const val STATE_DRAFT_UPLOAD_TOKEN = "state_draft_upload_token"
        private const val STATE_DRAFT_UPLOAD_INTERVAL = "state_draft_upload_interval"
        private const val STATE_DRAFT_DISPLAY_DELAY = "state_draft_display_delay"
        private const val STATE_FOREGROUND_FILTER_MODE = "state_foreground_filter_mode"
        private const val STATE_FOREGROUND_PACKAGES = "state_foreground_packages"

        private val validFilterModes = setOf(
            AppSettings.FOREGROUND_FILTER_NONE,
            AppSettings.FOREGROUND_FILTER_BLACKLIST,
            AppSettings.FOREGROUND_FILTER_WHITELIST
        )
    }
}
