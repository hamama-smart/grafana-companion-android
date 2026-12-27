package io.github.yogevm15.grafana.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.panels.category.Motion
import io.github.yogevm15.grafana.dashboard.panels.category.rememberMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class CategoryTouchTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val scroll = ScrollState(0)
    private var frames by mutableStateOf(emptyList<Frame>())
    private val opened = mutableListOf<Pair<String, List<ResolvedLink>>>()
    private val host = object : PanelHost by PanelHost.None {
        override fun openLinks(title: String, links: List<ResolvedLink>) { opened += title to links }
    }

    private val table = Frame("t", "A", listOf(texts("city", "Oslo", "Rome", "Lima", "Bonn"), numbers("visits", 11, 22, 33, 44)))

    private fun show(panel: Panel, vararg data: Frame, isExpanded: Boolean = false) {
        frames = data.toList()
        rule.setContent {
            Themed(Look.LIGHT) {
                Column(Modifier.verticalScroll(scroll)) {
                    Box(Modifier.size(360.dp, 260.dp).testTag("panel")) { PANEL_TYPES.getValue(panel.type).view(props(panel, frames, isExpanded = isExpanded, host = host), Modifier) }
                    Box(Modifier.height(2000.dp))
                }
            }
        }
    }

    private fun touch(x: Float, y: Float) = rule.onNodeWithTag("panel").performTouchInput { click(Offset(width * x, height * y)) }

    @Test fun aTapShowsValuesAndAnotherHidesThem() {
        show(panel("barchart", """{"showValue":"never"}"""), table)
        touch(0.6f, 0.6f)
        rule.onNodeWithText("Lima").assertIsDisplayed()
        rule.onNodeWithText("33").assertIsDisplayed()
        touch(0.6f, 0.6f)
        rule.waitForIdle()
        rule.onAllNodesWithText("Lima").assertCountEquals(0)
    }

    @Test fun draggingSidewaysMovesAndUpwardsScrolls() {
        show(panel("barchart", "{}"), table)
        rule.onNodeWithTag("panel").performTouchInput {
            down(Offset(width * 0.2f, height * 0.5f))
            repeat(12) { moveBy(Offset(width * 0.05f, 0f)) }
            up()
        }
        rule.onNodeWithText("44").assertIsDisplayed()
        assertEquals(0, scroll.value)
        rule.onNodeWithTag("panel").performTouchInput { swipeUp() }
        rule.waitForIdle()
        assertTrue(scroll.value > 0)
    }

    @Test fun whatIsPickedStaysWhenDataChanges() {
        show(panel("histogram", """{"bucketSize":10}"""), Frame("t", "A", listOf(numbers("v", 1, 12, 13, 25))))
        touch(0.5f, 0.6f)
        rule.onNodeWithText("10 – 20").assertIsDisplayed()
        frames = listOf(Frame("t", "A", listOf(numbers("v", -5, 12, 13, 14, 25))))
        rule.waitForIdle()
        rule.onNodeWithText("10 – 20").assertIsDisplayed()
        rule.onNodeWithText("3").assertIsDisplayed()
    }

    @Test fun linksOpen() {
        show(panel("barchart", "{}", """{"defaults":{"links":[{"title":"See it","url":"/d/a"}]}}"""), table)
        touch(0.15f, 0.8f)
        rule.onNodeWithText("See it").performClick()
        assertEquals(listOf("Oslo"), opened.map { it.first })
        assertEquals("/d/a", opened.single().second.single().url)
    }

    @Test fun aPieIsPickedFromChartAndLegend() {
        show(panel("piechart", """{"pieType":"donut","reduceOptions":{"values":true},"legend":{"values":["value"]}}"""), table)
        rule.onNodeWithText("Total").assertIsDisplayed()
        rule.onNodeWithText("110").assertIsDisplayed()
        rule.onNodeWithText("Rome").performClick()
        rule.onNodeWithText("20%").assertIsDisplayed()
        // Taken out, the others make up the whole. The first one with this text is the middle of the ring.
        rule.onAllNodesWithText("Rome")[1].performTouchInput { longClick() }
        rule.waitForIdle()
                rule.onNodeWithText("88").assertIsDisplayed()
    }

    @Test fun aLongChartScrollsOnTheWholeScreen() {
        val many = Frame("t", "A", listOf(texts("name", *Array(80) { "some very long name $it" }), numbers("n", *Array(80) { it })))
        show(panel("barchart", """{"legend":{"showLegend":false}}"""), many, isExpanded = true)
        touch(0.6f, 0.1f)
        rule.onNodeWithText("some very long name 0").assertIsDisplayed()
        rule.onNodeWithTag("panel").performTouchInput { swipeUp() }
        rule.waitForIdle()
        touch(0.6f, 0.1f)
        rule.waitForIdle()
        rule.onAllNodesWithText("some very long name 0").assertCountEquals(0)
    }

    @Test fun comingBackDoesNotStartAllOver() {
        val keys = listOf("a")
        val start = floatArrayOf(0f)
        val end = floatArrayOf(1f)
        var motion: Motion? = null
        val tester = StateRestorationTester(rule)
        rule.mainClock.autoAdvance = false
        tester.setContent { motion = rememberMotion(keys, start, end) }
        assertEquals(0f, motion!!.at(0, 0), 0.1f)
        rule.mainClock.advanceTimeBy(2000)
        assertEquals(1f, motion!!.at(0, 0), 0f)
        tester.emulateSavedInstanceStateRestore()
        assertEquals(1f, motion!!.at(0, 0), 0f)
    }

    @Test fun legendsSortByACalculation() {
        val two = Frame("t", "A", listOf(texts("city", "Oslo", "Rome"), numbers("few", 1, 2), numbers("lots", 90, 80)))
        show(panel("barchart", """{"legend":{"displayMode":"table","calcs":["max"]}}"""), two, isExpanded = true)
        fun top(name: String) = rule.onNodeWithText(name).getBoundsInRoot().top
        assertTrue(top("few") < top("lots"))
        rule.onNodeWithText("Max").performClick()
        rule.waitForIdle()
        assertTrue(top("lots") < top("few"))
    }

    @Test fun chartsAreDescribed() {
        show(panel("barchart", "{}"), table)
        rule.onNode(hasContentDescription("Bar chart with 4 groups. visits: highest 44 (Bonn), lowest 11 (Oslo)")).assertIsDisplayed()
    }
}
