package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.TEST_USER
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.vars.Moment
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.VariableInterpolator
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.dashboard.vars.referencedVariables
import io.github.yogevm15.grafana.dashboard.vars.replaceInfluxQl
import io.github.yogevm15.grafana.dashboard.vars.with
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class InterpolatorTest {
    private val now = Instant.parse("2024-03-05T14:07:09.045Z")

    private fun custom(
        name: String, choice: Choice, vararg options: String, multi: Boolean = true, includeAll: Boolean = true, allValue: String? = null,
    ) = VariableState(
        Variable.Custom(name, null, null, Variable.Hide.NO, choice, multi, includeAll, allValue, true, emptyList(), ""),
        options.map { Option(it, it) }, choice,
    )

    private fun several(vararg values: String) = Choice(values.map { Option(it, it) })
    private val all = Choice.of(Choice.ALL)

    private fun vars(vararg states: VariableState, range: TimeRange = TimeRange("now-6h", "now"), zone: String = "Europe/Berlin") = VariableInterpolator(
        states.toList(), Dashboard("abc", "My board", timezone = "browser"), TEST_USER.copy(orgName = "Main Org."), "default",
        Moment(range, now, ZoneId.of(zone)),
    )

    private fun check(vars: VariableInterpolator, vararg cases: Pair<String, String>, format: String? = null, scoped: Map<String, ScopedVar> = emptyMap()) =
        cases.forEach { (text, expected) -> assertEquals(text, expected, vars.replace(text, scoped, format)) }

    @Test
    fun `finds variables in every way of writing them`() {
        val v = vars(custom("host", several("a"), "a", "b", multi = false), custom("host_name", several("x"), "x", multi = false))
        check(
            v,
            "\$host" to "a", "\${host}" to "a", "[[host]]" to "a", "\${host:raw}" to "a", "[[host:csv]]" to "a", "\$host_name" to "x",
            "\${host}_name" to "a_name", "\$host.name" to "a.name", "\$host個" to "a個", "\$host/\$host" to "a/a", "" to "", "no variables" to "no variables",
            "\$unknown \${unknown} [[unknown]] \${unknown:csv} \$ \$\$ \${} \${host" to "\$unknown \${unknown} [[unknown]] \${unknown:csv} \$ \$\$ \${} \${host",
            "\$__interval \$__rate_interval \$__timeFilter(time) \$timeFilter" to "\$__interval \$__rate_interval \$__timeFilter(time) \$timeFilter",
        )
    }

    /** Compared with the test dashboard "Global variables and interpolation" in Grafana 13.4. */
    @Test
    fun `writes several values in every format`() {
        val values = arrayOf("A'A\"A", "BB\\B", "CCC")
        check(
            vars(custom("Server", all, *values)),
            "\$Server" to "{A'A\"A,BB\\B,CCC}",
            "\${Server:raw}" to "A'A\"A,BB\\B,CCC",
            "\${Server:regex}" to "(A'A\"A|BB\\\\B|CCC)",
            "\${Server:lucene}" to "(\"A'A\\\"A\" OR \"BB\\\\B\" OR \"CCC\")",
            "\${Server:glob}" to "{A'A\"A,BB\\B,CCC}",
            "\${Server:pipe}" to "A'A\"A|BB\\B|CCC",
            "\${Server:distributed}" to "A'A\"A,Server=BB\\B,Server=CCC",
            "\${Server:csv}" to "A'A\"A,BB\\B,CCC",
            "\${Server:join:; }" to "A'A\"A; BB\\B; CCC",
            "\${Server:html}" to "A&#39;A&quot;A, BB\\B, CCC",
            "\${Server:json}" to "[\"A'A\\\"A\",\"BB\\\\B\",\"CCC\"]",
            "\${Server:percentencode}" to "%7BA%27A%22A%2CBB%5CB%2CCCC%7D",
            "\${Server:uriencode}" to "%7BA%27A%22A,BB%5CB,CCC%7D",
            "\${Server:singlequote}" to "'A\\'A\"A','BB\\B','CCC'",
            "\${Server:doublequote}" to "\"A'A\\\"A\",\"BB\\B\",\"CCC\"",
            "\${Server:sqlstring}" to "'A''A\\\"A','BB\\B','CCC'",
            "\${Server:date}" to "NaN",
            "\${Server:text}" to "All",
            "\${Server:queryparam}" to "var-Server=\$__all",
            "\${Server:customqueryparam:p:x-}" to "p=x-A%27A%22A&p=x-BB%5CB&p=x-CCC",
            "\${Server:nonsense}" to "{A'A\"A,BB\\B,CCC}",
            "\${Server:prometheus}" to "(A'A\"A|BB\\\\\\\\B|CCC)",
            "\${Server:sql}" to "'A''A\"A','BB\\B','CCC'",
        )
    }

    @Test
    fun `one value of several is still a list`() = check(
        vars(custom("s", several("a.b"), "a.b", "c")),
        "\$s" to "a.b", "\${s:regex}" to "a\\.b", "\${s:lucene}" to "(\"a.b\")", "\${s:json}" to "[\"a.b\"]", "\${s:percentencode}" to "%7Ba.b%7D",
        "\${s:queryparam}" to "var-s=a.b", "\${s:text}" to "a.b", "\${s:prometheus}" to "a\\\\.b", "\${s:sql}" to "'a.b'", "\${s:0}" to "a.b",
    )

    @Test
    fun `a single value stays plain`() {
        val v = vars(
            custom("s", several("it's \"5.0\" a\\b"), multi = false, includeAll = false), custom("n", several("12"), multi = false, includeAll = false),
            custom("none", Choice(), includeAll = false), custom("m", several("x.y"), multi = false),
        )
        check(
            v,
            "\$s" to "it's \"5.0\" a\\b", "\${s:json}" to "it's \"5.0\" a\\b", "\${s:lucene}" to "it's\\ \\\"5.0\\\"\\ a\\\\b", "\${n:lucene}" to "12",
            "\${s:prometheus}" to "it\\\\'s \"5.0\" a\\\\b", "\${s:sql}" to "it''s \"5.0\" a\\b", "\${m:prometheus}" to "x\\\\.y", "\${m:sql}" to "'x.y'",
            "a\${none}b" to "ab", "\${none:lucene}" to "__empty__", "\${none:sql}" to "", "\${s:singlequote}" to "'it\\'s \"5.0\" a\\b'",
        )
        assertEquals("up{job=~\"x\\\\.y\"}", v.replace("up{job=~\"\$m\"}", format = "prometheus"))
        assertEquals("x.y", v.replace("\${m:raw}", format = "prometheus"))
    }

    @Test
    fun `All can stand for a value of its own`() = check(
        vars(custom("s", all, "a", "b", allValue = ".*"), custom("t", all, "a", allValue = "\$u-x"), custom("u", several("me"), multi = false), custom("loop", all, allValue = "\$loop!")),
        "\$s" to ".*", "\${s:regex}" to ".*", "\${s:prometheus}" to ".*", "\${s:text}" to "All", "\${s:queryparam}" to "var-s=\$__all",
        "\${s:percentencode}" to ".%2A", "\$t" to "me-x", "\$loop" to "\$loop!!!!",
    )

    @Test
    fun `follows paths in what is only known in one place`() {
        val scoped = mapOf(
            "__field" to ScopedVar(mapOf("name" to "Value", "labels" to linkedMapOf("dc" to "eu", "a b" to "x y")), "Value"),
            "__value" to ScopedVar(mapOf("raw" to 12.5, "numeric" to 12.5, "text" to "12.5 ms", "time" to 1_700_000_000_000L), "12.5 ms"),
            "__series" to ScopedVar(mapOf("name" to "A-series")),
            "__data" to ScopedVar(mapOf("fields" to listOf(mapOf("name" to "time", "text" to "noon"), mapOf("name" to "max", "text" to "9", "numeric" to 9.0)))),
            "json" to ScopedVar(JSONObject().put("list", JSONArray().put("p").put("q"))),
            "host" to ScopedVar("b", "Bee"), "__interval_ms" to ScopedVar(20_000L), "__interval" to ScopedVar("20s"), "nothing" to ScopedVar(null),
        )
        check(
            vars(custom("host", several("a"), "a", "b.c"), custom("other", several("a"))),
            "\${__field.name}" to "Value", "\${__field.labels.dc}" to "eu", "\${__field.labels[\"a b\"]}" to "x y", "\${__field.labels['a b']}" to "x y",
            "\${__field.labels}" to "dc=\"eu\", a b=\"x y\"", "\${__field.labels.__values}" to "eu, x y", "\${__field.labels.nope}" to "",
            "\${__value.raw}" to "12.5", "\${__value.text}" to "12.5 ms", "\${__value}" to "12.5 ms", "\${__value.time:date:YYYY}" to "2023",
            "\${__value.text:percentencode}" to "12.5%20ms", "\${__series.name}" to "A-series", "\${__data.fields[0].text}" to "noon",
            "\${__data.fields.max}" to "name=\"max\", text=\"9\", numeric=\"9\"", "\${__data.fields.max.numeric}" to "9", "\${__data.fields[\"max\"].text}" to "9",
            "\${json.list[1]}" to "q", "\${json.list:json}" to "[\"p\",\"q\"]", "\${json.list}" to "{p,q}",
            "\$host \${host:text}" to "b Bee", "\$__interval \$__interval_ms" to "20s 20000", "[\$nothing]" to "[]", "\$other" to "a",
            scoped = scoped,
        )
        check(vars(), "\${__value.raw} \${__field.name}" to "\${__value.raw} \${__field.name}")
        // A repeated panel's value is still escaped as the variable of the dashboard needs it.
        assertEquals("x\\\\.y", vars(custom("host", all, "x.y")).with(mapOf("host" to ScopedVar("x.y"))).replace("\$host", format = "prometheus"))
        assertEquals("'x'", vars(custom("host", all, "x")).with(mapOf("host" to ScopedVar("x"))).replace("\$host", format = "sql"))
        assertEquals("20000", vars().replace("\$__interval_ms", scoped, "prometheus"))
    }

    @Test
    fun `knows properties of options`() {
        val options = listOf(
            Option("Production", "prod", mapOf("region" to "eu", "ports" to listOf(80L, 443L))), Option("Test", "test", mapOf("region" to "us")), Option("Plain", "plain"),
        )
        val v = vars(
            custom("one", Choice(options.take(1)), multi = false).copy(options = options), custom("more", Choice(options.take(2))).copy(options = options),
            custom("plain", Choice(options.takeLast(1)), multi = false).copy(options = options),
        )
        check(
            v, "\${one.region}" to "eu", "\${one.ports[1]}" to "443", "\${one.text}" to "Production", "\${one.none}" to "", "\${more.region:csv}" to "eu,us",
            "\${more.region:text}" to "eu + us", "\${more[1]}" to "test", "\${plain.region}" to "", "\${plain.text}" to "Plain", "\${more:text}" to "Production + Test",
        )
        assertEquals("us", v.replace("\${one.region}", mapOf("one" to ScopedVar("test", "Test"))))
    }

    @Test
    fun `fills in Grafana's own`() {
        val from = now.minusSeconds(6 * 3600).toEpochMilli()
        check(
            vars(custom("a", several("x y", "z"), "x y", "z"), custom("b", all, "q")),
            "\$__from" to "$from", "\${__to}" to "${now.toEpochMilli()}", "\${__from:date}" to "2024-03-05T08:07:09.045Z",
            "\${__from:date:iso}" to "2024-03-05T08:07:09.045Z", "\${__from:date:seconds}" to "${from / 1000}", "\${__to:date:YYYY-MM}" to "2024-03",
            "\${__to:date:YYYY-MM-DD HH:mm:ss}" to "2024-03-05 15:07:09", "\${__to:text}" to "2024-03-05 15:07:09", "\${__to:date:ms}" to "${now.toEpochMilli()}",
            "\${__to:date:dddd, MMMM Do YYYY, h:mm:ss a}" to "Tuesday, March 5th 2024, 3:07:09 pm",
            "\${__to:date:ddd D MMM YY [at] H A SSS Z ZZ Q DDDD WW GGGG X}" to "Tue 5 Mar 24 at 15 PM 045 +01:00 +0100 1 065 10 2024 ${now.epochSecond}",
            "\$__range \$__range_s \$__range_ms" to "21600s 21600 21600000", "\$__dashboard \${__dashboard.uid} \${__dashboard.name}" to "My board abc My board",
            "\${__org} \${__org.name} \${__user.id} \${__user.login} \${__user.email}" to "1 Main Org. 1 demo demo@example.com", "\$__timezone" to "Europe/Berlin",
            "?\${__url_time_range}&\${__all_variables}" to "?from=now-6h&to=now&timezone=browser&var-a=x%20y&var-a=z&var-b=\$__all",
        )
        check(vars(range = TimeRange("nonsense", "now/d"), zone = "UTC"), "\${__to:date}" to "2024-03-05T23:59:59.999Z", "\$__range" to "21600s")
    }

    @Test
    fun `an automatic interval follows the time range`() {
        fun interval(from: String, count: Int = 30, min: String = "10s"): String {
            val variable = Variable.Interval("i", null, null, Variable.Hide.NO, Choice(), "1m", true, count, min)
            return vars(VariableState(variable, choice = Choice(listOf(Option("Auto", "\$__auto")))), range = TimeRange(from, "now")).replace("\$i")
        }
        assertEquals("10m", interval("now-6h"))
        assertEquals("10s", interval("now-1m"))
        assertEquals("100ms", interval("now-1s", min = "1ms", count = 10))
        assertEquals("7d", interval("now-1y"))
        assertEquals("1h", interval("now-6h", min = ">1h"))
        assertEquals("6h", interval("now-6h", count = 0))
    }

    @Test
    fun `other kinds of variables`() {
        fun <T> make(build: (String, String?, String?, Variable.Hide, Choice) -> T, name: String, value: String) = build(name, null, null, Variable.Hide.NO, Choice.of(value))
        val filters = listOf(AdHocFilter("job", "=", "a\"b"), AdHocFilter("dc", "=|", "e.u", listOf("e.u", "us")))
        val adHoc = Variable.AdHoc("f", null, null, Variable.Hide.NO, Choice(), null, filters, emptyList())
        val states = listOf(make(Variable::Text, "t", "some text"), make(Variable::Constant, "c", "fixed")).map { VariableState(it as Variable, choice = it.current) }
        check(
            vars(*states.toTypedArray(), VariableState(adHoc, filters = filters)),
            "\$t" to "some text", "\${t:queryparam}" to "var-t=some%20text", "\$c" to "fixed", "\${c:queryparam}" to "var-c=fixed",
            "\$f" to "job=\"a\\\"b\",dc=~\"e\\\\.u|us\"", "\${f:queryparam}" to "var-f=job%7C%3D%7Ca%22b&var-f=dc%7C%3D__gfp__%7Ce.u%7Cus",
        )
    }

    @Test
    fun `InfluxQL has values inside and outside of expressions`() {
        val v = vars(custom("one", several("a/b.c"), multi = false, includeAll = false), custom("more", several("x.y", "z")), custom("n", several("5m"), multi = false))
        assertEquals(
            "SELECT 1 WHERE a = 'a/b.c' AND b =~ /^a\\/b\\.c$/ AND c !~ /^(x\\.y|z)$/ GROUP BY time(5m)",
            v.replaceInfluxQl("SELECT 1 WHERE a = '\$one' AND b =~ /^\$one$/ AND c !~ /^\$more$/ GROUP BY time(\$n)"),
        )
    }

    @Test
    fun `lists the variables a text or JSON asks for`() {
        assertEquals(setOf("a", "b", "c", "__from", "d"), referencedVariables("\$a \${b:csv} [[c]] \${__from:date} \${d.x[\"y\"]:raw} $ a"))
        assertEquals(emptySet<String>(), referencedVariables("none"))
        val json = JSONObject().put("x", JSONArray().put("\$a").put(1).put(JSONObject().put("\${b}", JSONObject.NULL)))
        assertEquals(setOf("a", "b"), referencedVariables(json))
    }
}
