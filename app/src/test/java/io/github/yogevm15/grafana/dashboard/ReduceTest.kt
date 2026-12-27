package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.field.calcLabel
import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.field.reduceValues
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calculations and the big numbers made with them, compared with Grafana 13.4. */
class ReduceTest {
    @Test
    fun `calculates`() {
        val f = numbers("a", 4, null, 1, 0, 9, 9, null)
        val expected = mapOf<String, Any?>(
            "lastNotNull" to 9.0, "last" to null, "firstNotNull" to 4.0, "first" to 4.0, "min" to 0.0, "max" to 9.0, "mean" to 4.6, "avg" to 4.6, "median" to 4.0,
            "variance" to 14.64, "sum" to 23.0, "total" to 23.0, "count" to 5.0, "countAll" to 7.0, "range" to 9.0, "delta" to 0.0, "step" to -3.0, "diff" to 5.0,
            "diffperc" to 125.0, "logmin" to 1.0, "allIsZero" to false, "allIsNull" to false, "changeCount" to 3.0, "distinctCount" to 4.0, "p50" to 4.0, "p99" to 9.0,
            "p1" to 0.0, "p0" to null, "nonsense" to null, "allValues" to f.values, "uniqueValues" to listOf(4.0, null, 1.0, 0.0, 9.0),
        )
        expected.forEach { (calc, value) ->
            val result = reduce(f, calc)
            if (value is Double) assertEquals(calc, value, result as Double, 1e-9) else assertEquals(calc, value, result)
        }
        assertEquals(6.0, reduce(numbers("a", 1, 3, 0, 2, 6), "delta"))
        assertEquals(NOW, reduce(times(5), "max"))
        assertEquals("b", reduce(texts("a", "a", "b", null), "lastNotNull"))
        assertEquals(2.0, reduce(texts("a", "a", "b", null, "b"), "distinctCount"))
        assertEquals(true, reduce(numbers("a", 0, 0), "allIsZero"))
    }

    @Test
    fun `calculates without values`() {
        for (empty in listOf(numbers("a"), numbers("a", null, null))) {
            listOf("lastNotNull", "last", "min", "max", "mean", "median", "range", "diff", "diffperc", "step", "logmin", "p95").forEach { assertNull(it, reduce(empty, it)) }
            assertEquals(listOf(0.0, 0.0, true, false), listOf("sum", "count", "allIsNull", "allIsZero").map { reduce(empty, it) })
        }
    }

    @Test
    fun `counts missing values as told`() {
        fun f(mode: String) = numbers("a", 4, null, 2).copy(config = FieldConfig(nullValueMode = mode))
        assertEquals(listOf(2.0, 0.0, 3.0, 3.0), listOf("mean", "min", "count", "distinctCount").map { reduce(f("null as zero"), it) })
        assertEquals(3.0, reduce(f("null"), "count"))
        assertEquals(2.0, reduce(f("connected"), "count"))
    }

    @Test
    fun `names calculations`() {
        val names = mapOf(
            "lastNotNull" to "Last *", "sum" to "Total", "avg" to "Mean", "p95" to "95th %", "p1" to "1st %", "p22" to "22nd %", "p100" to "p100", "custom" to "custom",
        )
        names.forEach { (calc, name) -> assertEquals(name, calcName(calc)) }
        assertNull(calcLabel("p95"))
        assertTrue(calcLabel("current") != null)
    }

    private fun values(frames: List<Frame>, options: String?, config: String = "{}"): List<ReducedValue> =
        reduceValues(processFields(frames, parseFieldConfigSource(JSONObject(config)), FieldEnv(true, UTC, panelType = "stat")), options?.let(::JSONObject))
    private fun List<ReducedValue>.texts() = joinToString { "${it.title}: ${it.value.full}" }
    private fun named(template: String) = """{"defaults":{"displayName":${JSONObject.quote(template)}}}"""

    @Test
    fun `reduces fields`() {
        val frames = listOf(Frame("web", "A", listOf(times(3), numbers("cpu", 1, 4, 2))), Frame("db", "B", listOf(times(3), numbers("cpu", 5, null, null), texts("host", "a", "b", "c"))))
        assertEquals("web cpu: 2, db cpu: 5", values(frames, null).texts())
        assertEquals("web cpu: 2, db cpu: 5", values(frames, "{}").texts())
        assertEquals("web cpu: 2, db cpu: ", values(frames, """{"calcs":[]}""").texts())
        assertEquals("web cpu: 4, web cpu: 1, db cpu: 5, db cpu: 5", values(frames, """{"calcs":["max","min"]}""").texts())
        assertEquals("db host: c", values(frames, """{"calcs":["lastNotNull"],"fields":"/host/"}""").texts())
        assertEquals("max of cpu: 4, max of cpu: 5", values(frames, """{"calcs":["max"]}""", named("\${__calc} of \${__field.name}")).texts())
        val (web, db) = values(frames, """{"calcs":["lastNotNull"]}""")
        assertEquals(listOf(1.0, 4.0, 2.0), web.trend!!.toList())
        assertEquals(NOW, web.times!!.last())
        assertEquals(1.0, web.change!!, 1e-9)
        assertEquals(0.0, db.change!!, 1e-9)
        assertEquals(1.0..5.0, web.field.config.let { it.min!!..it.max!! })
        // Sums aren't between the smallest and largest value.
        val sums = values(frames, """{"calcs":["sum"]}""")
        assertEquals(listOf(0.0..7.0, 0.0..7.0), sums.map { it.field.config.min!!..it.field.config.max!! })
        assertEquals(1.0, sums[0].value.percent, 1e-9)
        assertNull(values(listOf(Frame(fields = listOf(numbers("a", 1)))), null)[0].trend)
    }

