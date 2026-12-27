package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.TestSession
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.NumberColumn
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.GridItem
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.LiveDashboard
import io.github.yogevm15.grafana.dashboard.state.OpenDashboards
import java.lang.ref.WeakReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the dashboards on the way back keep, in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenDashboardsTest {
    private val session = TestSession("http://grafana.example.com/".toHttpUrl())

    /** The columns of every answer, as long as anything holds on to them. */
    private val answers = mutableListOf<WeakReference<DoubleArray>>()

    private val source = FakeDashboards { uid ->
        val panels = (1..PANELS).map { queryPanel(it) }
        Dashboard(uid, uid, panels = panels.associateBy { it.key }, layout = Layout.Grid(panels.map { GridItem(it.key, 0, 0, 24, 8) }))
    }.apply {
        delayMs = 1
        answer = { _, context ->
            val values = DoubleArray(100_000).also { answers += WeakReference(it) }
            QueryResult(listOf(Frame("a", "A", listOf(Field("v", FieldType.NUMBER, NumberColumn(values))))), TimeWindow(0, context.now.toEpochMilli()))
        }
    }

    private fun TestScope.open() = OpenDashboards(backgroundScope, MutableStateFlow(true), { _, _, _ -> }, {}) { source }

    private fun held(): Int {
        System.gc()
        return answers.count { it.get() != null }
    }

    /** The work on the data is done on other threads, which don't know about virtual time. */
    private fun TestScope.untilLoaded(live: LiveDashboard) {
        advanceTimeBy(200)
        val end = System.nanoTime() + 10_000_000_000
        while ((1..PANELS).any { i -> live.panel("panel-$i").value.run { isLoading || frames == null } } && System.nanoTime() < end) {
            Thread.sleep(2)
            runCurrent()
        }
    }

    private fun TestScope.look(live: LiveDashboard, then: () -> Unit = {}) {
        val screen = backgroundScope.launch {
            launch { live.state.collect {} }
            for (i in 1..PANELS) launch { live.panel("panel-$i").collect {} }
        }
        untilLoaded(live)
        then()
        untilLoaded(live)
        screen.cancel()
        runCurrent()
    }

    @Test
    fun `only the last dashboards keep their data, and the others get it back`() = runTest {
        val open = open()
        for (page in 1L..10L) {
            val live = open.getOrOpen(page, "d/uid$page", session)!!
            look(live) { live.refresh() }
            advanceTimeBy(10_000)
        }
        assertEquals(10 * 2 * PANELS, answers.size)
        // Two answers for each panel of ten dashboards were 100. This one and the two before it need one each.
        held().let { assertTrue("$it", it <= 3 * PANELS) }
        val first = open.getOrOpen(1, "d/uid1", session)!!
        assertNull(first.panel("panel-1").value.frames)
        look(first)
        assertNotNull(first.panel("panel-1").value.frames)
        assertNotNull(first.state.value.layout)
    }

    @Test
    fun `a dashboard that is left and opened again at once shows its data`() = runTest {
        val open = open()
        look(open.getOrOpen(1, "d/uid1", session)!!)
        for (page in 2L..5L) look(open.getOrOpen(page, "d/uid$page", session)!!)
        val first = open.getOrOpen(1, "d/uid1", session)!!
        look(first)
        assertEquals(1, first.panel("panel-1").value.frames?.size)
    }

    private companion object {
        const val PANELS = 5
    }
}
