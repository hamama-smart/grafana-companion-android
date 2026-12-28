package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.TEST_USER
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Section
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.model.Variable.Refresh
import io.github.yogevm15.grafana.dashboard.model.Variable.Sort
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.vars.JsRegex
import io.github.yogevm15.grafana.dashboard.vars.VariableProblem
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.dashboard.vars.Variables
import io.github.yogevm15.grafana.dashboard.vars.optionsOf
import io.github.yogevm15.grafana.dashboard.vars.parseCustom
import io.github.yogevm15.grafana.dashboard.vars.sortOptions
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VariablesTest {
    private val now = Instant.ofEpochSecond(1_700_000_000)
    private val range = TimeRange("now-1h", "now")

    /** What was asked, as "path?query" without the time, and "path body" for a POST. */
    private val asked = CopyOnWriteArrayList<String>()
    private var answer: suspend (String) -> Pair<Int, String> = { 200 to "{}" }

    private val session = object : GrafanaSession {
        override val baseUrl = "http://grafana/sub/".toHttpUrl()
        override val user = TEST_USER
        override suspend fun open(request: Request): Response {
            val url = request.url.newBuilder().removeAllQueryParameters("start").removeAllQueryParameters("end").removeAllQueryParameters("limit").build()
            val query = (0 until url.querySize).joinToString("&") { "${url.queryParameterName(it)}=${url.queryParameterValue(it)}" }
            val body = request.body?.let { b -> Buffer().also(b::writeTo).readUtf8() }
            val what = url.encodedPath.removePrefix("/sub/api/") + (if (query.isEmpty()) "" else "?$query") + (body?.let { " $it" } ?: "")
            asked += what
            val (code, text) = answer(what)
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("").body(text.toResponseBody()).build()
        }
    }

    private fun source(uid: String, type: String, settings: JSONObject = JSONObject(), backend: Boolean = true) =
        DataSourceInfo(uid, "The $uid", type, uid == "prom", backend, settings)

    private val sources = DataSources(
        listOf(
            source("prom", "prometheus"), source("prom2", "prometheus"), source("loki", "loki"), source("test", "grafana-testdata-datasource"), source("my", "mysql"),
            source("influx", "influxdb"), source("elastic", "elasticsearch", JSONObject().put("index", "[logs-]YYYY.MM").put("timeField", "ts")),
            source("graphite", "graphite"), source("cw", "cloudwatch", JSONObject().put("defaultRegion", "eu-west-1")), source("own", "some-datasource"),
            source("web", "browser-datasource", backend = false),
        ),
    )

    private fun query(
        name: String, query: Any, source: String? = "prom", multi: Boolean = false, all: Boolean = false, current: Choice = Choice(), regex: String? = null,
        sort: Sort = Sort.NONE, refresh: Refresh = Refresh.ON_LOAD, options: List<Option> = emptyList(), fixed: List<Option> = emptyList(), first: Boolean = true,
        applyTo: String? = null, allValue: String? = null,
    ) = Variable.Query(
        name, null, null, Variable.Hide.NO, current, multi, all, allValue, true, options, source?.let { DataSourceRef(null, it) },
        query as? JSONObject ?: JSONObject().put("query", query), regex, applyTo, sort, refresh, fixed, first,
    )

    private fun custom(name: String, query: String, multi: Boolean = false, all: Boolean = false, current: Choice = Choice(), json: Boolean = false, allValue: String? = null) =
        Variable.Custom(name, null, null, Variable.Hide.NO, current, multi, all, allValue, true, emptyList(), query, json)

    private fun picked(vararg values: String) = Choice(values.map { Option(it, it) })

    private fun variables(vararg variables: Variable, initial: Map<String, List<String>> = emptyMap(), layout: Layout = Layout.Grid(emptyList())) =
        Variables(Dashboard("uid", "Board", variables = variables.toList(), layout = layout), GrafanaRest(session), { sources }, initial)

    private suspend fun Variables.load(onlyTimeDependent: Boolean = false, range: TimeRange = this@VariablesTest.range) = load(range, now, ZoneOffset.UTC, onlyTimeDependent)
    private suspend fun Variables.pick(name: String, choice: Choice) = pick(name, choice, range, now, ZoneOffset.UTC)
    private operator fun Variables.get(name: String): VariableState = state.value.first { it.name == name }
    private val VariableState.values get() = options.map { it.value }

    /** Loads one variable and says what was asked and found. */
    private fun ask(variable: Variable, reply: String = "{}"): Pair<List<String>, List<Option>> = runBlocking {
        asked.clear()
        answer = { 200 to reply }
        val vars = variables(custom("job", "a.b, c", multi = true, all = true, current = Choice.of(Choice.ALL)), custom("plain", "it's"), variable)
        vars.load()
        val state = vars[variable.name]
        assertNull(state.problem)
        assertFalse(state.isLoading)
        asked.toList() to state.options
    }

    private fun values(vararg values: String) = JSONObject().put("status", "success").put("data", JSONArray(values.toList())).toString()

    @Test
    fun `keeps to the default data source when the dashboard says so`() = runBlocking {
        fun ds(current: Choice, regex: String? = null) = Variable.DataSource("ds", null, null, Variable.Hide.NO, current, false, false, null, true, emptyList(), "prometheus", regex)
        val others = DataSources(listOf(source("alpha", "prometheus")) + sources.all)
        suspend fun loaded(variable: Variable) = Variables(Dashboard("uid", "Board", variables = listOf(variable)), GrafanaRest(session), { others }).also { it.load() }["ds"]
        val state = loaded(ds(picked("default")))
        assertEquals(picked("default"), state.choice)
        assertEquals(listOf("alpha", "prom", "default", "prom2"), state.values)
        assertEquals(listOf("alpha", "prom", "prom2"), loaded(ds(picked("prom"))).values)
        assertEquals(picked("alpha").values, loaded(ds(picked("default"), "/alpha/")).choice.values)
    }

    @Test
    fun `takes everything when the values can't be loaded and none is picked`() = runBlocking {
        answer = { 500 to """{"message":"broken"}""" }
        val vars = variables(query("new", "label_values(a)", all = true), query("old", "label_values(a)", all = true, current = picked("x")), query("one", "label_values(a)"))
        vars.load()
        assertEquals(listOf(true, false, false), listOf("new", "old", "one").map { vars[it].choice.isAll })
        assertEquals(listOf("x"), vars["old"].choice.values)
        assertEquals("broken", vars["new"].problem)
    }

    @Test
    fun `asks Prometheus in all its ways`() {
        fun check(text: Any, path: String) {
            val (paths, options) = ask(query("v", text), values("x", "y"))
            assertEquals(listOf(path), paths)
            assertEquals(listOf("x", "y"), options.map { it.value })
        }
        val api = "datasources/uid/prom/resources/api/v1"
        check("label_names()", "$api/labels")
        check("label_names(node)", "$api/labels?match[]={__name__=~\".*node.*\"}")
        check("label_values(job)", "$api/label/job/values")
        check("label_values({}, job)", "$api/label/job/values")
        check("label_values(up{job=~\"\$job\", dc=\"\$plain\"}, instance) ", "$api/label/instance/values?match[]=up{job=~\"(a\\\\.b|c)\", dc=\"it\\\\'s\"}")
        check("label_values(up, k8s.pod)", "$api/label/U__k8s_2E_pod/values?match[]=up")
        check("metrics(node_.*)", "$api/label/__name__/values?match[]={__name__=~\"node_.*\"}")
        check(JSONObject().put("query", "label_values(up, job)").put("qryType", 1).put("refId", "x"), "$api/label/job/values?match[]=up")
        check(JSONObject().put("__legacyStringValue", "label_values(job)"), "$api/label/job/values")
        val filters = JSONArray().put(JSONObject().put("label", "a").put("op", "=").put("value", "b"))
        check(JSONObject().put("qryType", 1).put("label", "job").put("metric", "up").put("labelFilters", filters), "$api/label/job/values?match[]=up{a=\"b\"}")

        val series = """{"data":[{"__name__":"up","job":"a","dc":"x"},{"job":"b"}]}"""
        assertEquals(
            listOf("$api/series?match[]=up{a=\"1\"}") to listOf("up{dc=\"x\",job=\"a\"}", "{job=\"b\"}"),
            ask(query("v", "up{a=\"1\"}"), series).let { (a, b) -> a to b.map { it.value } },
        )
        val vector = """{"data":{"resultType":"vector","result":[{"metric":{"__name__":"up","job":"a"},"value":[1700000000.5,"0.25"]},{"metric":{},"value":[1700000000,"NaN"]}]}}"""
        val (paths, options) = ask(query("v", "query_result(topk(1,\nup[\$__range]))"), vector)
        assertEquals(listOf("$api/query?query=topk(1,up[3600s])&time=1700000000"), paths)
        assertEquals(listOf("up{job=\"a\"} 0.25 1700000000500", "{} NaN 1700000000000"), options.map { it.value })
        assertEquals(listOf("3"), ask(query("v", "query_result(scalar(x))"), """{"data":{"resultType":"scalar","result":[1,"3"]}}""").second.map { it.value })
        assertEquals(emptyList<Option>(), ask(query("v", "label_values()"))
            .second)
    }

    @Test
    fun `falls back to the proxy and says what went wrong`() = runBlocking {
        answer = { if ("/resources/" in it) 404 to """{"message":"Not found"}""" else 200 to values("x") }
        val vars = variables(query("v", "label_values(job)"))
        vars.load()
        assertEquals("datasources/proxy/uid/prom/api/v1/label/job/values", asked.last())
        assertEquals(picked("x"), vars["v"].choice)

        answer = { 400 to """{"status":"error","error":"parse error: unexpected end"}""" }
        vars.load()
        assertEquals("parse error: unexpected end", vars["v"].problem)
        assertEquals("What was there stays", listOf("x"), vars["v"].values)
        answer = { throw IOException("down") }
        vars.load()
        assertEquals(VariableProblem.Offline, vars["v"].cause)
        answer = { 403 to """{"message":"No"}""" }
        vars.load()
        assertEquals("No" to VariableProblem.NotAllowed, vars["v"].problem to vars["v"].cause)
        answer = { 200 to values("y") }
        vars.load()
        assertNull(vars["v"].problem)
        assertEquals(picked("y"), vars["v"].choice)

        val others = variables(query("a", "x", "gone"), query("b", "x", "web"), query("c", "x", regex = "/(/"), query("d", JSONObject()))
        others.load()
        assertEquals(VariableProblem.DataSourceMissing("gone"), others["a"].cause)
        assertEquals(VariableProblem.NotSupported("The web"), others["b"].cause)
        assertTrue(others["c"].problem!!.startsWith("Not a valid regular expression"))
        assertNull(others["d"].problem)
    }

    @Test
    fun `asks other data sources in their own way`() {
        fun check(variable: Variable, reply: String, path: String, vararg found: Option) = ask(variable, reply).let { (paths, options) ->
            assertTrue("$paths", paths.single().startsWith(path))
            assertEquals(found.toList(), options)
        }
        fun o(value: String, text: String = value) = Option(text, value)
        fun frame(vararg fields: Pair<String, List<Any?>>) = JSONObject().put(
            "results",
            JSONObject().put("A", JSONObject().put("frames", JSONArray().put(
                JSONObject().put("schema", JSONObject().put("fields", JSONArray(fields.map { (name, values) ->
                    JSONObject().put("name", name).put("type", if (values.first() is String) "string" else "number")
                }))).put("data", JSONObject().put("values", JSONArray(fields.map { (_, values) -> JSONArray(values) }))),
            ))),
        ).toString()
        fun posted(text: String) = JSONObject(text.substringAfter(' ')).getJSONArray("queries").getJSONObject(0)

        val loki = "datasources/uid/loki/resources"
        check(query("v", "label_names()", "loki"), values("x"), "$loki/labels", o("x"))
        check(query("v", "label_values({job=~\"\$job\"}, pod)", "loki"), values("x"), "$loki/label/pod/values?query={job=~\"(a\\\\.b|c)\"}", o("x"))
        check(query("v", JSONObject().put("type", 1).put("label", "pod").put("stream", ""), "loki"), values("x"), "$loki/label/pod/values", o("x"))
        check(query("v", JSONObject().put("type", 0), "loki"), """{"status":"success"}""", "$loki/labels")

        check(query("v", "SELECT x FROM t WHERE a IN (\$job) AND b='\$plain'", "my"), frame("x" to listOf("p", "q", "p")), "ds/query", o("p"), o("q"))
        assertEquals("SELECT x FROM t WHERE a IN ('a.b','c') AND b='it''s'", posted(asked.single()).getString("rawSql"))
        check(
            query("v", JSONObject().put("rawSql", "SELECT").put("format", "table"), "my"), frame("__text" to listOf("One", "Two"), "__value" to listOf(1, 2)),
            "ds/query", o("1", "One"), o("2", "Two"),
        )
        check(query("v", "SHOW TAG VALUES WHERE a =~ /^\$job$/", "influx"), frame("time" to listOf(1), "value" to listOf("p", "q")), "ds/query", o("p"), o("q"))
        assertEquals("SHOW TAG VALUES WHERE a =~ /^(a\\.b|c)$/", posted(asked.single()).getString("query"))

        check(query("v", """{"find":"terms","field":"host","query":"dc:${'$'}job"}""", "elastic"), frame("host" to listOf("p"), "Count" to listOf(3)), "ds/query", o("p"))
        posted(asked.single()).let {
            assertEquals("dc:(\"a.b\" OR \"c\")", it.getString("query"))
            assertEquals("ts" to "host", it.getString("timeField") to it.getJSONArray("bucketAggs").getJSONObject(0).getString("field"))
        }
        val caps = """{"fields":{"b":{"keyword":{}},"a":{"long":{}},"_id":{"_id":{"metadata_field":true}},"o":{"object":{}}}}"""
        check(query("v", """{"find":"fields"}""", "elastic"), caps, "datasources/uid/elastic/resources/logs-*/_field_caps?fields=*", o("a"), o("b"))
        check(query("v", """{"find":"fields","type":"number"}""", "elastic"), caps, "datasources/uid/elastic/resources/", o("a"))

        check(query("v", "servers.\$job.*", "graphite"), """[{"text":"p"},{"text":"q"}]""", "datasources/uid/graphite/resources/metrics/find", o("p"), o("q"))
        assertEquals("servers.{a.b,c}.*", JSONObject(asked.single().substringAfter(' ')).getString("query"))
        check(query("v", "tag_values(host, dc=eu)", "graphite"), """["p"]""", "datasources/uid/graphite/resources/tags/autoComplete/values", o("p"))

        check(
            query("v", "dimension_values(default,AWS/EC2,CPU,InstanceId,{\"Job\":\"\$job\"})", "cw"), """[{"value":"i-1"},{"value":"i-2"}]""",
            "datasources/uid/cw/resources/dimension-values?region=eu-west-1&namespace=AWS/EC2&accountId=&metricName=CPU&dimensionKey=InstanceId&dimensionFilters={\"Job\":[\"a.b\",\"c\"]}",
            o("i-1"), o("i-2"),
        )
        check(query("v", JSONObject().put("queryType", "regions").put("region", "us"), "cw"), """[{"value":{"name":"us"}}]""", "datasources/uid/cw/resources/regions", o("default"), o("us"))

        check(query("v", "SHOW x", "own"), frame("n" to listOf(1), "text" to listOf("p"), "value" to listOf(7)).replace("\"A\"", "\"v\""), "ds/query", Option("p", "7", mapOf("n" to "1")))
    }

    @Test
    fun `makes up the tree of TestData`() {
        fun tree(query: String) = ask(query("v", query, "test"), "").also { assertTrue(it.first.isEmpty()) }.second.map { it.value }
        assertEquals("ABCDEFGH".map { it.toString() }, tree("*"))
        assertEquals("ABCDEFGH".map { "A$it" }, tree("A.*"))
        assertEquals(16, tree("{A,B}.*").size)
        assertEquals("ABCDEFGH".map { "ABC$it" }, tree("A.AB.ABC.*"))
        assertEquals(listOf("AB"), tree("A.AB*"))
        assertEquals(listOf("value.1"), tree("value.1"))
        assertEquals(emptyList<String>(), tree("nope.*"))
    }

    @Test
    fun `picks names and values with a regular expression`() {
        val found = listOf("go{instance=\"a:90\",job=\"p\"} 1", "go{instance=\"b:90\",job=\"n\"} 1").map { Option(it, it) }
        fun check(regex: String, vararg expected: Pair<String, String>) =
            assertEquals(regex, expected.map { (text, value) -> Option(text, value) }, optionsOf(found, query("v", ""), JsRegex.parse(regex)))
        val same = found.map { it.text to it.value }.toTypedArray()
        check("/unknown/")
        check("/go/", *same)
        check("go")
        check("go.*", *same)
        check("/(go)/", "go" to "go")
        check("/go{(\\w+)/", "instance" to "instance")
        check("/instance=\"(?<value>[^\"]+)/", "a:90" to "a:90", "b:90" to "b:90")
        check("/instance=\"(?<value>[^\"]+)|job=\"(?<text>[^\"]+)/g", "p" to "a:90", "n" to "b:90")
        check("/instance=\"(?<value>[^\"]+)|job=\"(?<text>[^\"]+)/", "a:90" to "a:90", "b:90" to "b:90")
        check("/JOB=\"(?<the_job>[^\"]+)\"}/i", "p" to "p", "n" to "n")
        check("/\"([^\"]+)\"/g", "a:90" to "a:90", "p" to "p", "b:90" to "b:90", "n" to "n")
        check("/[[]|[^\\]]{99}/")

        val named = listOf(Option("Prod 1", "x1"), Option("Test 2", "x2"), Option("Again", "x2"))
        assertEquals(listOf(Option("1", "1")), optionsOf(named, query("v", "", applyTo = "text"), JsRegex.parse("/Prod (\\d)/")))
        val fixed = listOf(Option("Fixed", "f"), Option("Two", "x2"))
        assertEquals(listOf("f", "x2", "x1"), optionsOf(named, query("v", "", fixed = fixed), null).map { it.value })
        assertEquals(listOf("x1", "f", "x2"), optionsOf(named, query("v", "", fixed = fixed, first = false), null).map { it.value })
    }

    @Test
    fun `sorts as Grafana does`() {
        fun sorted(sort: Sort, vararg texts: String) = sortOptions(texts.map { Option(it, it) }, sort).joinToString(" ") { it.text }
        assertEquals("b B a", sorted(Sort.NONE, "b", "B", "a"))
        assertEquals("B C a", sorted(Sort.ALPHA_ASC, "a", "C", "B"))
        assertEquals("a C B", sorted(Sort.ALPHA_DESC, "a", "C", "B"))
        assertEquals("a B C", sorted(Sort.ALPHA_IGNORE_CASE_ASC, "C", "a", "B"))
        assertEquals("C B a", sorted(Sort.ALPHA_IGNORE_CASE_DESC, "C", "a", "B"))
        assertEquals("none x2 a10y3", sorted(Sort.NUM_ASC, "a10y3", "x2", "none"))
        assertEquals("a10y3 x2 none", sorted(Sort.NUM_DESC, "a10y3", "x2", "none"))
        assertEquals("4m1 4m2 4m10 12-lax lhr01 sjc01 SJC2", sorted(Sort.NATURAL_ASC, "SJC2", "4m10", "sjc01", "12-lax", "4m2", "4m1", "lhr01"))
        assertEquals("10 2 1", sorted(Sort.NATURAL_DESC, "10", "1", "2"))
    }

    @Test
    fun `reads custom values`() = runBlocking {
        assertEquals(
            listOf(Option("a", "a"), Option("b,c", "b,c"), Option("Name", "value"), Option("http://x", "http://x"), Option("A : B", "c")),
            parseCustom("a, b\\,c, Name : value,http://x,A : B : c"),
        )
        assertEquals(emptyList<Option>(), parseCustom(""))
        val vars = variables(
            custom("x", "q, r"), custom("y", "\$x-1,2"), custom("bad", "{\"a\":1}", json = true),
            custom("j", """[{"text":"Prod","value":"p","region":"eu","n":{"m":1}},{"value":7}]""", json = true, multi = true),
        )
        vars.load()
        assertEquals(listOf("q-1", "2"), vars["y"].values)
        assertEquals(listOf(Option("Prod", "p", mapOf("text" to "Prod", "value" to "p", "region" to "eu", "n" to mapOf("m" to 1))), Option("7", "7", mapOf("value" to 7))), vars["j"].options)
        assertEquals("eu 1", vars.interpolator(range, now, ZoneOffset.UTC).replace("\${j.region} \${j.n.m}"))
        assertTrue(vars["bad"].problem != null)
    }

    @Test
    fun `starts with the address, then what was saved, then the first`() = runBlocking {
        suspend fun choice(variable: Variable, vararg address: String): Choice {
            val vars = variables(variable, initial = if (address.isEmpty()) emptyMap() else mapOf("v" to address.toList()))
            vars.load()
            return vars["v"].choice
        }
        val list = "a,b,Name : c"
        assertEquals(picked("a"), choice(custom("v", list)))
        assertEquals(picked("b"), choice(custom("v", list, current = picked("b"))))
        assertEquals(picked("a"), choice(custom("v", list, current = picked("gone"))))
        assertEquals(picked("a"), choice(custom("v", list, current = Choice.of(Choice.ALL))))
        assertEquals("found by its name", listOf("c"), choice(custom("v", list, current = picked("Name"))).values)
        assertTrue(choice(custom("v", list, all = true)).isAll)
        assertTrue(choice(custom("v", list, all = true, multi = true, current = picked("gone"))).isAll)
        assertEquals(picked("a", "b"), choice(custom("v", list, multi = true, current = picked("a", "gone", "b"))))
        assertEquals(picked("b"), choice(custom("v", list, current = picked("a")), "b"))
        assertEquals(Choice(listOf(Option("Name", "c"))), choice(custom("v", list), "c"))
        assertEquals("typed in", picked("other"), choice(custom("v", list), "other"))
        assertEquals(picked("a", "other"), choice(custom("v", list, multi = true), "a", "other"))
        assertEquals(picked("a"), choice(custom("v", list), "a", "b"))
        assertTrue(choice(custom("v", list, all = true), "All").isAll)
        assertTrue(choice(custom("v", list, all = true), Choice.ALL).isAll)
        assertTrue(choice(custom("v", list, all = true, allValue = ".*"), ".*").isAll)
        assertEquals(Choice(), choice(custom("v", "")))
        assertTrue(choice(custom("v", "", all = true)).isAll)
    }

    @Test
    fun `keeps what still exists when the time changes`() = runBlocking {
        val vars = variables(
            query("host", "label_values(host)", multi = true, refresh = Refresh.ON_TIME_CHANGE, current = picked("a", "b")), query("once", "label_values(once)"),
            query("never", "label_values(never)", refresh = Refresh.NEVER, options = listOf(ALL, Option("s", "s"))), query("below", "label_values(up{h=~\"\$host\"}, x)"),
        )
        answer = { 200 to values("a", "b") }
        vars.load()
        assertEquals(3, asked.size)
        assertEquals(listOf("s"), vars["never"].values)
        asked.clear()
        vars.load(onlyTimeDependent = true)
        assertEquals("host again, and nothing below it since it stayed the same", 1, asked.size)
        asked.clear()
        answer = { 200 to values("b", "c") }
        vars.load(onlyTimeDependent = true)
        assertEquals(picked("b"), vars["host"].choice)
        assertEquals(listOf("host/values", "x/values?match[]=up{h=~\"b\"}"), asked.map { it.substringAfter("label/") })
    }

    @Test
    fun `loads in order, and again only what depends on a pick`() = runBlocking {
        answer = { path -> 200 to values(*(1..2).map { path.substringAfter("label/").substringBefore('/') + it + path.substringAfter("m=\"", "").substringBefore('"') }.toTypedArray()) }
        val vars = variables(
            query("c", "label_values(x{m=\"\$b\"}, c)"), query("b", "label_values(x{m=\"\$a\"}, b)"), query("a", "label_values(a)"),
            query("other", "label_values(other)"), custom("free", "x,y"), query("self", "label_values(x{m=\"\$self\$round\"}, self)"), query("round", "label_values(x{m=\"\$self\"}, round)"),
        )
        withTimeout(5000) { vars.load() }
        assertEquals("c1b1a1", vars["c"].choice.values.single())
        assertEquals(setOf("a", "b", "c"), vars.dependentOn("a"))
        asked.clear()
        vars.pick("a", picked("a2"))
        assertEquals(2, asked.size)
        assertEquals("c1b1a2", vars["c"].choice.values.single())
        asked.clear()
        vars.pick("a", picked("a2"))
        vars.pick("free", picked("y"))
        assertTrue(asked.isEmpty())
        assertEquals(picked("y"), vars["free"].choice)
    }

    @Test
    fun `the last pick wins`() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        answer = { path -> if ("\"q\"" in path) slow.await(); 200 to values("of " + path.substringAfter("a=\"", "").substringBefore('"')) }
        val vars = variables(custom("a", "p,q,r,s"), query("b", "label_values(x{a=\"\$a\"}, b)"))
        vars.load()
        assertEquals(picked("of p"), vars["b"].choice)
        val first = launch { vars.pick("a", picked("q")) }
        while (asked.none { "\"q\"" in it }) yield()
        assertTrue(vars["b"].isLoading)
        vars.pick("a", picked("r"))
        assertEquals(picked("of r"), vars["b"].choice)
        assertFalse(vars["b"].isLoading)
        slow.complete(Unit)
        first.join()
        assertEquals("of r", vars["b"].choice.values.single())
    }

    @Test
    fun `what a cancelled call left is done by the next`() = runBlocking {
        val never = CompletableDeferred<Unit>()
        var isStuck = true
        answer = { path -> if (isStuck && "/b/" in path) never.await(); 200 to values("of " + path.substringAfter("a=\"", "").substringBefore('"')) }
        val vars = variables(custom("a", "p,q"), query("b", "label_values(x{a=\"\$a\"}, b)"), custom("z", "1,2"))
        val job = launch { vars.load() }
        while (asked.isEmpty()) yield()
        job.cancelAndJoin()
        assertFalse(vars["b"].isLoading)
        isStuck = false
        vars.pick("z", picked("2"))
        assertEquals(listOf("of p"), vars["b"].values)
        isStuck = true
        val pick = launch { vars.pick("a", picked("q")) }
        while ("\"q\"" !in asked.last()) yield()
        pick.cancelAndJoin()
        isStuck = false
        vars.pick("z", picked("1"))
        assertEquals(listOf("of q"), vars["b"].values)
    }

    @Test
    fun `the end of the session is told`() = runBlocking {
        answer = { throw UnauthorizedException() }
        val vars = variables(query("a", "label_values(a)"), query("b", "label_values(b)"))
        assertTrue(runCatching { vars.load() }.exceptionOrNull() is UnauthorizedException)
        assertFalse(vars["a"].isLoading || vars["b"].isLoading)
    }

    @Test
    fun `a data source that refuses doesn't end the session`() = runBlocking {
        answer = { if ("/resources/" in it) throw UnauthorizedException() else 200 to "{}" }
        val vars = variables(query("a", "label_values(a)"))
        vars.load()
        assertEquals("Authentication to data source failed", vars["a"].problem)
    }

    @Test
    fun `picks are tidied up`() = runBlocking {
        val vars = variables(custom("m", "a,Bee : b,c", multi = true, all = true), custom("s", "a,b"), interval("i", auto = true))
        vars.load()
        assertEquals(listOf("All", "a", "Bee", "c"), vars["m"].options.map { it.text })
        vars.pick("m", Choice(listOf(ALL, Option("b", "b"))))
        assertEquals(Choice(listOf(Option("Bee", "b"))), vars["m"].choice)
        vars.pick("m", Choice(listOf(Option("b", "b"), ALL)))
        assertTrue(vars["m"].choice.isAll)
        vars.pick("m", Choice())
        assertTrue("nothing means All", vars["m"].choice.isAll)
        vars.pick("s", picked("typed"))
        assertEquals(picked("typed"), vars["s"].choice)
        vars.pick("nope", picked("x"))
        vars.pick("i", Choice(listOf(Option("Auto", "\$__auto"))))
        assertEquals("2m", vars.interpolator(range, now, ZoneOffset.UTC).replace("\$i"))
        assertEquals(listOf("var-m" to "\$__all", "var-s" to "typed", "var-i" to "\$__auto"), vars.toParameters())
    }

    private fun interval(name: String, auto: Boolean, current: Choice = Choice()) = Variable.Interval(name, null, null, Variable.Hide.NO, current, "1m,10m, 1h", auto, 30, "10s")

    @Test
    fun `other kinds of variables`() = runBlocking {
        val hide = Variable.Hide.NO
        val ds = Variable.DataSource("ds", null, null, hide, Choice(), true, false, null, true, emptyList(), "prometheus", "/^The prom/")
        val vars = variables(
            ds, query("jobs", "label_values(job)", "\${ds}"), interval("i", false, picked("5m")), interval("old", true, picked("\$__auto_interval_old")),
            Variable.Text("t", null, null, hide, picked("x")), Variable.Constant("c", null, null, hide, picked("k")),
            Variable.Switch("on", null, null, hide, Choice(), "yes", "no"), Variable.GroupBy("g", null, null, hide, Choice(), DataSourceRef("loki", null), emptyList()),
            initial = mapOf("ds" to listOf("prom", "prom2"), "t" to listOf("from address"), "c" to listOf("no"), "on" to listOf("yes"), "g" to listOf("a,Label")),
        )
        answer = { 200 to values("of " + it.substringAfter("uid/").substringBefore('/')) }
        vars.load()
        assertEquals(listOf("prom", "prom2"), vars["ds"].values)
        assertEquals("The prom", vars["ds"].options[0].text)
        assertEquals("asks each", listOf("of prom", "of prom2"), vars["jobs"].values)
        assertEquals(listOf("of loki"), vars["g"].values)
        assertEquals("{prom,prom2} 1m 2m from address k yes a", vars.interpolator(range, now, ZoneOffset.UTC).replace("\$ds \$i \$old \$t \$c \$on \$g"))
        assertEquals(
            listOf("ds" to "prom", "ds" to "prom2", "jobs" to "of prom", "i" to "1m", "old" to "\$__auto", "t" to "from address", "on" to "yes", "g" to "a"),
            vars.toParameters().map { (a, b) -> a.removePrefix("var-") to b },
        )
    }

    @Test
    fun `filters go to their data source`() = runBlocking {
        val base = listOf(AdHocFilter("env", "=", "prod"))
        val filters = Variable.AdHoc("f", null, null, Variable.Hide.NO, Choice(), DataSourceRef("prometheus", "prom"), listOf(AdHocFilter("a", "=", "b")), base)
        val vars = variables(filters, custom("dc", "eu"), initial = mapOf("f" to listOf("job|=|x__gfp__y", "dc|=~|\$dc", "broken")))
        answer = { 200 to values("job", "dc", "pod") }
        vars.load()
        assertEquals(mapOf("prom" to base + AdHocFilter("job", "=", "x|y") + AdHocFilter("dc", "=~", "eu")), vars.adHocFilters())
        assertEquals(listOf("var-f" to "job|=|x__gfp__y", "var-f" to "dc|=~|\$dc", "var-dc" to "eu"), vars.toParameters())
        assertEquals("already used ones are left out", listOf("pod"), vars.filterKeys("f").map { it.value })
        vars.filterValues("f", "job")
        assertEquals("datasources/uid/prom/resources/api/v1/label/job/values?match[]={dc=~\"eu\",env=\"prod\"}", asked.last())
        vars.setFilters("f", emptyList(), range, now, ZoneOffset.UTC)
        assertEquals(mapOf("prom" to base), vars.adHocFilters())
        assertEquals("var-f" to "", vars.toParameters().first())
        answer = { 500 to """{"message":"broken"}""" }
        assertEquals(emptyList<Option>(), vars.filterKeys("f"))
        assertEquals("broken", vars["f"].problem)
    }

    @Test
    fun `knows the variables of rows and tabs`() = runBlocking {
        val inner = Section("Tab", Layout.Grid(emptyList()), variables = listOf(custom("deep", "\$top-1")))
        val layout = Layout.Rows(listOf(Section("Row", Layout.Tabs(listOf(inner)), variables = listOf(custom("row", "r"), custom("top", "hidden")))))
        val vars = variables(custom("top", "t"), layout = layout)
        vars.load()
        assertEquals(listOf("top" to false, "row" to true, "deep" to true), vars.state.value.map { it.name to it.isLocal })
        assertEquals("t-1", vars.interpolator(range, now, ZoneOffset.UTC).replace("\$deep"))
    }

    private companion object {
        val ALL = Option("All", Choice.ALL)
    }
}