    @Test
    fun `makes a value of each row`() {
        val frame = Frame("t", "A", listOf(texts("host", "a", "b", "c"), numbers("cpu", 1, 2, 3)))
        val two = Frame(fields = listOf(texts("host", "a", "b"), numbers("cpu", 1, 2), numbers("mem", 7, 8)))
        val all = """{"values":true}"""
        assertEquals("a: 1, b: 2, c: 3", values(listOf(frame), all).texts())
        assertEquals("a: 1, b: 2", values(listOf(frame), """{"values":true,"limit":2}""").texts())
        assertEquals("a cpu: 1, b cpu: 2, a mem: 7, b mem: 8", values(listOf(two), all).texts())
        assertEquals("cpu 1: 1, cpu 2: 2", values(listOf(Frame(fields = listOf(numbers("cpu", 1, 2)))), all, named("cpu \$__cell_0")).texts())
        assertEquals("a!: 1, b!: 2, c!: 3", values(listOf(frame), all, named("\${__data.fields.host}!")).texts())
        assertEquals(25, values(listOf(Frame(fields = listOf(numbers("a", *Array(100) { it })))), all).size)
        val config = """{"defaults":{"color":{"mode":"palette-classic"}},"overrides":[${override("byName", "\"b\"", "color" to """{"mode":"fixed","fixedColor":"#123456"}""")}]}"""
        assertEquals(listOf(classicColor(0), Color(0xFF123456), classicColor(2)), values(listOf(frame), all, config).map { it.color })
    }

    @Test
    fun `links reduced values`() {
        val config = """{"defaults":{"unit":"percent","links":[{"title":"t","url":"/${'$'}{__value.text}/${'$'}{__value.raw}/${'$'}{__data.fields.host}"}]}}"""
        val many = Frame(fields = listOf(texts("host", "a", "b"), numbers("cpu", 1, 3)))
        assertEquals("/2%25/2/\${__data.fields.host}", values(listOf(many), """{"calcs":["mean"]}""", config)[0].links[0].url)
        assertEquals("/1/1/a", values(listOf(Frame(fields = listOf(texts("host", "a"), numbers("cpu", 1)))), null, config)[0].links[0].url)
        assertEquals("/3/3/b", values(listOf(many), """{"values":true}""", config)[1].links[0].url)
    }

    @Test
    fun `survives odd data`() {
        assertEquals(emptyList<Any>(), values(emptyList(), null))
        val nothing = listOf(Frame(), Frame("a"), Frame(fields = listOf(texts("t"))))
        assertEquals(emptyList<Any>(), values(nothing, null))
        assertEquals("nothing here", values(nothing, null, """{"defaults":{"noValue":"nothing here"}}""").single().value.full)
        assertEquals("-", values(listOf(Frame(fields = listOf(numbers("a", null)))), null, """{"defaults":{"noValue":"-"}}""").single().value.full)
        val config = """{"defaults":{"unit":"","decimals":"x","min":"5","max":{},"mappings":{},"links":[{}],"color":{},"thresholds":{"steps":[]},"custom":[]},
            "overrides":[{},{"matcher":{}},{"matcher":{"id":"byNames"},"properties":[{}]},{"matcher":{"id":"byName","options":5},"properties":"x"},
            ${override("numeric", "{}", "unit" to "{}", "color" to "3", "thresholds" to "[]", "mappings" to "3", "links" to "{}", "decimals" to "\"NaN\"", "min" to "[]", "custom." to "1")}]}"""
        val frames = Field("d", FieldType.FRAMES, listOf(null, listOf(Frame())))
        val frame = Frame(fields = listOf(times(1), numbers("a", 1, null, Double.NaN, 1 / 0.0), texts("b", ""), booleans("c", null), frames, Field("e", FieldType.OTHER, listOf(null))))
        processFields(listOf(frame), parseFieldConfigSource(JSONObject(config)), FieldEnv(false, UTC))[0].fields.forEach { f -> (0..4).forEach { f.at(it).full + f.links(it) + f.nested(it) } }
        listOf("""{"calcs":[null,3]}""", """{"values":true,"limit":-1}""", """{"fields":"/(/"}""", """{"fields":"/.*/","calcs":["allValues","allIsZero"]}""").forEach { values(listOf(frame), it, config) }
    }
}
