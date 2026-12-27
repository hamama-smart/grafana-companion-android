package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.arrange as arrangeAsGrafana
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.GridItem
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.Repeat
import io.github.yogevm15.grafana.dashboard.model.Section
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.DashboardAddress
import io.github.yogevm15.grafana.dashboard.state.LiveDashboard
import io.github.yogevm15.grafana.dashboard.ui.openPanels
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whatever a user does in whatever order, and however slow or broken Grafana is meanwhile, the dashboard ends up right. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveDashboardRandomTest {
    private val hosts = listOf("a", "b", "c d")

    private fun dashboard(refresh: String?) = Dashboard(
        "abc", "Web servers", refresh = refresh,
        variables = listOf(queryVariable("host", "a", options = hosts), queryVariable("app", "x", query = "apps(\$host)"), queryVariable("free", "z")),
        panels = listOf(queryPanel(1, "\$host"), queryPanel(2, "\$app"), queryPanel(3, "up"), queryPanel(4, "\$host \$free")).associateBy { it.key },
        layout = Layout.Tabs(
            listOf(
                Section("One", Layout.Grid(listOf(GridItem("panel-1", 0, 0, 24, 8), GridItem("panel-2", 0, 8, 24, 8)))),
                Section("Two", Layout.Grid(listOf(GridItem("panel-3", 0, 0, 24, 8), GridItem("panel-4", 0, 8, 24, 8, Repeat("host"))))),
            ),
        ),
    )

    private val Panel.query get() = queries.single().model.getString("expr")

    private class Expired(var isIt: Boolean = false)

    private fun TestScope.play(seed: Int) {
        val random = Random(seed)
        val log = mutableListOf<String>()
        val inFront = MutableStateFlow(true)
        val expired = Expired()
        val source = FakeDashboards { dashboard(if (seed % 2 == 0) "10s" else null) }.apply {
            arranging = { dashboard, variables, span -> arrangeAsGrafana(dashboard, variables, span) }
            answer = { panel, context ->
                QueryResult(series("${panel.id} ${context.interpolator.replace(panel.query)} ${context.range}" to listOf(1.0)), TimeWindow(0, context.now.toEpochMilli()))
            }
        }
        val background = StandardTestDispatcher(testScheduler)
        fun open(path: String) = LiveDashboard(
            "abc", path, backgroundScope, source, inFront, onSessionExpired = { expired.isIt = true }, background = background,
            clock = { NOW + testScheduler.currentTime },
        )
        fun pass(ms: Long) {
            advanceTimeBy(ms)
            runCurrent()
        }

        val live = open("d/abc")
        var screen: Job? = null
        /** Like the screen: only what is in the open tab, or the open panel. */
        fun visible() = live.state.value.run {
            openPanel?.let { listOf(it) } ?: layout?.openPanels(collapsed, selectedTabs).orEmpty().map { it.id }
        }
        fun look() {
            screen?.cancel()
            screen = backgroundScope.launch {
                launch { live.state.collect {} }
                visible().forEach { id -> launch { live.panel(id).collect {} } }
            }
        }
        fun step(name: String, action: () -> Unit) {
            log += name
            action()
        }
        val actions = listOf<() -> Unit>(
            { step("refresh") { live.refresh() } },
            { step("reload") { live.reload() } },
            { visible().randomOrNull(random)?.let { step("refresh $it") { live.refreshPanel(it) } } },
            { listOf(TimeRange("now-1h", "now"), TimeRange("now/d", "now/d"), TimeRange("${NOW - HOUR}", "$NOW")).random(random).let { step("range $it") { live.setRange(it) } } },
            { (NOW - random.nextLong(1, 5 * HOUR)).let { step("zoom $it") { live.zoom(it, NOW) } } },
            { step("zoomBack") { live.zoomBack() } },
            { step("zoomOut") { live.zoomOut() } },
            { (if (random.nextBoolean()) 1 else -1).let { step("shift $it") { live.shift(it) } } },
            { listOf("5s", "1m", null).random(random).let { step("every $it") { live.setRefresh(it) } } },
            { hosts.random(random).let { step("host $it") { live.pick("host", Choice.of(it)) } } },
            { listOf("x", "y").random(random).let { step("free $it") { live.pick("free", Choice.of(it)) } } },
            {
                listOf("var-host=b&dtab=two", "from=now-2h&to=now", "viewPanel=3", "var-free=q&from=now-3h&to=now-1h&refresh=1m", "").random(random)
                    .let { step("go $it") { live.go("d/abc?$it") } }
            },
            { step("goBack") { live.goBack() } },
            { visible().randomOrNull(random)?.let { step("open $it") { live.openPanel(it) } } },
            { step("close") { live.openPanel(null) } },
            { step("release") { live.release() } },
            {
                (live.state.value.layout as? Placed.Tabs)?.tabs?.let { tabs ->
                    tabs.random(random).let { step("tab ${it.title}") { live.selectTab(tabs.first().id, it.id) } }
                }
            },
            { step("front ${!inFront.value}") { inFront.value = !inFront.value } },
            { step("offline") { source.failWith = IOException("offline"); if (random.nextBoolean()) source.failLoadWith = IOException("offline") } },
            { step("expired") { source.failWith = UnauthorizedException(); if (random.nextBoolean()) source.failLoadWith = UnauthorizedException() } },
            { step("works") { source.failWith = null; source.failLoadWith = null; if (!expired.isIt) live.retryOffline() } },
            { if (expired.isIt) step("signed in") { source.failWith = null; source.failLoadWith = null; expired.isIt = false; live.resume() } },
            { source.delayMs = listOf(0L, 100L, 3_000L).random(random); source.variableDelayMs = listOf(0L, 100L, 3_000L).random(random) },
        )
        try {
            look()
            repeat(60) {
                actions.random(random)()
                if (random.nextInt(3) > 0) look()
                if (random.nextInt(3) > 0) listOf(1L, 150L, 700L, 6_000L, 400_000L).random(random).let { ms -> log += "+$ms"; pass(ms) }
                val path = live.path()
                assertEquals(path, DashboardAddress.of(path)!!.toPath())
            }

            log += "all is well"
            source.failWith = null
            source.failLoadWith = null
            source.delayMs = 100
            source.variableDelayMs = 100
            inFront.value = true
            if (expired.isIt) live.resume() else live.retryOffline()
            pass(20_000)
            if (live.state.value.problem != null) live.reload()
            live.setRefresh(null)
            pass(20_000)
            look()
            pass(20_000)

            val state = live.state.value
            assertNull(state.problem)
            assertFalse("the dashboard still loads", state.isLoading)
            assertTrue(visible().isNotEmpty())
            visible().forEach { id ->
                val panel = live.panel(id).value
                assertFalse("$id still loads", panel.isLoading)
                assertNull(id, panel.problem)
                val placed = live.placedPanel(id)!!
                assertEquals("${placed.panel.id} ${state.interpolator.replace(placed.panel.query, placed.scoped)} ${state.range}", panel.frames?.single()?.name)
            }

            val again = open(live.path())
            pass(20_000)
            assertEquals(live.path(), again.path())
            val other = again.state.value
            assertEquals(state.range, other.range)
            assertEquals(state.openPanel, other.openPanel)
            assertEquals(state.variables.map { it.choice.values }, other.variables.map { it.choice.values })

            repeat(100) { live.goBack() }
            assertFalse(live.canGoBack.value)
            pass(20_000)
            assertFalse(live.state.value.isLoading)
        } catch (e: Throwable) {
            throw AssertionError("Seed $seed: ${e.message}\n${log.joinToString()}", e)
        }
    }

    @Test
    fun `ends up right whatever happens`() = (1..100).forEach { seed -> runTest { play(seed) } }
}
