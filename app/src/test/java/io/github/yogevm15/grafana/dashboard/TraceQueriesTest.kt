package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.TestSession
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.PanelQueryRunner
import io.github.yogevm15.grafana.dashboard.query.QueryContext
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** How a trace is asked for by its ID, and what the TestData source makes up. */
class TraceQueriesTest {
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private var answer = ""
    private var code = 200

    private val sources = DataSources.parse(
        JSONObject().put("datasources", JSONObject().also { all ->
            listOf("tempo", "jaeger", "zipkin", "grafana-testdata-datasource").forEach { type ->
                for (backend in listOf(true, false)) (if (backend) type else "old-$type").let { uid ->
                    all.put(uid, JSONObject().put("uid", uid).put("name", uid).put("type", type).put("meta", JSONObject().put("backend", backend)))
                }
            }
        }),
    )

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse(code = code, body = answer).also { asked += request }
        }
        server.start()
    }

    @After fun stop() = server.close()

    private fun run(source: String, model: String): QueryResult = runBlocking {
        val panel = Panel("p", 7, "traces", "P", dataSource = DataSourceRef(null, source), queries = listOf(PanelQuery("Q", false, null, JSONObject(model))))
        val runner = PanelQueryRunner(GrafanaRest(TestSession(server.url("/")))) { sources }
        runner.run(panel, QueryContext(Dashboard("d", "D"), TimeRange("now-1h", "now"), Instant.ofEpochMilli(NOW), UTC, Interpolator.None))
    }

    private fun body() = JSONObject(asked.single().body!!.utf8())

    @Test fun `all three by ID, whenever the trace was`() {
        answer = """{"results":{"Q":{"status":200,"frames":[{"schema":{"fields":[{"name":"spanID","type":"string"}]},"data":{"values":[["a"]]}}]}}}"""
        for (source in listOf("tempo", "jaeger", "zipkin")) {
            asked.clear()
            val result = run(source, """{"query":" 4BF92f3577b34da6a3ce929d0e0e4736 "}""")
            assertNull(result.error)
            assertEquals("Q", result.frames.single().refId)
            assertEquals(source, result.frames.single().meta.dataSourceUid)
            assertEquals("0", body().getString("from"))
            val query = body().getJSONArray("queries").getJSONObject(0)
            assertEquals("4BF92f3577b34da6a3ce929d0e0e4736", query.getString("query"))
            assertEquals(if (source == "tempo") "traceId" else "", query.optString("queryType"))
        }
    }

    @Test fun `what isn't an ID goes the usual way`() {
        answer = """{"traces":[{"traceID":"abc","rootServiceName":"web","durationMs":3}]}"""
        assertEquals("tempo", run("tempo", """{"queryType":"traceql","query":"{ status = error }"}""").frames.single().meta.dataSourceUid)
        assertTrue("api/search" in asked.single().url.toString())
        asked.clear()
        answer = """{"results":{"Q":{"status":200,"frames":[]}}}"""
        run("jaeger", """{"queryType":"search","service":"web"}""")
        assertEquals("web", body().getJSONArray("queries").getJSONObject(0).getString("service"))
        asked.clear()
        assertNull(run("zipkin", """{"query":""}""").error)
        assertTrue(run("jaeger", """{"queryType":"upload"}""").error is QueryProblem.NeedsBrowser)
        assertTrue(asked.isEmpty())
    }

    @Test fun `a trace that isn't there`() {
        code = 500
        answer = """{"results":{"Q":{"error":"trace not found","status":500,"frames":[]}}}"""
        assertEquals(QueryProblem.Failed("trace not found", "Q"), run("tempo", """{"query":"abc123"}""").error)
    }

    @Test fun `old servers only hand the question on`() {
        answer = """{"data":[{"traceID":"t","spans":[{"traceID":"t","spanID":"1","operationName":"GET","startTime":1000,"duration":5}],"processes":{}}]}"""
        assertEquals("GET", run("old-jaeger", """{"query":"t"}""").frames.single().fields.first { it.name == "operationName" }.values.single())
        assertTrue(asked.single().url.toString().endsWith("api/datasources/proxy/uid/old-jaeger/api/traces/t"))
        asked.clear()
        answer = """[{"traceId":"t","id":"1","name":"get"}]"""
        assertEquals(1, run("old-zipkin", """{"query":"t"}""").frames.single().rows)
        assertTrue(asked.single().url.toString().endsWith("api/datasources/proxy/uid/old-zipkin/api/v2/trace/t"))
    }

    @Test fun `made-up data needs no server`() {
        fun fields(model: String) = run("grafana-testdata-datasource", model).also { assertNull(it.error) }.frames.single().fields
        assertEquals(listOf("level", "value", "label", "self"), fields("""{"scenarioId":"flame_graph"}""").map { it.name })
        assertEquals(6, fields("""{"scenarioId":"flame_graph","flamegraphDiff":true}""").size)
        assertEquals(6, fields("""{"scenarioId":"flame_graph_diff"}""").size)
        assertEquals(10, fields("""{"scenarioId":"trace"}""")[0].size)
        assertEquals(33, fields("""{"scenarioId":"trace","spanCount":33}""")[0].size)
        assertTrue(asked.isEmpty())
    }
}
