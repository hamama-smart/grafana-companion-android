package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.TEST_USER
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.colorScale
import io.github.yogevm15.grafana.dashboard.field.fieldMatcher
import io.github.yogevm15.grafana.dashboard.field.fieldName
import io.github.yogevm15.grafana.dashboard.field.frameMatcher
import io.github.yogevm15.grafana.dashboard.field.frameName
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.field.reduceValues
import io.github.yogevm15.grafana.dashboard.field.valueMatcher
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Matcher
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.ThresholdStep
import io.github.yogevm15.grafana.dashboard.model.Thresholds
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfig
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import io.github.yogevm15.grafana.dashboard.vars.Moment
import io.github.yogevm15.grafana.dashboard.vars.VariableInterpolator
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun booleans(name: String, vararg values: Boolean?) = Field(name, FieldType.BOOLEAN, values.toList())

/** An override as in a dashboard's JSON. */
internal fun override(matcher: String, options: String, vararg properties: Pair<String, String?>) =
    """{"matcher":{"id":"$matcher","options":$options},"properties":[${properties.joinToString { (id, value) -> """{"id":"$id","value":$value}""" }}]}"""

/** Names, settings, colors and links of fields, compared with Grafana 13.4. */
class FieldsTest {
    private val green = namedColor("green", true)
    private val red = namedColor("red", true)
    private val vars = Choice(listOf(Option("web 1", "web 1"), Option("web2", "web2"))).let { picked ->
        VariableInterpolator(
            listOf(VariableState(Variable.Custom("host", null, null, Variable.Hide.NO, picked, true, false, null, true, emptyList(), ""), picked.options, picked)),
            Dashboard("abc", "My board"), TEST_USER, "default", Moment(TimeRange("now-6h", "now"), Instant.ofEpochMilli(NOW), UTC),
        )
    }

    private fun env(panelType: String? = "stat") = FieldEnv(true, UTC, vars, NOW - 6 * HOUR, NOW, panelType)
    private fun shown(frames: List<Frame>, config: String = "{}", env: FieldEnv = env()): List<DisplayFrame> = processFields(frames, parseFieldConfigSource(JSONObject(config)), env)
    private fun shown(field: Field, defaults: String = "{}", env: FieldEnv = env()): DisplayField = shown(listOf(Frame(fields = listOf(field))), """{"defaults":$defaults}""", env)[0].fields[0]
    private fun Field.with(config: String) = copy(config = parseFieldConfig(JSONObject(config)))

    private fun names(vararg frames: Frame) = frames.flatMap { frame -> frame.fields.map { fieldName(it, frame, frames.toList()) } }

    @Test
    fun `names fields by what sets them apart`() {
        fun value(vararg labels: Pair<String, String>, name: String = "Value") = numbers(name, 1, labels = mapOf(*labels))
        assertEquals(listOf("Time", "cpu"), names(Frame(fields = listOf(times(2), numbers("cpu", 1)))))
        assertEquals(listOf("web1"), names(Frame(fields = listOf(value("host" to "web1")))))
        assertEquals(listOf("""{a="1", b="2"}"""), names(Frame(fields = listOf(value("b" to "2", "a" to "1")))))
        assertEquals(listOf("web1", "web2"), names(Frame(fields = listOf(value("host" to "web1"))), Frame(fields = listOf(value("host" to "web2")))))
        assertEquals(listOf("cpu web1"), names(Frame(fields = listOf(value("host" to "web1", name = "cpu")))))
        assertEquals(listOf("A web1", "B web1"), names(Frame("A", fields = listOf(value("host" to "web1"))), Frame("B", fields = listOf(value("host" to "web1")))))
        assertEquals(listOf("A"), names(Frame("A", fields = listOf(value()))))
        assertEquals(listOf("Value"), names(Frame(fields = listOf(value()))))
        assertEquals(listOf("Value 1", "Value 2"), names(Frame(fields = listOf(value(), value()))))
        assertEquals(listOf("Value"), names(Frame(fields = listOf(value(name = "")))))
        // One field has two labels, so the value of a label alone wouldn't say enough.
        assertEquals(listOf("""{host="a"}""", """{host="a", job="b"}"""), names(Frame(fields = listOf(value("host" to "a"), value("host" to "a", "job" to "b")))))
        val named = listOf(value("a" to "b").with("""{"displayName":"set","displayNameFromDS":"x"}"""), value().with("""{"displayNameFromDS":"from source"}"""))
        assertEquals(listOf("set", "from source"), names(Frame(fields = named)))
        assertEquals("cpu", fieldName(numbers("cpu", 1), null))
    }

