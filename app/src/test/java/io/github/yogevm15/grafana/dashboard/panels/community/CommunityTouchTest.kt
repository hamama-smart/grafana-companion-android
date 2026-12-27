package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.dashboard.Look
import io.github.yogevm15.grafana.dashboard.Themed
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.numbers
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.texts
import io.github.yogevm15.grafana.dashboard.times
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class CommunityTouchTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val opened = mutableListOf<String>()
    private val host = object : PanelHost by PanelHost.None {
        override fun openLinks(title: String, links: List<ResolvedLink>) { opened += links.map { it.url } }
        override fun openUrl(url: String) { opened += url }
    }

    private fun show(panel: Panel, frames: List<Frame>, isExpanded: Boolean = false) {
        rule.setContent {
            Themed(Look.LIGHT) { PANEL_TYPES.getValue(panel.type).view(props(panel, frames, host = host, isExpanded = isExpanded), Modifier.size(380.dp, 240.dp)) }
        }
        // Where things are is only known once they're drawn.
        rule.onRoot().captureToImage()
    }

    private val loads = listOf("web" to 20.0, "db" to 90.0).map { (name, v) -> Frame(name, "A", listOf(times(1), numbers("Value", v))) }

    @Test fun polystatsShowAndOpenWhatIsTapped() {
        show(panel("grafana-polystat-panel", """{"globalClickthrough":"/d/host?var-host=${"\${__cell_name}"}","globalUnitFormat":"percent"}"""), loads)
        rule.onNodeWithContentDescription("db 90.00%", substring = true).performTouchInput { click(Offset(width * 0.25f, height / 2f)) }
        rule.onNodeWithText("90.00%").assertIsDisplayed()
        // The link carries the name of what it's for.
        rule.onNode(hasText("db") and hasClickAction()).performClick()
        assertEquals(listOf("/d/host?var-host=db"), opened)
    }

    @Test fun polystatsWithoutTooltipsOpenAtOnce() {
        show(panel("grafana-polystat-panel", """{"globalTooltipsEnabled":false,"globalClickthrough":"/d/${"\${__cell_name}"}"}"""), loads)
        rule.onNodeWithContentDescription("web", substring = true).performTouchInput { click(Offset(width * 0.75f, height / 2f)) }
        assertEquals(listOf("/d/web"), opened)
    }

    @Test fun textsAreAsTallAsTheyNeed() {
        val panel = panel("marcusolsson-dynamictext-panel", """{"renderMode":"everyRow","content":"<h1>{{n}}</h1><p>First</p><p>Second</p>"}""")
        val frames = listOf("one", "two").map { Frame(it, "A", listOf(texts("n", it))) }
        // As between other panels, where a text may be as tall as it likes.
        rule.setContent { Themed(Look.LIGHT) { Column(Modifier.verticalScroll(rememberScrollState())) { PANEL_TYPES.getValue(panel.type).view(props(panel, frames), Modifier.heightIn(min = 56.dp)) } } }
        rule.onNodeWithText("First", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Second", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun tilesTellTheirValue() {
        show(panel("marcusolsson-treemap-panel"), listOf(Frame(fields = listOf(texts("n", "one", "two"), numbers("v", 5, 1)))))
        rule.onNodeWithContentDescription("one 5", substring = true).performTouchInput { click(Offset(20f, 20f)) }
        rule.onNodeWithText("one").assertIsDisplayed()
        rule.onNodeWithText("5").assertIsDisplayed()
    }

    @Test fun whatIsPickedStaysWithNewData() {
        val panel = panel("marcusolsson-treemap-panel")
        var value by mutableIntStateOf(5)
        rule.setContent {
            Themed(Look.LIGHT) { PANEL_TYPES.getValue(panel.type).view(props(panel, listOf(Frame(fields = listOf(texts("n", "one", "two"), numbers("v", value, 1))))), Modifier.size(380.dp, 240.dp)) }
        }
        rule.onRoot().captureToImage()
        rule.onNodeWithContentDescription("one 5", substring = true).performTouchInput { click(Offset(20f, 20f)) }
        rule.onNodeWithText("5").assertIsDisplayed()
        value = 7
        rule.onNodeWithText("7").assertIsDisplayed()
    }

    @Test fun statusesAreReadableOnNarrowCards() {
        rule.setContent { Themed(Look.LIGHT) { PANEL_TYPES.getValue("vonage-status-panel").view(props(panel("vonage-status-panel"), loads), Modifier.size(117.dp, 112.dp)) } }
        val lines = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("Critical").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
        assertFalse(lines.single().isLineEllipsized(0))
    }

    @Test fun statusPanelsLeadToTheirCluster() {
        show(panel("vonage-status-panel", """{"clusterName":"Shop","clusterUrl":"/d/shop"}"""), loads)
        rule.onNodeWithText("Shop").performClick()
        assertEquals(listOf("/d/shop"), opened)
        rule.onNodeWithText("db – 90").assertIsDisplayed()
    }

    /** Whatever comes in, nothing may crash. */
    @Test fun nothingBreaksOnOddData() {
        val odd = listOf(
            emptyList(), listOf(Frame()), listOf(Frame(fields = listOf(times(0), numbers("v")))), listOf(Frame(fields = listOf(numbers("v", null, Double.NaN, Double.POSITIVE_INFINITY, -5)))),
            listOf(Frame(fields = listOf(texts("t", null, ""), numbers("v", 0, 0)))), listOf(Frame(fields = listOf(times(1), times(1), texts("t", "x"), numbers("v", 1)))),
        )
        val types = PANEL_TYPES.filterKeys { it.count { c -> c == '-' } >= 2 && it != "pr0ps-trackmap-panel" }
        rule.setContent {
            Themed(Look.DARK) {
                Column {
                    for ((name, type) in types) for (frames in odd) type.view(props(panel(name, """{"content":"graph TD"}"""), frames, isExpanded = frames.size % 2 == 0), Modifier.size(60.dp, 8.dp))
                }
            }
        }
        rule.waitForIdle()
    }
}
