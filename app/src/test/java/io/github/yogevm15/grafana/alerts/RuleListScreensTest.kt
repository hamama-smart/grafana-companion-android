package io.github.yogevm15.grafana.alerts

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import io.github.yogevm15.grafana.alerts.ui.LocalAlertClock
import io.github.yogevm15.grafana.alerts.ui.list.FilterOptions
import io.github.yogevm15.grafana.alerts.ui.list.RuleFilter
import io.github.yogevm15.grafana.alerts.ui.list.RuleList
import io.github.yogevm15.grafana.alerts.ui.list.RuleSearch
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.ui.TabFrame
import io.github.yogevm15.grafana.ui.WallpaperDark
import io.github.yogevm15.grafana.ui.WallpaperLight
import io.github.yogevm15.grafana.ui.nav.BackStack
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.Tab
import io.github.yogevm15.grafana.ui.screens.AlertPanes
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import java.io.File
import org.junit.Rule as TestRule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

private const val PHONE = "w411dp-h891dp-xhdpi"
private const val PHONE_SIDEWAYS = "w891dp-h411dp-land-xhdpi"
private const val TABLET = "w1280dp-h800dp-land-mdpi"
private const val TABLET_UPRIGHT = "w800dp-h1280dp-port-mdpi"

/** Pictures of the list in build/screenshots, to look at without a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class RuleListScreensTest {
    @get:TestRule val rule = createAndroidComposeRule<ComponentActivity>()

    private enum class Look(val dark: Boolean, val wallpaper: Boolean) {
        LIGHT(false, false), DARK(true, false), BLUE_LIGHT(false, true), BLUE_DARK(true, true)
    }

    private fun show(look: Look, content: @Composable () -> Unit) = rule.setContent {
        val body = @Composable {
            CompositionLocalProvider(LocalAlertClock provides { NOW }) { Surface(Modifier.fillMaxSize(), content = content) }
        }
        if (look.wallpaper) {
            MaterialExpressiveTheme(if (look.dark) WallpaperDark else WallpaperLight, content = body)
        } else {
            GrafanaCompanionTheme(look.dark, wallpaperColors = false, content = body)
        }
    }

    private fun save(name: String) {
        repeat(5) {
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
        }
        val file = File("build/screenshots/alerts-$name.png")
        file.parentFile!!.mkdirs()
        val windows = listOf(rule.onRoot()) + listOf(isPopup(), isDialog())
            .flatMap { matcher -> rule.onAllNodes(matcher).let { nodes -> nodes.fetchSemanticsNodes().indices.map { nodes[it] } } }
        val image = windows.last().captureToImage().asAndroidBitmap()
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun list(name: String, look: Look, state: AlertsState = SampleAlerts.state, search: String = "", act: () -> Unit = {}) {
        val actions = AlertActions(onAskAssistant = {}, onCopyLink = {})
        show(look) { AlertRulesScreen(FakeAlerts(state), actions, search) }
        act()
        save(name)
    }

    private val calm = SampleAlerts.state.copy(
        rules = SampleAlerts.rules.map { r ->
            if (r.name == "Disk almost full") r else r.copy(state = if (r.state == RuleState.PAUSED) r.state else RuleState.NORMAL, error = null, since = null, instances = emptyList())
        },
        brokenSources = emptyList(),
    )

    @Test fun light() = list("light", Look.LIGHT)
    @Test fun dark() = list("dark", Look.DARK)
    @Test fun wallpaper() = list("blue-light", Look.BLUE_LIGHT)
    @Test fun wallpaperDark() = list("blue-dark", Look.BLUE_DARK)
    @Test fun folders() = list("folders", Look.BLUE_LIGHT) { rule.onNode(hasScrollToIndexAction()).performScrollToIndex(13) }
    @Test fun foldersDark() = list("folders-dark", Look.DARK) { rule.onNode(hasScrollToIndexAction()).performScrollToIndex(20) }
    @Test fun quiet() = list("quiet", Look.LIGHT, calm)
    @Test fun quietDark() = list("quiet-dark", Look.BLUE_DARK, calm)
    @Test fun quietFiring() = list("quiet-firing", Look.BLUE_LIGHT, calm, "state:firing")
    @Test fun firing() = list("firing", Look.BLUE_LIGHT, search = "state:firing state:silenced")
    @Test fun search() = list("search", Look.DARK, search = "folder:infra node")
    @Test fun nothing() = list("nothing", Look.LIGHT, search = "zebra")
    @Test fun loading() = list("loading", Look.LIGHT, AlertsState(isLoading = true))
    @Test fun none() = list("none", Look.BLUE_LIGHT, AlertsState(rules = emptyList(), loadedAt = NOW))
    @Test fun notAllowed() = list("not-allowed", Look.BLUE_LIGHT, AlertsState(problem = AlertsProblem.NotAllowed))
    @Test fun offline() = list("offline", Look.DARK, AlertsState(problem = AlertsProblem.Offline))
    @Test fun failed() = list("failed", Look.LIGHT, AlertsState(problem = AlertsProblem.Failed("Internal server error")))
    @Test fun stale() = list("stale", Look.LIGHT, SampleAlerts.state.copy(problem = AlertsProblem.Offline)) { rule.onNodeWithText("The rules of Loki", substring = true).performClick() }
    @Test @Config(qualifiers = "+iw-ldrtl") fun hebrew() = list("hebrew", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = "+iw-ldrtl") fun hebrewFolders() = list("hebrew-folders", Look.DARK) { rule.onNode(hasScrollToIndexAction()).performScrollToIndex(13) }
    @Test @Config(qualifiers = PHONE_SIDEWAYS) fun sideways() = list("sideways", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = TABLET_UPRIGHT) fun tablet() = list("tablet-upright", Look.LIGHT)
    @Test fun largeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        list("large-text", Look.LIGHT)
    }
    @Test fun hugeText() {
        RuntimeEnvironment.setFontScale(2f)
        list("huge-text", Look.BLUE_DARK, calm)
    }
    @Test fun menu() = list("menu", Look.BLUE_LIGHT) {
        rule.onNodeWithText("Checkout latency above 500 ms").performTouchInput { longClick() }
    }
    @Test fun sort() = list("sort", Look.DARK) { rule.onNodeWithContentDescription("Sort").performClick() }

    /** The panes as the app shows them. */
    private fun panes(name: String, look: Look, rule: RuleId?) {
        val stack = BackStack().openAlertRules().let { if (rule == null) it else it.openAlertRule(rule) }
        val alerts = FakeAlerts()
        show(look) {
            TabFrame(Tab.HOME, 2, {}, showBar = false, showRail = true, remember { SnackbarHostState() }) {
                NavDisplay(stack.entries, onBack = {}, sceneStrategies = listOf(AlertPanes())) { place ->
                    NavEntry(place, contentKey = place.key) {
                        if (place is Destination.AlertRule) AlertRuleScreen(alerts, place.id, AlertActions(), look.dark, null)
                        else AlertRulesScreen(alerts, AlertActions(), selected = rule)
                    }
                }
            }
        }
        save(name)
    }

    @Test @Config(qualifiers = TABLET) fun tabletPanes() = panes("tablet", Look.BLUE_LIGHT, null)
    @Test @Config(qualifiers = TABLET) fun tabletRule() = panes("tablet-rule", Look.DARK, SampleAlerts.latency.id)
    @Test @Config(qualifiers = "iw-ldrtl-w1280dp-h800dp-land-mdpi") fun tabletHebrew() = panes("tablet-hebrew", Look.LIGHT, SampleAlerts.latency.id)

    private fun filters(name: String, look: Look) {
        val choices = RuleList.of(SampleAlerts.rules, RuleFilter(), RuleSearch("")).choices
        show(look) { FilterOptions(RuleFilter(folders = setOf("Shop"), labels = setOf("severity" to "critical")), choices) {} }
        save(name)
    }

    @Test fun filters() = filters("filters", Look.LIGHT)
    @Test @Config(qualifiers = "+iw-ldrtl") fun filtersHebrew() = filters("filters-hebrew", Look.DARK)
}