    @Test
    fun `names frames`() {
        assertEquals("A", frameName(Frame("A", "Q"), 3))
        assertEquals("cpu", frameName(Frame(fields = listOf(times(1), numbers("cpu", 1)))))
        assertEquals("a, b", frameName(Frame(fields = listOf(numbers("a", 1), numbers("b", 1)))))
        assertEquals("Series (Q)", frameName(Frame(refId = "Q", fields = listOf(numbers("a", 1), numbers("b", 1))), 0))
        assertEquals("Series (2)", frameName(Frame(), 2))
    }

    @Test
    fun `gives every field of a panel its own name`() {
        val frames = shown(List(3) { Frame(fields = listOf(times(1), numbers("cpu", 1))) })
        assertEquals(listOf("Time", "cpu", "Time", "cpu 2", "Time", "cpu 3"), frames.flatMap { f -> f.fields.map { it.name } })
        assertEquals(listOf("cpu", "cpu", "cpu"), reduceValues(frames, null).map { it.title })
    }

    @Test
    fun `fills in names`() {
        val frame = Frame("frame", "A", listOf(times(1), numbers("cpu", 1, labels = mapOf("job" to "api", "a.b" to "x \$host"))))
        fun name(template: String) = shown(listOf(frame), """{"defaults":{"displayName":${JSONObject.quote(template)}}}""")[0].fields[1].name
        val cases = mapOf(
            "\${__field.name} on \${__field.labels.job}" to "cpu on api", "\${__field.labels[\"a.b\"]}" to "x \$host", "[\${__field.labels.nope}]" to "[]",
            "\${__field.displayName}!" to "cpu {a.b=\"x \$host\", job=\"api\"}!", "\${__field.labels}" to "a.b=\"x \$host\", job=\"api\"",
            "\${__series.name}" to "frame", "\${__field.labels.__values}" to "api, x \$host", "\$host" to "{web 1,web2}", "\${host:csv}: \${__field.name}" to "web 1,web2: cpu",
            "\${__nope.name} \$nope" to "\${__nope.name} \$nope", "\$__field" to "\$__field", "plain" to "plain",
        )
        cases.forEach { (template, expected) -> assertEquals(template, expected, name(template)) }
    }

    @Test
    fun `applies defaults and overrides in order`() {
        val mem = numbers("mem", 3, 4).with("""{"unit":"bytes","links":[{"title":"own","url":"/own"}]}""")
        val frame = Frame("f", "A", listOf(times(2), numbers("cpu", 1, 2), mem, texts("host", "a", "b")))
        val config = """{"defaults":{"unit":"short","decimals":1,"min":0,"max":10,"links":[{"title":"all","url":"/all"}],"custom":{"width":1,"hideFrom":{"legend":false,"viz":false}},
            "mappings":[{"type":"value","options":{"1":{"text":"one"},"2":{"text":"two"}}}]},"overrides":[
            ${override("byName", "\"cpu\"", "unit" to "\"percent\"", "min" to null, "custom.width" to "5", "custom.hideFrom.viz" to "true", "displayName" to "\"load\"")},
            ${override("byName", "\"load\"", "decimals" to "2", "mappings" to """[{"type":"value","options":{"1":{"text":"uno"}}}]""", "custom.list" to "[1]")},
            ${override("byType", "\"number\"", "max" to "50", "custom.list" to "[2]")},
            ${override("nonsense", "\"cpu\"", "unit" to "\"s\"")},
            ${override("byName", "\"mem\"", "links" to null, "nonsense" to "1", "custom.width" to null, "min" to "90")}]}"""
        val (time, cpu, memory, host) = shown(listOf(frame), config)[0].fields
        assertEquals(listOf("percent", 2, null, 50.0, "load"), cpu.config.run { listOf(unit, decimals, min, max, displayName) })
        assertEquals(listOf("uno", "two"), listOf(cpu.at(0).full, cpu.at(1).full))
        assertEquals(5, cpu.config.custom.getInt("width"))
        assertEquals(listOf(false, true), cpu.config.custom.getJSONObject("hideFrom").let { listOf(it.get("legend"), it.get("viz")) })
        assertEquals("[2,1]", cpu.config.custom.getJSONArray("list").toString())
        // What the data source says wins over the defaults, and a range that's the wrong way round is turned.
        assertEquals(listOf("bytes", 1, 50.0, 90.0), memory.config.run { listOf(unit, decimals, min, max) })
        assertEquals(emptyList<Any>(), memory.config.links)
        assertFalse(memory.config.custom.has("width"))
        // Settings for numbers aren't for texts, and a time is never mapped.
        assertEquals(listOf("short", null, null), host.config.run { listOf(unit, decimals, min) })
        assertEquals(emptyList<Any>(), time.config.mappings)
        assertEquals(1, host.config.custom.getInt("width"))
        // Thresholds and a color mode are always there.
        assertEquals(listOf("green", "red"), cpu.config.thresholds!!.steps.map { it.color })
        assertEquals("thresholds", cpu.config.color!!.mode)
    }

