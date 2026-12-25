package cafe.miafetta.hikari

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Looper
import android.view.View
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
            val expectedLabel = context.getString(
                R.string.settings_app_picker_uninstalled_label,
                UNINSTALLED_PACKAGE
            )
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
