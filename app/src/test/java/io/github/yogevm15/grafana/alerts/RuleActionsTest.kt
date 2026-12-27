package io.github.yogevm15.grafana.alerts

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.alerts.ui.LocalAlertClock
import io.github.yogevm15.grafana.dashboard.Look
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.Themed
import io.github.yogevm15.grafana.dashboard.ui.LocalFieldWork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Acting on a rule: silencing, pausing, and going elsewhere. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class RuleActionsTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()
    private val went = ArrayList<String>()
    private val actions = AlertActions(
        onOpenDashboard = { uid, panel -> went += "$uid/$panel" }, onOpenUrl = { went += it }, onOpenWebPage = { went += "edit ${it?.uid}" }, onAskAssistant = { went += "ask ${it.name}" },
    )
    private var now = NOW

    private fun page(alerts: AlertsController) = rule.setContent {
        CompositionLocalProvider(LocalAlertClock provides { now }, LocalFieldWork provides Dispatchers.Unconfined) {
            Themed(Look.LIGHT) { AlertRuleScreen(alerts, Samples.latency.id, actions, false, null) }
        }
    }

    private fun sheet(alerts: FakeRuleAlerts, instance: RuleInstance? = null, existing: Silence? = null, onDone: ((SilenceDone) -> Unit)? = null) {
        val first = alerts.state.value.rules!!.first()
        rule.setContent {
            CompositionLocalProvider(LocalAlertClock provides { now }) {
                Themed(Look.LIGHT) { SilenceSheet(alerts, first, instance, existing, { went += "closed" }, onDone) }
            }
        }
    }

    private fun button(text: String) = rule.onNode(hasText(text).and(hasClickAction()))

    @Test fun `two quick taps make one silence`() {
        val alerts = FakeRuleAlerts()
        alerts.gate = CompletableDeferred()
        sheet(alerts) { went += it.message }
        button("30 minutes").performClick()
        val tap = button("Silence").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        rule.runOnUiThread {
            tap()
            tap()
        }
        rule.waitForIdle()
        assertEquals(listOf("silence [__alert_rule_uid__=\"lat\"] 30 min \"Looking into it\""), alerts.calls)
        button("1 hour").assertIsNotEnabled()
        alerts.gate!!.complete(Unit)
        rule.waitForIdle()
        assertEquals("closed", went.first())
        assertEquals(1, went.count { it.startsWith("Silenced until") })
    }

    @Test fun `a new state is said aloud, but not every minute of the old one`() {
        val alerts = FakeRuleAlerts()
        page(alerts)
        rule.onNodeWithText("Firing for", substring = true).assertExists()
        val aloud = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        rule.onAllNodes(aloud).assertCountEquals(0)
        val fine = Samples.latency.copy(state = RuleState.NORMAL, since = null)
        alerts.state.update { it.copy(rules = listOf(fine)) }
        alerts.own.update { it.copy(rule = fine) }
        rule.onNode(aloud).assertContentDescriptionEquals("Normal")
    }

    @Test fun `a refusal stays in the sheet and can be tried again`() {
        val alerts = FakeRuleAlerts()
        alerts.failure = AlertsProblem.Offline
        sheet(alerts) { went += "done" }
        button("Silence").performClick()
        rule.onNodeWithText("Can't reach Grafana").assertIsDisplayed()
        alerts.failure = null
        button("Silence").performClick()
        rule.waitForIdle()
        assertEquals(listOf("closed", "done"), went)
    }

    @Test fun `labels are let go one by one`() {
        val alerts = FakeRuleAlerts(Samples.latency.copy(instances = Samples.latency.instances.map { it.copy(state = RuleState.FIRING) }))
        sheet(alerts, Samples.latency.instances[1])
        rule.onNodeWithText("1 of 4 firing instances go quiet").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("route = /checkout", substring = true).performClick()
        rule.onNodeWithText("2 of 4 firing instances go quiet").assertExists()
        rule.onNodeWithText("Whole rule").performClick()
        rule.onNodeWithText("All 4 firing instances go quiet").assertExists()
        rule.onNodeWithText("This instance").performClick()
        rule.onNodeWithContentDescription("instance = web-1", substring = true).performClick()
        rule.onNodeWithText("3 of 4 firing instances go quiet").assertExists()
        button("Silence").performClick()
        rule.waitForIdle()
        assertEquals("silence [__alert_rule_uid__=\"lat\", route=\"/checkout\"] 120 min \"Looking into it\"", alerts.calls.single())
        // The sheet says it itself when nobody else does, and takes it back.
        button("Undo").performClick()
        rule.waitForIdle()
        assertEquals("end new1", alerts.calls.last())
        assertEquals(listOf("closed"), went)
    }

    @Test fun `a reason is needed`() {
        sheet(FakeRuleAlerts())
        rule.onNode(hasSetTextAction()).performTextClearance()
        button("Silence").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("Deploying")
        button("Silence").assertIsEnabled()
    }

    @Test fun `an existing one is changed or ended`() {
        val alerts = FakeRuleAlerts(Samples.silenced, silences = listOf(Samples.silence))
        page(alerts)
        rule.onNodeWithText("Deploying a fix, back in a moment").assertExists()
        button("Change").performClick()
        button("8 hours").performClick()
        button("Save").performClick()
        rule.waitForIdle()
        assertEquals("silence [__alert_rule_uid__=\"lat\"] 480 min \"Deploying a fix, back in a moment\" replaces s1", alerts.calls.single())
    }

    @Test fun `ending can be taken back`() {
        val alerts = FakeRuleAlerts(Samples.silenced, silences = listOf(Samples.silence))
        page(alerts)
        button("End now").performClick()
        rule.waitForIdle()
        assertEquals("end s1", alerts.calls.single())
        button("Undo").performClick()
        rule.waitForIdle()
        assertEquals("silence [__alert_rule_uid__=\"lat\"] 150 min \"Deploying a fix, back in a moment\"", alerts.calls.last())
    }

    @Test fun `pausing asks first`() {
        val alerts = FakeRuleAlerts()
        page(alerts)
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Pause rule").performClick()
        button("Cancel").performClick()
        assertEquals(emptyList<String>(), alerts.calls)
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Pause rule").performClick()
        button("Pause").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Rule paused").assertExists()
        button("Resume").performClick()
        rule.waitForIdle()
        assertEquals(listOf("pause", "resume"), alerts.calls)
    }

    @Test fun `the ways out`() {
        page(FakeRuleAlerts())
        rule.onNodeWithText("Dashboard").performClick()
        rule.onNodeWithText("Runbook").performClick()
        rule.onNodeWithText("Ask").performClick()
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Edit in Grafana").performClick()
        assertEquals(listOf("shop/4", "https://example.com/runbook", "ask High latency at checkout", "edit lat"), went)
    }

    @Test fun `what isn't allowed isn't offered`() {
        page(FakeRuleAlerts(details = Samples.details.copy(dashboard = null, runbookUrl = null, isProvisioned = true), canSilence = false))
        listOf("Silence", "Dashboard", "Runbook").forEach { rule.onAllNodesWithText(it).fetchSemanticsNodes().let { found -> assertEquals(it, 0, found.size) } }
        rule.onNodeWithContentDescription("More options").performClick()
        assertEquals(0, rule.onAllNodesWithText("Pause rule").fetchSemanticsNodes().size)
    }

    @Test fun `time goes on`() {
        page(FakeRuleAlerts())
        rule.onAllNodesWithText("Firing for 12\u00A0min")[0].assertExists()
        now += 3 * MIN
        rule.mainClock.advanceTimeBy(11_000)
        rule.onAllNodesWithText("Firing for 15\u00A0min")[0].assertExists()
    }
}