    @Test
    fun `leaves the dashboard's settings as they are`() {
        val source = parseFieldConfigSource(JSONObject("""{"defaults":{"custom":{"a":{"b":1}}},"overrides":[${override("numeric", "null", "custom.a.b" to "2", "custom.c" to "3")}]}"""))
        val field = processFields(listOf(Frame(fields = listOf(numbers("x", 1)))), source, env())[0].fields[0]
        assertEquals(2, field.config.custom.getJSONObject("a").getInt("b"))
        assertEquals("""{"a":{"b":1}}""", source.defaults.custom.toString())
    }

    @Test
    fun `picks fields`() {
        val a = Frame("web", "A", listOf(times(2), numbers("cpu", 0, 0), texts("host", "a", null), numbers("Value", 5, 9, labels = mapOf("__name__" to "up", "job" to "x"))))
        val b = Frame("db", "B", listOf(times(2).copy(name = "ts"), booleans("ok", true, false), numbers("empty", null, null)))
        val all = listOf(a, b)
        fun picked(id: String, options: Any?) = fieldMatcher(Matcher(id, options)).let { matches -> all.flatMap { frame -> frame.fields.filter { matches(it, frame, all) }.map { it.name } } }
        val cases = listOf(
            Triple("byName", "cpu", "cpu"), Triple("byName", "web cpu", "cpu"), Triple("byName", """web {__name__="up", job="x"}""", "Value"),
            Triple("byName", "Time", "Time ts"), Triple("byName", "nope", ""), Triple("byRegexp", "/CPU|ok/i", "cpu ok"), Triple("byRegexp", "cpu", ""), Triple("byRegexp", "web cpu", "cpu"),
            Triple("byRegexp", "/(/", ""), Triple("byType", "string", "host"), Triple("byTypes", JSONArray("""["time","boolean"]"""), "Time ts ok"),
            Triple("numeric", null, "cpu Value empty"), Triple("time", null, "Time ts"), Triple("first", null, "Time ts"), Triple("firstTimeField", null, "Time ts"),
            Triple("byFrameRefID", "B", "ts ok empty"), Triple("byFrameName", "/^d/", "ts ok empty"),
            Triple("byNames", JSONObject("""{"mode":"include","names":["cpu","ok"],"readOnly":true}"""), "cpu ok"),
            Triple("byNames", JSONObject("""{"mode":"exclude","names":["cpu","db ok","Time"],"readOnly":true}"""), "host Value empty"),
            Triple("byRegexpOrNames", JSONObject("""{"pattern":"/em/","names":["host"]}"""), "host empty"),
            Triple("byValue", JSONObject("""{"reducer":"max","op":"gte","value":5}"""), "Time Value ts"), Triple("byValue", JSONObject("""{"reducer":"allIsZero"}"""), "cpu"),
            Triple("byValue", JSONObject("""{"reducer":"count","op":"eq","value":"0"}"""), "empty"), Triple("byValue", null, ""),
            Triple("anyMatch", JSONArray("""[{"id":"byName","options":"cpu"},{"id":"byType","options":"boolean"}]"""), "cpu ok"),
            Triple("allMatch", JSONArray("""[{"id":"numeric"},{"id":"byFrameRefID","options":"A"}]"""), "cpu Value"),
            Triple("invertMatch", JSONObject("""{"id":"numeric"}"""), "Time host ts ok"), Triple("alwaysMatch", null, "Time cpu host Value ts ok empty"),
            Triple("neverMatch", null, ""), Triple("nonsense", null, ""),
        )
        cases.forEach { (id, options, expected) -> assertEquals("$id $options", expected, picked(id, options).joinToString(" ")) }
    }

