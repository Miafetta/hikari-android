package cafe.miafetta.hikari

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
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
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SettingsPersistenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettings.resetForTesting(context)
    }

    @Test
    fun interruptedPrivacySave_requiresExplicitConfirmationEvenWithInvalidUrlDraft() {
        AppSettings.saveConnection(context, SERVER_A, TOKEN_A)
        // Simulate process death after approval was revoked but before preferences reached disk.
        assertTrue(File(context.noBackupFilesDir, "privacy/saved").delete())
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val retry = activity.findViewById<Button>(R.id.btnConfirmPrivacy)
            assertEquals(View.VISIBLE, retry.visibility)
            assertEquals(activity.getString(R.string.privacy_save_pending), ShadowToast.getTextOfLatestToast())
            activity.findViewById<TextInputEditText>(R.id.inputServerUrl).setText("https://")
            activity.findViewById<MaterialSwitch>(R.id.switchPrivateMode).isChecked = true
            activity.findViewById<TextView>(R.id.btnForegroundFilterBlacklist).performClick()
            assertTrue(AppSettings.snapshot(context).privacyPending)
            retry.performClick()
            assertEquals(View.GONE, retry.visibility)
            AppSettings.resetForTesting()
            val saved = AppSettings.snapshot(context)
            assertFalse(saved.privacyPending)
            assertTrue(saved.privateMode)
            assertEquals(AppSettings.FOREGROUND_FILTER_BLACKLIST, saved.foregroundFilterMode)
            assertEquals(SERVER_A, saved.serverUrl)
            assertEquals(TOKEN_A, saved.uploadToken)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun privateModeToggle_persistsImmediatelyEvenWhenServerUrlIsInvalid() {
        AppSettings.saveConnection(context, SERVER_A, TOKEN_A)

        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val inputServerUrl = activity.findViewById<TextInputEditText>(R.id.inputServerUrl)
            val switchPrivateMode = activity.findViewById<MaterialSwitch>(R.id.switchPrivateMode)

            inputServerUrl.setText("https://")
            switchPrivateMode.isChecked = true

            assertTrue(AppSettings.privateMode(context))
            assertEquals(SERVER_A, AppSettings.serverUrl(context))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun foregroundFilterMode_persistsImmediatelyEvenWhenIntervalAndDelayAreInvalid() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val inputUploadInterval =
                activity.findViewById<TextInputEditText>(R.id.inputUploadInterval)
            val inputDisplayDelay =
                activity.findViewById<TextInputEditText>(R.id.inputDisplayDelay)
            val btnBlacklist =
                activity.findViewById<TextView>(R.id.btnForegroundFilterBlacklist)

            inputUploadInterval.setText("0")
            inputDisplayDelay.setText("")
            btnBlacklist.performClick()

            assertEquals(
                AppSettings.FOREGROUND_FILTER_BLACKLIST,
                AppSettings.foregroundFilterMode(context)
            )
            assertEquals(
                AppSettings.DEFAULT_UPLOAD_INTERVAL_MINUTES,
                AppSettings.uploadIntervalMinutes(context)
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun typingNewServerUrl_doesNotImmediatelyPairWithOldTokenBeforeExplicitSave() {
        AppSettings.saveConnection(context, SERVER_A, TOKEN_A)

        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val inputServerUrl = activity.findViewById<TextInputEditText>(R.id.inputServerUrl)

            inputServerUrl.setText(SERVER_B)

            assertEquals(SERVER_A, AppSettings.serverUrl(context))
            assertEquals(TOKEN_A, AppSettings.uploadToken(context))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun emptyWhitelist_showsExplicitWarningThatNothingIsHiddenYet() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val btnWhitelist =
                activity.findViewById<TextView>(R.id.btnForegroundFilterWhitelist)
            val tvForegroundFilterHint =
                activity.findViewById<TextView>(R.id.tvForegroundFilterHint)

            btnWhitelist.performClick()

            val hint = tvForegroundFilterHint.text.toString()
            assertTrue(
                "Expected empty-whitelist warning containing '为空' or '不生效', but was: '$hint'",
                hint.contains("为空") || hint.contains("不生效")
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun explicitConnectionSave_updatesAtomicallyAndRejectsInvalidUrls() {
        AppSettings.saveConnection(context, SERVER_A, TOKEN_A)
        val initialSnapshot = AppSettings.snapshot(context)

        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val layoutServerUrl = activity.findViewById<TextInputLayout>(R.id.layoutServerUrl)
            val inputServerUrl = activity.findViewById<TextInputEditText>(R.id.inputServerUrl)
            val inputUploadToken = activity.findViewById<TextInputEditText>(R.id.inputUploadToken)
            val btnSaveConnection = activity.findViewById<Button>(R.id.btnSaveConnection)

            val invalidUrls = listOf(
                "http://example.com:abc",
                "https://ex ample.com",
                "ftp://example.com",
                "https://"
            )
            for (invalidUrl in invalidUrls) {
                inputServerUrl.setText(invalidUrl)
                inputUploadToken.setText(TOKEN_B)
                btnSaveConnection.performClick()

                assertNotNull("Expected error for '$invalidUrl'", layoutServerUrl.error)
                assertEquals(initialSnapshot, AppSettings.snapshot(context))
            }

            inputServerUrl.setText(SERVER_B)
            inputUploadToken.setText(TOKEN_B)
            assertEquals(initialSnapshot, AppSettings.snapshot(context))
            assertTrue(btnSaveConnection.isEnabled)

            btnSaveConnection.performClick()

            assertNull(layoutServerUrl.error)
            val savedSnapshot = AppSettings.snapshot(context)
            assertEquals(SERVER_B, savedSnapshot.serverUrl)
            assertEquals(TOKEN_B, savedSnapshot.uploadToken)
            assertEquals(initialSnapshot.connectionVersion + 1L, savedSnapshot.connectionVersion)
            assertEquals(initialSnapshot.configVersion + 1L, savedSnapshot.configVersion)
            assertFalse(btnSaveConnection.isEnabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun blankServerUrl_canBeSavedExplicitlyToClearServerUrl() {
        AppSettings.saveConnection(context, SERVER_A, TOKEN_A)

        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val layoutServerUrl = activity.findViewById<TextInputLayout>(R.id.layoutServerUrl)
            val inputServerUrl = activity.findViewById<TextInputEditText>(R.id.inputServerUrl)
            val tvConnectionStatus = activity.findViewById<TextView>(R.id.tvConnectionStatus)
            val btnSaveConnection = activity.findViewById<Button>(R.id.btnSaveConnection)

            inputServerUrl.setText("")
            assertTrue(btnSaveConnection.isEnabled)
            btnSaveConnection.performClick()

            assertNull(layoutServerUrl.error)
            assertEquals("", AppSettings.serverUrl(context))
            assertEquals(
                context.getString(R.string.settings_connection_status_empty),
                tvConnectionStatus.text.toString()
            )
            assertFalse(btnSaveConnection.isEnabled)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun cleartextHttpUrl_showsWarningInConnectionStatus() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val layoutServerUrl = activity.findViewById<TextInputLayout>(R.id.layoutServerUrl)
            val inputServerUrl = activity.findViewById<TextInputEditText>(R.id.inputServerUrl)
            val tvConnectionStatus = activity.findViewById<TextView>(R.id.tvConnectionStatus)
            val btnSaveConnection = activity.findViewById<Button>(R.id.btnSaveConnection)

            inputServerUrl.setText(CLEARTEXT_SERVER)
            assertNull(layoutServerUrl.error)
            val draftStatus = tvConnectionStatus.text.toString()
            assertTrue("Expected HTTP cleartext warning, got: $draftStatus", draftStatus.contains("HTTP"))
            assertTrue("Expected cleartext warning text, got: $draftStatus", draftStatus.contains("明文"))

            btnSaveConnection.performClick()
            assertEquals(CLEARTEXT_SERVER, AppSettings.serverUrl(context))
            val savedStatus = tvConnectionStatus.text.toString()
            assertTrue("Expected saved HTTP warning, got: $savedStatus", savedStatus.contains("HTTP"))
            assertTrue("Expected saved cleartext warning, got: $savedStatus", savedStatus.contains("明文"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun intervalAndDelayValidation_savesValidBoundsIndependently_andPreservesPreviousOnError() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val layoutUploadInterval =
                activity.findViewById<TextInputLayout>(R.id.layoutUploadInterval)
            val layoutDisplayDelay =
                activity.findViewById<TextInputLayout>(R.id.layoutDisplayDelay)
            val inputUploadInterval =
                activity.findViewById<TextInputEditText>(R.id.inputUploadInterval)
            val inputDisplayDelay =
                activity.findViewById<TextInputEditText>(R.id.inputDisplayDelay)
            val switchPrivateMode = activity.findViewById<MaterialSwitch>(R.id.switchPrivateMode)
            val btnBlacklist =
                activity.findViewById<TextView>(R.id.btnForegroundFilterBlacklist)

            for (invalidInterval in listOf("", "0", "-1", "10081")) {
                inputUploadInterval.setText(invalidInterval)
                assertNotNull("Expected error for interval '$invalidInterval'", layoutUploadInterval.error)
                assertEquals(
                    AppSettings.DEFAULT_UPLOAD_INTERVAL_MINUTES,
                    AppSettings.uploadIntervalMinutes(context)
                )
            }

            inputUploadInterval.setText("1")
            assertNull(layoutUploadInterval.error)
            assertEquals(1L, AppSettings.uploadIntervalMinutes(context))

            inputUploadInterval.setText("10080")
            assertNull(layoutUploadInterval.error)
            assertEquals(10_080L, AppSettings.uploadIntervalMinutes(context))

            inputUploadInterval.setText("0")
            assertNotNull(layoutUploadInterval.error)
            assertEquals(10_080L, AppSettings.uploadIntervalMinutes(context))

            for (invalidDelay in listOf("", "-1", "10081")) {
                inputDisplayDelay.setText(invalidDelay)
                assertNotNull("Expected error for delay '$invalidDelay'", layoutDisplayDelay.error)
                assertEquals(0L, AppSettings.displayDelayMinutes(context))
            }

            inputDisplayDelay.setText("5")
            assertNull(layoutDisplayDelay.error)
            assertEquals(5L, AppSettings.displayDelayMinutes(context))

            inputDisplayDelay.setText("0")
            assertNull(layoutDisplayDelay.error)
            assertEquals(0L, AppSettings.displayDelayMinutes(context))

            inputDisplayDelay.setText("10080")
            assertNull(layoutDisplayDelay.error)
            assertEquals(10_080L, AppSettings.displayDelayMinutes(context))

            inputDisplayDelay.setText("-1")
            assertNotNull(layoutDisplayDelay.error)
            assertEquals(10_080L, AppSettings.displayDelayMinutes(context))

            switchPrivateMode.isChecked = true
            btnBlacklist.performClick()

            assertTrue(AppSettings.privateMode(context))
            assertEquals(
                AppSettings.FOREGROUND_FILTER_BLACKLIST,
                AppSettings.foregroundFilterMode(context)
            )
            assertEquals(10_080L, AppSettings.uploadIntervalMinutes(context))
            assertEquals(10_080L, AppSettings.displayDelayMinutes(context))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun appPickerAndClearPackages_saveImmediatelyWithInvalidDrafts_andUpdateHintsDynamically() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            val inputServerUrl = activity.findViewById<TextInputEditText>(R.id.inputServerUrl)
            val inputUploadInterval =
                activity.findViewById<TextInputEditText>(R.id.inputUploadInterval)
            val btnBlacklist =
                activity.findViewById<TextView>(R.id.btnForegroundFilterBlacklist)
            val btnWhitelist =
                activity.findViewById<TextView>(R.id.btnForegroundFilterWhitelist)
            val tvForegroundFilterHint =
                activity.findViewById<TextView>(R.id.tvForegroundFilterHint)
            val btnAddForegroundPackage =
                activity.findViewById<Button>(R.id.btnAddForegroundPackage)
            val btnClearForegroundPackages =
                activity.findViewById<Button>(R.id.btnClearForegroundPackages)

            inputServerUrl.setText("https://")
            inputUploadInterval.setText("0")

            btnBlacklist.performClick()
            val emptyBlacklistHint = tvForegroundFilterHint.text.toString()
            assertTrue(emptyBlacklistHint.contains("为空") && emptyBlacklistHint.contains("不生效"))

            btnAddForegroundPackage.performClick()
            val started = Shadows.shadowOf(activity).nextStartedActivityForResult
            assertNotNull(started)
            Shadows.shadowOf(activity).receiveResult(
                started.intent,
                Activity.RESULT_OK,
                Intent().putStringArrayListExtra(
                    AppPickerActivity.EXTRA_SELECTED_PACKAGES,
                    arrayListOf(PRIVATE_PACKAGE)
                )
            )

            assertEquals(setOf(PRIVATE_PACKAGE), AppSettings.foregroundFilterPackages(context))
            assertEquals(
                context.getString(R.string.settings_foreground_filter_blacklist_hint),
                tvForegroundFilterHint.text.toString()
            )

            btnWhitelist.performClick()
            assertEquals(
                AppSettings.FOREGROUND_FILTER_WHITELIST,
                AppSettings.foregroundFilterMode(context)
            )
            assertEquals(
                context.getString(R.string.settings_foreground_filter_whitelist_hint),
                tvForegroundFilterHint.text.toString()
            )

            btnClearForegroundPackages.performClick()
            assertTrue(AppSettings.foregroundFilterPackages(context).isEmpty())
            val emptyWhitelistHint = tvForegroundFilterHint.text.toString()
            assertTrue(emptyWhitelistHint.contains("为空") && emptyWhitelistHint.contains("不生效"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun configurationChange_preservesDraftsWithoutOverwritingSavedSettings() {
        AppSettings.saveConnection(context, SERVER_A, TOKEN_A)
        AppSettings.saveDisplayDelay(context, 2L)

        val outState = Bundle()
        val firstController = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val snapshotBeforeRotate: SettingsSnapshot
        try {
            val activity = firstController.get()
            activity.findViewById<TextInputEditText>(R.id.inputServerUrl).setText(SERVER_B)
            activity.findViewById<TextInputEditText>(R.id.inputUploadToken).setText(TOKEN_B)
            activity.findViewById<TextInputEditText>(R.id.inputUploadInterval).setText("0")
            activity.findViewById<TextInputEditText>(R.id.inputDisplayDelay).setText("-1")
            activity.findViewById<MaterialSwitch>(R.id.switchPrivateMode).isChecked = true
            activity.findViewById<TextView>(R.id.btnForegroundFilterBlacklist).performClick()

            snapshotBeforeRotate = AppSettings.snapshot(context)
            firstController.pause().saveInstanceState(outState).stop().destroy()
        } catch (t: Throwable) {
            firstController.pause().stop().destroy()
            throw t
        }

        val recreatedController = Robolectric.buildActivity(SettingsActivity::class.java)
            .create(outState)
            .start()
            .restoreInstanceState(outState)
            .resume()
            .visible()
        try {
            val activity = recreatedController.get()
            assertEquals(snapshotBeforeRotate, AppSettings.snapshot(context))
            assertEquals(SERVER_A, AppSettings.serverUrl(context))
            assertEquals(TOKEN_A, AppSettings.uploadToken(context))
            assertEquals(15L, AppSettings.uploadIntervalMinutes(context))
            assertEquals(2L, AppSettings.displayDelayMinutes(context))
            assertTrue(AppSettings.privateMode(context))
            assertEquals(
                AppSettings.FOREGROUND_FILTER_BLACKLIST,
                AppSettings.foregroundFilterMode(context)
            )

            assertEquals(
                SERVER_B,
                activity.findViewById<TextInputEditText>(R.id.inputServerUrl).text?.toString()
            )
            assertEquals(
                TOKEN_B,
                activity.findViewById<TextInputEditText>(R.id.inputUploadToken).text?.toString()
            )
            assertEquals(
                "0",
                activity.findViewById<TextInputEditText>(R.id.inputUploadInterval).text?.toString()
            )
            assertEquals(
                "-1",
                activity.findViewById<TextInputEditText>(R.id.inputDisplayDelay).text?.toString()
            )
            assertNotNull(activity.findViewById<TextInputLayout>(R.id.layoutUploadInterval).error)
            assertNotNull(activity.findViewById<TextInputLayout>(R.id.layoutDisplayDelay).error)
            assertTrue(activity.findViewById<MaterialSwitch>(R.id.switchPrivateMode).isChecked)
            assertTrue(activity.findViewById<Button>(R.id.btnSaveConnection).isEnabled)
        } finally {
            recreatedController.pause().stop().destroy()
        }
    }

    @Test
    fun leavingSettings_promptsWhenDraftsExist_andFinishesImmediatelyWhenClean() {
        AppSettings.saveConnection(context, SERVER_A, TOKEN_A)

        val cleanController = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = cleanController.get()
            activity.findViewById<Button>(R.id.btnBack).performClick()
            assertTrue(activity.isFinishing)
        } finally {
            cleanController.pause().stop().destroy()
        }

        val dirtyController = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = dirtyController.get()
            activity.findViewById<TextInputEditText>(R.id.inputServerUrl).setText(SERVER_B)

            activity.findViewById<Button>(R.id.btnBack).performClick()
            assertFalse(activity.isFinishing)

            val firstDialog = ShadowDialog.getLatestDialog() as? AlertDialog
            assertNotNull(firstDialog)
            assertTrue(firstDialog!!.isShowing)

            firstDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(activity.isFinishing)
            assertFalse(firstDialog.isShowing)

            activity.findViewById<Button>(R.id.btnBack).performClick()
            val confirmDialog = ShadowDialog.getLatestDialog() as? AlertDialog
            assertNotNull(confirmDialog)
            assertTrue(confirmDialog!!.isShowing)

            confirmDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
            assertEquals(SERVER_A, AppSettings.serverUrl(context))
        } finally {
            dirtyController.pause().stop().destroy()
        }
    }

    companion object {
        private const val PREFS_NAME = "hikari_settings"
        private const val SERVER_A = "https://server-a.example/hikari/upload"
        private const val SERVER_B = "https://server-b.example/hikari/upload"
        private const val CLEARTEXT_SERVER = "http://server-a.example/hikari/upload"
        private const val TOKEN_A = "token-a"
        private const val TOKEN_B = "token-b"
        private const val PRIVATE_PACKAGE = "com.example.privateapp"
    }
}
