package io.github.yogevm15.grafana.alerts

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.alerts.ui.LocalAlertClock
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import org.junit.Assert.assertEquals
import org.junit.Rule as TestRule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class RuleListScreenTest {
    @get:TestRule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:TestRule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val alerts = FakeAlerts()
    private val log = mutableListOf<String>()
    private val actions = AlertActions(
        onOpenRule = { log += "open ${it.uid ?: it.name}" }, onOpenDashboard = { uid, panel -> log += "dashboard $uid $panel" },
        onShare = { log += "share ${it.name}" }, onAskAssistant = { log += "ask ${it.name}" }, onOpenWebPage = { log += "web ${it?.uid}" },
    )
    private val restoring = StateRestorationTester(rule)

    private fun show(search: String = "") = restoring.setContent {
        CompositionLocalProvider(LocalAlertClock provides { NOW }) {
            GrafanaCompanionTheme(darkTheme = false, wallpaperColors = false) { AlertRulesScreen(alerts, actions, search) }
        }
    }

    private fun waitForText(text: String, isThere: Boolean = true) =
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() == isThere }

    @Test
    fun `chips and words narrow the list down, also after the process was ended`() {
        show()
        rule.onNodeWithText("Pending  2").performClick()
        waitForText("Checkout latency above 500 ms", isThere = false)
        rule.onNode(hasSetTextAction()).performTextInput("label:team=search")
        waitForText("Pending  1")
        rule.onNodeWithText("Error budget burns too fast").assertIsDisplayed()
        restoring.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Pending  1").assertIsSelected()
        rule.onNodeWithText("label:team=search").assertIsDisplayed()
        rule.onNodeWithText("Error budget burns too fast").performClick()
        assertEquals(listOf("open errors"), log)
    }

    @Test
    fun `follows new states and tells when it's quiet`() {
        show("state:firing")
        rule.onNodeWithText("Firing  2").assertIsSelected()
        alerts.state.value = alerts.state.value.copy(rules = alerts.state.value.rules!!.map { it.copy(state = RuleState.NORMAL, error = null, instances = emptyList()) })
        waitForText("All quiet")
        rule.onNodeWithText("Clear filters").performClick()
        waitForText("Development")
        rule.onNodeWithText("All quiet").assertIsDisplayed()
    }

    @Test
    fun `a folder can be collapsed, but not hide what was found`() {
        show("rule:orders")
        waitForText("No orders for 10 minutes")
        rule.onNodeWithContentDescription("Clear search").performClick()
        rule.onNodeWithContentDescription("Sort").performClick()
        rule.onNodeWithText("Name, A to Z").performClick()
        waitForText("Needs attention", isThere = false)
        rule.onNodeWithText("Builds wait for more than 30 minutes").assertIsDisplayed()
        rule.onNodeWithContentDescription("Sort").performClick()
        rule.onNodeWithText("Worst first").performClick()
        waitForText("Needs attention")
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Collapse all").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("orders")
        waitForText("No orders for 10 minutes")
    }

    @Test
    fun `the menu of a rule offers what it has`() {
        show()
        rule.onNodeWithText("Checkout latency above 500 ms").performTouchInput { longClick() }
        rule.onNodeWithText("Open dashboard").performClick()
        rule.onNodeWithText("Checkout latency above 500 ms").performTouchInput { longClick() }
        rule.onNodeWithText("Ask why it's firing").performClick()
        rule.onNodeWithText("KubePodCrashLooping").performTouchInput { longClick() }
        rule.onNodeWithText("Open dashboard").assertDoesNotExist()
        rule.onNodeWithText("Copy link").assertDoesNotExist()
        rule.onNodeWithText("Share link").performClick()
        assertEquals(listOf("dashboard shop 4", "ask Checkout latency above 500 ms", "share KubePodCrashLooping"), log)
    }

    @Test
    fun `offers a silence only to those who may`() {
        show()
        rule.onNodeWithContentDescription("Silence Checkout latency above 500 ms").assertIsDisplayed()
        alerts.state.value = alerts.state.value.copy(canSilence = false)
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Silence Checkout latency above 500 ms").assertDoesNotExist()
    }

    @Test
    fun `the filter sheet chooses at once`() {
        show()
        rule.onNodeWithContentDescription("Filter").performClick()
        rule.onNode(hasText("Shop  4")).performClick()
        waitForText("KubePodCrashLooping", isThere = false)
        rule.onNodeWithContentDescription("Filter, 1 in use").assertExists()
    }

    @Test
    fun `old news aren't called quiet`() {
        val calm = alerts.state.value.rules!!.map { it.copy(state = RuleState.NORMAL, error = null, instances = emptyList()) }
        alerts.state.value = alerts.state.value.copy(rules = calm)
        show()
        waitForText("All quiet")
        alerts.state.value = alerts.state.value.copy(problem = AlertsProblem.Offline)
        waitForText("Can't reach Grafana")
        rule.onNodeWithText("All quiet").assertDoesNotExist()
        rule.onNodeWithText("Firing  0").assertIsDisplayed()
        // Neither to someone who only wants to see what fires.
        rule.onNodeWithText("Firing  0").performClick()
        waitForText("No matches")
        rule.onNodeWithText("All quiet").assertDoesNotExist()
    }
}
