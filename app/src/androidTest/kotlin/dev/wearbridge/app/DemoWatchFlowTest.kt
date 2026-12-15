package dev.wearbridge.app

import android.Manifest
import android.os.Build
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import dev.wearbridge.app.devices.DemoWatch
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * The whole app on a real Android runtime (emulator in CI), driven like a user: add the demo watch,
 * let it pair and connect, sync its activity history, then open every tab and settings page. The
 * demo watch speaks the real Xiaomi protocol through the real driver, so this exercises the driver,
 * DeviceManager, the connection service, Room and the UI together. It does not exercise Bluetooth
 * hardware: that needs a physical watch (TESTING_REPORT §5).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class DemoWatchFlowTest {
    private val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        *buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray(),
    )
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(permissions).around(compose)

    private fun tab(label: String) = compose.onNode(hasText(label) and isSelectable())

    private fun waitForText(text: String, substring: Boolean = false, timeoutMs: Long = 30_000) {
        compose.waitUntil(timeoutMs) {
            compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun back() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun scrollTo(matcher: SemanticsMatcher) {
        compose.onNode(hasScrollAction()).performScrollToNode(matcher)
    }

    @Test
    fun demoWatchPairsConnectsSyncsAndEveryScreenOpens() {
        try {
            flow()
        } catch (e: Throwable) {
            // What was on screen when the flow failed (CI prints the WB-TREE logcat lines).
            runCatching { compose.onRoot().printToLog("WB-TREE") }
            throw e
        }
    }

    private fun flow() {
        // A freshly booted emulator may still be locked; touches only reach a focused window.
        compose.activityRule.scenario.onActivity {
            it.setShowWhenLocked(true)
            it.setTurnScreenOn(true)
        }
        compose.waitForIdle()
        // Devices → Add → demo watch. Pairing runs the real Xiaomi handshake against the simulator.
        waitForText("WearBridge")
        tab("Devices").performClick()
        waitForText("No wearables yet")
        compose.onNodeWithText("Add a wearable").performClick()
        waitForText("Add the demo watch")
        compose.onNodeWithText("Add the demo watch").performClick()

        // After pairing the app opens the device screen; it connects and offers the device actions.
        waitForText("Sync activity")
        waitForText("Disconnect")

        compose.onNodeWithText("Sync activity").performClick()
        waitForText("Activity synced", substring = true, timeoutMs = 60_000)

        // The device screen is a detail page without the bottom bar: go back to the tabs.
        back()
        waitForText(DemoWatch.model.displayName, substring = true)

        // Health shows the synced history: every card renders.
        tab("Health").performClick()
        waitForText("Steps, last 7 days")
        for (card in listOf("Sleep, last 7 days", "Blood oxygen (SpO2), last 7 days", "Stress, last 7 days")) {
            scrollTo(hasText(card))
            compose.onNodeWithText(card).assertExists()
        }

        // Home shows the connected demo watch.
        tab("Home").performClick()
        waitForText(DemoWatch.model.displayName, substring = true)

        tab("Notifications").performClick()
        waitForText("Notifications")

        // Settings and the pages behind it.
        tab("Settings").performClick()
        for (page in listOf("Privacy dashboard", "Protocol console", "About WearBridge")) {
            scrollTo(hasText(page))
            compose.onNodeWithText(page).performClick()
            compose.waitForIdle()
            back()
            waitForText("Privacy dashboard")
        }

        // Back on the device screen, the watch is still connected after all that navigation.
        tab("Devices").performClick()
        waitForText(DemoWatch.model.displayName, substring = true)
        compose.onAllNodesWithText(DemoWatch.model.displayName, substring = true).onFirst().performClick()
        waitForText("Disconnect")
    }
}
