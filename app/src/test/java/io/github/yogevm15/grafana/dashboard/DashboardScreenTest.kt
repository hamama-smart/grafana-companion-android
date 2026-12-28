package io.github.yogevm15.grafana.dashboard

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.PlacedSection
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.state.ChartCursor
import io.github.yogevm15.grafana.dashboard.state.DashboardProblem
import io.github.yogevm15.grafana.dashboard.state.DashboardState
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.ui.DashboardActions
import io.github.yogevm15.grafana.dashboard.ui.LocalFieldWork
import io.github.yogevm15.grafana.dashboard.ui.PanelEnv
import io.github.yogevm15.grafana.dashboard.ui.Pictures
import io.github.yogevm15.grafana.dashboard.ui.pictureOf
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class DashboardScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val controller = FakeDashboard.controller()

    private fun show(controller: FakeController = this.controller, actions: DashboardActions = DashboardActions(onAskAssistant = {}, onPin = {})) = rule.showDashboard(controller, actions = actions)
    private fun list() = rule.onAllNodes(hasScrollToIndexAction()).onFirst()
    private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    @Test fun `a tap opens a small panel, back closes it`() {
        show()
        rule.onNodeWithText("Orders").performClick()
        rule.waitForIdle()
        assertEquals(FakeDashboard.orders.id, controller.state.value.openPanel)
        rule.onNodeWithContentDescription("Next panel").assertIsDisplayed()
        back()
        rule.waitForIdle()
        assertNull(controller.state.value.openPanel)
        rule.onNodeWithText("Error rate").assertIsDisplayed()
    }

    /** The list would lie over the panel, unseen, and take every touch. */
    private fun assertOnlyThePanelIsThere() {
        rule.waitForIdle()
        rule.onNodeWithText("Error rate").assertDoesNotExist()
        rule.onNodeWithContentDescription("Next panel").performClick()
        rule.waitForIdle()
        assertNotEquals(FakeDashboard.orders.id, controller.state.value.openPanel)
    }

    @Test fun `a back gesture that is taken back leaves the panel as it was`() {
        for (progress in listOf(0f, 0.5f)) {
            controller.openPanel(FakeDashboard.orders.id)
            if (progress == 0f) show()
            rule.waitForIdle()
            val dispatcher = rule.activity.onBackPressedDispatcher
            rule.runOnUiThread { dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT)) }
            rule.waitForIdle()
            rule.runOnUiThread { dispatcher.dispatchOnBackProgressed(BackEventCompat(progress * 100, 900f, progress, BackEventCompat.EDGE_LEFT)) }
            rule.waitForIdle()
            rule.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
            assertOnlyThePanelIsThere()
        }
    }

    @Test fun `a panel that is closed while it opens is gone, and the other way round`() {
        show()
        rule.waitForIdle()
        for (frames in 0..12) {
            fun set(id: String?) = rule.runOnUiThread { controller.openPanel(id) }
            fun wait() = repeat(frames) { rule.mainClock.advanceTimeByFrame() }
            rule.mainClock.autoAdvance = false
            set(FakeDashboard.orders.id)
            wait()
            set(null)
            rule.mainClock.autoAdvance = true
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Next panel").assertDoesNotExist()
            set(FakeDashboard.orders.id)
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
            set(null)
            wait()
            set(FakeDashboard.orders.id)
            rule.mainClock.autoAdvance = true
            assertOnlyThePanelIsThere()
            set(null)
            rule.waitForIdle()
        }
    }

    @Test fun `the title opens a chart, and the next one is a step away`() {
        show()
        list().performScrollToKey("row:traffic")
        rule.onNodeWithText("Requests by service").performClick()
        rule.waitForIdle()
        assertEquals(FakeDashboard.requests.id, controller.state.value.openPanel)
        rule.onNodeWithText("6 / 15").assertIsDisplayed()
        rule.onNodeWithContentDescription("Next panel").performClick()
        rule.waitForIdle()
        assertEquals(FakeDashboard.latency.id, controller.state.value.openPanel)
        rule.onNodeWithText("Last hour · 1 d earlier").assertIsDisplayed()
        back()
        rule.waitForIdle()
        rule.onNodeWithText(FakeDashboard.latency.panel.title).assertIsDisplayed()
    }

    @Test fun `a link can lead to a panel in a closed row`() {
        val hidden = (FakeDashboard.database.content as Placed.Grid).panels[2]
        controller.openPanel(hidden.id)
        show()
        rule.onNodeWithText(hidden.panel.title).assertIsDisplayed()
    }

    @Test fun `holding a panel offers more`() {
        val asked = ArrayList<String?>()
        show(actions = DashboardActions(onAskAssistant = { asked += it?.id }))
        rule.onNodeWithText("Orders").performTouchInput { longClick() }
        rule.onNodeWithText("Ask the assistant").performClick()
        rule.waitForIdle()
        assertEquals(listOf<String?>(FakeDashboard.orders.id), asked)
        rule.onNodeWithText("Ask the assistant").assertDoesNotExist()
        rule.onNodeWithText("Orders").performTouchInput { longClick() }
        rule.onNodeWithText("Refresh").performClick()
        rule.waitForIdle()
        assertEquals("refresh ${FakeDashboard.orders.id}", controller.calls.last())
    }

    @Test fun `one value is picked with a tap`() {
        show()
        rule.onNodeWithText("Job", substring = true).performClick()
        rule.onNodeWithText("mail").performClick()
        rule.waitForIdle()
        assertEquals(listOf("mail"), controller.picked("job").values)
        rule.onNodeWithText("Job  mail").assertIsDisplayed()
    }

    @Test fun `any value can be typed in`() {
        show()
        rule.onNodeWithText("Job", substring = true).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("shop-.*")
        rule.onNodeWithText("Use “shop-.*”").performClick()
        rule.waitForIdle()
        assertEquals(listOf("shop-.*"), controller.picked("job").values)
    }

    @Test fun `several values are picked together`() {
        show()
        rule.onNodeWithText("Instance", substring = true).performClick()
        rule.onNodeWithText("web-0007.eu-west").performClick()
        rule.onNodeWithText("web-0000.eu-west").performClick()
        assertTrue("nothing loads before all are picked", controller.picked("instance").values.first().startsWith("web-0007"))
        rule.onNodeWithText("Apply (4)").performClick()
        rule.waitForIdle()
        assertEquals(listOf("web-0012", "web-0040", "web-0041", "web-0000"), controller.picked("instance").values.map { it.take(8) })

        rule.onNodeWithText("Instance", substring = true).performClick()
        rule.onNodeWithText("Select none").performClick()
        rule.onNodeWithText("All").performClick()
        rule.onNodeWithText("Apply").performClick()
        rule.waitForIdle()
        assertTrue(controller.picked("instance").isAll)
    }

    @Test fun `a switch switches`() {
        show()
        rule.onNodeWithText("Compare").performScrollTo().performClick()
        assertEquals(listOf("off"), controller.picked("compare").values)
    }

    @Test fun `filters are added, changed and removed`() {
        show()
        rule.onNodeWithText("Add filter").performScrollTo().performClick()
        rule.onNodeWithText("route").performClick()
        rule.onNodeWithText("!=").performClick()
        rule.onNodeWithText("route-3").performClick()
        rule.waitForIdle()
        assertEquals(AdHocFilter("route", "!=", "route-3"), controller.filters("filters").last())
        rule.onNodeWithContentDescription("Remove filter cluster").performScrollTo().performClick()
        assertEquals(listOf("status", "route"), controller.filters("filters").map { it.key })
        rule.onNodeWithText("status", substring = true).performScrollTo().performClick()
        rule.onNodeWithText("status-1").performClick()
        rule.onNodeWithText("Apply").performClick()
        rule.waitForIdle()
        assertEquals(listOf("500", "503", "status-1"), controller.filters("filters").first().values)
    }

    @Test fun `rows close and open`() {
        show()
        list().performScrollToKey("row:traffic")
        rule.onNodeWithText("Traffic").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Requests by service").assertDoesNotExist()
        rule.onNodeWithText("Database on shop").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Queries 1").assertExists()
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Close all rows").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Queries 1").assertDoesNotExist()
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Open all rows").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "+iw-ldrtl") fun `a row without a name says so in Hebrew too`() {
        val layout = Placed.Rows(listOf(PlacedSection("nameless", " ", Placed.Grid(emptyList()), isCollapsed = true)))
        show(FakeDashboard.controller(layout))
        rule.onNodeWithText(rule.activity.getString(R.string.dash_shell_row_untitled)).assertExists()
    }

    @Test fun `tabs switch`() {
        show(FakeDashboard.controller(FakeDashboard.tabs))
        rule.onNodeWithText("Shipping").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Parcels 1").assertIsDisplayed()
        rule.onNodeWithText("Orders").assertDoesNotExist()
        rule.onNodeWithText("Overview").performClick()
        rule.onNodeWithText("Orders").assertIsDisplayed()
    }

    @Test fun `the bar makes room while scrolling`() {
        show()
        rule.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.3f) }
        rule.waitForIdle()
        assertTrue(rule.onNodeWithText("Shop overview").fetchSemanticsNode().positionInRoot.y < 0)
        rule.onRoot().performTouchInput { swipeDown(startY = height * 0.4f, endY = height * 0.65f) }
        rule.waitForIdle()
        rule.onNodeWithText("Shop overview").assertIsDisplayed()
    }

    @Test fun `pulling refreshes`() {
        show()
        rule.onRoot().performTouchInput { swipeDown(startY = height * 0.5f, endY = height * 0.95f, durationMillis = 500) }
        rule.waitForIdle()
        assertEquals("refresh", controller.calls.last())
    }

    @Test fun `time moves, and a zoom can be taken back`() {
        show()
        rule.onNodeWithContentDescription("Earlier").performClick()
        rule.onNodeWithContentDescription("Zoom out").performClick()
        assertEquals(listOf("shift -1", "zoom out"), controller.calls)
        rule.onNodeWithText("Zoom back").assertDoesNotExist()
        controller.zoom(NOW - HOUR, NOW)
        rule.waitForIdle()
        rule.onNodeWithText("Zoom back").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Zoom back").assertDoesNotExist()
        rule.onNodeWithText("Last 6 hours").performClick()
        rule.onNodeWithText("7 d").performClick()
        rule.waitForIdle()
        assertEquals("now-7d", controller.state.value.range.from)
    }

    @Test fun `annotations switch`() {
        show()
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Annotations").performClick()
        rule.onNode(isToggleable() and hasText("Deployments")).assertIsOn()
        rule.onNode(isToggleable() and hasText("Incidents")).assertIsOff().performClick()
        assertEquals(mapOf("Incidents" to true), controller.state.value.annotationSwitches)
    }

    @Test fun `links next to the variables`() {
        val opened = ArrayList<String>()
        show(actions = DashboardActions(onOpenUrl = { opened += it }))
        rule.onNodeWithText("Runbook").performScrollTo().performClick()
        assertEquals(listOf("https://example.com/runbook?from=now-6h&to=now"), opened)
    }

    @Test fun `full screen leaves only the panels`() {
        show()
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Full screen").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Shop overview").assertDoesNotExist()
        rule.onNodeWithText("Orders").assertIsDisplayed()
        back()
        rule.waitForIdle()
        rule.onNodeWithText("Shop overview").assertIsDisplayed()
    }

    @Test fun `problems can be tried again`() {
        val broken = FakeController(DashboardState(problem = DashboardProblem.NotFound))
        show(broken)
        rule.onNodeWithText("Dashboard not found").assertIsDisplayed()
        rule.onNodeWithText("Try again").performClick()
        assertEquals("reload", broken.calls.last())
    }

    @Test fun `a failed panel says why`() {
        val troubled = FakeDashboard.controller(panels = FakeDashboard.troubled())
        show(troubled)
        list().performScrollToKey("panels:${FakeDashboard.latency.id}")
        rule.onAllNodes(hasText("Details")).onLast().performClick()
        rule.waitForIdle()
        rule.onAllNodes(hasText("Try again")).onLast().performClick()
        rule.waitForIdle()
        assertEquals("refresh ${FakeDashboard.latency.id}", troubled.calls.last())
    }

    @Test fun `other panels open on Grafana's page`() {
        val pages = ArrayList<String?>()
        show(actions = DashboardActions(onOpenWebPage = { pages += it?.panel?.type }))
        val map = FakeDashboard.rows.rows[1].let { (it.content as Placed.Grid).panels }.first { it.panel.type == "acme-floor-plan-panel" }
        list().performScrollToKey("panels:${map.id}")
        rule.onNodeWithText("Open in Grafana").performClick()
        assertEquals(listOf<String?>("acme-floor-plan-panel"), pages)
    }

    @Test fun `the same data is prepared once`() {
        class Fill(val job: String) : Interpolator {
            override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?) = text.replace("\$job", job)
        }
        val pictures = Pictures()
        var interpolator by mutableStateOf<Interpolator>(Fill("shop"))
        var picked by mutableStateOf(listOf<Any>("shop"))
        var data by mutableStateOf(FakeDashboard.data(FakeDashboard.requests))
        var shown: List<DisplayFrame>? = null
        rule.setContent {
            CompositionLocalProvider(LocalFieldWork provides Dispatchers.Main.immediate) {
                val env = PanelEnv(
                    FakeDashboard.dashboard(), controller, DashboardActions(), PanelHost.None, pictures, ChartCursor(), false, UTC, interpolator, picked, emptyList(),
                ) {}
                shown = pictureOf(FakeDashboard.requests, data, env)?.frames
            }
        }
        rule.waitForIdle()
        val first = shown!!
        // A refresh brings a new interpolator before the new data.
        interpolator = Fill("shop")
        data = data.copy(isLoading = true)
        rule.waitForIdle()
        assertSame(first, shown)
        picked = listOf("mail")
        rule.waitForIdle()
        val second = shown
        assertNotSame("links and names can hold variables", first, second)
        data = FakeDashboard.data(FakeDashboard.requests)
        rule.waitForIdle()
        assertNotSame(second, shown)
    }

    @Test fun `panels without queries have nothing to explore`() {
        show()
        rule.onNodeWithText("Orders").performTouchInput { longClick() }
        rule.onNodeWithText("Explore").assertExists()
        back()
        rule.waitForIdle()
        rule.onNodeWithText("On call this week", substring = true).performTouchInput { longClick() }
        rule.waitForIdle()
        rule.onNodeWithText("Inspect data").assertExists()
        rule.onNodeWithText("Explore").assertDoesNotExist()
    }

    @Test fun `cards are as high as what they show`() {
        fun table(id: String, y: Int) = PlacedPanel(id, panel("table", title = id), y = y)
        fun rows(count: Int) = PanelState(listOf(Frame("rows", "A", listOf(numbers("Value", *Array(count) { it })))))
        val some = FakeDashboard.controller(
            Placed.Grid(listOf(table("few", 0), table("none", 8), table("many", 16), table("last", 24))),
            panels = mapOf("few" to rows(2), "none" to PanelState(emptyList()), "many" to rows(500), "last" to rows(2)),
        )
        show(some)
        rule.waitForIdle()
        val tops = listOf("few", "none", "many", "last").map { rule.onNodeWithText(it).fetchSemanticsNode().positionInRoot.y / 2 }
        val (few, none, many) = tops.zipWithNext { a, b -> b - a }
        assertTrue("$few", few in 150f..260f)
        assertTrue("$none", none in 80f..120f)
        assertTrue("$many", many in 340f..420f)
    }

    @Test fun `panels far away are not loaded`() {
        val long = FakeDashboard.controller(Placed.Grid(FakeDashboard.charts("Long", 150)))
        show(long)
        assertTrue("${long.asked}", long.asked.size in 2..8)
        list().performScrollToIndex(100)
        rule.waitForIdle()
        assertTrue("${long.asked}", long.asked.size in 4..18)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun `panels far away are not loaded beside a very tall one`() {
        val panels = FakeDashboard.charts("Long", 100)
        // Every second one starts in the middle of the one beside it, so nothing divides them.
        val long = FakeDashboard.controller(Placed.Grid(panels.map { if (it.x == 0) it else it.copy(y = it.y + 4) }))
        show(long)
        assertTrue("${long.asked}", long.asked.size in 4..10)
        rule.onRoot().performTouchInput { swipeUp(startY = height * 0.9f, endY = height * 0.1f) }
        rule.waitForIdle()
        assertTrue("${long.asked}", long.asked.size in 6..40)
    }

    @Test fun `a panel that only shows with data`() {
        val asked = FakeDashboard.orders.copy(id = "asked", needsData = true)
        val some = FakeDashboard.controller(
            Placed.Grid(listOf(asked, FakeDashboard.errors)),
            panels = mapOf("asked" to PanelState(isLoading = true), FakeDashboard.errors.id to FakeDashboard.data(FakeDashboard.errors)),
        )
        show(some)
        rule.onNodeWithText("Orders").assertDoesNotExist()
        some.panel("asked").value = FakeDashboard.data(FakeDashboard.orders)
        rule.waitForIdle()
        rule.onNodeWithText("Orders").assertIsDisplayed()
        some.panel("asked").value = PanelState(emptyList())
        rule.waitForIdle()
        rule.onNodeWithText("Orders").assertDoesNotExist()
    }
}
