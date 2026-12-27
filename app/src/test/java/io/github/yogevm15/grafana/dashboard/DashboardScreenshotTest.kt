package io.github.yogevm15.grafana.dashboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.state.DashboardProblem
import io.github.yogevm15.grafana.dashboard.state.DashboardState
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.ui.DashboardActions
import io.github.yogevm15.grafana.dashboard.ui.DashboardScreen
import io.github.yogevm15.grafana.dashboard.ui.LocalFieldWork
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.util.TimeRange
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

private const val PHONE = "w411dp-h891dp-xhdpi"
private const val SIDEWAYS = "w891dp-h411dp-land-xhdpi"
private const val TABLET = "w1280dp-h800dp-land-mdpi"
private const val FOLDABLE = "w673dp-h841dp-xhdpi"

/** Shows the whole screen with [controller]. */
internal fun Rule.showDashboard(controller: FakeController, look: Look = Look.LIGHT, folder: String? = "Production", actions: DashboardActions = DashboardActions(onAskAssistant = {}, onPin = {})) = setContent {
    Themed(look) {
        CompositionLocalProvider(LocalFieldWork provides Dispatchers.Main.immediate) {
            DashboardScreen(controller, "Shop overview", folder, true, look.isDark, actions, null)
        }
    }
}

/** Renders the dashboard screen to build/dashboard-screens, to look at without a device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class DashboardScreenshotTest {
    @get:org.junit.Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun save(name: String, settle: Boolean = true) {
        if (settle) repeat(3) {
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
        }
        // Sheets and menus are windows of their own, above the page.
        val windows = (listOf(rule.onAllNodes(isRoot()).onFirst()) + listOf(isPopup(), isDialog())
            .flatMap { matcher -> rule.onAllNodes(matcher).let { nodes -> nodes.fetchSemanticsNodes().indices.map { nodes[it] } } }).map { it.captureToImage().asAndroidBitmap() }
        val page = windows.first().copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(page)
        windows.drop(1).forEach { window ->
            if (window.height == page.height) canvas.drawColor(0x52000000)
            canvas.drawBitmap(window, if (window.width == page.width) 0f else (page.width - window.width).toFloat(), if (window.height == page.height) 0f else 80f, Paint())
        }
        val file = File("build/dashboard-screens/shell-$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shoot(name: String, look: Look = Look.LIGHT, controller: FakeController = FakeDashboard.controller(), then: () -> Unit = {}) {
        rule.showDashboard(controller, look)
        rule.waitForIdle()
        then()
        save(name)
    }

    private fun scrollTo(index: Int) = rule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(index)

    @Test fun light() = shoot("light")
    @Test fun dark() = shoot("dark", Look.DARK)
    @Test fun blueLight() = shoot("blue-light", Look.BLUE_LIGHT) { scrollTo(5) }
    @Test fun blueDark() = shoot("blue-dark", Look.BLUE_DARK) { scrollTo(8) }
    @Test fun end() = shoot("end") { scrollTo(15) }
    @Test fun scrolled() = shoot("scrolled", Look.BLUE_LIGHT) { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.35f) } }
    @Test fun troubled() = shoot("troubled", Look.LIGHT, FakeDashboard.controller(panels = FakeDashboard.troubled()))
    @Test fun troubledDark() = shoot("troubled-dark", Look.BLUE_DARK, FakeDashboard.controller(panels = FakeDashboard.troubled())) { scrollTo(5) }
    @Test @Config(qualifiers = "+iw-ldrtl") fun hebrew() = shoot("hebrew", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = "+iw-ldrtl") fun hebrewRows() = shoot("hebrew-rows", Look.LIGHT, FakeDashboard.controller(FakeDashboard.closed))
    @Test fun largeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        shoot("large-text", Look.LIGHT)
    }
    @Test @Config(qualifiers = SIDEWAYS) fun sideways() = shoot("sideways", Look.LIGHT) { scrollTo(1) }
    @Test @Config(qualifiers = TABLET) fun tablet() = shoot("tablet", Look.BLUE_LIGHT)
    @Test @Config(qualifiers = TABLET) fun tabletDark() = shoot("tablet-dark", Look.DARK) { scrollTo(3) }
    @Test @Config(qualifiers = FOLDABLE) fun foldable() = shoot("foldable", Look.BLUE_DARK)
    @Test fun closedRows() = shoot("closed-rows", Look.BLUE_DARK, FakeDashboard.controller(FakeDashboard.closed))
    @Test fun tabs() = shoot("tabs", Look.LIGHT, FakeDashboard.controller(FakeDashboard.tabs))

    private fun state(name: String, look: Look, state: DashboardState) = shoot(name, look, FakeController(state))

    @Test fun loading() = state("loading", Look.LIGHT, DashboardState(isLoading = true))
    @Test @Config(qualifiers = TABLET) fun loadingTablet() = state("loading-tablet", Look.DARK, DashboardState(isLoading = true))
    @Test fun offline() = state("offline", Look.BLUE_LIGHT, DashboardState(problem = DashboardProblem.Offline(ConnectProblem.TimedOut("grafana.example.com"))))
    @Test fun notFound() = state("not-found", Look.DARK, DashboardState(problem = DashboardProblem.NotFound))
    @Test fun empty() = state("empty", Look.LIGHT, FakeDashboard.state(Placed.Grid(emptyList())).copy(variables = emptyList()))
    @Test fun refreshing() {
        val panels = FakeDashboard.panels().mapValues { it.value.copy(isLoading = true) }
        rule.mainClock.autoAdvance = false
        rule.showDashboard(FakeDashboard.controller(state = FakeDashboard.state().copy(isLoading = true, refresh = "30s", canZoomBack = true), panels = panels), Look.BLUE_DARK)
        rule.mainClock.advanceTimeBy(1700)
        save("refreshing", settle = false)
    }

    /** Only the bars, for each length of the label. */
    private fun bars(name: String) {
        val controller = FakeDashboard.controller(state = FakeDashboard.state().copy(refresh = "30s"))
        rule.showDashboard(controller)
        val start = NOW - 1000 * 24 * HOUR
        val ranges = listOf(
            TimeRange("now-30m", "now"), TimeRange("now-90d", "now"), TimeRange("now/d", "now"), TimeRange("$start", "${start + 2 * HOUR}"),
            TimeRange("$start", "${start + 40 * HOUR}"), TimeRange("now-1M/M", "now-1M/M"),
        )
        ranges.forEachIndexed { i, range ->
            controller.setRange(range)
            save("range-$name-$i")
        }
    }
    @Test fun ranges() = bars("en")
    @Test @Config(qualifiers = "+iw-ldrtl") fun rangesHebrew() = bars("iw")
    @Test fun rangesLargeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        bars("large")
    }

    @Test fun missing() {
        val na = """{"defaults":{"unit":"percent","mappings":[{"type":"special","options":{"match":"null","result":{"text":"N/A"}}}]}}"""
        fun p(i: Int, type: String, config: String, w: Int = 6) =
            PlacedPanel("$i", panel(type, fieldConfig = config, title = type), x = i % 4 * 6, y = i / 4 * 5, w = w, h = 5)
        val panels = listOf(p(0, "gauge", na), p(1, "stat", na), p(2, "gauge", "{}"), p(3, "stat", """{"defaults":{"noValue":"nothing"}}"""), p(4, "bargauge", na, 24), p(8, "table", na, 24), p(12, "timeseries", "{}", 24))
        val layout = Placed.Grid(panels)
        shoot("missing", Look.DARK, FakeDashboard.controller(layout, panels = panels.associate { it.id to PanelState(emptyList()) }))
    }

    @Test fun menu() = shoot("menu", Look.LIGHT) { rule.onNodeWithContentDescription("More options").performClick() }
    @Test fun panelMenu() = shoot("panel-menu", Look.BLUE_LIGHT) {
        scrollTo(3)
        rule.onNodeWithContentDescription("Options for Requests by service").performClick()
    }
    @Test fun panelInfo() = shoot("panel-info", Look.DARK, FakeDashboard.controller(panels = FakeDashboard.troubled())) {
        scrollTo(3)
        rule.onAllNodes(hasClickAction() and hasContentDescription("Alert is pending", substring = true)).onFirst().performClick()
    }
    @Test fun variableOne() = shoot("variable-one", Look.LIGHT) { rule.onNodeWithText("Job", substring = true).performClick() }
    @Test fun variableMany() = shoot("variable-many", Look.BLUE_DARK) { rule.onNodeWithText("Instance", substring = true).performClick() }

    @Test fun variableText() = shoot("variable-text", Look.LIGHT) {
        rule.onNodeWithText("Search", substring = true).performScrollTo().performClick()
    }
    @Test fun filter() = shoot("filter", Look.BLUE_LIGHT) { rule.onNodeWithText("status", substring = true).performScrollTo().performClick() }
    @Test @Config(qualifiers = "+iw-ldrtl") fun filterHebrew() = shoot("filter-hebrew", Look.DARK) { rule.onNodeWithText("הוספת מסנן").performScrollTo().performClick() }
    @Test fun annotations() = shoot("annotations", Look.BLUE_DARK) {
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Annotations").performClick()
    }
    @Test fun about() = shoot("about", Look.LIGHT) {
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("About this dashboard").performClick()
    }
    @Test fun morph() {
        val controller = FakeDashboard.controller()
        rule.showDashboard(controller, Look.BLUE_LIGHT)
        rule.waitForIdle()
        scrollTo(3)
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { controller.openPanel(FakeDashboard.requests.id) }
        for (i in 1..4) {
            rule.mainClock.advanceTimeBy(80)
            save("morph-$i", settle = false)
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { controller.openPanel(null) }
        for (i in 5..8) {
            rule.mainClock.advanceTimeBy(80)
            save("morph-$i", settle = false)
        }
    }

    private fun opened(id: String = FakeDashboard.requests.id) = FakeDashboard.controller(state = FakeDashboard.state().copy(openPanel = id))
    @Test fun viewer() = shoot("viewer", Look.LIGHT, opened())
    @Test fun viewerStat() = shoot("viewer-stat", Look.BLUE_DARK, opened(FakeDashboard.orders.id))
    @Test @Config(qualifiers = SIDEWAYS) fun viewerSideways() = shoot("viewer-sideways", Look.DARK, opened())
    @Test @Config(qualifiers = TABLET) fun viewerTablet() = shoot("viewer-tablet", Look.BLUE_LIGHT, opened())
    @Test fun inspect() = shoot("inspect", Look.LIGHT, opened()) { rule.onNodeWithContentDescription("Inspect data").performClick() }
    @Test fun inspectStatistics() = shoot("inspect-statistics", Look.BLUE_LIGHT, opened()) {
        rule.onNodeWithContentDescription("Inspect data").performClick()
        rule.onNodeWithText("Statistics").performClick()
    }
    @Test fun inspectQuery() = shoot("inspect-query", Look.DARK, opened()) {
        rule.onNodeWithContentDescription("Inspect data").performClick()
        rule.onNodeWithText("Query").performClick()
    }
}
