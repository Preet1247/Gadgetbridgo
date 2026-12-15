package dev.wearbridge.app.ui.devices

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.wearbridge.app.devices.ActivitySyncStatus
import dev.wearbridge.app.devices.AuthKeys
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ScanCandidate
import dev.wearbridge.core.ui.WearBridgeTheme
import dev.wearbridge.device.xiaomi.XiaomiModels
import dev.wearbridge.device.zeppos.ZeppOsModels
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** A password field (set by the password keyboard type, whether or not the text is shown). */
private val PASSWORD = SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)

/**
 * What the field displays: EditableText is the visually transformed text (masked while hidden).
 * `hasText` also matches InputText, the raw text, so it cannot tell hidden from shown.
 */
private fun displays(part: String) = SemanticsMatcher("EditableText contains '$part'") { node ->
    node.config.getOrNull(SemanticsProperties.EditableText)?.text?.contains(part) == true
}

/**
 * Declares the empty activity the compose rule launches. The usual way is the `ui-test-manifest`
 * library, which adds an exported activity to the debug APK; registering it with Robolectric keeps
 * the APKs unchanged.
 */
private class HostActivityRule : TestWatcher() {
    override fun starting(description: Description) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
    }
}

/**
 * Compose UI tests of the pairing and key dialogs and the activity-sync line, with static colours
 * (`dynamicColor = false`) in both themes. They run under Robolectric in CI only: the type-check
 * harness compiles them, but cannot run them (TESTING_REPORT §3). A plain [Application] stands in
 * for the app's, so no Keystore, Bluetooth or database is started.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DeviceDialogsUiTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val band9 = XiaomiModels.all.first { it.id == "xiaomi_smart_band_9" }
    private val miWatchLite = XiaomiModels.all.first { it.id == "mi_watch_lite" }
    private val gtr4 = ZeppOsModels.ALL.first { it.id == "zeppos_amazfit_gtr_4" }

    private fun candidate(name: String) = ScanCandidate("AA:BB:CC:00:00:01", name, -60)

    private fun show(dark: Boolean = false, content: @androidx.compose.runtime.Composable () -> Unit) =
        compose.setContent { WearBridgeTheme(darkTheme = dark, dynamicColor = false, content = content) }

    @Test
    fun keyIsHiddenUntilShownAndPairNeedsOne() {
        var paired: String? = null
        show { PairingDialog(PairingUi(candidate("Xiaomi Smart Band 9"), band9), onPair = { paired = it }, onCancel = {}) }
        compose.onNodeWithText("Xiaomi Smart Band 9").assertExists()
        compose.onNode(hasText("Pair") and hasClickAction()).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput(" 00112233445566778899aabbccddeeff ")
        // Hidden by default: the field shows its masked text (EditableText is the transformed text).
        compose.onNode(hasSetTextAction()).assert(PASSWORD).assert(!displays("00112233"))
        compose.onNode(hasText("Pair") and hasClickAction()).assertIsEnabled().performClick()
        assertEquals("00112233445566778899aabbccddeeff", paired)
        compose.onNodeWithText("Show").performClick()
        compose.onNode(hasSetTextAction()).assert(displays("00112233"))
        compose.onNodeWithText("Hide").assertExists()
    }

    @Test
    fun darkThemeRendersThePairingDialog() {
        show(dark = true) { PairingDialog(PairingUi(candidate("Xiaomi Smart Band 9"), band9), onPair = {}, onCancel = {}) }
        compose.onNodeWithText("Authentication key").assertExists()
        compose.onNode(hasText("Pair") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun clearTextBleModelsAskForTheUserId() {
        show { PairingDialog(PairingUi(candidate("Mi Watch Lite"), miWatchLite), onPair = {}, onCancel = {}) }
        compose.onNodeWithText("User ID").assertExists()
    }

    @Test
    fun progressListsBluetoothPairingForZeppOs() {
        show { PairingDialog(PairingUi(candidate("Amazfit GTR 4"), gtr4, step = PairStep.CONNECTING, running = true), onPair = {}, onCancel = {}) }
        // Key and Bluetooth pairing are done, connecting is under way; no Pair or Retry while running.
        compose.onAllNodesWithContentDescription("Done").assertCountEquals(2)
        compose.onNodeWithText("Bluetooth pairing").assertExists()
        compose.onNodeWithText("Connecting").assertExists()
        compose.onNode(hasText("Pair") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithText("Cancel").assertExists()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun aFailureShowsTheHintRetryAndTroubleshooting() {
        val error = ConnectionError.AuthFailed()
        var retried: String? = null
        show {
            PairingDialog(
                PairingUi(candidate("Xiaomi Smart Band 9"), band9, step = PairStep.AUTHENTICATING, error = error),
                onPair = { retried = it }, onCancel = {},
            )
        }
        compose.onNodeWithText(error.title).assertExists()
        compose.onNodeWithText(error.hint).assertExists()
        compose.onNodeWithContentDescription("Failed").assertExists()
        compose.onNodeWithText("Keep the wearable within a metre", substring = true).assertDoesNotExist()
        // The dialog scrolls; on a small screen the button is below the fold until scrolled to.
        compose.onNodeWithText("Troubleshooting").performScrollTo().performClick()
        compose.onNodeWithText("Keep the wearable within a metre", substring = true).assertExists()
        compose.onNodeWithText("Hide troubleshooting").assertExists()
        compose.onNodeWithText("Retry").performClick()
        assertNotNull(retried)
    }

    @Test
    fun whenPairingIsDoneOnlyDoneRemains() {
        var closed = false
        show { PairingDialog(PairingUi(candidate("Xiaomi Smart Band 9"), band9, step = PairStep.DONE), onPair = {}, onCancel = { closed = true }) }
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNode(hasText("Done") and hasClickAction()).performClick()
        assertEquals(true, closed)
    }

    @Test
    fun replacingAKeyKeepsItHiddenAndShowsTheError() {
        val spec = assertNotNull(AuthKeys.specFor(band9))
        val saved = mutableListOf<String>()
        show {
            KeyDialog(spec, onDismiss = {}, onSave = { text -> saved += text; if (spec.parse(text) == null) "Not a valid key" else null })
        }
        compose.onNodeWithText("Replace authentication key", substring = true, ignoreCase = true).assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("1234")
        compose.onNode(hasSetTextAction()).assert(PASSWORD).assert(!displays("1234"))
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Not a valid key").assertExists()
        assertEquals(listOf("1234"), saved)
    }

    @Test
    fun activitySyncLineStates() {
        show { ActivitySyncLine(ActivitySyncStatus.Running(filesDone = 0, filesTotal = 0)) }
        compose.onNodeWithText("Syncing activity: reading the file list…").assertExists()
    }

    @Test
    fun activitySyncFailureIsShown() {
        show { ActivitySyncLine(ActivitySyncStatus.Failed("The device stopped responding", System.currentTimeMillis())) }
        compose.onNodeWithText("Activity sync failed just now: The device stopped responding", substring = true).assertExists()
    }

    @Test
    fun activitySyncSummaries() {
        val now = System.currentTimeMillis()
        fun done(listed: Int, imported: Int, unsupported: Int = 0, failed: Int = 0, kept: Int = 0) =
            ActivitySyncStatus.Done(listed, imported, unsupported, failed, kept, samples = 120, sleepSessions = 1, atEpochMs = now)
        assertEquals("Activity synced just now: nothing new on the wearable.", activitySyncSummary(done(0, 0)))
        assertEquals(
            "Activity synced just now: 2 of 3 files imported (120 minutes, 1 sleep sessions) · 1 failed (see the protocol log) · 1 left on the wearable for later.",
            activitySyncSummary(done(3, 2, failed = 1, kept = 1)),
        )
        assertEquals(
            "Activity synced just now: 1 of 2 files imported (120 minutes, 1 sleep sessions) · 1 in formats WearBridge cannot read yet (not kept; see Settings).",
            activitySyncSummary(done(2, 1, unsupported = 1)),
        )
        assertEquals(
            "Activity synced just now: 4 of 4 files imported (120 minutes, 1 sleep sessions, 30 SpO2/stress readings).",
            activitySyncSummary(done(4, 4).copy(readings = 30)),
        )
    }
}
