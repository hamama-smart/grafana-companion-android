package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.TestSession
import io.github.yogevm15.grafana.dashboard.field.fieldName
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.earlierBy
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.AnnotationQuery
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.PanelQueryRunner
import io.github.yogevm15.grafana.dashboard.query.QueryContext
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.query.alertStates
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Fills in a few variables, with the formats the queries ask for. */
private class FakeVariables(private val values: Map<String, List<String>>) : Interpolator {
    private val name = Regex("""\$(\w+)|\$\{(\w+)(?::(\w+))?\}""")

    override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?): String = name.replace(text) { m ->
        val key = m.groupValues[1].ifEmpty { m.groupValues[2] }
        val all = scoped[key]?.let { listOf(it.value.toString()) } ?: values[key] ?: return@replace m.value
        when (m.groupValues[3].ifEmpty { format ?: "glob" }) {
            "json" -> if (all.size == 1) all[0] else JSONArray(all).toString()
            "prometheus" -> if (all.size == 1) all[0] else all.joinToString("|", "(", ")")
            "influxql", "regex" -> if (all.size == 1) all[0] else all.joinToString("|", "(", ")")
            "sql" -> if (all.size == 1) all[0] else all.joinToString(",") { "'${it.replace("'", "''")}'" }
            "lucene" -> if (all.size == 1) all[0] else all.joinToString(" OR ", "(", ")") { "\"$it\"" }
            else -> if (all.size == 1) all[0] else all.joinToString(",", "{", "}")
        }
    }
}

class QueryRunnerTest {
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private var answer: (RecordedRequest) -> MockResponse = { ok("""{"results":{}}""") }
    private lateinit var rest: GrafanaRest
    private lateinit var runner: PanelQueryRunner
    private val now = Instant.ofEpochMilli(1_700_000_000_000)

