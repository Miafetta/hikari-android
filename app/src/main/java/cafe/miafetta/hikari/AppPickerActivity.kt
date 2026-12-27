package cafe.miafetta.hikari

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.forEach
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class AppPickerActivity : AppCompatActivity() {

    private lateinit var inputAppSearch: TextInputEditText
    private lateinit var switchShowSystemApps: MaterialSwitch
    private lateinit var listApps: ListView
    private lateinit var tvEmptyApps: TextView
    private lateinit var adapter: AppPackageAdapter

    private val selectedPackages = linkedSetOf<String>()
    private var allApps = emptyList<AppPackageItem>()
    private var appsLoaded = false
    private var loadFailed = false
    private var loadingDialog: AlertDialog? = null
    private var loadExecutor: ExecutorService? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBarStyle()
        setContentView(R.layout.activity_app_picker)
        applyContentInsets()
        loadExecutor = executorFactory()

        inputAppSearch = findViewById(R.id.inputAppSearch)
        switchShowSystemApps = findViewById(R.id.switchShowSystemApps)
        listApps = findViewById(R.id.listApps)
        tvEmptyApps = findViewById(R.id.tvEmptyApps)
        val btnBack = findViewById<Button>(R.id.btnBack)

        val initialSelection = savedInstanceState
            ?.getStringArrayList(STATE_SELECTED_PACKAGES)
            ?: intent.getStringArrayListExtra(EXTRA_SELECTED_PACKAGES)
            ?: emptyList()
        selectedPackages.clear()
        selectedPackages.addAll(
            initialSelection.map { it.trim() }.filter { it.isNotBlank() }
        )

        savedInstanceState?.getString(STATE_SEARCH_QUERY)?.let { query ->
            inputAppSearch.setText(query)
        }
        if (savedInstanceState?.containsKey(STATE_SHOW_SYSTEM_APPS) == true) {
            switchShowSystemApps.isChecked = savedInstanceState.getBoolean(STATE_SHOW_SYSTEM_APPS)
        }

        adapter = AppPackageAdapter()
        listApps.adapter = adapter
        listApps.setOnItemClickListener { _, _, position, _ ->
            val item = adapter.getItem(position)
            if (item.packageName in selectedPackages) {
                selectedPackages.remove(item.packageName)
            } else {
                selectedPackages.add(item.packageName)
            }
            adapter.notifyDataSetChanged()
        }

        btnBack.setOnClickListener { finishWithResult() }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    finishWithResult()
                }
            }
        )
        switchShowSystemApps.setOnCheckedChangeListener { _, _ -> updateFilteredApps() }
        inputAppSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) =
                Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
                Unit

            override fun afterTextChanged(s: Editable?) {
                updateFilteredApps()
            }
        })

        loadApplicationsAsync()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_SELECTED_PACKAGES, ArrayList(selectedPackages.sorted()))
        outState.putString(STATE_SEARCH_QUERY, inputAppSearch.text?.toString().orEmpty())
        outState.putBoolean(STATE_SHOW_SYSTEM_APPS, switchShowSystemApps.isChecked)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        savedInstanceState.getStringArrayList(STATE_SELECTED_PACKAGES)?.let { restored ->
            selectedPackages.clear()
            selectedPackages.addAll(restored.map { it.trim() }.filter { it.isNotBlank() })
        }
        if (appsLoaded) {
            updateFilteredApps()
        }
    }

    override fun onDestroy() {
        dismissLoadingDialog()
        loadExecutor?.shutdownNow()
        loadExecutor = null
        super.onDestroy()
    }

    private fun applyContentInsets() {
        val root = findViewById<View>(R.id.appPickerRoot)
        val list = findViewById<ListView>(R.id.listApps)
        val listPadding = list.paddingBottom
        val emptyScroll = findViewById<ScrollView>(R.id.appPickerEmptyScroll)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // Let rows scroll behind the gesture handle, but never behind the IME or navigation buttons.
            val buttons = insets.getInsets(WindowInsetsCompat.Type.tappableElement()).bottom
            val bottom = maxOf(systemBars.bottom, ime.bottom)
            val gesture = if (ime.bottom == 0 && buttons == 0) {
                insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            } else 0
            root.setPadding(systemBars.left, systemBars.top, systemBars.right, bottom - gesture)
            list.updatePadding(bottom = listPadding + gesture)
            emptyScroll.updatePadding(bottom = gesture)
            insets
        }
        ViewCompat.requestApplyInsets(root)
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

    private fun loadApplications(initialSelected: Set<String>): List<AppPackageItem> {
        val installedItems = getInstalledApplications()
            .mapNotNull { appInfo ->
                val packageName = appInfo.packageName?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val label = runCatching {
                    appInfo.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() }
                }.getOrNull() ?: packageName
                val icon = runCatching {
                    appInfo.loadIcon(packageManager)
                }.getOrNull()
                AppPackageItem(
                    label = label,
                    packageName = packageName,
                    icon = icon,
                    isSystem = appInfo.isSystemComponent()
                )
            }
            .distinctBy { it.packageName }

        val installedPackageNames = installedItems.mapTo(HashSet()) { it.packageName }
        val uninstalledItems = initialSelected
            .filter { it !in installedPackageNames }
            .map { packageName ->
                AppPackageItem(
                    label = getString(R.string.settings_app_picker_uninstalled_label),
                    packageName = packageName,
                    icon = null,
                    isSystem = false
                )
            }

        return (installedItems + uninstalledItems)
            .sortedWith(
                compareBy<AppPackageItem> { if (it.packageName in initialSelected) 0 else 1 }
                    .thenBy(String.CASE_INSENSITIVE_ORDER, AppPackageItem::label)
                    .thenBy(String.CASE_INSENSITIVE_ORDER, AppPackageItem::packageName)
            )
    }

    private fun loadApplicationsAsync() {
        val initialSelected = selectedPackages.toSet()
        appsLoaded = false
        loadFailed = false
        showLoadingDialog()

        val executor = loadExecutor
        if (executor == null || executor.isShutdown) {
            dismissLoadingDialog()
            showLoadFailedState()
            return
        }

        runCatching {
            executor.execute {
                val result = runCatching { loadApplications(initialSelected) }
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        return@runOnUiThread
                    }
                    dismissLoadingDialog()
                    result
                        .onSuccess { loadedApps ->
                            appsLoaded = true
                            loadFailed = false
                            allApps = loadedApps
                            updateFilteredApps()
                        }
                        .onFailure {
                            showLoadFailedState()
                        }
                }
            }
        }.onFailure {
            dismissLoadingDialog()
            showLoadFailedState()
        }
    }

    private fun showLoadFailedState() {
        appsLoaded = false
        loadFailed = true
        allApps = emptyList()
        adapter.submitList(emptyList())
        listApps.visibility = View.GONE
        tvEmptyApps.setText(R.string.settings_app_picker_load_failed)
        tvEmptyApps.visibility = View.VISIBLE
    }

    private fun showLoadingDialog() {
        if (loadingDialog?.isShowing == true) {
            return
        }
        val content = layoutInflater.inflate(R.layout.dialog_loading_system_apps, null)
        loadingDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_loading_system_apps)
            .setView(content)
            .setCancelable(false)
            .create()
            .also { dialog ->
                dialog.setCanceledOnTouchOutside(false)
                dialog.show()
            }
    }

    private fun dismissLoadingDialog() {
        loadingDialog?.dismiss()
        loadingDialog = null
    }

    private fun getInstalledApplications(): List<ApplicationInfo> {
        installedAppsProvider?.let { provider ->
            return provider(packageManager)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getInstalledApplications(
                PackageManager.ApplicationInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstalledApplications(0)
        }
    }

    private fun updateFilteredApps() {
        if (loadFailed) {
            listApps.visibility = View.GONE
            tvEmptyApps.setText(R.string.settings_app_picker_load_failed)
            tvEmptyApps.visibility = View.VISIBLE
            return
        }
        if (!appsLoaded) {
            return
        }

        val query = inputAppSearch.text?.toString()
            ?.trim()
            ?.lowercase(Locale.getDefault())
            .orEmpty()
        val showSystemApps = switchShowSystemApps.isChecked
        val filteredApps = allApps.filter { item ->
            (showSystemApps || !item.isSystem) &&
                (query.isBlank() ||
                    item.label.lowercase(Locale.getDefault()).contains(query) ||
                    item.packageName.lowercase(Locale.getDefault()).contains(query))
        }
        adapter.submitList(filteredApps)
        if (filteredApps.isEmpty()) {
            listApps.visibility = View.GONE
            tvEmptyApps.setText(R.string.settings_app_picker_empty)
            tvEmptyApps.visibility = View.VISIBLE
        } else {
            tvEmptyApps.visibility = View.GONE
            listApps.visibility = View.VISIBLE
        }
    }

    private fun finishWithResult() {
        val result = Intent().putStringArrayListExtra(
            EXTRA_SELECTED_PACKAGES,
            ArrayList(selectedPackages.sorted())
        )
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    private fun ApplicationInfo.isSystemComponent(): Boolean {
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        return flags and systemFlags != 0
    }

    private data class AppPackageItem(
        val label: String,
        val packageName: String,
        val icon: Drawable?,
        val isSystem: Boolean
    )

    private class AppItemViewHolder(
        val icon: ImageView,
        val label: TextView,
        val packageName: TextView,
        val switchSelected: MaterialSwitch
    )

    private inner class AppPackageAdapter : BaseAdapter() {
        private val items = mutableListOf<AppPackageItem>()

        fun submitList(newItems: List<AppPackageItem>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = getItem(position).packageName.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view: View
            val holder: AppItemViewHolder
            if (convertView == null) {
                view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_app_package_picker, parent, false)
                holder = AppItemViewHolder(
                    icon = view.findViewById(R.id.ivAppIcon),
                    label = view.findViewById(R.id.tvAppLabel),
                    packageName = view.findViewById(R.id.tvAppPackage),
                    switchSelected = view.findViewById(R.id.switchAppPackage)
                )
                view.tag = holder
            } else {
                view = convertView
                holder = view.tag as AppItemViewHolder
            }

            val item = getItem(position)
            if (item.icon != null) {
                holder.icon.setImageDrawable(item.icon)
            } else {
                holder.icon.setImageResource(android.R.drawable.sym_def_app_icon)
            }
            holder.label.text = item.label
            holder.packageName.text = item.packageName
            holder.switchSelected.isChecked = item.packageName in selectedPackages
            return view
        }
    }

    companion object {
        const val EXTRA_SELECTED_PACKAGES = "selected_packages"
        private const val STATE_SELECTED_PACKAGES = "state_selected_packages"
        private const val STATE_SEARCH_QUERY = "state_search_query"
        private const val STATE_SHOW_SYSTEM_APPS = "state_show_system_apps"

        @Volatile
        internal var executorFactory: () -> ExecutorService = {
            Executors.newSingleThreadExecutor()
        }

        @Volatile
        internal var installedAppsProvider: ((PackageManager) -> List<ApplicationInfo>)? = null

        internal fun resetForTesting() {
            executorFactory = { Executors.newSingleThreadExecutor() }
            installedAppsProvider = null
        }
    }
}