    @Test
    fun `picks frames and values`() {
        val frame = Frame("web", "A")
        listOf(
            Triple("byRefId", "A", true), Triple("byRefId", "B|A", true), Triple("byRefId", "B", false), Triple("byRefId", "/a/i", true), Triple("byName", "/we/", true),
            Triple("byName", "we", false), Triple("byName", "/(/", false), Triple("nonsense", "A", false),
        ).forEach { (id, options, expected) -> assertEquals("$id $options", expected, frameMatcher(Matcher(id, options))(frame)) }

        val values = listOf(null, 0.0, 5.0, 7.5, "Abc", "7.5", "", true)
        fun picked(id: String, options: String) = valueMatcher(id, JSONObject(options)).let { matches -> values.filter(matches).joinToString(" ") { if (it == "") "''" else "$it" } }
        listOf(
            Triple("isNull", "{}", "null"), Triple("isNotNull", "{}", "0.0 5.0 7.5 Abc 7.5 '' true"), Triple("equal", """{"value":"7.5"}""", "7.5 7.5"),
            Triple("equal", """{"value":5}""", "5.0"), Triple("notEqual", """{"value":"Abc"}""", "null 0.0 5.0 7.5 7.5 '' true"), Triple("greater", """{"value":5}""", "7.5 7.5"),
            Triple("greaterOrEqual", """{"value":"5"}""", "5.0 7.5 7.5"), Triple("lower", """{"value":1}""", "null 0.0 ''"), Triple("lowerOrEqual", """{"value":-1}""", ""),
            Triple("between", """{"from":0,"to":7.5}""", "5.0 true"), Triple("between", """{"from":0,"to":7.5,"inclusive":true}""", "null 0.0 5.0 7.5 7.5 '' true"),
            Triple("substring", """{"value":"b"}""", "Abc"), Triple("notSubstring", """{"value":"b"}""", "7.5"), Triple("regex", """{"value":"^[0-7]"}""", "0.0 5.0 7.5 7.5"),
            Triple("regex", """{"value":"("}""", ""), Triple("inSet", """{"values":["Abc",5]}""", "5.0 Abc"), Triple("nonsense", "{}", ""),
        ).forEach { (id, options, expected) -> assertEquals("$id $options", expected, picked(id, options)) }
    }

    @Test
    fun `shows values of every type`() {
        val number = shown(numbers("a", 1234.5, null, Double.NaN, 1 / 0.0), """{"unit":"suffix:km","noValue":"nothing"}""")
        assertEquals(listOf("1235 km", "nothing", "NaN", "∞ km", "nothing"), (0..4).map { number.at(it).full })
        assertEquals("", shown(numbers("a", null)).at(0).full)
        val texts = shown(texts("a", "x", "12", "", null), """{"noValue":"-"}""")
        assertEquals(listOf("x", "12", "-", "-"), (0..3).map { texts.at(it).full })
        assertEquals("1 KiB", shown(texts("a", "1024"), """{"unit":"bytes"}""").at(0).full)
        assertEquals("true", shown(booleans("a", true)).at(0).full)
        assertEquals("Off", shown(booleans("a", false), """{"unit":"bool_on_off"}""").at(0).full)
        assertEquals("a, 1, true", shown(Field("a", FieldType.OTHER, listOf(JSONArray("""["a",1,true]""")))).at(0).full)
        assertEquals("""{"a":1}""", shown(Field("a", FieldType.OTHER, listOf(JSONObject("""{"a":1}""")))).at(0).full)
        assertEquals("2026-12-27 12:00:00", shown(times(3), """{"unit":"s"}""").at(2).full)
        assertEquals("2026-12-27 12:00:00.000", shown(times(3, NOW - 5000)).at(2).full)
        assertEquals("12:00", shown(times(3), """{"unit":"time:HH:mm"}""").at(2).full)
        assertEquals("2020-01-02 03:04:05", shown(texts("a", "2020-01-02T03:04:05Z"), """{"unit":"dateTimeAsIso"}""").at(0).full)
    }