    private val sources = DataSources.parse(
        JSONObject().put("defaultDatasource", "Prom").put(
            "datasources",
            JSONObject().also { all ->
                listOf("prom" to "prometheus", "prom2" to "prometheus", "loki" to "loki", "sql" to "mysql", "es" to "elasticsearch", "graphite" to "graphite", "cw" to "cloudwatch", "influx" to "influxdb", "test" to "grafana-testdata-datasource", "tempo" to "tempo").forEach { (uid, type) ->
                    all.put(uid, JSONObject().put("uid", uid).put("name", if (uid == "prom") "Prom" else uid).put("type", type).put("meta", JSONObject().put("backend", true)))
                }
                all.getJSONObject("tempo").put("jsonData", JSONObject("""{"serviceMap":{"datasourceUid":"prom2"}}"""))
                all.put("web", JSONObject().put("uid", "web").put("name", "Web").put("type", "web").put("meta", JSONObject()))
                all.put("g", JSONObject().put("uid", "grafana").put("name", "-- Grafana --").put("type", "datasource").put("meta", JSONObject().put("backend", true)))
                all.put("d", JSONObject().put("name", "-- Dashboard --").put("type", "datasource").put("meta", JSONObject()))
            },
        ),
    )

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request.also { asked += it })
        }
        server.start()
        rest = GrafanaRest(TestSession(server.url("/")))
        runner = PanelQueryRunner(rest) { sources }
    }

    @After fun stop() = server.close()

    private fun samples(refId: String, extra: String = "") =
        """"$refId":{"frames":[{"schema":{"refId":"$refId","fields":[{"name":"Time","type":"time"},{"name":"Value","type":"number","labels":{"job":"api"}}]},"data":{"values":[[1700000000000],[1]]}}$extra]}"""

    @Test fun `an earlier time is asked for to compare with`() {
        answer = { ok("""{"results":{${samples("A")},${samples("B")}}}""") }
        val result = run(
            query("A", "test", """{"scenarioId":"csv_metric_values"}"""), query("B", "test", """{"scenarioId":"csv_metric_values","timeRangeCompare":false}"""),
            options = QueryOptions(timeCompare = "1d"),
        )
        val day = 86_400_000L
        val bodies = asked.map { JSONObject(it.body!!.utf8()) }.sortedByDescending { it.getString("from").toLong() }
        assertEquals(2, bodies.size)
        assertEquals(day, bodies[0].getString("from").toLong() - bodies[1].getString("from").toLong())
        assertEquals(listOf(2, 1), bodies.map { it.getJSONArray("queries").length() })
        assertEquals(result.window.from, bodies[0].getString("from").toLong())
        assertEquals(day, result.frames.last().earlierBy)
        assertEquals("A-compare", result.frames.last().refId)
        assertTrue(result.frames.dropLast(1).all { it.earlierBy == 0L })
        assertEquals("api (comparison)", fieldName(result.frames.last().fields[1], result.frames.last(), result.frames))

        asked.clear()
        run(query("A", "test", """{"scenarioId":"csv_metric_values"}"""), options = QueryOptions(timeCompare = "__previousPeriod"))
        assertEquals(2 * HOUR, asked.map { JSONObject(it.body!!.utf8()) }.let { all -> all.maxOf { it.getString("to").toLong() } - all.minOf { it.getString("from").toLong() } })
    }

    @Test fun `exemplars come apart from the series, with links to their traces`() {
        val exemplars = """,{"schema":{"refId":"A","name":"exemplar","meta":{"custom":{"resultType":"exemplar"}},"fields":[{"name":"Time","type":"time"},{"name":"Value","type":"number"},{"name":"traceID","type":"string"},{"name":"job","type":"string"}]},"data":{"values":[[1700000000000,1700000001000],[0.25,null],["abc 1","x"],["api","api"]]}}"""
        answer = { ok("""{"results":{${samples("A", exemplars)}}}""") }
        sources.all.first { it.uid == "prom" }.settings.put(
            "exemplarTraceIdDestinations", JSONArray("""[{"name":"traceID","datasourceUid":"tempo"},{"name":"traceID","url":"https://t.example/${'$'}{__value.raw}","urlDisplayLabel":"Trace"},{"name":"other","url":"x"}]"""),
        )
        val result = run(query("A", "prom", """{"expr":"up","exemplar":true}"""))
        assertEquals(1, result.frames.size)
        assertTrue(JSONObject(asked.single().body!!.utf8()).getJSONArray("queries").getJSONObject(0).getBoolean("exemplar"))
        val exemplar = result.annotations.single().exemplar!!
        assertEquals(0.25, exemplar.value, 0.0)
        assertEquals(listOf("traceID" to "abc 1", "job" to "api"), exemplar.labels)
        assertEquals(listOf("tempo", "Trace"), exemplar.links.map { it.title })
        assertEquals("https://t.example/abc%201", exemplar.links[1].url)
        assertTrue(exemplar.links[0].url.startsWith("/explore?schemaVersion=1&panes=") && "abc%201" in exemplar.links[0].url)
    }

    private fun ok(body: String, code: Int = 200) = MockResponse(code = code, body = body)

    private fun query(refId: String, source: String?, model: String, hidden: Boolean = false) =
        PanelQuery(refId, hidden, source?.let { DataSourceRef(null, it) }, JSONObject(model))

    private fun context(
        variables: Map<String, List<String>> = emptyMap(), filters: Map<String, List<AdHocFilter>> = emptyMap(), annotations: List<AnnotationQuery> = emptyList(),
        other: suspend (Int, Boolean) -> List<Frame>? = { _, _ -> null },
    ) = QueryContext(Dashboard("dash", "D", annotations = annotations), TimeRange("now-1h", "now"), now, ZoneId.of("UTC"), FakeVariables(variables), filters, 600, other)

    private fun run(vararg queries: PanelQuery, source: String? = null, options: QueryOptions = QueryOptions(), context: QueryContext = context()): QueryResult =
        runBlocking { runner.run(Panel("p", 7, "timeseries", "P", dataSource = source?.let { DataSourceRef(null, it) }, queries = queries.toList(), queryOptions = options), context) }

    private fun QueryResult.orFail() = also { assertNull(it.error) }

    private fun bodies() = asked.map { JSONObject(it.body!!.utf8()) }
    private fun sent(): List<JSONObject> = bodies().flatMap { b -> b.getJSONArray("queries").let { a -> (0 until a.length()).map(a::getJSONObject) } }

    private fun series(refId: String, labels: String = "{}", values: String = "1,2", times: String = "1000,2000", type: String = "timeseries-multi", name: String = "Value") =
        """{"schema":{"refId":"$refId","meta":{"type":"$type"},"fields":[{"name":"Time","type":"time"},{"name":"$name","type":"number","labels":$labels}]},"data":{"values":[[$times],[$values]]}}"""

    private fun results(vararg parts: Pair<String, List<String>>) = ok("""{"results":{${parts.joinToString(",") { (id, frames) -> "\"$id\":{\"status\":200,\"frames\":$frames}" }}}}""")

    @Test
    fun `sends one request for each data source, and keeps the order of the queries`() {
        answer = { r -> if ("prometheus" in r.url.toString()) results("C" to listOf(series("C")), "A" to listOf(series("A"))) else results("B" to listOf(series("B"))) }
        val result = run(
            query("A", "Prom", """{"expr":"up"}"""), query("B", "loki", """{"expr":"rate({a=\"b\"}[1m])"}"""), query("C", "prom", """{"expr":"x"}"""),
            query("D", "prom", """{"expr":"y"}""", hidden = true), query("E", "prom", """{"expr":" "}"""), source = "-- Mixed --",
        ).orFail()
        assertEquals(listOf("A", "B", "C"), result.frames.map { it.refId })
        assertEquals(listOf("prometheus", "loki", "prometheus"), result.frames.map { it.meta.dataSourceType })
        assertNull(result.error)
        assertEquals(2, asked.size)
        assertEquals(setOf("A", "B", "C"), sent().map { it.getString("refId") }.toSet())
        val body = bodies()[0]
        assertEquals("1699996400000", body.getString("from"))
        assertEquals("1700000000000", body.getString("to"))
        val first = sent().first { it.getString("refId") == "A" }
        assertEquals("prom", first.getJSONObject("datasource").getString("uid"))
        assertEquals(600, first.getInt("maxDataPoints"))
        assertEquals(5_000, first.getInt("intervalMs"))
        assertEquals(5_000, result.intervalMs)
        val headers = asked.first { "prometheus" in it.url.toString() }.headers
        assertEquals(listOf("prom", "prometheus", "dash", "7"), listOf("X-Datasource-Uid", "X-Plugin-Id", "X-Dashboard-Uid", "X-Panel-Id").map { headers[it] })
    }

    @Test
    fun `fills in variables as each data source needs them`() {
        val several = mapOf("h" to listOf("a", "b'c"), "one" to listOf("x"))
        fun first(source: String, model: String, filters: List<AdHocFilter> = emptyList()): JSONObject {
            asked.clear()
            run(query("A", source, model), context = context(several, mapOf(source to filters))).orFail()
            return sent().single()
        }
        val filter = listOf(AdHocFilter("k", "=", "x"))
        first("prom", """{"expr":"rate(up{h=~\"${'$'}h\"}[${'$'}__rate_interval])","legendFormat":"${'$'}one ${'$'}__interval","interval":"1m"}""", filter).let {
            assertEquals("""rate(up{h=~"(a|b'c)", k="x"}[${'$'}__rate_interval])""", it.getString("expr"))
            assertEquals("x \$__interval", it.getString("legendFormat"))
            assertEquals(15_000, it.getInt("intervalMs"))
        }
        first("loki", """{"expr":"{h=~\"${'$'}h\"}","instant":true}""", filter).let {
            assertEquals("""{h=~"(a|b'c)", k="x"}""", it.getString("expr"))
            assertEquals("range", it.getString("queryType"))
            assertEquals(1000, it.getInt("maxLines"))
        }
        assertEquals("select * where h in ('a','b''c') and i = 1m", first("sql", """{"rawSql":"select * where h in (${'$'}h) and i = ${'$'}__interval"}""").getString("rawSql"))
        assertEquals("""(h:("a" OR "b'c")) AND k:"x"""", first("es", """{"query":"h:${'$'}h","metrics":[]}""", filter).getString("query"))
        first("influx", """{"query":"select /${'$'}h/ group by time(${'$'}__interval)","rawQuery":true,"alias":"${'$'}one"}""", filter).let {
            assertEquals("select /(a|b'c)/ group by time(\$__interval)", it.getString("query"))
            assertEquals("x", it.getString("alias"))
            assertEquals("k", it.getJSONArray("adhocFilters").getJSONObject(0).getString("key"))
        }
        first("cw", """{"dimensions":{"Id":"${'$'}h","Z":["${'$'}one","y"]},"region":"${'$'}one"}""").let {
            assertEquals("""["a","b'c"]""", it.getJSONObject("dimensions").getJSONArray("Id").toString())
            assertEquals("""["x","y"]""", it.getJSONObject("dimensions").getJSONArray("Z").toString())
            assertEquals("x", it.getString("region"))
        }
        asked.clear()
        run(query("A", "graphite", """{"target":"a.${'$'}h"}""", hidden = true), query("B", "graphite", """{"target":"sum(#A, #B, #Z)"}"""), context = context(several))
        assertEquals("sum(a.{a,b'c}, #B, #Z)", sent().single().getString("target"))
        first("test", """{"scenarioId":"manual_entry","points":[[5,1000]]}""").let {
            assertEquals("csv_content", it.getString("scenarioId"))
            assertEquals("Time,Value\n1000,5\n", it.getString("csvContent"))
        }
    }

    @Test
    fun `uses the panel's own time and interval`() {
        val options = QueryOptions(maxDataPoints = 10, minInterval = "\$min", timeFrom = "10m", timeShift = "1h")
        val result = run(query("A", "sql", """{"rawSql":"${'$'}__interval ${'$'}__interval_ms ${'$'}__range ${'$'}__from"}"""), options = options, context = context(mapOf("min" to listOf("2m"))))
        assertEquals(1_700_000_000_000 - 3_600_000 - 600_000, result.window.from)
        assertEquals(1_700_000_000_000 - 3_600_000, result.window.to)
        assertEquals("2m 120000 600s ${result.window.from}", sent().single().getString("rawSql"))
        assertEquals(10, sent().single().getInt("maxDataPoints"))
    }

    @Test
    fun `sends expressions with what they use`() {
        answer = { r ->
            if ("X-Grafana-From-Expr" in r.headers.names()) results("A" to listOf(series("A")), "X" to listOf(series("X"))) else results("B" to listOf(series("B")))
        }
        val expression = PanelQuery("X", false, DataSourceRef("__expr__", "__expr__"), JSONObject("""{"type":"math","expression":"${'$'}A * ${'$'}n"}"""))
        val result = run(query("A", "prom", """{"expr":"up"}""", hidden = true), query("B", "prom", """{"expr":"b"}"""), expression, context = context(mapOf("n" to listOf("2"))))
        assertEquals(listOf("B", "X"), result.frames.map { it.refId })
        val together = bodies().first { it.getJSONArray("queries").length() == 2 }.getJSONArray("queries")
        assertTrue(together.getJSONObject(0).getBoolean("hide"))
        assertEquals("\$A * 2", together.getJSONObject(1).getString("expression"))
        assertEquals("__expr__", together.getJSONObject(1).getJSONObject("datasource").getString("uid"))
    }

    @Test
    fun `makes a table of Prometheus series`() {
        answer = {
            results(
                "A" to listOf(series("A", """{"job":"x","le":"0.5"}""", "1", "5"), series("A", """{"job":"y","zone":"z"}""", "2,3", "5,6")),
                "B" to listOf(series("B", "{}", "9", "5")),
            )
        }
        val (a, b) = run(query("A", "prom", """{"expr":"a","format":"table"}"""), query("B", "prom", """{"expr":"b","format":"table"}""")).frames
        assertEquals(listOf("Time", "job", "le", "zone", "Value #A"), a.fields.map { it.name })
        assertEquals(listOf("x", "y", "y"), a.fields[1].values)
        assertEquals(listOf(0.5, null, null), a.fields[2].values)
        assertEquals(listOf("", "z", "z"), a.fields[3].values)
        assertEquals(listOf(1.0, 2.0, 3.0), a.fields[4].values)
        assertEquals(listOf(5L, 5L, 6L), a.fields[0].values)
        assertEquals(listOf("Time", "Value #B"), b.fields.map { it.name })
        assertEquals(listOf("Time", "Value"), run(query("B", "prom", """{"expr":"b","format":"table"}""")).frames.single().fields.map { it.name })
    }

    @Test
    fun `keeps the columns of a Prometheus table without rows`() {
        val empty = """{"schema":{"refId":"A","meta":{"typeVersion":[0,0],"custom":{"calculatedMinStep":1}},"fields":[]},"data":{"values":[]}}"""
        answer = { results("A" to listOf(empty), "B" to listOf(series("B", """{"job":"x"}""", "9", "5"))) }
        val result = run(query("A", "prom", """{"expr":"a","format":"table","instant":true}"""), query("B", "prom", """{"expr":"b","format":"table","instant":true}"""))
        assertEquals(listOf(listOf("Time", "Value #A"), listOf("Time", "job", "Value #B")), result.frames.map { f -> f.fields.map { it.name } })
    }

    @Test
    fun `sorts the rows of several Prometheus series by time`() {
        answer = { results("A" to listOf(series("A", """{"job":"x"}""", "1,2"), series("A", """{"job":"y"}""", "3,4"))) }
        val table = run(query("A", "prom", """{"expr":"a","format":"table"}""")).frames.single()
        assertEquals(listOf(listOf(1000L, 1000L, 2000L, 2000L), listOf("x", "y", "x", "y"), listOf(1.0, 3.0, 2.0, 4.0)), table.fields.map { it.values })
    }

    @Test
    fun `keeps the buckets of several histograms apart`() {
        answer = {
            results("A" to listOf(series("A", """{"le":"1","job":"x"}""", "1,2"), series("A", """{"le":"1","job":"y"}""", "10,20"), series("A", """{"le":"+Inf","job":"x"}""", "5,5"), series("A", """{"le":"+Inf","job":"y"}""", "11,30")))
        }
        val frames = run(query("A", "prom", """{"expr":"a","format":"heatmap"}""")).frames
        assertEquals(
            listOf(listOf(listOf(1.0, 2.0), listOf(4.0, 3.0)), listOf(listOf(10.0, 20.0), listOf(1.0, 10.0))), frames.map { f -> f.fields.drop(1).map { it.values } },
        )
    }

    @Test
    fun `puts the last values of Prometheus behind the series`() {
        fun series(type: String, value: Int) = """{"schema":{"refId":"A","meta":{"custom":{"resultType":"$type"}},"fields":[{"name":"Time","type":"time"},{"name":"up","type":"number","labels":{"__name__":"up"}}]},"data":{"values":[[1000],[$value]]}}"""
        answer = { results("B" to listOf(series("vector", 3).replace("\"A\"", "\"B\"")), "A" to listOf(series("vector", 1), series("matrix", 2))) }
        val frames = run(query("A", "prom", """{"expr":"up","instant":true,"range":true}"""), query("B", "prom", """{"expr":"up","instant":true}""")).frames
        assertEquals(listOf("A" to 2.0, "A-Instant" to 1.0, "B" to 3.0), frames.map { it.refId to it.fields[1].values[0] })
    }

    @Test
    fun `leaves what all series have in common out of automatic names`() {
        fun up(labels: String) = series("A", """{"__name__":"up","dc":"eu",$labels}""", name = "up")
        fun names(vararg all: String): List<String> {
            answer = { results("A" to all.toList()) }
            val frames = run(query("A", "prom", """{"expr":"up","legendFormat":"__auto"}""")).frames
            return frames.map { fieldName(it.fields[1], it, frames) }
        }
        assertEquals(listOf("""{host="a"}""", """{host="b"}"""), names(up(""""host":"a""""), up(""""host":"b"""")))
        assertEquals(listOf("""{__name__="up", dc="eu", host="a"}"""), names(up(""""host":"a"""")))
    }

    @Test
    fun `calls series of Elasticsearch what older servers call their frames`() {
        val old = """{"schema":{"refId":"A","name":"web Average","fields":[{"name":"Time","type":"time"},{"name":"Value","type":"number","labels":{"host":"web","metricId":"1"}}]},"data":{"values":[[1],[2]]}}"""
        answer = { results("A" to listOf(old, old.replace("web", "db"))) }
        val frames = run(query("A", "es", """{"query":"*"}""")).frames
        assertEquals(listOf("web Average", "db Average"), frames.map { fieldName(it.fields[1], it, frames) })
    }

    @Test
    fun `makes one table of Loki's values at a moment`() {
        answer = { results("A" to listOf(series("A", """{"level":"info"}""", "7", "5", "numeric-multi"), series("A", """{"app":"x","level":"error"}""", "3", "5", "numeric-multi"))) }
        for (kind in listOf(""""queryType":"instant"""", """"instant":true,"range":false""")) {
            val table = run(query("A", "loki", """{"expr":"sum by (app, level) (count_over_time({a=\"b\"}[1m]))",$kind}""")).frames.single()
            assertEquals(listOf("Time", "app", "level", "Value #A"), table.fields.map { it.name })
            assertEquals(listOf(listOf(5L, 5L), listOf("", "x"), listOf("info", "error"), listOf(7.0, 3.0)), table.fields.map { it.values })
        }
        assertEquals(2, run(query("A", "loki", """{"expr":"sum(rate({a=\"b\"}[1m]))"}""")).frames.size)
    }

    @Test
    fun `tells Prometheus where days start`() {
        fun offset(range: TimeRange, zone: String?) = runBlocking {
            asked.clear()
            val at = QueryContext(Dashboard("dash", "D", timezone = zone), range, now, ZoneId.of("Asia/Jerusalem"), FakeVariables(emptyMap()))
            runner.run(Panel("p", 7, "timeseries", "P", queries = listOf(query("A", "prom", """{"expr":"a"}"""))), at)
            sent().single().getInt("utcOffsetSec")
        }
        assertEquals(7200, offset(TimeRange("now-30d", "now"), null))
        assertEquals(0, offset(TimeRange("1699900000000", "1700000000000"), "browser"))
        assertEquals(7200, offset(TimeRange("1699900000000", "1700000000000"), "Asia/Jerusalem"))
    }

    @Test
    fun `leaves filters to panels of a single data source`() {
        val filters = mapOf("prom" to listOf(AdHocFilter("k", "=", "x")))
        run(query("A", "prom", """{"expr":"a"}"""), context = context(filters = filters))
        assertEquals("a{k=\"x\"}", sent().single().getString("expr"))
        asked.clear()
        run(query("A", "prom", """{"expr":"a"}"""), query("B", "loki", """{"expr":"{a=\"b\"}"}"""), context = context(filters = filters))
        assertEquals(setOf("a", "{a=\"b\"}"), sent().map { it.getString("expr") }.toSet())
    }

    @Test
    fun `takes the interval of a hidden query's data source`() {
        run(query("A", "prom", """{"expr":"a"}""", hidden = true), query("B", "__expr__", """{"type":"math","expression":"${'$'}A * 2"}"""))
        assertEquals(listOf(15_000), sent().filter { it.has("intervalMs") }.map { it.getInt("intervalMs") }.distinct())
    }

    @Test
    fun `turns cumulative buckets into single ones`() {
        answer = {
            results("A" to listOf(series("A", """{"le":"+Inf"}""", "10,20"), series("A", """{"le":"5"}""", "4,20"), series("A", """{"le":"10"}""", "7", "2000"), series("A", """{"le":"0.5"}""", "1,null")))
        }
        val frame = run(query("A", "prom", """{"expr":"a","format":"heatmap"}""")).frames.single()
        assertEquals("heatmap-rows", frame.meta.type)
        assertEquals(listOf(null, "0.5", "5", "10", "+Inf"), frame.fields.map { it.labels["le"] })
        assertEquals(listOf("0.5", "5", "10", "+Inf"), frame.fields.drop(1).map { it.name })
        assertEquals(listOf(listOf(1.0, 0.0), listOf(3.0, 20.0), listOf(0.0, 0.0), listOf(6.0, 13.0)), frame.fields.drop(1).map { it.values })
    }

    @Test
    fun `says what went wrong`() {
        fun problem(body: String, code: Int): QueryProblem? {
            answer = { ok(body, code) }
            return run(query("A", "prom", """{"expr":"a"}"""), query("B", "prom", """{"expr":"b"}""")).error
        }
        assertEquals(QueryProblem.Failed("bad query", "B"), problem("""{"results":{"A":{"frames":[${series("A")}]},"B":{"error":"bad query","status":400}}}""", 400))
        assertEquals(1, run(query("A", "prom", """{"expr":"a"}"""), query("B", "prom", """{"expr":"b"}""")).frames.size)
        assertEquals(QueryProblem.NotAllowed("Access denied"), problem("""{"message":"Access denied"}""", 403))
        assertEquals(QueryProblem.DataSourceMissing("Prom"), problem("""{"message":"Data source not found"}""", 404))
        assertEquals(QueryProblem.Failed("Server broke"), problem("""{"message":"Server broke"}""", 500))
        assertEquals(QueryProblem.Failed("HTTP 502"), problem("<html>Bad gateway</html>", 502))
        assertEquals(QueryProblem.Failed("Unexpected answer from Grafana"), problem("<html>Hello</html>", 200))
        assertThrows(UnauthorizedException::class.java) { problem("{}", 401) }

        asked.clear()
        answer = { results("B" to listOf(series("B"))) }
        run(query("A", "gone", "{}"), query("B", "prom", """{"expr":"b"}"""), query("C", "web", "{}")).let {
            assertEquals(QueryProblem.DataSourceMissing("gone"), it.error)
            assertEquals(listOf("B"), it.frames.map { f -> f.refId })
        }
        assertEquals(QueryProblem.NeedsBrowser("Web"), run(query("C", "web", "{}")).error)
        assertEquals(1, asked.size)
        server.close()
        assertEquals(QueryProblem.Offline, run(query("A", "prom", """{"expr":"a"}""")).error)
    }

    @Test
    fun `asks once for the same data`() = runBlocking {
        answer = { MockResponse.Builder().body("""{"results":{"A":{"frames":[${series("A")}]}}}""").headersDelay(300, TimeUnit.MILLISECONDS).build() }
        val panel = Panel("p", 7, "stat", "P", queries = listOf(query("A", "prom", """{"expr":"up"}""")))
        val all = List(5) { async { runner.run(panel, context()) } }.awaitAll()
        assertTrue(all.all { it.frames.size == 1 })
        assertEquals(1, asked.size)
        runner.run(panel, context())
        assertEquals(2, asked.size)
    }

    @Test
    fun `asks each data source a variable stands for`() {
        answer = { results("A" to listOf(series("A"))) }
        val result = run(query("A", "\${ds}", """{"expr":"up","legendFormat":"${'$'}ds"}"""), context = context(mapOf("ds" to listOf("prom", "prom2"))))
        assertEquals(2, result.frames.size)
        assertEquals(listOf("prom", "prom2"), sent().map { it.getString("legendFormat") }.sorted())
        assertEquals(listOf("prom", "prom2"), sent().map { it.getJSONObject("datasource").getString("uid") }.sorted())
    }

    @Test
    fun `reuses the data of another panel`() {
        val frame = Frame(fields = listOf(Field("n", FieldType.STRING, listOf("a", "b")), Field("v", FieldType.NUMBER, listOf(1.0, 2.0))))
        val context = context(filters = mapOf("-- Dashboard --" to listOf(AdHocFilter("n", "=", "b")))) { id, transformed -> listOf(frame).takeIf { id == 3 && transformed } }
        assertEquals(2, run(query("A", "-- Dashboard --", """{"panelId":3,"withTransforms":true}"""), context = context).frames.single().rows)
        assertEquals(listOf<Any?>(2.0), run(query("A", "-- Dashboard --", """{"panelId":3,"withTransforms":true,"adHocFiltersEnabled":true}"""), context = context).frames.single().fields[1].values)
        assertTrue(run(query("A", "-- Dashboard --", """{"panelId":7}"""), context = context).frames.isEmpty())
        assertTrue(run(query("A", "-- Dashboard --", """{"panelId":4}"""), context = context).error is QueryProblem.Failed)
    }

    @Test
    fun `answers what only the page can`() {
        assertEquals(2, run(query("A", "grafana", """{"queryType":"randomWalk","seriesCount":2,"min":0}""")).frames.size)
        assertEquals(2, run(query("A", null, """{"queryType":"snapshot","snapshot":[${series("Q")}]}"""), source = "-- Grafana --").frames.single().rows)
        assertTrue(run(query("A", "grafana", """{"queryType":"measurements"}""")).orFail().frames.isEmpty())
        run(query("A", "test", """{"scenarioId":"raw_frame","rawFrameContent":"[{\"fields\":[{\"name\":\"x\",\"values\":[1]}]}]"}""")).let { assertEquals("A", it.frames.single().refId) }
        assertTrue(run(query("A", "test", """{"scenarioId":"raw_frame","rawFrameContent":"[{"}""")).error is QueryProblem.Failed)
        run(query("A", "test", """{"scenarioId":"annotations","lines":3}""")).let {
            assertTrue(it.frames.isEmpty())
            assertEquals(listOf("text", "server"), it.annotations[2].tags)
        }
        assertTrue(asked.isEmpty())
        answer = { ok("""[{"id":1,"title":"D"}]""") }
        assertEquals(listOf("id", "title"), run(query("A", "test", """{"scenarioId":"grafana_api","stringInput":"search"}""")).frames.single().fields.map { it.name }.sorted())
        assertEquals("/api/search", asked.last().url.encodedPath)
        answer = { ok("""{"traces":[{"traceID":"ab","rootServiceName":"s","startTimeUnixNano":"1700000000000000000","durationMs":5}]}""") }
        val filters = """[{"scope":"resource","tag":"service.name","operator":"=","value":["a"],"valueType":"string"},{"scope":"span","tag":"n","operator":">","value":"5","valueType":"int"}]"""
        run(query("A", "tempo", """{"queryType":"traceqlSearch","filters":$filters}""")).frames.single().let { assertEquals(listOf<Any?>(1_700_000_000_000L), it.fields[1].values) }
        assertEquals("""{resource.service.name="a" && span.n>5}""", asked.last().url.queryParameter("q"))
    }

    private fun annotation(name: String, source: String?, query: String, builtIn: Boolean = false, on: Boolean = true, mappings: String? = null) =
        AnnotationQuery(name, on, false, "red", builtIn, source?.let { DataSourceRef(null, it) }, JSONObject(query), mappings = mappings?.let(::JSONObject))

    @Test
    fun `loads annotations of every kind`() = runBlocking {
        answer = { r ->
            val path = r.url.encodedPath
            when {
                path == "/api/annotations" && r.url.queryParameter("tags") != null -> ok("""[{"time":50,"text":"tagged","tags":["a"]}]""")
                path == "/api/annotations" -> ok("""[{"time":3000,"timeEnd":4000,"text":"","alertName":"CPU","newState":"Alerting","panelId":2,"tags":[]},{"time":0,"timeEnd":0,"text":"zero"}]""")
                "prometheus" in r.url.toString() -> results("Anno" to listOf(series("Anno", """{"job":"j","x":"y"}""", "1,1,0,1", "60000,120000,180000,500000")))
                "loki" in r.url.toString() -> ok("""{"results":{"Anno":{"frames":[{"schema":{"fields":[{"name":"labels","type":"other"},{"name":"Time","type":"time"},{"name":"Line","type":"string"}]},"data":{"values":[[{"a":"b","c":"b"}],[7],["line"]]}}]}}}""")
                "mysql" in r.url.toString() -> ok("""{"results":{"Anno":{"frames":[{"schema":{"fields":[{"name":"time","type":"time"},{"name":"timeend","type":"time"},{"name":"msg","type":"string"},{"name":"tags","type":"string"}]},"data":{"values":[[8],[9],["hello"],["x, y"]]}}]}}}""")
                else -> ok("{}", 500)
            }
        }
        val all = listOf(
            annotation("built-in", null, """{"type":"dashboard","limit":100}""", builtIn = true),
            annotation("tags", "-- Grafana --", """{"type":"tags","tags":["${'$'}t"],"matchAny":true}"""),
            annotation("prom", "prom", """{"expr":"up","step":"1m","titleFormat":"{{job}}!","textFormat":"{{nope}}","tagKeys":"x"}"""),
            annotation("loki", "loki", """{"expr":"{a=\"b\"}"}"""),
            annotation("sql", "sql", """{"target":{"rawSql":"select"}}""", mappings = """{"title":{"source":"text","value":"T"}}"""),
            annotation("broken", "es", """{"query":"x"}"""),
            annotation("off", "prom", """{"expr":"up"}""", on = false),
        )
        val found = runner.annotations(context(mapOf("t" to listOf("a", "b")), annotations = all)).groupBy { it.source }
        assertEquals(setOf("built-in", "tags", "prom", "loki", "sql"), found.keys)
        found.getValue("built-in").let { (zero, alert) ->
            assertEquals("zero", zero.text)
            assertEquals(listOf(4000L, "CPU", "Alerting", 2), listOf(alert.timeEnd, alert.title, alert.newState, alert.panelId))
        }
        assertEquals(listOf("a", "b"), asked.first { it.url.queryParameter("tags") != null }.url.queryParameterValues("tags"))
        found.getValue("prom").let { list ->
            assertEquals(listOf(60_000L to 120_000L, 500_000L to 500_000L), list.map { it.time to it.timeEnd })
            assertEquals(listOf("j!", "nope", listOf("y"), "red"), list[0].let { listOf(it.title, it.text, it.tags, it.color) })
        }
        assertEquals(listOf("line", listOf("b")), found.getValue("loki").single().let { listOf(it.text, it.tags) })
        assertEquals(listOf("hello", "T", listOf("x", "y"), 9L), found.getValue("sql").single().let { listOf(it.text, it.title, it.tags, it.timeEnd) })
        assertEquals(listOf("tags"), runner.annotations(context(annotations = all), all.associate { it.name to (it.name == "tags") }).map { it.source })
    }

    @Test
    fun `knows the alerts of each panel`() = runBlocking {
        fun rule(panel: Any, state: String, dashboard: String = "dash", health: String = "ok") = """{"state":"$state","health":"$health","annotations":{"__dashboardUid__":"$dashboard","__panelId__":"$panel"}}"""
        answer = { ok("""{"data":{"groups":[{"rules":[${rule(1, "inactive")},${rule(1, "firing")},${rule(2, "pending")},${rule(3, "inactive", health = "nodata")},${rule(4, "firing", "other")},${rule("x", "firing")},{}]}]}}""") }
        assertEquals(mapOf(1 to "alerting", 2 to "pending", 3 to "nodata"), alertStates(rest, "dash"))
        for (code in listOf(403, 404, 500)) {
            answer = { ok("{}", code) }
            assertEquals(emptyMap<Int, String>(), alertStates(rest, "dash"))
        }
        assertFalse(asked.isEmpty())
    }

    @Test
    fun `makes graphs like TestData`() {
        val result = run(query("A", "test", """{"scenarioId":"node_graph","nodes":{"type":"random","count":30,"seed":5}}"""))
        assertNull(result.error)
        val (nodes, edges) = result.frames
        assertEquals(30, nodes.rows)
        assertEquals("nodeGraph", nodes.meta.preferredVisualization)
        val ids = nodes.fields.first { it.name == "id" }.values
        for (end in listOf("source", "target")) assertTrue(ids.containsAll(edges.fields.first { it.name == end }.values))
        val same = run(query("A", "test", """{"scenarioId":"node_graph","nodes":{"type":"random","count":30,"seed":5}}""")).frames
        assertEquals(edges.fields.map { it.values }, same[1].fields.map { it.values })
        assertEquals(1, run(query("A", "test", """{"scenarioId":"node_graph","nodes":{"type":"random edges"}}""")).frames.size)
        assertEquals(4, run(query("A", "test", """{"scenarioId":"node_graph","nodes":{"type":"feature_showcase"}}""")).frames[0].rows)
    }

    @Test
    fun `asks Prometheus for Tempo's map of services`() {
        fun series(client: String, server: String, value: Double, more: String = "") =
            """{"schema":{"fields":[{"name":"Time","type":"time"},{"name":"Value","type":"number","labels":{"client":"$client","server":"$server"$more}}]},"data":{"values":[[1],[$value]]}}"""
        answer = {
            ok(
                """{"results":{
                "traces_service_graph_request_total":{"frames":[${series("web", "shop", 4.0)},${series("shop", "db", 2.0)},${series("job", "db", 2.0)}]},
                "traces_service_graph_request_server_seconds_sum":{"frames":[${series("web", "shop", 2.0)},${series("shop", "db", 0.1)},${series("job", "db", 0.3)}]},
                "traces_service_graph_request_failed_total":{"frames":[${series("web", "shop", 1.0)}]},
                "traces_service_graph_request_total_labels":{"frames":[${series("web", "shop", 1.0, ""","connection_type":""""")},${series("shop", "db", 1.0, ""","connection_type":"database"""")}]}}}""",
            )
        }
        val result = run(query("A", "tempo", """{"queryType":"serviceMap","serviceMapQuery":"{cluster=\"a\"}"}"""))
        assertNull(result.error)
        val sent = JSONObject(asked.single().body!!.utf8()).getJSONArray("queries")
        assertEquals("prom2", sent.getJSONObject(0).getJSONObject("datasource").getString("uid"))
        assertEquals("sum by (client, server) (rate(traces_service_graph_request_total{cluster=\"a\"}[3600s]))", sent.getJSONObject(0).getString("expr"))
        assertTrue(sent.getJSONObject(0).getBoolean("instant"))
        val (nodes, edges) = result.frames
        fun values(frame: Frame, name: String) = frame.fields.first { it.name == name }.values
        assertEquals(listOf("web", "shop", "db", "job"), values(nodes, "id"))
        assertEquals(listOf(Double.NaN, 500.0, 100.0, Double.NaN), values(nodes, "mainstat"))
        assertEquals(listOf(0.0, 0.25, 0.0, 0.0), values(nodes, "arc__failed"))
        assertEquals(listOf(true, true, false, true), values(nodes, "isinstrumented"))
        assertEquals(listOf("web_shop", "shop_db", "job_db"), values(edges, "id"))
        assertEquals(listOf(4.0, 2.0, 2.0), values(edges, "secondarystat"))
    }
}
