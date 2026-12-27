package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.arrange as arrangeAsGrafana
import io.github.yogevm15.grafana.dashboard.load.parseClassic
import io.github.yogevm15.grafana.dashboard.model.AnnotationQuery
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Condition
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.GridItem
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.model.Repeat
import io.github.yogevm15.grafana.dashboard.model.Section
import io.github.yogevm15.grafana.dashboard.model.ShowIf
import io.github.yogevm15.grafana.dashboard.model.Transformation
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.DashboardAddress
import io.github.yogevm15.grafana.dashboard.state.DashboardProblem
import io.github.yogevm15.grafana.dashboard.state.LiveDashboard
import io.github.yogevm15.grafana.dashboard.ui.selectedTab
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.util.TimeRange
import java.io.IOException
import java.net.URLDecoder
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dashboard behind the screen, in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveDashboardTest {
    private val inFront = MutableStateFlow(true)
    private val moves = mutableListOf<Pair<String, String?>>()
    private var expirations = 0

    private fun dashboard(
        vararg panels: Panel, variables: List<Variable> = emptyList(), refresh: String? = null, time: TimeRange = TimeRange("now-6h", "now"),
        annotations: List<AnnotationQuery> = emptyList(), repeat: String? = null, layout: Layout? = null,
    ) = Dashboard(
        "abc", "Web servers", variables = variables, refresh = refresh, time = time, panels = panels.associateBy { it.key }, annotations = annotations,
        layout = layout ?: Layout.Grid(panels.map { GridItem(it.key, 0, 0, 24, 8, repeat?.takeIf { r -> "\$$r" in it.title }?.let(::Repeat)) }),
    )

    private fun TestScope.open(source: FakeDashboards, path: String = "d/abc") = LiveDashboard(
        "abc", path, backgroundScope, source, inFront,
        onMoved = { to, title -> moves += to to title }, onSessionExpired = { expirations++ },
        background = StandardTestDispatcher(testScheduler), clock = { NOW + testScheduler.currentTime },
    )

    /** Shows the dashboard with some of its panels on the screen, until the job ends. */
    private fun TestScope.show(live: LiveDashboard, vararg panels: String, width: Int = 1000) = backgroundScope.launch {
        launch { live.state.collect {} }
        panels.forEach { id ->
            launch { live.panel(id).collect {} }
            live.setPanelWidth(id, width)
        }
    }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun Job.leave(test: TestScope) {
        cancel()
        test.runCurrent()
    }

    @Test
    fun `loads only the panels on the screen, once`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), queryPanel(2)) }
        val live = open(source)
        val screen = show(live, "panel-1")
        pass(50)
        assertNull(live.state.value.dashboard)
        assertTrue(live.state.value.isLoading)
        pass(60)
        assertEquals("Web servers", live.state.value.dashboard?.title)
        assertEquals(listOf(1), source.take())
        assertTrue(live.panel("panel-1").value.isLoading)
        pass(100)
        val panel = live.panel("panel-1").value
        assertFalse(panel.isLoading)
        assertEquals("panel 1", panel.frames?.single()?.name)
        assertEquals(NOW + 100, panel.window.to)
        assertFalse(live.state.value.isLoading)
        assertEquals(6 * HOUR, live.state.value.window.span)

        // Scrolled away and back: at once, or a while later.
        screen.leave(this)
        pass(1_000)
        show(live, "panel-1").also { pass(500) }.leave(this)
        pass(60_000)
        show(live, "panel-1", "panel-2")
        pass(500)
        assertEquals(listOf(2), source.take())
        // As of the same moment as the first one.
        assertEquals(live.panel("panel-1").value.window, live.panel("panel-2").value.window)
    }

    @Test
    fun `goes by the time zone the user prefers, unless the dashboard has one`() = runTest {
        fun zone(own: String?): String {
            val source = FakeDashboards { Dashboard("abc", "Web servers", timezone = own) }.apply { timezone = "Asia/Tokyo" }
            val live = open(source)
            pass(500)
            return live.state.value.zone.id
        }
        assertEquals(listOf("Asia/Tokyo", ZoneId.systemDefault().id, "UTC"), listOf(null, "browser", "utc").map(::zone))
    }

    @Test
    fun `doesn't run queries that were left in a text`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1, type = "text")) }
        val live = open(source)
        show(live, "panel-1")
        pass(500)
        assertEquals(emptyList<Any>(), source.take())
        assertEquals(emptyList<Any>(), live.panel("panel-1").value.frames)
    }

    @Test
    fun `what nobody looks at any more is cancelled after a moment`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1)) }.apply { delayMs = 10_000 }
        val live = open(source)
        val screen = show(live, "panel-1")
        pass(11_000)
        assertEquals(1, source.asked.size)
        screen.leave(this)
        pass(6_000)
        assertFalse(live.panel("panel-1").value.isLoading)
        pass(10_000)
        assertEquals(0, source.finished)
        show(live, "panel-1")
        pass(11_000)
        assertEquals(1, source.finished)
    }

    @Test
    fun `panels that only fly by don't keep the others waiting`() = runTest {
        val source = FakeDashboards { dashboard(*Array(20) { queryPanel(it + 1) }) }.apply { delayMs = 4_000 }
        val live = open(source)
        val screen = show(live)
        pass(4_500)
        for (i in 1..19) show(live, "panel-$i").also { pass(50) }.leave(this)
        show(live, "panel-20")
        pass(2_000)
        assertEquals(listOf("panel-20"), (1..20).map { "panel-$it" }.filter { live.panel(it).value.isLoading })
        pass(5_000)
        assertEquals(1, source.finished)
        screen.leave(this)
    }

    @Test
    fun `a refresh only asks for what is on the screen`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), queryPanel(2)) }
        val live = open(source)
        show(live, "panel-1")
        val gone = show(live, "panel-2")
        pass(500)
        assertEquals(setOf(1, 2), source.take().toSet())
        gone.leave(this)
        live.refresh()
        pass(500)
        assertEquals(listOf(1), source.take())
        assertFalse(live.state.value.isLoading)
        // Back a moment later, as after a turn of the phone.
        show(live, "panel-2")
        pass(500)
        assertEquals(listOf(2), source.take())
    }

    @Test
    fun `nothing loads while the app is in the background`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), refresh = "10s") }
        val live = open(source)
        show(live, "panel-1")
        pass(300)
        assertEquals(listOf(1), source.take())
        assertEquals("10s", live.state.value.refresh)
        pass(10_200)
        assertEquals(listOf(1), source.take())
        // The next one counts from when this one was done.
        pass(9_700)
        assertEquals(emptyList<Int>(), source.take())
        pass(300)
        assertEquals(listOf(1), source.take())
        pass(200)

        inFront.value = false
        pass(3_600_000)
        assertEquals(emptyList<Int>(), source.take())
        inFront.value = true
        runCurrent()
        assertEquals("overdue", listOf(1), source.take())
        pass(200)
        assertEquals(NOW + testScheduler.currentTime - 200, live.state.value.window.to)
    }

    @Test
    fun `loads again after a long absence, unless that changes nothing`() = runTest {
        fun asked(away: Long, time: TimeRange = TimeRange("now-6h", "now"), refresh: String? = null): List<Int> {
            val source = FakeDashboards { dashboard(queryPanel(1), refresh = refresh, time = time) }
            val live = open(source)
            val screen = show(live, "panel-1")
            pass(500)
            source.take()
            inFront.value = false
            pass(away)
            inFront.value = true
            pass(500)
            // Once, and as of now.
            if (time.to == "now" && source.asked.isNotEmpty()) assertTrue(live.state.value.window.to > NOW + testScheduler.currentTime - 1_000)
            screen.cancel()
            return source.take()
        }
        assertEquals(listOf(1), asked(6 * 60_000))
        assertEquals("only a short while", emptyList<Int>(), asked(4 * 60_000))
        assertEquals("a time that has passed stays as it is", emptyList<Int>(), asked(HOUR, TimeRange("1700000000000", "1700003600000")))
        assertEquals("not due yet", emptyList<Int>(), asked(6 * 60_000, refresh = "1h"))
        assertEquals("not twice", listOf(1), asked(6 * 60_000, refresh = "1m"))
    }

    @Test
    fun `loads again when it was behind another screen for long`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1)) }
        val live = open(source)
        val screen = show(live, "panel-1")
        pass(500)
        screen.leave(this)
        pass(HOUR)
        source.take()
        show(live, "panel-1")
        pass(500)
        assertEquals(listOf(1), source.take())
        assertTrue(live.state.value.window.to > NOW + HOUR)
    }

    @Test
    fun `auto refresh can be changed and switched off`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), refresh = "10s") }
        val live = open(source)
        show(live, "panel-1")
        pass(300)
        live.setRefresh(null)
        assertNull(live.state.value.refresh)
        assertTrue(moves.last().first.contains("refresh="))
        pass(60_000)
        assertEquals(1, source.asked.size)
        live.setRefresh("1m")
        pass(500)
        assertEquals("it was due", 2, source.asked.size)
        listOf("auto", "live", "").forEach {
            assertNull(open(FakeDashboards { dashboard(refresh = it) }).also { pass(200) }.state.value.refresh)
        }
    }

    @Test
    fun `a refresh gives all panels the same new time, and keeps the old data meanwhile`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), queryPanel(2)) }
        val live = open(source)
        show(live, "panel-1", "panel-2")
        pass(5_000)
        source.take()
        live.refresh()
        runCurrent()
        assertTrue(live.state.value.isLoading)
        val during = live.panel("panel-1").value
        assertTrue(during.isLoading)
        assertNotNull(during.frames)
        pass(50)
        // A second one takes the place of the first.
        live.refresh()
        pass(300)
        assertEquals(listOf(1, 2, 1, 2), source.asked.map { it.panel })
        assertEquals(4, source.finished)
        assertEquals(1, source.asked.takeLast(2).map { it.context.now }.toSet().size)
        assertEquals(NOW + 5_050, live.panel("panel-2").value.window.to)
        source.take()
        live.refreshPanel("panel-2")
        pass(300)
        assertEquals(listOf(2), source.take())
    }

    @Test
    fun `zooms in and back`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1)) }
        val live = open(source)
        show(live, "panel-1")
        pass(300)
        source.take()
        live.zoom(NOW - HOUR, NOW)
        assertEquals(TimeWindow(NOW - HOUR, NOW), live.state.value.window)
        assertTrue(live.state.value.canZoomBack)
        pass(300)
        live.zoom(NOW - HOUR / 2, NOW)
        live.zoom(5, 5)
        pass(300)
        assertEquals(listOf(1, 1), source.take())
        live.zoomBack()
        assertEquals(TimeRange("${NOW - HOUR}", "$NOW"), live.state.value.range)
        pass(1)
        assertFalse("what was there before is still there", live.panel("panel-1").value.isLoading)
        assertEquals(emptyList<Int>(), source.take())
        live.zoomBack()
        assertEquals(TimeRange("now-6h", "now"), live.state.value.range)
        assertFalse(live.state.value.canZoomBack)
        live.zoomBack()
        pass(300)
        assertEquals(listOf(1), source.take())

        live.zoom(NOW - HOUR, NOW)
        live.setRange(TimeRange.last(1, 'h'))
        assertFalse(live.state.value.canZoomBack)
    }

    @Test
    fun `moves the time range`() = runTest {
        val live = open(FakeDashboards { dashboard() })
        pass(200)
        live.zoomOut()
        assertEquals(TimeRange("now-12h", "now"), live.state.value.range)
        live.shift(-1)
        assertEquals(TimeWindow(NOW + 200 - 18 * HOUR, NOW + 200 - 6 * HOUR), live.state.value.window)
        live.shift(1)
        live.shift(1)
        assertEquals("not into the future", TimeWindow(NOW + 200 - 12 * HOUR, NOW + 200), live.state.value.window)
        live.setRange(TimeRange("${NOW - 4 * HOUR}", "${NOW - 2 * HOUR}"))
        live.zoomOut()
        assertEquals(TimeWindow(NOW + 200 - 4 * HOUR, NOW + 200).span, live.state.value.window.span)
        assertEquals(TimeWindow(NOW - 5 * HOUR, NOW - HOUR), live.state.value.window)
    }

    @Test
    fun `a new width asks again only when it's a very different one`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), queryPanel(2, options = QueryOptions(maxDataPoints = 50))) }
        val live = open(source)
        show(live, "panel-1", "panel-2", width = 1000)
        pass(500)
        assertEquals(listOf(1000, 1000), source.asked.map { it.context.widthPx })
        source.take()
        live.setPanelWidth("panel-1", 1400)
        live.setPanelWidth("panel-1", 0)
        pass(500)
        assertEquals(emptyList<Int>(), source.take())
        live.setPanelWidth("panel-1", 2400)
        live.setPanelWidth("panel-2", 2400)
        pass(500)
        assertEquals(listOf(1), source.take())
        live.setPanelWidth("panel-1", 1000)
        pass(500)
        assertEquals("the phone was turned back", emptyList<Int>(), source.take())
    }

    @Test
    fun `picking a value loads what uses it`() = runTest {
        val source = FakeDashboards {
            dashboard(
                queryPanel(1, "up{h=\"\$host\"}"), queryPanel(2), queryPanel(3, "x{d=~\"\${disk:regex}\"}"), queryPanel(4, title = "On [[host]]"),
                variables = listOf(queryVariable("host", "a"), queryVariable("disk", "sda", "disks(\$host)")),
            )
        }
        val live = open(source)
        show(live, "panel-1", "panel-2", "panel-3", "panel-4")
        pass(150)
        assertEquals("the others wait for the variables", listOf(2), source.take())
        pass(500)
        assertEquals(setOf(1, 3, 4), source.take().toSet())
        live.pick("host", Choice.of("b"))
        runCurrent()
        assertEquals("b", live.state.value.variables[0].choice.values.single())
        assertEquals(listOf(1, 4), source.asked.map { it.panel })
        assertEquals("b", source.asked[0].query)
        assertTrue("its variable is loading", live.panel("panel-3").value.isLoading)
        source.take()
        pass(300)
        assertEquals(listOf(3), source.take())
        assertEquals("disk of b", live.state.value.variables[1].choice.values.single())
        // The values before are still known.
        live.pick("host", Choice.of("a"))
        pass(1)
        assertFalse(live.panel("panel-1").value.isLoading)
        assertEquals(emptyList<Int>(), source.take())
    }

    @Test
    fun `quick picks don't lose what the first one started`() = runTest {
        val source = FakeDashboards {
            dashboard(
                queryPanel(1, "\$host \$disk \$zone"),
                variables = listOf(queryVariable("host", "a"), queryVariable("disk", "sda", "disks(\$host)"), queryVariable("zone", "eu")),
            )
        }
        val live = open(source)
        show(live, "panel-1")
        pass(500)
        source.take()
        live.pick("host", Choice.of("b"))
        live.pick("host", Choice.of("c"))
        pass(50)
        live.pick("zone", Choice.of("us"))
        pass(500)
        assertEquals(listOf("c", "disk of c", "us"), live.state.value.variables.map { it.choice.values.single() })
        assertEquals(1, source.take().size)
    }

    @Test
    fun `variables that depend on the time load whenever it moves on`() = runTest {
        val source = FakeDashboards {
            dashboard(queryPanel(1, "\$host"), queryPanel(2), variables = listOf(queryVariable("host", "a", refresh = Variable.Refresh.ON_TIME_CHANGE)))
        }
        val live = open(source)
        show(live, "panel-1", "panel-2")
        pass(500)
        source.take()
        live.refresh()
        pass(500)
        assertEquals("the last hours are others now", listOf("all", "timed"), source.variableLoads)
        source.take()
        live.setRange(TimeRange("$NOW", "${NOW + HOUR}"))
        pass(50)
        assertEquals("only the panel without the variable goes ahead", listOf(2), source.take())
        pass(300)
        assertEquals(listOf(1), source.take())
        assertEquals(listOf("all", "timed", "timed"), source.variableLoads)
        live.refresh()
        pass(500)
        assertEquals("a fixed range stays the same", 3, source.variableLoads.size)
    }

    @Test
    fun `repeated panels keep their data when values come and go`() = runTest {
        val source = FakeDashboards {
            dashboard(queryPanel(1, "\$host", title = "CPU by \$host"), variables = listOf(queryVariable("host", "a")), repeat = "host")
        }
        val live = open(source, "d/abc?var-host=a&var-host=b&viewPanel=b\$panel-1")
        pass(150)
        assertNull("the values may still change", live.state.value.layout)
        pass(100)
        assertEquals(listOf("panel-1/a", "panel-1/b"), live.state.value.panelIds)
        assertEquals("panel-1/b", live.state.value.openPanel)
        show(live, "panel-1/a", "panel-1/b")
        pass(300)
        assertEquals(listOf("a", "b"), source.asked.map { it.query })
        source.take()
        live.pick("host", Choice(listOf(Option("b", "b"), Option("c", "c"))))
        pass(300)
        assertEquals(emptyList<Int>(), source.take())
        assertEquals(listOf("panel-1/b", "panel-1/c"), live.state.value.panelIds)
        assertEquals("panel-1/b", live.state.value.openPanel)
        live.pick("host", Choice.of("c"))
        pass(1)
        assertNull("it's gone", live.state.value.openPanel)
    }

    private val io.github.yogevm15.grafana.dashboard.state.DashboardState.panelIds
        get() = (layout as io.github.yogevm15.grafana.dashboard.load.Placed.Grid).panels.map { it.id }

    @Test
    fun `a query with a condition runs when its value is picked`() = runTest {
        val always = queryPanel(1).queries.single()
        val sometimes = PanelQuery("B", false, null, always.model, ShowIf(listOf(Condition.VariableIs("host", "equals", "b"))))
        val panel = queryPanel(1).run { Panel(key, id, type, title, dataSource = dataSource, queries = listOf(always, sometimes)) }
        val source = FakeDashboards { dashboard(panel, variables = listOf(queryVariable("host", "a"))) }.apply { arranging = ::arrangeAsGrafana }
        val live = open(source)
        show(live, "panel-1")
        pass(500)
        assertEquals(1, live.placedPanel("panel-1")!!.panel.queries.size)
        assertEquals(listOf(1), source.take())
        live.pick("host", Choice.of("b"))
        pass(500)
        assertEquals(2, live.placedPanel("panel-1")!!.panel.queries.size)
        assertEquals(listOf(1), source.take())
    }

    @Test
    fun `a panel that reuses the data of another waits for it`() = runTest {
        fun reuse(id: Int, from: Int) = queryPanel(id, dataSource = "-- Dashboard --", model = JSONObject().put("panelId", from))
        val source = FakeDashboards { dashboard(queryPanel(1), reuse(2, 1), reuse(3, 9), reuse(4, 5), reuse(5, 4)) }
        source.answer = { panel, context ->
            val from = panel.queries.single().model.optInt("panelId")
            val frames = if (from > 0) context.otherPanel(from, true) else series("own" to listOf(1.0))
            QueryResult(frames.orEmpty(), TimeWindow(0, 1), if (frames == null) QueryProblem.DataSourceMissing("panel $from") else null)
        }
        val live = open(source)
        // The first one isn't on the screen.
        show(live, "panel-2", "panel-3", "panel-4")
        pass(1_000)
        assertEquals("own", live.panel("panel-2").value.frames?.single()?.name)
        assertEquals(QueryProblem.DataSourceMissing("panel 9"), live.panel("panel-3").value.problem)
        assertEquals("no way out", QueryProblem.DataSourceMissing("panel 5"), live.panel("panel-4").value.problem)
        assertEquals(listOf(1, 2, 3, 4), source.take().sorted())
        live.refreshPanel("panel-2")
        pass(1_000)
        assertEquals(listOf(1, 2), source.take().sorted())
    }

    @Test
    fun `failed queries keep what was there`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1, "\$host"), variables = listOf(queryVariable("host", "a"))) }
        val live = open(source)
        show(live, "panel-1")
        pass(500)
        source.failWith = IOException("gone")
        live.refresh()
        pass(300)
        live.panel("panel-1").value.run {
            assertEquals(QueryProblem.Offline, problem)
            assertEquals("panel 1", frames?.single()?.name)
            assertFalse(isLoading)
        }
        source.failWith = IllegalStateException("too many series")
        live.pick("host", Choice.of("b"))
        pass(300)
        live.panel("panel-1").value.run {
            assertEquals(QueryProblem.Failed("too many series"), problem)
            assertEquals("not the values of another host", 0, frames?.size)
        }
        source.failWith = null
        live.refreshPanel("panel-1")
        pass(300)
        assertNull(live.panel("panel-1").value.problem)
        source.failWith = IOException("gone")
        live.refresh()
        pass(300)
        source.failWith = null
        live.retryOffline()
        pass(300)
        assertNull(live.panel("panel-1").value.problem)
    }

    @Test
    fun `transformations run on the result and tell what is missing`() = runTest {
        val panel = queryPanel(1).run {
            Panel(key, id, type, title, dataSource = dataSource, queries = queries, transformations = listOf(
                Transformation("double", JSONObject()), Transformation("off", JSONObject(), isDisabled = true), Transformation("notes", JSONObject(), topic = "annotations"),
            ))
        }
        val live = LiveDashboard(
            "abc", "d/abc", backgroundScope, FakeDashboards { dashboard(panel) }, inFront,
            transform = { frames, list, _ -> (frames + frames) to list.map { it.id } },
            background = StandardTestDispatcher(testScheduler), clock = { NOW },
        )
        show(live, "panel-1")
        pass(500)
        assertEquals(2, live.panel("panel-1").value.frames?.size)
        assertEquals(listOf("double"), live.panel("panel-1").value.missingTransformations)
    }

    @Test
    fun `says why a dashboard can't be shown, and keeps the last one`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1)) }
        val problems = mapOf(
            HttpStatusException(404, "gone") to DashboardProblem.NotFound,
            HttpStatusException(403, "no") to DashboardProblem.NoPermission,
            HttpStatusException(500, "broken") to DashboardProblem.Unreadable("broken"),
        )
        val live = open(source.apply { failLoadWith = IOException() })
        pass(200)
        assertTrue(live.state.value.problem is DashboardProblem.Offline)
        problems.forEach { (cause, problem) ->
            source.failLoadWith = cause
            live.reload()
            assertNull(live.state.value.problem)
            pass(200)
            assertEquals(problem, live.state.value.problem)
        }
        source.failLoadWith = null
        live.reload()
        pass(200)
        assertNull(live.state.value.problem)
        source.failLoadWith = IOException()
        live.reload()
        pass(200)
        assertNotNull(live.state.value.dashboard)
        assertTrue(live.state.value.problem is DashboardProblem.Offline)
        source.failLoadWith = null
        live.retryOffline()
        pass(200)
        assertNull(live.state.value.problem)
    }

    @Test
    fun `a remembered dashboard shows at once and loads its data when the new one is there`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), queryPanel(2)) }.apply { remembered = dashboard(queryPanel(1)) }
        val live = open(source)
        show(live, "panel-1")
        runCurrent()
        assertEquals(listOf("panel-1"), live.state.value.panelIds)
        assertTrue(live.panel("panel-1").value.isLoading)
        pass(300)
        assertEquals(listOf("panel-1", "panel-2"), live.state.value.panelIds)
        assertEquals(listOf(1), source.take())

        val quick = open(source)
        quick.go("d/abc?var-x=1")
        pass(300)
        assertEquals(listOf("panel-1", "panel-2"), quick.state.value.panelIds)

        source.failLoadWith = IOException()
        val offline = open(source)
        show(offline, "panel-1")
        pass(300)
        assertTrue(offline.state.value.problem is DashboardProblem.Offline)
        assertEquals("the panels say so themselves", listOf(1), source.take())
    }

    @Test
    fun `what is picked on a remembered dashboard counts, what was saved with it doesn't`() = runTest {
        fun saved(host: String, zone: String) = dashboard(queryPanel(1, "\$host \$zone"), variables = listOf(queryVariable("host", host), queryVariable("zone", zone)))
        val source = FakeDashboards { saved("new", "new") }.apply { remembered = saved("old", "old") }
        val live = open(source)
        live.pick("zone", Choice.of("eu"))
        runCurrent()
        assertFalse(live.path().contains("old"))
        pass(500)
        assertEquals(listOf("new", "eu"), live.state.value.variables.map { it.choice.values.single() })
    }

    @Test
    fun `goes on after signing in again`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1)) }.apply { failLoadWith = UnauthorizedException() }
        val live = open(source)
        show(live, "panel-1")
        pass(200)
        assertEquals(1, expirations)
        assertNull(live.state.value.problem)
        source.failLoadWith = null
        live.resume()
        pass(300)
        assertNotNull(live.panel("panel-1").value.frames)

        source.failWith = UnauthorizedException()
        live.refresh()
        pass(300)
        assertEquals(2, expirations)
        assertFalse(live.panel("panel-1").value.isLoading)
        source.failWith = null
        live.resume()
        pass(300)
        assertNull(live.panel("panel-1").value.problem)
        assertFalse(live.state.value.isLoading)
    }

    @Test
    fun `annotations and alerts come with the time range`() = runTest {
        val query = AnnotationQuery("Deploys", isEnabled = true, isHidden = false, color = null, isBuiltIn = false, dataSource = null, query = JSONObject())
        val source = FakeDashboards { dashboard(queryPanel(1), annotations = listOf(query)) }.apply { alerts = mapOf(1 to "alerting") }
        val own = Annotation(NOW, NOW, "Own", "", emptyList(), null, "Panel 1")
        source.answer = { _, _ -> QueryResult(emptyList(), TimeWindow(0, 1), annotations = listOf(own)) }
        val live = open(source)
        show(live, "panel-1")
        pass(500)
        assertEquals(listOf("Deploys"), live.state.value.annotations.map { it.title })
        assertEquals("only for this panel", listOf(own), live.panel("panel-1").value.annotations)
        assertEquals("alerting", live.panel("panel-1").value.alertState)
        live.setAnnotations("Deploys", false)
        pass(500)
        assertEquals(mapOf("Deploys" to false), live.state.value.annotationSwitches)
        assertEquals(0, live.state.value.annotations.size)
        source.alerts = emptyMap()
        live.refresh()
        pass(500)
        assertNull(live.panel("panel-1").value.alertState)
    }

    @Test
    fun `its state is its address`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), queryPanel(3), variables = listOf(queryVariable("host", "a"), queryVariable("q", "x"))) }
        val path = "d/abc/old-name?from=now-1h&to=now&timezone=utc&refresh=30s&var-host=a%26b&var-host=c&viewPanel=3&kiosk=true"
        val live = open(source, path)
        assertEquals("before anything is loaded", listOf("a&b", "c"), DashboardAddress.of(live.path())?.variables?.get("host"))
        pass(500)
        live.state.value.run {
            assertEquals(TimeRange("now-1h", "now"), range)
            assertEquals("30s", refresh)
            assertEquals("UTC", zone.id)
            assertEquals("panel-3", openPanel)
        }
        val expected = "d/abc/web-servers?from=now-1h&to=now&timezone=utc&refresh=30s&var-host=a%26b&var-host=c&var-q=x&viewPanel=panel-3"
        assertEquals(expected to "Web servers", moves.last())
        val again = open(source, expected)
        pass(500)
        assertEquals(expected, again.path())

        live.openPanel(null)
        live.setRefresh(null)
        live.zoom(NOW - HOUR, NOW)
        live.pick("host", Choice.of("d"))
        pass(500)
        assertEquals("d/abc/web-servers?from=${NOW - HOUR}&to=$NOW&timezone=utc&var-host=d&var-q=x", moves.last().first)
        val count = moves.size
        live.refresh()
        pass(500)
        assertEquals("nothing to tell", count, moves.size)
    }

    @Test
    fun `finds panels however the address names them`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), queryPanel(2, title = "by \$host"), variables = listOf(queryVariable("host", "a"))) }
        mapOf(
            "panel-1" to "panel-1", "1" to "panel-1", "2" to "panel-2/a", "panel-2-clone-1" to "panel-2/a", "b\$panel-2" to "panel-2/b",
            "panel-9" to null,
        ).forEach { (address, id) ->
            val live = open(source, "d/abc?var-host=a&var-host=b&viewPanel=${address.replace("$", "%24")}")
            pass(500)
            assertEquals(address, id, live.state.value.openPanel)
        }
        val live = open(source, "d/abc?var-host=a&var-host=b")
        pass(500)
        val second = live.placedPanel("panel-2/b")!!
        assertTrue(URLDecoder.decode(live.path(second), "UTF-8").endsWith("viewPanel=b\$panel-2"))
        assertNull(live.state.value.openPanel)
    }

    @Test
    fun `follows a link to itself and back`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1, "\$host"), queryPanel(2), variables = listOf(queryVariable("host", "a"), queryVariable("q", "x"))) }
        val live = open(source)
        show(live, "panel-1", "panel-2")
        pass(500)
        source.take()
        assertFalse(live.canGoBack.value)
        live.go("d/abc/web?var-host=b&viewPanel=2")
        pass(500)
        assertEquals(1, source.loads)
        assertEquals("only what is different", listOf(1), source.take())
        assertEquals("panel-2", live.state.value.openPanel)
        assertEquals(listOf("b", "x"), live.state.value.variables.map { it.choice.values.single() })
        live.go("d/abc?from=now-1h&to=now")
        pass(500)
        assertEquals(TimeRange("now-1h", "now"), live.state.value.range)
        assertNull(live.state.value.openPanel)
        live.goBack()
        live.goBack()
        pass(500)
        assertFalse(live.canGoBack.value)
        assertEquals(TimeRange("now-6h", "now"), live.state.value.range)
        assertEquals(listOf("a", "x"), live.state.value.variables.map { it.choice.values.single() })
    }

    @Test
    fun `back from a link that was followed before the variables were known`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), variables = listOf(queryVariable("host", "a"))) }.apply { variableDelayMs = 5_000 }
        val live = open(source)
        pass(500)
        live.go("d/abc?var-host=b")
        pass(6_000)
        assertEquals("b", live.state.value.variables.single().choice.values.single())
        live.goBack()
        pass(6_000)
        assertEquals("a", live.state.value.variables.single().choice.values.single())
    }

    @Test
    fun `back from a link to another tab shows the first one again`() = runTest {
        val source = FakeDashboards {
            dashboard(
                queryPanel(1), queryPanel(2), layout = Layout.Tabs(listOf(1, 2).map { Section("Tab $it", Layout.Grid(listOf(GridItem("panel-$it", 0, 0, 24, 8)))) }),
            )
        }.apply { arranging = { dashboard, variables, span -> arrangeAsGrafana(dashboard, variables, span) } }
        val live = open(source)
        pass(500)
        val first = live.path()
        live.go("d/abc?dtab=tab-2&refresh=30s&timezone=utc")
        pass(500)
        assertTrue(live.path(), "dtab=tab-2" in live.path())
        live.goBack()
        pass(500)
        assertEquals(first, live.path())
        assertNull(live.state.value.refresh)
    }

    @Test
    fun `tabs have the names that Grafana gives them in the address`() = runTest {
        val titles = listOf("Overview", "Disk & I/O", "רשת", "CPU", "CPU")
        val source = FakeDashboards {
            dashboard(queryPanel(1), layout = Layout.Tabs(titles.map { Section(it, Layout.Grid(listOf(GridItem("panel-1", 0, 0, 24, 8)))) }))
        }.apply { arranging = { dashboard, variables, span -> arrangeAsGrafana(dashboard, variables, span) } }
        fun LiveDashboard.tab() = (state.value.layout as Placed.Tabs).tabs.let { selectedTab(it, state.value.selectedTabs) }
        mapOf("disk-io" to 1, "רשת" to 2, "CPU" to 3, "CPU__2" to 4).forEach { (name, index) ->
            val live = open(source)
            pass(500)
            val tabs = (live.state.value.layout as Placed.Tabs).tabs
            live.selectTab(tabs[0].id, tabs[index].id)
            assertEquals(name, DashboardAddress.of(live.path())!!.tab)
            val again = open(source, live.path())
            pass(500)
            assertEquals(name, index, again.tab())
        }
        // Since 13.1 the web says it in full.
        assertEquals(1, open(source, "d/abc?dtab=Disk-%26-I%2FO").also { pass(500) }.tab())
        assertEquals(0, open(source, "d/abc?dtab=gone").also { pass(500) }.tab())
    }

    @Test
    fun `a week starts on Sunday, or as the dashboard says`() = runTest {
        // NOW is a Sunday.
        mapOf("" to "2026-12-27", ""","weekStart":"browser" """ to "2026-12-27", ""","weekStart":"monday" """ to "2026-12-21").forEach { (setting, start) ->
            val json = JSONObject("""{"title":"T","timezone":"utc","time":{"from":"now/w","to":"now"}$setting}""")
            val live = open(FakeDashboards { parseClassic("abc", json) })
            pass(500)
            assertEquals("${start}T00:00:00Z", Instant.ofEpochMilli(live.state.value.window.from).toString())
        }
    }

    @Test
    fun `goes on refreshing when the phone's clock is set back`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), refresh = "10s") }
        var offset = 0L
        val live = LiveDashboard(
            "abc", "d/abc", backgroundScope, source, inFront, background = StandardTestDispatcher(testScheduler),
            clock = { NOW + offset + testScheduler.currentTime },
        )
        show(live, "panel-1")
        pass(1_000)
        inFront.value = false
        pass(10_000)
        offset = -HOUR
        source.take()
        inFront.value = true
        pass(11_000)
        assertEquals(listOf(1), source.take())
    }

    @Test
    fun `a panel loads again for what All is made from`() = runTest {
        val all = queryVariable("host", "x").copy(current = Choice.of(Choice.ALL), includeAll = true, allValue = "\$zone.*")
        val source = FakeDashboards { dashboard(queryPanel(1, "\$host"), queryPanel(2), variables = listOf(all, queryVariable("zone", "eu"))) }
        val live = open(source)
        show(live, "panel-1", "panel-2")
        pass(500)
        source.take()
        live.pick("zone", Choice.of("us"))
        pass(500)
        assertEquals(listOf(1), source.take())
    }

    @Test
    fun `opens the queries of a panel in Explore`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1, "up{h=\"\$host\"}[\$__rate_interval]"), queryPanel(2).let { Panel("panel-2", 2, "text", "Text") }, variables = listOf(queryVariable("host", "a"))) }
        val live = open(source)
        pass(500)
        var path: String? = null
        backgroundScope.launch { path = live.explorePath(live.placedPanel("panel-1")!!, 1) }
        pass(1)
        val pane = JSONObject(URLDecoder.decode(path!!.substringAfter("panes="), "UTF-8")).getJSONObject("a")
        assertEquals("prom", pane.getString("datasource"))
        assertEquals("up{h=\"a\"}[\$__rate_interval]", pane.getJSONArray("queries").getJSONObject(0).getString("expr"))
        assertEquals("now-6h", pane.getJSONObject("range").getString("from"))
        backgroundScope.launch { path = live.explorePath(live.placedPanel("panel-2")!!, 1) }
        pass(1)
        assertNull(path)
    }

    @Test
    fun `a panel that streams goes on while someone looks at it`() = runTest {
        var streams = 0
        val source = FakeDashboards { dashboard(queryPanel(1), queryPanel(2, dataSource = "-- Dashboard --", model = JSONObject().put("panelId", 1))) }
        fun result(value: Double, updates: Flow<QueryResult>? = null) = QueryResult(series("v" to listOf(value)), TimeWindow(0, 1), updates = updates)
        val feed = flow {
            streams++
            try {
                while (true) {
                    delay(250)
                    emit(result(testScheduler.currentTime.toDouble()))
                }
            } finally {
                streams--
            }
        }
        source.answer = { panel, context ->
            if (panel.id == 1) result(0.0, feed) else QueryResult(context.otherPanel(1, true).orEmpty(), TimeWindow(0, 1))
        }
        fun LiveDashboard.last(id: String) = panel(id).value.frames?.single()?.fields?.last()?.values?.last()
        val live = open(source)
        val both = show(live, "panel-1", "panel-2")
        pass(2_000)
        assertTrue(live.panel("panel-1").value.isStreaming && live.panel("panel-2").value.isStreaming)
        assertEquals(1, streams)
        val one = live.last("panel-1") as Double
        assertTrue(one > 0)
        pass(1_000)
        assertEquals(one + 1_000, live.last("panel-1"))
        assertTrue("the other panel goes along", live.last("panel-2") as Double > one)
        assertEquals("only asked for once", listOf(1), source.take().filter { it == 1 })
        assertFalse(live.state.value.isLoading)

        both.leave(this)
        pass(10_000)
        assertEquals("nobody looks", 0, streams)
        val stopped = live.last("panel-1")
        pass(10_000)
        assertEquals(stopped, live.last("panel-1"))
        // It goes on from there, and only the reusing panel is enough to keep it going.
        show(live, "panel-2")
        pass(2_000)
        assertEquals(1, streams)
        assertTrue(live.last("panel-2") as Double > stopped as Double)
        inFront.value = false
        pass(10_000)
        assertEquals(0, streams)
    }

    @Test
    fun `a stream waits for its first rows and may end with the session`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1)) }
        source.answer = { _, _ ->
            QueryResult(emptyList(), TimeWindow(0, 1), updates = flow {
                delay(1_000)
                emit(QueryResult(series("v" to listOf(1.0)), TimeWindow(0, 2)))
                delay(1_000)
                throw UnauthorizedException()
            })
        }
        val live = open(source)
        show(live, "panel-1")
        pass(1_000)
        assertNull("not empty, only quiet", live.panel("panel-1").value.frames)
        pass(1_000)
        assertEquals(1, live.panel("panel-1").value.frames?.size)
        pass(3_000)
        assertEquals(1, expirations)
        assertEquals(1, live.panel("panel-1").value.frames?.size)
    }

    @Test
    fun `does nothing after it's closed`() = runTest {
        val source = FakeDashboards { dashboard(queryPanel(1), refresh = "5s") }
        val live = open(source)
        show(live, "panel-1")
        pass(50)
        live.close()
        pass(60_000)
        assertEquals(0, source.asked.size)
        val second = open(source)
        show(second, "panel-1")
        pass(500)
        second.close()
        source.take()
        second.refresh()
        second.reload()
        pass(60_000)
        assertEquals(emptyList<Int>(), source.take())
        assertNotNull(second.panel("panel-1").value.frames)
    }

    @Test
    fun `knows which pages are native`() {
        listOf("d/abc", "d/abc/web?from=now-1h&viewPanel=2").forEach { assertTrue(it, GrafanaUrls.isNativeDashboard(it)) }
        listOf("d/abc?editview=settings", "d/abc?editPanel=2", "dashboard/new", "dashboard/snapshot/x", "public-dashboards/x", "explore", "", "d/")
            .forEach { assertFalse(it, GrafanaUrls.isNativeDashboard(it)) }
    }
}