    @Test
    fun `labels axes`() {
        fun tick(config: String, v: Double, decimals: Int?) = shown(numbers("a", 1), config).tick(v, decimals)
        assertEquals("150 ms", tick("""{"unit":"s"}""", 0.15, 2))
        assertEquals("0.2", tick("{}", 0.2, 1))
        assertEquals("1", tick("{}", 1.0, 3))
        assertEquals("1.00", tick("""{"decimals":2}""", 1.0, 0))
        assertEquals("$1.50", tick("""{"unit":"currencyUSD"}""", 1.5, 1))
    }

    @Test
    fun `maps values`() {
        val mappings = """{"mappings":[
            {"type":"value","options":{"5":{"text":"five","color":"red","icon":"cloud"},"true":{"text":"yes"},"6":{"color":"blue"},"7":{"text":""}}},
            {"type":"range","options":{"from":10,"to":20,"result":{"text":"some"}}},{"type":"range","options":{"from":90,"to":null,"result":{"text":"many"}}},
            {"type":"regex","options":{"pattern":"/^web-(\\d+)\\.(.*)$/","result":{"text":"${'$'}1 at ${'$'}2 ${'$'}3"}}},{"type":"regex","options":{"pattern":"/(/","result":{"text":"broken"}}},
            {"type":"special","options":{"match":"null+nan","result":{"text":"none"}}},{"type":"special","options":{"match":"false","result":{"text":"no"}}},
            {"type":"special","options":{"match":"empty","result":{"text":"blank"}}}]}"""
        val field = shown(numbers("a", 1), mappings)
        val cases = mapOf(
            5.0 to "five", 6.0 to "6", 7.0 to "", 9.99 to "9.99", 10.0 to "some", 20.0 to "some", 20.5 to "20.5", 1e6 to "many", null to "none", Double.NaN to "none",
            true to "yes", false to "no", "5" to "five", "web-12.eu" to "12 at eu \$3", "15 or so" to "some", "" to "blank", "other" to "other",
        )
        cases.forEach { (value, expected) -> assertEquals("$value", expected, field.display(value).full) }
        assertEquals(red to "cloud", field.display(5.0).let { it.color to it.icon })
        assertEquals(namedColor("blue", true), field.display(6.0).color)
    }

    private fun colors(config: String, vararg values: Number?, env: FieldEnv = env()): List<Color> = shown(numbers("a", *values), config, env).let { f -> values.indices.map { f.at(it).color } }

    @Test
    fun `starts thresholds of the data with green`() {
        val limit = numbers("a", 1, 3).let { it.copy(config = it.config.copy(thresholds = Thresholds(false, listOf(ThresholdStep(2.0, "red"))))) }
        val field = shown(limit, "{}")
        assertEquals(listOf(Color(0xFF73BF69), Color(0xFFF2495C)), listOf(field.at(0).color, field.at(1).color))
    }

    @Test
    fun `colors by thresholds`() {
        val steps = """"steps":[{"color":"green","value":null},{"color":"red","value":80}]"""
        assertEquals(listOf(green, green, red, red, green), colors("""{"thresholds":{"mode":"absolute",$steps}}""", -5, 79.9, 80, 1000, null))
        assertEquals(listOf(green, green, red), colors("""{"thresholds":{"mode":"percentage",$steps}}""", 0, 70, 100))
        assertEquals(listOf(green, red), colors("""{"min":0,"max":10,"thresholds":{"mode":"percentage",$steps}}""", 7, 8))
        val field = shown(numbers("a", 100, 0), """{"min":0,"max":200,"color":{"mode":"thresholds","seriesBy":"max"}}""")
        assertEquals(red, field.color)
        assertTrue(field.at(0).isColorByValue)
        assertEquals(listOf(0.5, 0.0), listOf(field.at(0).percent, field.at(1).percent))
        assertEquals(green, shown(numbers("a", 100, 0)).color)
        assertEquals(Color(0xFF808080), shown(numbers("a", 1), """{"thresholds":{"mode":"absolute","steps":[]}}""").at(0).color)
    }

