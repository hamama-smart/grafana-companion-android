package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.TestSession
import io.github.yogevm15.grafana.dashboard.frame.LiveBuffer
import io.github.yogevm15.grafana.dashboard.frame.parseFrame
import io.github.yogevm15.grafana.dashboard.frame.parseLabels
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.LiveClient
import io.github.yogevm15.grafana.dashboard.query.LiveEvent
import io.github.yogevm15.grafana.dashboard.query.LiveFeeds
import io.github.yogevm15.grafana.dashboard.query.PanelQueryRunner
import io.github.yogevm15.grafana.dashboard.query.QueryContext
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.query.parseCsv
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val FIELDS = """{"fields":[{"name":"Time","type":"time"},{"name":"Value","type":"number"}]}"""
private fun rows(vararg rows: Pair<Long, Double?>) = """{"values":[${rows.map { it.first }},${rows.map { it.second }}]}"""

/** Data that keeps coming in, in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTest {
    // The rows

    private fun LiveBuffer.push(text: String) = push(JSONObject(text))
    private fun LiveBuffer.table(most: Int = 1000, span: Long? = null) = frame("A", most, span)!!.fields.associate { f -> f.name + f.labels.values.joinToString("") to f.values }

    @Test
    fun `rows are added to the fields that came first`() {
        val buffer = LiveBuffer()
        assertNull(buffer.frame("A", 10, null))
        buffer.push("""{"schema":$FIELDS}""")
        assertEquals(0, buffer.frame("A", 10, null)!!.rows)
        buffer.push("""{"data":${rows(1L to 1.0, 2L to null)}}""")
        buffer.push("""{"data":{"values":[[3],[null]],"entities":[null,{"Inf":[0]}]}}""")
        buffer.push("""{"data":{"values":[[4]]}}""")
        assertEquals(mapOf("Time" to listOf(1L, 2L, 3L), "Value" to listOf(1.0, null, Double.POSITIVE_INFINITY)), buffer.table())
        assertEquals(listOf(2L, 3L), buffer.table(most = 2)["Time"])
        assertEquals(listOf(2L, 3L), buffer.table(span = 1)["Time"])
        assertEquals(setOf("Value"), buffer.frame("A", 10, null, setOf("Value"))!!.fields.map { it.name }.toSet())
    }

    @Test
    fun `new fields keep the old rows, and a buffer without fields guesses them`() {
        val buffer = LiveBuffer()
        buffer.push("""{"schema":$FIELDS,"data":${rows(1L to 1.0)}}""")
        buffer.push("""{"schema":{"fields":[{"name":"Time","type":"time"},{"name":"Other","type":"string"},{"name":"Value","type":"number"}]},"data":{"values":[[2],["x"],[2]]}}""")
        assertEquals(mapOf("Time" to listOf(1L, 2L), "Other" to listOf(null, "x"), "Value" to listOf(1.0, 2.0)), buffer.table())
        val bare = LiveBuffer()
        bare.push("""{"data":{"values":[[1700000000000],[5],["a"]]}}""")
        assertEquals(mapOf("Time" to listOf(1_700_000_000_000L), "Field 1" to listOf(5.0), "Field 2" to listOf("a")), bare.table())
    }

    @Test
    fun `labels in the first column make a series each`() {
        val buffer = LiveBuffer()
        buffer.push("""{"schema":{"fields":[{"name":"labels","type":"string"},{"name":"Time","type":"time"},{"name":"Value","type":"number"}]}}""")
        buffer.push("""{"data":{"values":[["s=A,x=1","s=B,x=1"],[10,10],[1,2]]}}""")
        buffer.push("""{"data":{"values":[["s=C","s=A,x=1"],[20,10],[4,3]]}}""")
        assertEquals(mapOf("Time" to listOf(10L, 10L, 20L), "ValueA1" to listOf(1.0, 3.0, null), "ValueB1" to listOf(2.0, null, null), "ValueC" to listOf(null, null, 4.0)), buffer.table())
        assertEquals(mapOf("a" to "b, c", "d" to "e"), parseLabels("""{a="b, c", d="e"}"""))
        assertEquals(mapOf("name" to "cpu"), parseLabels("cpu"))
        assertEquals(emptyMap<String, String>(), parseLabels(""))
    }

    @Test
    fun `only what is needed is kept`() {
        val buffer = LiveBuffer().apply { keep(100, 1_000_000); keep(50, null) }
        buffer.push("""{"schema":$FIELDS}""")
        repeat(1000) { buffer.push("""{"data":${rows(it.toLong() to it.toDouble())}}""") }
        val kept = buffer.frame("A", 10_000, null)!!.rows
        assertTrue("$kept", kept in 100..400)
        assertEquals((900L..999L).toList(), buffer.table(most = 100)["Time"])
        // What the server knew from before goes in front.
        val short = LiveBuffer()
        short.push("""{"schema":$FIELDS,"data":${rows(5L to 5.0)}}""")
        short.begin(parseFrame(JSONObject("""{"schema":$FIELDS,"data":${rows(3L to 3.0, 4L to 4.0, 5L to 0.0)}}"""))!!)
        assertEquals(listOf(3.0, 4.0, 5.0), short.table()["Value"])
        short.begin(JSONObject("""{"schema":$FIELDS,"data":${rows(9L to 9.0)}}"""))
        assertEquals(listOf(3.0, 4.0, 5.0), short.table()["Value"])
    }

    @Test
    fun `reads comma-separated text`() {
        val frame = parseCsv("time,\"a, b\",ok\r\n1000,1.5,true\n2000,,false\n\n3000,\"3\",", "n", "A")
        assertEquals(listOf(listOf(1000L, 2000L, 3000L), listOf(1.5, null, 3.0), listOf(true, false, null)), frame.fields.map { it.values })
        assertEquals("a, b", frame.fields[1].name)
        assertEquals(0, parseCsv("", null, null).rows)
    }

    // The connection

    private val sockets = mutableListOf<FakeSocket>()
    private var isSignedIn = true

    private fun TestScope.client() = LiveClient(
        { listener -> FakeSocket(listener).also { sockets += it } }, { "default" }, { if (!isSignedIn) throw UnauthorizedException() }, StandardTestDispatcher(testScheduler),
    )

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** Gets a new connection as far as Grafana would. */
    private fun TestScope.welcome(socket: FakeSocket = sockets.last()) {
        socket.open()
        runCurrent()
        assertEquals("""{"name":"android"}""", socket.take().single().getJSONObject("connect").toString())
        socket.say("""{"id":1,"connect":{"client":"x","ping":25,"pong":true}}""")
        runCurrent()
    }

    private fun LiveEvent.text() = when (this) {
        is LiveEvent.Joined -> "joined ${first?.value}"
        is LiveEvent.Message -> "${message.value}"
        is LiveEvent.Lost -> "lost $problem"
    }

    @Test
    fun `one connection serves all listeners`() = runTest {
        val client = client()
        val a = mutableListOf<String>()
        val b = mutableListOf<String>()
        val first = backgroundScope.launch { client.listen("s/t/a").collect { a += it.text() } }
        runCurrent()
        welcome()
        val socket = sockets.single()
        val second = backgroundScope.launch { client.listen("s/t/b").collect { b += it.text() } }
        runCurrent()
        val asked = socket.take()
        assertEquals(listOf("default/s/t/a", "default/s/t/b"), asked.map { it.getJSONObject("subscribe").getString("channel") })
        socket.say("""{"id":${asked[0].getInt("id")},"subscribe":{"data":{"schema":{"fields":[]}}}}""", """{"id":${asked[1].getInt("id")},"error":{"code":103,"message":"permission denied"}}""")
        socket.say("""{"push":{"channel":"default/s/t/a","pub":{"data":{"x":1}}}}""", """{"push":{"channel":"default/s/t/b","pub":{"data":"never"}}}""", "nonsense")
        socket.say("{}")
        runCurrent()
        assertEquals(listOf("""joined {"schema":{"fields":[]}}""", """{"x":1}"""), a)
        assertEquals(listOf("lost NotAllowed(message=permission denied)"), b)
        assertEquals("{}", socket.take().single().toString())
        // Someone who comes later learns the fields too.
        val late = mutableListOf<String>()
        val third = backgroundScope.launch { client.listen("s/t/a").collect { late += it.text() } }
        runCurrent()
        assertEquals(a.take(1), late)
        first.cancel()
        runCurrent()
        assertTrue(socket.take().isEmpty())
        third.cancel()
        runCurrent()
        assertEquals("default/s/t/a", socket.take().single().getJSONObject("unsubscribe").getString("channel"))
        second.cancel()
        pass(2_000)
        assertTrue(!socket.isClosed)
        pass(2_000)
        assertTrue(socket.isClosed)
        pass(60_000)
        assertEquals(1, sockets.size)
        client.close()
    }

    @Test
    fun `comes back by itself`() = runTest {
        val client = client()
        val heard = mutableListOf<String>()
        backgroundScope.launch { client.listen("s/t/a").collect { heard += it.text() } }
        runCurrent()
        welcome()
        sockets[0].lose()
        pass(1_300)
        assertEquals("a short break is not worth a word", emptyList<String>(), heard)
        assertEquals(2, sockets.size)
        sockets[1].lose()
        pass(2_500)
        sockets[2].lose(502)
        pass(5_000)
        assertEquals(listOf("lost Offline", "lost Failed(message=HTTP 502, refId=null)"), heard)
        welcome()
        assertNotNull(sockets.last().take().single().getJSONObject("subscribe"))
        // The server went silent without a goodbye.
        pass(36_500)
        assertTrue(sockets[3].isClosed)
        assertEquals(5, sockets.size)
        client.close()
    }

    @Test
    fun `renews the session, and ends with it`() = runTest {
        val client = client()
        val failure = backgroundScope.async { runCatching { client.listen("s/t/a").collect {} }.exceptionOrNull() }
        runCurrent()
        sockets[0].lose(401)
        pass(1_300)
        assertEquals(2, sockets.size)
        isSignedIn = false
        sockets[1].lose(401)
        runCurrent()
        assertTrue(failure.await() is UnauthorizedException)
        pass(100_000)
        assertEquals(2, sockets.size)
        // After signing in again it's as if nothing had happened.
        isSignedIn = true
        backgroundScope.launch { client.listen("s/t/a").collect {} }
        runCurrent()
        assertEquals(3, sockets.size)
        client.close()
    }

    // Queries

    private val start = 1_700_000_000_000

    private fun TestScope.runner(client: LiveClient?): PanelQueryRunner {
        val clock = { start + testScheduler.currentTime }
        val sources = DataSources(
            listOf(
                DataSourceInfo("grafana", DataSources.GRAFANA, "datasource", false, true, JSONObject()),
                DataSourceInfo("test", "test", "grafana-testdata-datasource", true, true, JSONObject()),
            ),
        )
        val work = StandardTestDispatcher(testScheduler)
        return PanelQueryRunner(GrafanaRest(TestSession("http://localhost:1/".toHttpUrl())), { sources }, LiveFeeds(client, work, clock), clock, work)
    }

    private fun TestScope.context(range: TimeRange = TimeRange("now-1m", "now")) =
        QueryContext(Dashboard("d", "D"), range, Instant.ofEpochMilli(start + testScheduler.currentTime), ZoneOffset.UTC, Interpolator.None, widthPx = 400)

    private fun panel(source: String, model: String) =
        Panel("p", 1, "timeseries", "P", queries = listOf(PanelQuery("A", false, DataSourceRef(null, source), JSONObject(model))))

    @Test
    fun `a channel is shown at a calm pace, and a refresh goes on with it`() = runTest {
        val client = client()
        val runner = runner(client)
        val panel = panel("grafana", """{"queryType":"measurements","channel":"stream/x/y"}""")
        val first = runner.run(panel, context())
        assertTrue(first.frames.isEmpty())
        val seen = mutableListOf<QueryResult>()
        val watching = backgroundScope.launch { first.updates!!.collect { seen += it } }
        runCurrent()
        welcome()
        val socket = sockets.single()
        socket.say("""{"id":2,"subscribe":{"data":{"schema":$FIELDS}}}""")
        repeat(100) {
            socket.say("""{"push":{"channel":"default/stream/x/y","pub":{"data":{"data":${rows(start + testScheduler.currentTime to 1.0)}}}}}""")
            pass(20)
        }
        assertTrue("${seen.size}", seen.size in 6..11)
        assertTrue(seen.last().frames.single().rows > 80)
        assertEquals("A", seen.last().frames.single().refId)
        assertTrue(seen.last().window.to > start + 1500)
        assertEquals(60_000, seen.last().window.span)
        // The time goes on without data too.
        seen.clear()
        pass(5_000)
        assertTrue("${seen.size}", seen.size in 4..6)
        watching.cancel()
        val again = runner.run(panel, context())
        assertEquals(100, again.frames.single().rows)
        backgroundScope.launch { again.updates!!.collect {} }
        pass(4_000)
        assertEquals("the same connection", 1, sockets.size)
        assertTrue(socket.take().none { it.has("unsubscribe") })
        assertNull("the past doesn't change", runner.run(panel, context(TimeRange("$start", "${start + 1000}"))).updates)
        runner.close()
    }

    @Test
    fun `says why nothing comes in`() = runTest {
        val client = client()
        val runner = runner(client)
        val seen = mutableListOf<QueryResult>()
        backgroundScope.launch { runner.run(panel("test", """{"scenarioId":"live","channel":"random-2s-stream"}"""), context()).updates!!.collect { seen += it } }
        runCurrent()
        welcome()
        assertEquals("default/plugin/testdata/random-2s-stream", sockets.single().take().single().getJSONObject("subscribe").getString("channel"))
        sockets.single().say("""{"id":2,"error":{"code":100,"message":"no such stream"}}""")
        pass(300)
        assertEquals(QueryProblem.Failed("no such stream"), seen.last().error)
        runner.close()
    }

    @Test
    fun `makes up the streams of the test data source`() = runTest {
        val runner = runner(null)
        val result = runner.run(panel("test", """{"scenarioId":"streaming_client","alias":"v","stream":{"type":"signal","speed":100,"bands":2}}"""), context())
        val seen = mutableListOf<QueryResult>()
        val watching = backgroundScope.launch { result.updates!!.collect { seen += it } }
        pass(1_000)
        val frame = seen.last().frames.single()
        assertEquals(listOf("time", "v", "Min 1", "Max 1", "Min 2", "Max 2"), frame.fields.map { it.name })
        assertTrue(frame.rows > 400)
        assertTrue(frame.fields[0].times.last() >= start + 700)
        assertEquals(setOf(100L), frame.fields[0].times.asList().zipWithNext { a, b -> b - a }.toSet())
        watching.cancel()
        pass(10_000)
        val logs = runner.run(panel("test", """{"scenarioId":"streaming_client","stream":{"type":"logs","speed":1000}}"""), context())
        backgroundScope.launch { logs.updates!!.collect { seen += it } }
        pass(500)
        assertEquals("logs", seen.last().frames.single().meta.preferredVisualization)
        runner.close()
    }
}
