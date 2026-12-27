package io.github.yogevm15.grafana.dashboard

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.ui.DashboardActions
import io.github.yogevm15.grafana.dashboard.ui.DashboardScreen
import io.github.yogevm15.grafana.dashboard.ui.LocalFieldWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How touches of panels live together with the page around them, pop-ups, sheets and the system's own gestures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class DashboardGesturesTest {
    @get:Rule(order = 0) val leaveNothingBehind = LeaveNothingBehind()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val ticks = ArrayList<HapticFeedbackType>()
    private val haptics = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { ticks += hapticFeedbackType }
    }
    private val back get() = rule.activity.onBackPressedDispatcher

    private fun show(controller: FakeController) = rule.setContent {
        Themed(Look.LIGHT) {
            CompositionLocalProvider(LocalFieldWork provides Dispatchers.Main.immediate, LocalHapticFeedback provides haptics) {
                DashboardScreen(controller, "Shop overview", null, true, false, DashboardActions(), null)
            }
        }
    }

    private fun only(vararg panels: PlacedPanel) = FakeDashboard.controller(Placed.Grid(panels.toList()))
    private fun chart() = rule.onAllNodes(hasContentDescription("cart", substring = true)).onFirst()
    private fun opened(id: String) = FakeDashboard.controller(state = FakeDashboard.state().copy(openPanel = id))

    @Test fun `the menu of a panel leads to its data`() {
        show(FakeDashboard.controller())
        rule.onNodeWithText("Orders").performTouchInput { longClick() }
        rule.onNodeWithText("Inspect data").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Statistics").assertIsDisplayed()
    }

    @Test fun `the values pointed at don't float over a panel that shrinks`() {
        show(opened(FakeDashboard.requests.id))
        rule.waitForIdle()
        chart().performTouchInput { down(Offset(width * 0.6f, height * 0.4f)); advanceEventTime(40); up() }
        rule.waitForIdle()
        rule.onAllNodes(isPopup()).assertCountEquals(1)
        fun event(p: Float) = BackEventCompat(p * 100, 900f, p, BackEventCompat.EDGE_LEFT)
        rule.runOnUiThread { back.dispatchOnBackStarted(event(0f)) }
        rule.runOnUiThread { back.dispatchOnBackProgressed(event(0.4f)) }
        rule.waitForIdle()
        rule.onAllNodes(isPopup()).assertCountEquals(0)
        rule.runOnUiThread { back.dispatchOnBackCancelled() }
        rule.waitForIdle()
        rule.onAllNodes(isPopup()).assertCountEquals(1)
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { back.onBackPressed() }
        repeat(4) { rule.mainClock.advanceTimeByFrame() }
        rule.onAllNodes(isPopup()).assertCountEquals(0)
    }

    @Test fun `going back from the edge of the screen isn't a touch of the chart there`() {
        show(only(FakeDashboard.requests))
        rule.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(
                rule.activity.window.decorView, WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemGestures(), Insets.of(60, 0, 60, 0)).build(),
            )
        }
        rule.waitForIdle()
        /** [from] is counted from the left of the chart. */
        fun drag(from: Float) = chart().performTouchInput {
            down(Offset(from, height * 0.5f))
            repeat(6) { moveBy(Offset(-24f, 0f)) }
        }
        val x = chart().fetchSemanticsNode().boundsInRoot
        drag(822 - 54f - x.left)
        rule.waitForIdle()
        rule.onAllNodes(isPopup()).assertCountEquals(0)
        assertEquals(emptyList<Any>(), ticks)
        chart().performTouchInput { cancel() }
        drag(822 - 120f - x.left)
        rule.waitForIdle()
        rule.onAllNodes(isPopup()).assertCountEquals(1)
        chart().performTouchInput { up() }
    }

    @Test fun `a page that turns by itself isn't felt`() {
        val controller = opened(FakeDashboard.requests.id)
        show(controller)
        rule.waitForIdle()
        ticks.clear()
        rule.runOnUiThread { controller.state.update { it.copy(layout = Placed.Rows(FakeDashboard.rows.rows.drop(1))) } }
        rule.waitForIdle()
        rule.onNodeWithText("1 / 10").assertIsDisplayed()
        assertEquals(FakeDashboard.requests.id, controller.state.value.openPanel)
        assertEquals(emptyList<Any>(), ticks)
        rule.onNodeWithContentDescription("Next panel").performClick()
        rule.waitForIdle()
        assertEquals(listOf(HapticFeedbackType.SegmentTick), ticks)
    }

    /** Every second one starts in the middle of the one beside it, so all of them are one block. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun `back in a very tall block, the list is where it was`() {
        val panels = FakeDashboard.charts("Long", 60)
        val controller = FakeDashboard.controller(Placed.Grid(panels.map { if (it.x == 0) it else it.copy(y = it.y + 4) }))
        show(controller)
        repeat(4) { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.9f, endY = height * 0.2f) } }
        rule.waitForIdle()
        val seen = panels.first { p -> rule.onAllNodes(hasText(p.panel.title)).fetchSemanticsNodes().any { it.boundsInRoot.top > 300 } }.panel.title
        val top = rule.onNodeWithText(seen).fetchSemanticsNode().boundsInRoot.top
        rule.onNodeWithText(seen).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Next panel").assertIsDisplayed()
        rule.runOnUiThread { back.onBackPressed() }
        rule.waitForIdle()
        assertEquals(top, rule.onNodeWithText(seen).fetchSemanticsNode().boundsInRoot.top, 1f)
        // The one that was looked at last is brought into sight.
        rule.runOnUiThread { controller.openPanel(panels[50].id) }
        rule.waitForIdle()
        rule.runOnUiThread { back.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText(panels[50].panel.title).assertIsDisplayed()
    }

    @Test fun `a touch that stops the page picks nothing`() {
        val bars = PlacedPanel("bars", panel("barchart", """{"showValue":"never"}""", title = "Bars"))
        val pie = FakeDashboard.rows.rows[1].let { (it.content as Placed.Grid).panels }.first { it.panel.type == "piechart" }
        val panels = listOf(bars) + FakeDashboard.charts("Before", 2) + List(12) { bars.copy(id = "bars-$it", y = 40 + it * 8) } + pie.copy(y = 200)
        val table = Frame("t", "A", listOf(texts("city", "Oslo", "Rome", "Lima", "Bonn"), numbers("visits", 11, 22, 33, 44)))
        val controller = FakeDashboard.controller(Placed.Grid(panels), panels = panels.associate { it.id to if (it.panel.type == "barchart") PanelState(listOf(table)) else FakeDashboard.data(it) })
        show(controller)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.3f, durationMillis = 80) }
        repeat(12) { rule.mainClock.advanceTimeByFrame() }
        val list = rule.onAllNodes(hasScrollToIndexAction()).onFirst()
        fun place() = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val moving = place()
        rule.mainClock.advanceTimeByFrame()
        assertTrue("still moving", place() != moving)
        rule.onRoot().performTouchInput { down(Offset(width * 0.55f, height * 0.6f)); advanceEventTime(40); up() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithText("33").assertDoesNotExist()
        rule.onNodeWithText("22").assertDoesNotExist()
    }
}