internal class AppPickerLayout(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val header by lazy { findViewById<ScrollView>(R.id.appPickerHeader) }
    private val content by lazy { header.getChildAt(0) as LinearLayout }
    private val title by lazy { findViewById<TextView>(R.id.appPickerTitle) }
    private val input by lazy { findViewById<TextInputEditText>(R.id.inputAppSearch) }
    private val message by lazy { findViewById<TextView>(R.id.tvEmptyApps) }
    private val emptyScroll by lazy { findViewById<ScrollView>(R.id.appPickerEmptyScroll) }
    private val results by lazy { findViewById<ViewGroup>(R.id.appPickerResults) }
    private val bar by lazy { findViewById<View>(R.id.appPickerTopBar) }
    private val search by lazy { findViewById<View>(R.id.appPickerSearch).layoutParams as LayoutParams }
    private val toggle by lazy { findViewById<View>(R.id.switchShowSystemApps) }
    private val filter by lazy { toggle.layoutParams as LayoutParams }
    private val inputPadding by lazy { input.paddingBottom }
    private var compact = false
    private var barHeight = 0
    private var topGap = 0
    private var filterGap = 0
    private var bottomGap = 0

    override fun onFinishInflate() {
        super.onFinishInflate()
        barHeight = bar.layoutParams.height
        topGap = search.topMargin
        filterGap = filter.topMargin
        bottomGap = filter.bottomMargin
        // The platform's resize animation targets the previous focus bounds.
        header.isSmoothScrollingEnabled = false
        // Material uses the clear icon container's measured height even when it is gone.
        (input.parent as? FrameLayout)?.measureAllChildren = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)

        // Reserve the same space for a list and an empty search, including fallback fonts.
        if (message.measuredHeight == 0) message.measure(widthMeasureSpec, MeasureSpec.UNSPECIFIED)
        val gesture = emptyScroll.paddingBottom
        val viewport = (measuredHeight - paddingTop - paddingBottom - gesture).coerceAtLeast(0)
        val filterHeight = maxOf(toggle.minimumHeight, toggle.measuredHeight)
        val normalHeight = barHeight + topGap + input.measuredHeight + inputPadding - input.paddingBottom +
            filterGap + filterHeight + bottomGap
        val needsCompact = viewport - normalHeight < message.measuredHeight
        if (needsCompact != compact) {
            compact = needsCompact
            setCompactSpacing(compact)
            title.includeFontPadding = !compact
            input.updatePadding(bottom = if (compact) 0 else inputPadding)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        val firstLine = message.layout?.getLineBottom(0) ?: message.measuredHeight
        val room = viewport - firstLine
        val controls = input.measuredHeight + filterHeight
        // Extend the existing scroll area only as far as the available height requires.
        val scrollFilter = compact && room < controls
        val scrollResults = compact && room < input.measuredHeight
        val headerHeight = if (compact && !scrollResults && room < bar.measuredHeight + controls) {
            input.measuredHeight
        } else {
            LayoutParams.WRAP_CONTENT
        }
        val resultsHeight = if (scrollResults) maxOf(viewport, firstLine) + gesture else 0
        if (header.layoutParams.height != headerHeight || results.layoutParams.height != resultsHeight ||
            (toggle.parent === content) != scrollFilter
        ) {
            place(toggle, scrollFilter)
            place(results, scrollResults)
            results.forEach { it.isNestedScrollingEnabled = scrollResults }
            header.layoutParams.height = headerHeight
            (results.layoutParams as LayoutParams).apply {
                this.height = resultsHeight
                weight = if (scrollResults) 0f else 1f
            }
            header.doOnNextLayout {
                if (input.hasFocus()) header.scrollTo(0, bar.bottom + search.topMargin)
            }
            content.forceLayout()
            header.forceLayout()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private fun place(view: View, scroll: Boolean) {
        val target = if (scroll) content else this
        if (view.parent === target) return
        val focused = view.findFocus()
        (view.parent as ViewGroup).removeView(view)
        if (view === toggle && !scroll) addView(view, 1) else target.addView(view)
        focused?.requestFocus()
    }

    private fun setCompactSpacing(compact: Boolean) {
        bar.layoutParams.height = if (compact) LayoutParams.WRAP_CONTENT else barHeight
        content.forceLayout()
        header.forceLayout()
        search.topMargin = if (compact) 0 else topGap
        filter.topMargin = if (compact) 0 else filterGap
        filter.bottomMargin = if (compact) 0 else bottomGap
    }
}
