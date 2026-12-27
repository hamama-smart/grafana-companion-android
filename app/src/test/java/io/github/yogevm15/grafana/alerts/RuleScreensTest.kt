package io.github.yogevm15.grafana.alerts

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToIndex
import io.github.yogevm15.grafana.alerts.ui.LocalAlertClock
import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.Look
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.Themed
import io.github.yogevm15.grafana.dashboard.ui.LocalFieldWork
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.TimeZone

private const val PHONE = "w411dp-h891dp-xhdpi"
private const val SIDEWAYS = "w891dp-h411dp-land-xhdpi"
private const val TABLET = "w1280dp-h800dp-land-mdpi"
/** Tall enough for the whole page. */
private const val LONG = "w411dp-h3400dp-xhdpi"

/** Pictures of the page of a rule, in build/alert-screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class RuleScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val zone = TimeZone.getDefault()

    @Before fun holdTime() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    @After fun letGo() = TimeZone.setDefault(zone)

    private val actions = AlertActions(onAskAssistant = {}, onCopyLink = {})

    private fun show(look: Look, content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalAlertClock provides { NOW }, LocalFieldWork provides Dispatchers.Unconfined) { Themed(look, content) }
    }

    private fun save(name: String) {
        repeat(3) {
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
        }
        val windows = listOf(rule.onRoot()) + listOf(isPopup(), isDialog())
            .flatMap { matcher -> rule.onAllNodes(matcher).let { nodes -> nodes.fetchSemanticsNodes().indices.map { nodes[it] } } }
        val file = File("build/alert-screens/$name.png")
        file.parentFile!!.mkdirs()
        val image = windows.last().captureToImage().asAndroidBitmap()
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun page(name: String, look: Look, alerts: AlertsController = FakeRuleAlerts(), id: RuleId = Samples.latency.id, then: () -> Unit = {}) {
        show(look) { AlertRuleScreen(alerts, id, actions, look.isDark, null) }
        rule.waitForIdle()
        then()
        save(name)
    }

    private fun sheet(name: String, look: Look, alerts: AlertsController = FakeRuleAlerts(), instance: RuleInstance? = null, existing: Silence? = null, then: () -> Unit = {}) {
        val rules = alerts.state.value.rules!!
        show(look) { SilenceSheet(alerts, rules.first(), instance, existing, {}) }
        rule.waitForIdle()
        then()
        save(name)
    }

    @Test fun light() = page("rule-light", Look.LIGHT)
    @Test fun dark() = page("rule-dark", Look.DARK)
    @Test @Config(qualifiers = LONG) fun longLight() = page("rule-long-light", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = LONG) fun longDark() = page("rule-long-dark", Look.BLUE_DARK)
    @Test @Config(qualifiers = "+iw-ldrtl-$LONG") fun hebrew() = page("rule-hebrew", Look.LIGHT)
    @Test @Config(qualifiers = LONG) fun largeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        page("rule-large-text", Look.DARK)
    }
    @Test @Config(qualifiers = LONG) fun hugeText() {
        RuntimeEnvironment.setFontScale(2f)
        page("rule-huge-text", Look.LIGHT)
    }
    @Test @Config(qualifiers = TABLET) fun tablet() = page("rule-tablet", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = SIDEWAYS) fun sideways() = page("rule-sideways", Look.DARK)

    @Test fun silenced() = page("rule-silenced", Look.BLUE_LIGHT, FakeRuleAlerts(Samples.silenced, silences = listOf(Samples.silence)))
    @Test fun silencedDark() = page("rule-silenced-dark", Look.DARK, FakeRuleAlerts(Samples.silenced, silences = listOf(Samples.silence)))
    @Test fun pending() = page(
        "rule-pending", Look.LIGHT, Samples.latency.copy(state = RuleState.PENDING, since = NOW - 2 * MIN, instances = Samples.latency.instances.filter { it.state != RuleState.FIRING }).let { FakeRuleAlerts(it) },
    )
    @Test fun normal() = page("rule-normal", Look.BLUE_DARK, FakeRuleAlerts(Samples.latency.copy(state = RuleState.NORMAL, since = null, instances = Samples.latency.instances.filter { it.state == RuleState.NORMAL })))
    @Test fun paused() = page("rule-paused", Look.LIGHT, FakeRuleAlerts(Samples.latency.copy(state = RuleState.PAUSED, since = null, instances = emptyList())))
    @Test fun broken() = page("rule-error", Look.LIGHT, FakeRuleAlerts(Samples.broken, Samples.failed))
    @Test fun noData() = page("rule-no-data", Look.DARK, FakeRuleAlerts(Samples.latency.copy(state = RuleState.NO_DATA, since = NOW - 40 * MIN, instances = emptyList()), Samples.details.copy(chart = null, chartState = null)))
    @Test fun fromPrometheus() = page("rule-prometheus", Look.BLUE_LIGHT, FakeRuleAlerts(Samples.fromPrometheus, RuleDetails()), Samples.fromPrometheus.id)
    @Test fun offline() = page("rule-offline", Look.LIGHT, FakeRuleAlerts(problem = AlertsProblem.Offline))
    @Test fun loading() = page("rule-loading", Look.BLUE_LIGHT, FakeRuleAlerts(details = null, isLoading = true))
    @Test fun loadingAll() = page("rule-loading-all", Look.DARK, FakeRuleAlerts(null, null, isLoading = true, isListed = false))
    @Test fun gone() = page("rule-gone", Look.LIGHT, FakeRuleAlerts(null, null))
    @Test fun notAllowed() = page("rule-not-allowed", Look.DARK, FakeRuleAlerts(null, null, problem = AlertsProblem.NotAllowed, isListed = false))
    @Test fun menu() = page("rule-menu", Look.LIGHT) { rule.onNodeWithContentDescription("More options").performClick() }
    @Test fun pausing() = page("rule-pausing", Look.BLUE_LIGHT) {
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Pause rule").performClick()
    }
    @Test fun many() = page("rule-many", Look.BLUE_LIGHT, FakeRuleAlerts(Samples.many)) {
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Show all 1200"))
        rule.onNodeWithText("Show all 1200").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Search instances").performTextInput("web-10")
        rule.waitForIdle()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
    }
    @Test fun instance() = page("instance", Look.LIGHT) { openInstance() }
    @Test fun instanceDark() = page("instance-silenced", Look.BLUE_DARK, FakeRuleAlerts(Samples.silenced, silences = listOf(Samples.silence))) { openInstance() }

    private fun openInstance() {
        val row = hasClickAction().and(hasText("web-1.example.com", substring = true)).and(hasText("Firing for", substring = true))
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        rule.onNode(row).performClick()
    }

    @Test fun silence() = sheet("silence-light", Look.LIGHT)
    @Test fun silenceDark() = sheet("silence-dark", Look.BLUE_DARK, instance = Samples.latency.instances[1])
    @Test fun silenceWallpaper() = sheet("silence-blue", Look.BLUE_LIGHT, FakeRuleAlerts(Samples.many), instance = Samples.many.instances[3])
    @Test @Config(qualifiers = "+iw-ldrtl") fun silenceHebrew() = sheet("silence-hebrew", Look.LIGHT, instance = Samples.latency.instances[1])
    @Test fun silenceLargeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        sheet("silence-large-text", Look.DARK, instance = Samples.latency.instances[1])
    }
    @Test @Config(qualifiers = SIDEWAYS) fun silenceSideways() = sheet("silence-sideways", Look.LIGHT)
    @Test @Config(qualifiers = TABLET) fun silenceTablet() = sheet("silence-tablet", Look.BLUE_LIGHT)
    @Test fun changeSilence() = sheet("silence-change", Look.LIGHT, FakeRuleAlerts(Samples.silenced, silences = listOf(Samples.silence)), existing = Samples.silence.copy(endsAt = NOW + 60 * HOUR))
    @Test fun silenceFails() = FakeRuleAlerts().let { alerts ->
        alerts.failure = AlertsProblem.Failed("the Alertmanager is not ready yet")
        sheet("silence-problem", Look.LIGHT, alerts) { rule.onNode(hasText("Silence").and(hasClickAction())).performClick() }
    }
    @Test fun silenceDone() = sheet("silence-done", Look.LIGHT) { rule.onNode(hasText("Silence").and(hasClickAction())).performClick() }
    @Test fun pickDay() = sheet("silence-day", Look.LIGHT) { rule.onNodeWithText("Other").performClick() }
    @Test fun pickTime() = sheet("silence-time", Look.DARK) {
        rule.onNodeWithText("Other").performClick()
        rule.onNodeWithText("Next").performClick()
    }
}