    @Test
    fun `colors by series`() {
        val frames = listOf(Frame(fields = listOf(times(1), texts("host", "a"), numbers("cpu", 1))), Frame(fields = listOf(times(1), numbers("mem", 1))))
        fun fields(mode: String, panelType: String?) = shown(frames, """{"defaults":{"color":$mode}}""", env(panelType)).flatMap { it.fields }.filter { it.type == FieldType.NUMBER }
        assertEquals(listOf(classicColor(1), classicColor(2)), fields("""{"mode":"palette-classic"}""", "stat").map { it.color })
        // Charts leave out what isn't drawn, and have a palette when nothing is set.
        assertEquals(listOf(classicColor(0), classicColor(1)), fields("null", "timeseries").map { it.color })
        assertFalse(fields("null", "timeseries")[0].at(0).isColorByValue)
        assertEquals(classicColor(7), fields("null", "timeseries")[0].colorAs(7))
        assertEquals(listOf(namedColor("blue", true)), fields("""{"mode":"fixed","fixedColor":"blue"}""", "stat").map { it.color }.distinct())
        assertEquals(2, fields("""{"mode":"shades","fixedColor":"blue"}""", "stat").map { it.color }.distinct().size)
        val byName = """{"mode":"palette-classic-by-name"}"""
        assertEquals(fields(byName, "stat").map { it.color }, fields(byName, "timeseries").map { it.color })
        assertEquals(listOf(green, green), fields("""{"mode":"nonsense"}""", "stat").map { it.color })
        assertEquals(Color.Unspecified, shown(times(3)).color)
    }

    @Test
    fun `colors along a scale`() {
        val scale = colorScale("continuous-GrYlRd", true)!!
        assertEquals(listOf(scale[0], scale[2]), colors("""{"color":{"mode":"continuous-GrYlRd"}}""", 10, 30))
        assertEquals(listOf(scale[2], scale[0]), colors("""{"color":{"mode":"continuous-GrYlRd","reverse":true}}""", 10, 30))
        val yesNo = shown(booleans("a", true, false), """{"color":{"mode":"continuous-GrYlRd"}}""")
        assertEquals(listOf(scale[2], scale[0]), listOf(yesNo.at(0).color, yesNo.at(1).color))
        assertEquals(listOf(green, red), shown(booleans("a", true, false)).let { listOf(it.at(0).color, it.at(1).color) })
    }

    @Test
    fun `shares a range unless told otherwise`() {
        val frame = Frame(fields = listOf(numbers("a", 0, 10), numbers("b", 50, 100)))
        fun ranges(config: String) = shown(listOf(frame), config)[0].fields.map { it.min..it.max }
        assertEquals(listOf(0.0..100.0, 0.0..100.0), ranges("{}"))
        assertEquals(listOf(0.0..10.0, 50.0..100.0), ranges("""{"defaults":{"fieldMinMax":true}}"""))
        assertEquals(listOf(0.0..10.0, 0.0..100.0), ranges("""{"overrides":[${override("byName", "\"a\"", "fieldMinMax" to "true")}]}"""))
        assertEquals(listOf(0.0..100.0, 50.0..100.0), ranges("""{"defaults":{"fieldMinMax":true},"overrides":[${override("byName", "\"a\"", "fieldMinMax" to "false")}]}"""))
        assertEquals(listOf(-5.0..10.0, -5.0..100.0), ranges("""{"defaults":{"fieldMinMax":true,"min":-5}}"""))
        assertEquals(listOf(-5.0..100.0, 0.0..100.0), ranges("""{"overrides":[${override("byName", "\"a\"", "min" to "-5")}]}"""))
        assertEquals(listOf(-20.0..-20.0, -20.0..-20.0), ranges("""{"defaults":{"max":-20}}"""))
        assertNull(shown(listOf(frame))[0].fields[0].config.max)
        assertEquals(0.0..0.0, shown(numbers("a", null)).let { it.min..it.max })
    }

    @Test
    fun `takes percent in a gauge for what they are`() {
        fun range(defaults: String, panelType: String) = shown(numbers("a", 40, 60), defaults, env(panelType)).let { it.min..it.max }
        assertEquals(0.0..100.0, range("""{"unit":"percent"}""", "gauge"))
        assertEquals(0.0..1.0, range("""{"unit":"percentunit"}""", "gauge"))
        assertEquals(20.0..100.0, range("""{"unit":"percent","min":20}""", "gauge"))
        assertEquals(0.0..50.0, range("""{"unit":"percent","max":50}""", "gauge"))
        assertEquals(40.0..60.0, range("""{"unit":"bytes"}""", "gauge"))
        assertEquals(40.0..60.0, range("""{"unit":"percent"}""", "stat"))
        val byPercentage = """{"unit":"percent","thresholds":{"mode":"percentage","steps":[{"color":"green","value":null},{"color":"red","value":50}]}}"""
        assertEquals(listOf(green, red), colors(byPercentage, 45, 55, env = env("gauge")))
        assertEquals(0.4, shown(numbers("a", 40, 60), """{"unit":"percent"}""", env("gauge")).at(0).percent, 1e-9)
    }

