package cafe.miafetta.hikari

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Insets
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AppPickerActivityTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppPickerActivity.executorFactory = { DirectExecutorService() }

        installApp(ALPHA_PACKAGE, ALPHA_LABEL, isSystem = false)
        installApp(BETA_PACKAGE, BETA_LABEL, isSystem = false)
        installApp(SYS_PACKAGE, SYS_LABEL, isSystem = true)
    }

    @After
    fun tearDown() {
        AppPickerActivity.resetForTesting()
    }

    @Test
    fun selectingAndTogglingApps_returnsSortedSelectedPackages() {
        val intent = pickerIntent(arrayListOf(BETA_PACKAGE))
        val controller = Robolectric.buildActivity(AppPickerActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val listApps = activity.findViewById<ListView>(R.id.listApps)
            val packagesBefore = visiblePackages(listApps)
            assertEquals(BETA_PACKAGE, packagesBefore.first())
            assertTrue(ALPHA_PACKAGE in packagesBefore)
            assertFalse(SYS_PACKAGE in packagesBefore)

            clickPackageRow(listApps, ALPHA_PACKAGE)
            activity.findViewById<Button>(R.id.btnBack).performClick()

            val shadowActivity = Shadows.shadowOf(activity)
            assertEquals(Activity.RESULT_OK, shadowActivity.resultCode)
            assertEquals(
                listOf(ALPHA_PACKAGE, BETA_PACKAGE),
                shadowActivity.resultIntent.getStringArrayListExtra(
                    AppPickerActivity.EXTRA_SELECTED_PACKAGES
                )
            )
        } finally {
            controller.pause().stop().destroy()
        }

        val deselectIntent = pickerIntent(arrayListOf(ALPHA_PACKAGE, BETA_PACKAGE))
        val deselectController =
            Robolectric.buildActivity(AppPickerActivity::class.java, deselectIntent).setup()
        try {
            val activity = deselectController.get()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val listApps = activity.findViewById<ListView>(R.id.listApps)
            clickPackageRow(listApps, ALPHA_PACKAGE)
            activity.findViewById<Button>(R.id.btnBack).performClick()

            val shadowActivity = Shadows.shadowOf(activity)
            assertEquals(Activity.RESULT_OK, shadowActivity.resultCode)
            assertEquals(
                listOf(BETA_PACKAGE),
                shadowActivity.resultIntent.getStringArrayListExtra(
                    AppPickerActivity.EXTRA_SELECTED_PACKAGES
                )
            )
        } finally {
            deselectController.pause().stop().destroy()
        }
    }

    @Test
    fun configurationChange_preservesToggledSelectionsAndSearchFilter() {
        val intent = pickerIntent(arrayListOf(BETA_PACKAGE))
        val outState = Bundle()

        val firstController =
            Robolectric.buildActivity(AppPickerActivity::class.java, intent).setup()
        try {
            val activity = firstController.get()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val listApps = activity.findViewById<ListView>(R.id.listApps)
            clickPackageRow(listApps, ALPHA_PACKAGE)
            activity.findViewById<TextInputEditText>(R.id.inputAppSearch).setText("Alpha")

            assertEquals(listOf(ALPHA_PACKAGE), visiblePackages(listApps))
            firstController.pause().saveInstanceState(outState).stop().destroy()
        } catch (t: Throwable) {
            firstController.pause().stop().destroy()
            throw t
        }

        val recreatedController = Robolectric.buildActivity(AppPickerActivity::class.java, intent)
            .create(outState)
            .start()
            .restoreInstanceState(outState)
            .resume()
            .visible()
        try {
            val activity = recreatedController.get()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                "Alpha",
                activity.findViewById<TextInputEditText>(R.id.inputAppSearch).text?.toString()
            )
            val listApps = activity.findViewById<ListView>(R.id.listApps)
            assertEquals(listOf(ALPHA_PACKAGE), visiblePackages(listApps))

            activity.findViewById<Button>(R.id.btnBack).performClick()
            val shadowActivity = Shadows.shadowOf(activity)
            assertEquals(Activity.RESULT_OK, shadowActivity.resultCode)
            assertEquals(
                listOf(ALPHA_PACKAGE, BETA_PACKAGE),
                shadowActivity.resultIntent.getStringArrayListExtra(
                    AppPickerActivity.EXTRA_SELECTED_PACKAGES
                )
            )
        } finally {
            recreatedController.pause().stop().destroy()
        }
    }

    @Test
    fun searchFilteringSystemToggleAndEmptyState_behaveCorrectly() {
        val controller = Robolectric.buildActivity(AppPickerActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val inputSearch = activity.findViewById<TextInputEditText>(R.id.inputAppSearch)
            val switchSystem = activity.findViewById<MaterialSwitch>(R.id.switchShowSystemApps)
            val listApps = activity.findViewById<ListView>(R.id.listApps)
            val tvEmptyApps = activity.findViewById<TextView>(R.id.tvEmptyApps)

            assertFalse(switchSystem.isChecked)
            assertFalse(SYS_PACKAGE in visiblePackages(listApps))
            assertEquals(View.VISIBLE, listApps.visibility)
            assertEquals(View.GONE, tvEmptyApps.visibility)

            inputSearch.setText("Beta")
            assertEquals(listOf(BETA_PACKAGE), visiblePackages(listApps))

            inputSearch.setText("example.alpha")
            assertEquals(listOf(ALPHA_PACKAGE), visiblePackages(listApps))

            inputSearch.setText("nonexistent.package.query")
            assertEquals(0, listApps.adapter.count)
            assertEquals(View.GONE, listApps.visibility)
            assertEquals(View.VISIBLE, tvEmptyApps.visibility)
            assertEquals(
                context.getString(R.string.settings_app_picker_empty),
                tvEmptyApps.text.toString()
            )

            inputSearch.setText("")
            switchSystem.isChecked = true
            assertTrue(SYS_PACKAGE in visiblePackages(listApps))
            assertEquals(View.VISIBLE, listApps.visibility)
            assertEquals(View.GONE, tvEmptyApps.visibility)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun gestureNavigation_allowsScrollingBehindHandleWithoutStackingImeInsets() {
        val controller = Robolectric.buildActivity(AppPickerActivity::class.java).setup()
        try {
            val activity = controller.get()
            val root = activity.findViewById<View>(R.id.appPickerRoot)
            val list = activity.findViewById<ListView>(R.id.listApps)
            val empty = activity.findViewById<View>(R.id.appPickerEmptyScroll)
            fun applyBars(nav: Int, buttons: Int = 0, ime: Int = 0) {
                root.dispatchApplyWindowInsets(
                    WindowInsets.Builder()
                        .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, nav))
                        .setInsets(WindowInsets.Type.tappableElement(), Insets.of(0, 0, 0, buttons))
                        .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, ime))
                        .build()
                )
            }

            applyBars(0)
            val base = list.paddingBottom
            repeat(2) { applyBars(48) }
            assertFalse(list.clipToPadding)
            assertEquals(0, root.paddingBottom)
            assertEquals(base + 48, list.paddingBottom)
            assertEquals(48, empty.paddingBottom)
            applyBars(48, ime = 560)
            assertEquals(560, root.paddingBottom)
            assertEquals(base, list.paddingBottom)
            assertEquals(0, empty.paddingBottom)
            applyBars(96, buttons = 96)
            assertEquals(96, root.paddingBottom)
            assertEquals(base, list.paddingBottom)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-port-xhdpi")
    fun emptySearch_fitsAboveImeWithAndWithoutWindowResize() {
        val controller = Robolectric.buildActivity(AppPickerActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val root = activity.findViewById<ViewGroup>(R.id.appPickerRoot)
            val input = activity.findViewById<TextInputEditText>(R.id.inputAppSearch)
            val list = activity.findViewById<ListView>(R.id.listApps)
            val empty = activity.findViewById<TextView>(R.id.tvEmptyApps)
            val originalPadding = list.paddingBottom

            val filter = activity.findViewById<MaterialSwitch>(R.id.switchShowSystemApps)

            fun layout(height: Int, ime: Int) {
                val insets = WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, ime))
                    .build()
                root.dispatchApplyWindowInsets(insets)
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                )
                root.layout(0, 0, 640, height)
            }

            fun bounds(view: View) = Rect().also {
                view.getDrawingRect(it)
                root.offsetDescendantRectToMyCoords(view, it)
            }

            input.requestFocus()
            layout(1136, 0)
            val results = bounds(list)
            val search = bounds(input)
            val switch = bounds(filter)
            input.setText("no.match")
            layout(1136, 0)
            val compact = results.top + requireNotNull(empty.layout).height
            for (end in listOf(compact, results.top)) {
                // An edge-to-edge window receives the IME inset. A resized one has already lost that height.
                for (ime in listOf(1136 - end, 0)) {
                    layout(end + ime, ime)
                    val top = bounds(empty).top + empty.totalPaddingTop
                    assertTrue(empty.isShown && top >= bounds(filter).bottom)
                    assertTrue(top + requireNotNull(empty.layout).height <= end)
                    assertTrue(input.hasFocus())
                    assertEquals(switch.height(), bounds(filter).height())
                    if (end == compact) assertTrue(top >= results.top)
                }
            }
            // Only the search field and one line fit. The switch must scroll out of their way.
            val tight = search.height() + requireNotNull(empty.layout).height
            for (ime in listOf(1136 - tight, 0)) {
                layout(tight + ime, ime)
                val field = bounds(input)
                val text = bounds(empty)
                assertTrue(field.top >= 0 && field.bottom <= text.top)
                assertTrue(text.top + requireNotNull(empty.layout).height <= tight)
                assertTrue(input.hasFocus())
                assertEquals(switch.height(), bounds(filter).height())
            }
            assertTrue(filter.requestFocus())
            layout(1136, 0)
            assertTrue(filter.hasFocus())
            assertTrue(input.requestFocus())

            // Grow and shrink through each scrolling boundary without recreating the picker.
            val header = activity.findViewById<ViewGroup>(R.id.appPickerHeader)
            val tiny = maxOf(search.height(), requireNotNull(empty.layout).height)
            val withFilter = tight + switch.height()
            val visible = Rect()
            for (resized in listOf(true, false)) {
                for (end in listOf(tiny, tight, withFilter, 1136, withFilter, tight, tiny)) {
                    val ime = if (resized) 0 else 1136 - end
                    layout(end + ime, ime)
                    assertTrue(input.hasFocus())
                    if (end == tiny) {
                        header.scrollTo(0, header.getChildAt(0).height)
                    } else {
                        assertTrue(input.getLocalVisibleRect(visible))
                        assertEquals(input.height, visible.height())
                        assertTrue(bounds(input).bottom <= bounds(empty).top)
                        if (end >= withFilter) assertTrue(bounds(filter).bottom <= bounds(empty).top)
                    }
                    assertTrue(empty.getLocalVisibleRect(visible))
                    assertEquals(empty.height, visible.height())
                    assertTrue(bounds(empty).top >= 0 && bounds(empty).bottom <= end)
                }
            }

            input.setText("Alpha")
            layout(1136, 1136 - compact)
            assertEquals(compact, bounds(list).bottom)
            assertEquals(originalPadding, list.paddingBottom)
            assertEquals(listOf(ALPHA_PACKAGE), visiblePackages(list))
            layout(1136, 0)
            assertEquals(search, bounds(input))
            assertEquals(switch, bounds(filter))
            assertEquals(results, bounds(list))

            // With only one control visible at a time, a drag past the start of the list
            // must be able to bring the search field and title back into view.
            layout(tiny, 0)
            header.scrollTo(0, header.getChildAt(0).height)
            assertTrue(header.scrollY > 0)
            assertTrue(list.startNestedScroll(View.SCROLL_AXIS_VERTICAL))
            assertTrue(list.dispatchNestedScroll(0, 0, 0, -header.scrollY, null))
            list.stopNestedScroll()
            assertEquals(0, header.scrollY)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h412dp-port-xhdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun clearAfterHidingIme_repeatingSearchKeepsEmptyMessageVisible() {
        val controller = Robolectric.buildActivity(AppPickerActivity::class.java).setup()
        try {
            val activity = controller.get()
            val loop = Shadows.shadowOf(Looper.getMainLooper())
            loop.idle()
            val root = activity.findViewById<ViewGroup>(R.id.appPickerRoot)
            val input = activity.findViewById<TextInputEditText>(R.id.inputAppSearch)
            val clear = activity.findViewById<View>(com.google.android.material.R.id.text_input_end_icon)
            val empty = activity.findViewById<TextView>(R.id.tvEmptyApps)

            // Leave the same 203 px above the IME for every search, even after the icon disappears.
            fun layout(ime: Boolean) {
                loop.idleFor(1, TimeUnit.SECONDS) // Finish Material icon animations on the virtual clock.
                val insets = WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, 48, 0, 0))
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, 96))
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, if (ime) 573 else 0))
                    .build()
                root.dispatchApplyWindowInsets(insets)
                // TextInputLayout may request another measure from its global layout callback.
                repeat(2) {
                    root.measure(
                        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(824, View.MeasureSpec.EXACTLY)
                    )
                    root.layout(0, 0, 640, 824)
                    root.viewTreeObserver.dispatchOnGlobalLayout()
                }
                if (ime) assertEquals(203, root.height - root.paddingTop - root.paddingBottom)
                assertTrue(input.hasFocus())
            }

            fun assertFullyVisible(view: View) {
                val visible = Rect()
                assertTrue(view.isShown && view.getLocalVisibleRect(visible))
                assertEquals(Rect(0, 0, view.width, view.height), visible)
            }

            fun search() {
                input.setText("zz")
                layout(true)
                assertFullyVisible(input)
                assertFullyVisible(clear)
                assertFullyVisible(empty)
            }

            fun clearSearch(ime: Boolean) {
                assertFullyVisible(clear)
                assertTrue(clear.performClick())
                layout(ime)
                assertFalse(clear.isShown)
                assertEquals("", input.text.toString())
            }

            assertTrue(input.requestFocus())
            layout(false)
            layout(true)
            search()
            layout(false)
            clearSearch(false)
            layout(true)
            search()
            layout(false)
            layout(true)
            assertFullyVisible(empty)
            clearSearch(true)
            search()
            clearSearch(true)
            layout(false)
            layout(true)
            search()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun previouslySelectedUninstalledPackage_appearsLabeledAndCanBeRemoved() {
        val intent = pickerIntent(arrayListOf(UNINSTALLED_PACKAGE, ALPHA_PACKAGE))
        val controller = Robolectric.buildActivity(AppPickerActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val listApps = activity.findViewById<ListView>(R.id.listApps)
            val packages = visiblePackages(listApps)
            assertTrue(UNINSTALLED_PACKAGE in packages)

            val uninstalledIndex = packages.indexOf(UNINSTALLED_PACKAGE)
            val rowView = listApps.adapter.getView(uninstalledIndex, null, listApps)
            val expectedLabel = context.getString(R.string.settings_app_picker_uninstalled_label)
            val packageView = rowView.findViewById<TextView>(R.id.tvAppPackage)
            assertEquals(UNINSTALLED_PACKAGE, packageView.text.toString())
            assertEquals(null, packageView.ellipsize)
            assertEquals(expectedLabel, rowView.findViewById<TextView>(R.id.tvAppLabel).text.toString())
            assertTrue(rowView.findViewById<MaterialSwitch>(R.id.switchAppPackage).isChecked)

            clickPackageRow(listApps, UNINSTALLED_PACKAGE)
            activity.findViewById<Button>(R.id.btnBack).performClick()

            val shadowActivity = Shadows.shadowOf(activity)
            assertEquals(Activity.RESULT_OK, shadowActivity.resultCode)
            assertEquals(
                listOf(ALPHA_PACKAGE),
                shadowActivity.resultIntent.getStringArrayListExtra(
                    AppPickerActivity.EXTRA_SELECTED_PACKAGES
                )
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun loadFailure_dismissesLoadingDialogAndShowsErrorState() {
        AppPickerActivity.installedAppsProvider = {
            throw RuntimeException("Simulated PackageManager failure")
        }

        val controller = Robolectric.buildActivity(AppPickerActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
            assertEquals(View.GONE, activity.findViewById<ListView>(R.id.listApps).visibility)
            val tvEmptyApps = activity.findViewById<TextView>(R.id.tvEmptyApps)
            assertEquals(View.VISIBLE, tvEmptyApps.visibility)
            assertEquals(
                context.getString(R.string.settings_app_picker_load_failed),
                tvEmptyApps.text.toString()
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun pickerIntent(selected: ArrayList<String>): Intent {
        return Intent(context, AppPickerActivity::class.java)
            .putStringArrayListExtra(AppPickerActivity.EXTRA_SELECTED_PACKAGES, selected)
    }

    private fun installApp(packageName: String, label: String, isSystem: Boolean) {
        val appInfo = ApplicationInfo().apply {
            this.packageName = packageName
            nonLocalizedLabel = label
            flags = if (isSystem) ApplicationInfo.FLAG_SYSTEM else 0
        }
        val packageInfo = PackageInfo().apply {
            this.packageName = packageName
            applicationInfo = appInfo
        }
        Shadows.shadowOf(context.packageManager).installPackage(packageInfo)
    }

    private fun visiblePackages(listView: ListView): List<String> {
        val adapter = listView.adapter
        return (0 until adapter.count).map { index ->
            val row = adapter.getView(index, null, listView)
            row.findViewById<TextView>(R.id.tvAppPackage).text.toString()
        }
    }

    private fun clickPackageRow(listView: ListView, packageName: String) {
        val index = visiblePackages(listView).indexOf(packageName)
        assertTrue("Package '$packageName' not found in visible list", index >= 0)
        val row = listView.adapter.getView(index, null, listView)
        listView.performItemClick(row, index, listView.adapter.getItemId(index))
    }

    private class DirectExecutorService : AbstractExecutorService() {
        @Volatile
        private var shutdown = false

        override fun execute(command: Runnable) {
            if (!shutdown) {
                command.run()
            }
        }

        override fun shutdown() {
            shutdown = true
        }

        override fun shutdownNow(): MutableList<Runnable> {
            shutdown = true
            return mutableListOf()
        }

        override fun isShutdown(): Boolean = shutdown
        override fun isTerminated(): Boolean = shutdown
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    }

    companion object {
        private const val ALPHA_PACKAGE = "com.example.alpha"
        private const val ALPHA_LABEL = "Alpha App"
        private const val BETA_PACKAGE = "com.example.beta"
        private const val BETA_LABEL = "Beta Utility"
        private const val SYS_PACKAGE = "com.example.sys"
        private const val SYS_LABEL = "System Helper"
        private const val UNINSTALLED_PACKAGE = "com.example.uninstalled"
    }
}