    @Test
    fun `fills in links`() {
        val frame = Frame("frame", "A", listOf(times(2), numbers("cpu %", 0.5, 7, labels = mapOf("job" to "a&b c")), texts("host name", "web 1", "web2")))
        fun link(url: String, title: String = "\${__series.name}", row: Int = 0): String {
            val config = """{"defaults":{"unit":"percent","links":[{"title":${JSONObject.quote(title)},"url":${JSONObject.quote(url)},"targetBlank":true}]}}"""
            return shown(listOf(frame), config)[0].fields[1].links(row).also { l -> assertTrue(l.all { it.opensOutside }) }.joinToString { "${it.title}: ${it.url}" }
        }
        val start = NOW - 6 * HOUR
        val cases = mapOf(
            "/d/x?h=\${__data.fields[\"host name\"]}&v=\${__value.raw}" to "/d/x?h=web%201&v=0.5",
            "/\${__value.numeric}/\${__value.text}/\${__value}/\${__value.time}" to "/0.5/0.500/0.500%25/$start",
            "/\${__field.labels.job}/\${__field.labels.job:percentencode}/\${__field.name}" to "/a&b%20c/a%26b%20c/cpu%20%25",
            "/\${__data.fields[2].text}/\${__data.fields.nope}" to "/web%201/", "/?from=\${__from}&to=\$__to" to "/?from=$start&to=$NOW",
            "/?\$__url_time_range" to "/?from=now-6h&to=now&timezone=browser", "/?\${host:queryparam}" to "/?var-host=web%201&var-host=web2",
            "/?\$__all_variables" to "/?var-host=web%201&var-host=web2", "/a\n/b" to "/a/b",
        )
        cases.forEach { (url, expected) -> assertEquals(url, "frame: $expected", link(url)) }
        assertEquals("7% on web2: /x", link("/x", "\${__value.text}% on \${__data.fields[\"host name\"]}", row = 1))
        assertEquals("/only: /only", link("/only", ""))
        listOf("javascript:alert(1)", " JavaScript:x", "data:text/html,x", "").forEach { assertEquals("", link(it)) }
    }

    @Test
    fun `applies the settings to frames in a field`() {
        val trend = Frame(fields = listOf(times(2), numbers("x", 1, 1000)))
        val table = Frame(fields = listOf(texts("x", "a"), numbers("y", 5)))
        fun nested(frame: Frame) = shown(Field("n", FieldType.FRAMES, listOf(listOf(frame))), """{"unit":"ms"}""").nested(0)[0].fields[1]
        assertEquals("1 s", nested(trend).at(1).full)
        assertEquals("5 ms", nested(table).at(0).full)
    }

    @Test
    fun `is fast`() {
        val frames = List(200) { s ->
            Frame("s$s", "A", listOf(times(1000), Field("Value", FieldType.NUMBER, List(1000) { (it * 31 + s) % 997 / 7.0 }, mapOf("instance" to "host$s", "job" to "api"))))
        }
        val overrides = (1..10).joinToString { override("byRegexp", "\"/host$it/\"", "custom.width" to "3", "unit" to "\"s\"") }
        val source = parseFieldConfigSource(JSONObject("""{"defaults":{"unit":"bytes","color":{"mode":"continuous-GrYlRd"},"custom":{"a":1}},"overrides":[$overrides]}"""))
        fun best(work: () -> Unit) = (1..15).minOf { System.nanoTime().let { start -> work(); (System.nanoTime() - start) / 1e6 } }
        val all = best { processFields(frames, source, env()) }
        val field = processFields(frames, source, env())[0].fields[1]
        val texts = best { repeat(100) { i -> for (row in 0 until 1000) field.display(row * 1.37 + i) } }
        println("processed in $all ms, 100000 values in $texts ms")
        assertTrue("processed in $all ms", all < 50)
        assertTrue("100000 values in $texts ms", texts < 400)
    }
}
