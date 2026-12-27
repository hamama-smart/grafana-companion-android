package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.field.fieldName
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.FieldColor
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.Matcher
import io.github.yogevm15.grafana.dashboard.model.ThresholdStep
import io.github.yogevm15.grafana.dashboard.model.Transformation
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.transform.MomentFormat
import io.github.yogevm15.grafana.dashboard.transform.TransformEnv
import io.github.yogevm15.grafana.dashboard.transform.UnsupportedTransformation
import io.github.yogevm15.grafana.dashboard.transform.applyTransformations
import io.github.yogevm15.grafana.dashboard.transform.applyTransformationsSafely
import io.github.yogevm15.grafana.dashboard.transform.jsPattern
import io.github.yogevm15.grafana.dashboard.transform.jsReplace
import io.github.yogevm15.grafana.dashboard.transform.jsText
import io.github.yogevm15.grafana.dashboard.transform.keyValuePairs
import io.github.yogevm15.grafana.dashboard.transform.leastSquares
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TransformTest {
    /** Times written as small numbers. */
    private fun time(vararg values: Long?, name: String = "time") = Field(name, FieldType.TIME, values.toList())
    private fun flags(name: String, vararg values: Boolean?) = Field(name, FieldType.BOOLEAN, values.toList())
    private fun other(name: String, vararg values: Any?) = Field(name, FieldType.OTHER, values.toList())
    private fun frame(vararg fields: Field, refId: String? = "A", name: String? = null) = Frame(name, refId, fields.toList())

    private fun run(id: String, options: String, vararg data: Frame, filter: Matcher? = null, env: TransformEnv = TransformEnv(zone = UTC)) =
        applyTransformations(data.toList(), listOf(Transformation(id, JSONObject(options), filter = filter)), env)

    /** Frames as text: "time 1 2 | x 5 -", a line for each frame. Labels come in braces, "-" is no value. */
    private fun show(frames: List<Frame>): String = frames.joinToString("\n") { frame ->
        frame.fields.joinToString(" | ") { field ->
            (listOf((field.config.displayName ?: field.name) + field.labels.ifEmpty { "" }) + field.values.map { v ->
                if (v is List<*>) "[${show(v.filterIsInstance<Frame>())}]" else if (v == null) "-" else jsText(v)
            }).joinToString(" ")
        }
    }

    private fun check(expected: String, id: String, options: String, vararg data: Frame) = assertEquals(expected, show(run(id, options, *data)))

    private val table = frame(time(1, 2, 3, 4), texts("host", "b", "a", null, "a"), numbers("cpu", 5, null, -1, 8), flags("ok", true, false, true, null))

    // Running

    @Test
    fun skipsWhatIsOffAndWhatIsMissing() {
        val data = listOf(table)
        val steps = listOf(
            Transformation("limit", JSONObject("""{"limitField":1}"""), isDisabled = true),
            Transformation("limit", JSONObject("""{"limitField":1}"""), topic = "annotations"),
            Transformation("fromTheFuture", JSONObject()),
            Transformation("limit", JSONObject("""{"limitField":2}""")),
            Transformation("filterByValue", JSONObject("""{"filters":[{"fieldName":"cpu","config":{"id":"nope"}}]}""")),
        )
        val (result, skipped) = applyTransformationsSafely(data, steps, TransformEnv(zone = UTC))
        assertEquals(2, result.single().rows)
        assertEquals(listOf("fromTheFuture", "filterByValue"), skipped)
        assertThrows(UnsupportedTransformation::class.java) { applyTransformations(data, steps, TransformEnv()) }
        assertSame(data, applyTransformations(data, steps.take(2), TransformEnv()))
    }

    @Test
    fun worksOnTheFramesItIsMeantFor() {
        val data = arrayOf("A", "B", "C").map { frame(numbers("x", 1, 2), refId = it) }.toTypedArray()
        fun rows(filter: Matcher) = run("limit", """{"limitField":1}""", *data, filter = filter).map { it.refId + it.rows }
        // As in Grafana, what isn't meant comes back together, where the second of them was.
        assertEquals(listOf("B1", "A2", "C2"), rows(Matcher("byRefId", "B")))
        assertEquals(listOf("A1", "B2", "C1"), rows(Matcher("byRefId", "A|C")))
        assertEquals(listOf("A2", "B1", "C1"), rows(Matcher("byRefId", "/[BC]/")))
        assertEquals(listOf("A1", "B1", "C1"), rows(Matcher("byRefId", null)))
        assertEquals(listOf("merge-A-C", "B"), run("merge", "{}", *data, filter = Matcher("byRefId", "A|C")).map { it.refId })
    }

    @Test
    fun fillsInVariables() {
        val variables = object : Interpolator {
            override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?) = text.replace("\$host", "db1").replace("\$both", "{x,y}")
        }
        val env = TransformEnv(variables, UTC)
        assertEquals("CPU of db1 1", show(run("organize", """{"renameByName":{"db1 cpu":"CPU of ${'$'}host"}}""", frame(numbers("db1 cpu", 1)), env = env)))
        assertEquals("CPU 1", show(run("organize", """{"renameByName":{"${'$'}host cpu":"CPU"}}""", frame(numbers("db1 cpu", 1)), env = env)))
        assertEquals("x 1 | y 2", show(run("filterFieldsByName", """{"byVariable":true,"include":{"variable":"${'$'}both"}}""", frame(numbers("x", 1), numbers("y", 2), numbers("z", 3)), env = env)))
    }

    // Fields

    @Test
    fun organizes() {
        val data = frame(numbers("a", 1), numbers("b", 2), numbers("c", 3))
        check("c 3 | A 1", "organize", """{"excludeByName":{"b":true,"a":false},"indexByName":{"c":0,"a":1},"renameByName":{"a":"A","c":""}}""", data)
        check("b 2", "organize", """{"includeByName":{"b":true}}""", data)
        check("a 1 | b 2 | c 3", "organize", "{}", data)
        check("", "organize", """{"includeByName":{"nope":true}}""", data)
        check("b 2 | a 1 | c 3", "order", """{"indexByName":{"b":0}}""", data)
        check("a 1 | bee 2 | c 3", "rename", """{"renameByName":{"b":"bee"}}""", data)
        assertSame(data, run("organize", "{}", data).single())
    }

    @Test
    fun ordersByNameAndLabel() {
        val data = frame(numbers("disk 10", 1), numbers("Disk 2", 2), time(5), numbers("cpu", 3))
        check("time 5 | cpu 3 | Disk 2 2 | disk 10 1", "organize", """{"orderByMode":"auto","orderBy":[{"type":"name"}]}""", data)
        check("time 5 | disk 10 1 | Disk 2 2 | cpu 3", "order", """{"orderByMode":"auto","orderBy":[{"type":"name","desc":true}]}""", data)
        val labeled = frame(numbers("x", 1, labels = mapOf("z" to "b")), numbers("x", 2, labels = mapOf("z" to "a")))
        check("x{z=a} 2 | x{z=b} 1", "order", """{"orderByMode":"auto","orderBy":[{"type":"label","name":"z"}]}""", labeled)
    }

    @Test
    fun renamesByPattern() {
        val data = frame(numbers("node_cpu_total", 1), numbers("memory", 2))
        check("cpu (node) 1 | memory 2", "renameByRegex", """{"regex":"/(\\w+?)_(.*)_total/","renamePattern":"$2 ($1)"}""", data)
        check("node-cpu-total 1 | memory 2", "renameByRegex", """{"regex":"/_/g","renamePattern":"-"}""", data)
        check("node_cpu_total 1 | M 2", "renameByRegex", """{"regex":"memory","renamePattern":"M"}""", data)
        assertThrows(IllegalArgumentException::class.java) { run("renameByRegex", """{"regex":"/(/"}""", data) }
    }

    @Test
    fun filtersFields() {
        check("time 1 2 3 4 | cpu 5 - -1 8", "filterFieldsByName", """{"include":{"names":["time","cpu"]}}""", table)
        check("host b a - a | ok true false true -", "filterFieldsByName", """{"exclude":{"names":["cpu"],"pattern":"/^t/"}}""", table)
        check("cpu 5 - -1 8", "filterFields", """{"include":{"id":"numeric"}}""", table)
        check("host b a - a | ok true false true -", "filterFields", """{"exclude":{"id":"byTypes","options":["time","number"]}}""", table)
        check("time 1 2 3 4", "filterFields", """{"include":{"id":"first"}}""", table)
        check("", "filterFieldsByName", """{"include":{"names":["nope"]}}""", table)
        check(show(listOf(table)), "filterFieldsByName", """{"include":{"names":[]}}""", table)
        // The time may have been called differently when the dashboard was made.
        check("time 1 2 3 4", "filterFieldsByName", """{"include":{"names":["Time"]}}""", table)
        assertEquals(listOf("A"), run("filterByRefId", """{"include":"A"}""", table, table.copy(refId = "B")).map { it.refId })
        assertEquals(listOf("B"), run("filterByRefId", """{"exclude":"A|C"}""", table, table.copy(refId = "B")).map { it.refId })
    }

    // Rows

    private fun rowsWhere(field: String, id: String, options: String = "{}", type: String = "include") = run(
        "filterByValue", """{"type":"$type","match":"any","filters":[{"fieldName":"$field","config":{"id":"$id","options":$options}}]}""", table,
    ).single().fields[0].values.joinToString("")

    @Test
    fun filtersByValue() {
        assertEquals("14", rowsWhere("cpu", "greater", """{"value":0}"""))
        assertEquals("4", rowsWhere("cpu", "greaterOrEqual", """{"value":"8"}"""))
        // Nothing counts as 0, as in Grafana.
        assertEquals("23", rowsWhere("cpu", "lower", """{"value":5}"""))
        assertEquals("123", rowsWhere("cpu", "lowerOrEqual", """{"value":5}"""))
        assertEquals("4", rowsWhere("cpu", "equal", """{"value":"8"}"""))
        assertEquals("123", rowsWhere("cpu", "notEqual", """{"value":8}"""))
        assertEquals("2", rowsWhere("cpu", "isNull"))
        assertEquals("134", rowsWhere("cpu", "isNotNull"))
        assertEquals("134", rowsWhere("cpu", "isNull", type = "exclude"))
        assertEquals("", rowsWhere("cpu", "between", """{"from":5,"to":8}"""))
        assertEquals("14", rowsWhere("cpu", "between", """{"from":5,"to":8,"inclusive":true}"""))
        assertEquals("23", rowsWhere("time", "between", """{"from":"1","to":"4"}"""))
        assertEquals("24", rowsWhere("host", "equal", """{"value":"a"}"""))
        assertEquals("124", rowsWhere("host", "regex", """{"value":"[ab]"}"""))
        assertEquals("1", rowsWhere("host", "substring", """{"value":"B"}"""))
        assertEquals("24", rowsWhere("host", "notSubstring", """{"value":"b"}"""))
        assertEquals("24", rowsWhere("host", "inSet", """{"values":["a","c"]}"""))
        assertEquals("13", rowsWhere("ok", "equal", """{"value":true}"""))
        assertEquals("", rowsWhere("nope", "isNull"))
        assertEquals("1234", rowsWhere("nope", "isNull", type = "exclude"))
    }

    @Test
    fun combinesFilters() {
        fun rows(match: String, type: String) = run(
            "filterByValue",
            """{"type":"$type","match":"$match","filters":[{"fieldName":"cpu","config":{"id":"greater","options":{"value":0}}},{"fieldName":"host","config":{"id":"equal","options":{"value":"a"}}}]}""",
            table,
        ).single().fields[0].values.joinToString("")
        assertEquals("4", rows("all", "include"))
        assertEquals("124", rows("any", "include"))
        assertEquals("123", rows("all", "exclude"))
        assertEquals("3", rows("any", "exclude"))
    }

    @Test
    fun sorts() {
        fun rows(sort: String) = run("sortBy", """{"sort":[$sort]}""", table).single().fields[0].values.joinToString("")
        assertEquals("3214", rows("""{"field":"cpu"}"""))
        assertEquals("4123", rows("""{"field":"cpu","desc":true}"""))
        assertEquals("2413", rows("""{"field":"host"}"""))
        assertEquals("4213", rows("""{"field":"host"},{"field":"time","desc":true}"""))
        assertEquals("4321", rows("""{"field":"time","desc":true}"""))
        assertEquals("1324", rows("""{"field":"ok"}"""))
        assertEquals("1234", rows("""{"field":"nope"}"""))
    }

    @Test
    fun limits() {
        val data = frame(numbers("x", *(1..20).map { it }.toTypedArray()))
        fun rows(options: String) = run("limit", options, data).single().fields[0].values.map { jsText(it) }
        assertEquals(10, rows("{}").size)
        assertEquals(listOf("1", "2"), rows("""{"limitField":2}"""))
        assertEquals(listOf("19", "20"), rows("""{"limitField":"-2"}"""))
        assertEquals(emptyList<String>(), rows("""{"limitField":0}"""))
        assertEquals(20, rows("""{"limitField":100}""").size)
    }

    // Joining

    @Test
    fun joinsByTime() {
        val a = frame(time(1, 2, 3), numbers("a", 1, 2, 3))
        val b = frame(time(1, 2, 3), numbers("b", 4, 5, 6), refId = "B")
        val joined = run("joinByField", """{"byField":"time"}""", a, b).single()
        assertEquals("time 1 2 3 | a 1 2 3 | b 4 5 6", show(listOf(joined)))
        assertEquals("joinByField-A-B", joined.refId)
        assertSame(a.fields[1].values, joined.fields[1].values)
        assertTrue(joined.fields[1].config.custom.length() == 0)

        val c = frame(time(4, 2, 0), numbers("c", 7, 8, 9), refId = "C")
        check("time 0 1 2 3 4 | a - 1 2 3 - | c 9 - 8 - 7", "joinByField", "{}", a, c)
        check("time 2 | a 2 | c 8", "joinByField", """{"mode":"inner"}""", a, c)
        check("time 2 1 3 4 0 | a 2 1 3 - - | c 8 - - 7 9", "joinByField", """{"mode":"outerTabular"}""", a, c)
        check("time 1 2 3 | a 1 2 3", "joinByField", "{}", a)
        check("time 1 2 3 | a 1 2 3 | b 4 5 6", "ensureColumns", "{}", a, b)
        assertEquals(2, run("ensureColumns", "{}", a, frame(numbers("x", 1))).size)
    }

    @Test
    fun drawsLinesOverGapsOfAJoin() {
        val joined = run(
            "joinByField", "{}", frame(time(10, 20, 30, 40, 50), numbers("a", 1, 2, 3, 4, 5)), frame(time(10, 30, 50), numbers("b", 1, 2, 3)),
            frame(time(10, 30, 50, 60), numbers("c", 1, 2, null, 3)),
        ).single()
        assertEquals("time 10 20 30 40 50 60 | a 1 2 3 4 5 - | b 1 - 2 - 3 - | c 1 - 2 - - 3", show(listOf(joined)))
        assertEquals(listOf(null, null, true, 21L), joined.fields.map { it.config.custom.opt("spanNulls") })
    }

    @Test
    fun joinsTables() {
        val people = frame(numbers("id", 1, 2, 3, 3, null), texts("name", "ann", "bob", "cid", "cat", "x"))
        val prices = frame(numbers("id", 3, 1, 4), numbers("price", 30, 10, 40))
        check("id 1 3 3 | name ann cid cat | price 10 30 30", "joinByField", """{"byField":"id","mode":"inner"}""", people, prices)
        check("id 1 3 3 2 - 4 | name ann cid cat bob x - | price 10 30 30 - - 40", "joinByField", """{"byField":"id","mode":"outerTabular"}""", people, prices)
        val left = frame(texts("k", "b", "a"), numbers("x", 1, 2))
        val right = frame(texts("k", "c", "a"), numbers("y", 3, 4))
        check("k b a c | x 1 2 - | y - 4 3", "seriesToColumns", """{"byField":"k"}""", left, right)
        // A frame without the field takes everything with it from an inner join, and nothing from an outer one.
        check("k | x", "joinByField", """{"byField":"k","mode":"inner"}""", left, prices)
        check("k b a | x 1 2", "joinByField", """{"byField":"k"}""", left, prices)
        assertEquals(2, run("joinByField", """{"byField":"k","keepUnjoinedFrames":true}""", left, prices, right).size)
        assertThrows(IllegalArgumentException::class.java) {
            val same = frame(numbers("id", *Array(4000) { 1 }), numbers("x", *Array(4000) { it }))
            run("joinByField", """{"byField":"id","mode":"inner"}""", same, same)
        }
    }

    @Test
    fun numbersTheTimesOfAJoin() {
        val a = frame(time(5, name = "Time"), texts("id", "x"), numbers("Value #A", 1))
        val b = frame(time(5, name = "Time"), texts("id", "x"), numbers("Value #B", 2), refId = "B")
        for (mode in listOf("outer", "inner", "outerTabular")) {
            val joined = run("seriesToColumns", """{"byField":"id","mode":"$mode"}""", a, b)
            assertEquals(listOf("id", "Time 1", "Value #A", "Time 2", "Value #B"), joined.single().fields.map { fieldName(it, joined.single(), joined) })
            check("id x | Value #A 1 | B 2", "organize", """{"excludeByName":{"Time 1":true,"Time 2":true},"renameByName":{"Time 1":"","Value #B":"B"}}""", joined.single())
        }
    }

    @Test
    fun merges() {
        val data = arrayOf(
            frame(texts("host", "a", "b"), numbers("cpu", 1, 2)),
            frame(texts("host", "b", "c"), numbers("mem", 3, 4), refId = "B"),
        )
        check("host a b c | cpu 1 2 - | mem - 3 4", "merge", "{}", *data)
        check("host a a | cpu 1 5", "merge", "{}", frame(texts("host", "a"), numbers("cpu", 1)), frame(texts("host", "a"), numbers("cpu", 5)))
        check("x 1\ny 2", "merge", "{}", frame(numbers("x", 1)), frame(numbers("y", 2)))
        check("x 1", "merge", "{}", frame(numbers("x", 1)), frame())
    }

    @Test
    fun concatenates() {
        val data = arrayOf(frame(numbers("x", 1, 2), name = "one"), frame(numbers("Value", 3), name = "two"), frame(numbers("z", 4)))
        check("one · x 1 2 | two 3 - | z 4 -", "concatenate", "{}", *data)
        check("x 1 2 | Value 3 - | z 4 -", "concatenate", """{"frameNameMode":"drop"}""", *data)
        check("x{src=one} 1 2 | Value{src=two} 3 - | z 4 -", "concatenate", """{"frameNameMode":"label","frameNameLabel":"src"}""", *data)
    }

    @Test
    fun makesRowsOfSeries() {
        check(
            "Time 3 2 1 | Metric b a a | Value 9 2 1", "seriesToRows", "{}",
            frame(time(1, 2), numbers("x", 1, 2), name = "a"), frame(time(3), numbers("x", 9), name = "b"),
        )
        check("x 1", "seriesToRows", "{}", frame(numbers("x", 1)))
    }

    @Test
    fun joinsByLabels() {
        fun series(site: String, measure: String, vararg values: Int) = frame(numbers("v", *values.toTypedArray(), labels = mapOf("site" to site, "measure" to measure)))
        val data = arrayOf(series("x", "temp", 1), series("x", "speed", 2), series("y", "temp", 3, 4))
        check("site x y y | temp 1 3 4 | speed 2 - -", "joinByLabels", """{"value":"measure"}""", *data)
        assertThrows(IllegalArgumentException::class.java) { run("joinByLabels", """{"value":"nope"}""", *data) }
    }

    // Calculating

    @Test
    fun calculatesWithTwoFields() {
        val data = frame(time(1, 2), numbers("a", 6, null), numbers("b", 3, 2), flags("c", true, false), texts("d", "x", "4"))
        fun last(options: String) = run("calculateField", """{"mode":"binary",$options}""", data).single().fields.last().let { show(listOf(frame(it))) }
        fun by(name: String) = """{"matcher":{"id":"byName","options":"$name"}}"""
        assertEquals("a / b 2 0", last(""""binary":{"left":${by("a")},"operator":"/","right":${by("b")}}"""))
        assertEquals("a - 1 5 -1", last(""""binary":{"left":${by("a")},"operator":"-","right":{"fixed":"1"}}"""))
        assertEquals("b * 2 6 4", last(""""binary":{"left":"b","operator":"*","right":"2"}"""))
        assertEquals("sum 4 2", last(""""alias":"sum","binary":{"left":${by("b")},"right":${by("c")}}"""))
        assertEquals("b + d - 6", last(""""binary":{"left":${by("b")},"operator":"+","right":${by("d")}}"""))
        assertEquals("d x 4", last(""""binary":{"left":${by("nope")},"operator":"+","right":${by("b")}}"""))
        check("time 1 2 | a + 1 7 1", "calculateField", """{"mode":"binary","replaceFields":true,"binary":{"left":${by("a")},"operator":"+","right":{"fixed":"1"}}}""", data)
        check(
            "time 1 2 | a * 2 12 0 | b * 2 6 4", "calculateField",
            """{"mode":"binary","replaceFields":true,"binary":{"left":{"matcher":{"id":"byType","options":"number"}},"operator":"*","right":{"fixed":"2"}}}""", data,
        )
    }

    @Test
    fun missingRowsOfAJoinStayMissing() = check(
        "time 1 2 3 | a 1 2 3 | b 5 - 6 | a + b 6 - 9", "calculateField",
        """{"mode":"binary","binary":{"left":{"matcher":{"id":"byName","options":"a"}},"operator":"+","right":{"matcher":{"id":"byName","options":"b"}}}}""",
        frame(time(1, 2, 3), numbers("a", 1, 2, 3)), frame(time(1, 3), numbers("b", 5, 6)),
    )

    @Test
    fun calculatesWithOneField() {
        val data = frame(numbers("a", -1.5, 2.5, 4))
        fun last(options: String) = run("calculateField", options, data).single().fields.last().let { show(listOf(frame(it))) }
        fun unary(operator: String) = last("""{"mode":"unary","unary":{"operator":"$operator","fieldName":"a"}}""")
        assertEquals("abs(a) 1.5 2.5 4", unary("abs"))
        assertEquals("round(a) -1 3 4", unary("round"))
        assertEquals("floor(a) -2 2 4", unary("floor"))
        assertEquals("ceil(a) -1 3 4", unary("ceil"))
        assertEquals("percent(a) -0.3 0.5 0.8", unary("percent"))
        assertEquals("a -1.5 2.5 4", last("""{"mode":"unary","unary":{"operator":"abs","fieldName":"nope"}}"""))
        assertEquals("Row 0 1 2", last("""{"mode":"index"}"""))
        assertEquals("n 0 1 2", last("""{"mode":"index","alias":"n","replaceFields":true}"""))
        assertEquals("cumulative sum(a) -1.5 1 5", last("""{"mode":"cumulativeFunctions","cumulative":{"field":"a","reducer":"sum"}}"""))
        assertEquals("cumulative mean -1.5 0.5 1.6666666666666667", last("""{"mode":"cumulativeFunctions","cumulative":{"reducer":"mean"}}"""))
        assertEquals("${calcName("lastNotNull")} -1.5 2.5 4", last("""{"mode":"reduceRow","reduce":{"reducer":"lastNotNull"}}"""))
        assertEquals("text a=-1.5 a=2.5 a=4", last("""{"mode":"template","alias":"text","template":{"template":"a=${'$'}{__data.fields[\"a\"]}"}}"""))
    }

    @Test
    fun calculatesOverRows() {
        val data = frame(numbers("a", 1, 2, 3), numbers("b", 10, null, 30), texts("c", "x", "y", "z"))
        fun last(options: String) = run("calculateField", """{"alias":"r","reduce":$options}""", data).single().fields.last().values
        assertEquals(listOf(10.0, 2.0, 30.0), last("""{"reducer":"lastNotNull"}"""))
        assertEquals(listOf(1.0, 2.0, 3.0), last("""{"reducer":"lastNotNull","include":["a"]}"""))
        assertEquals(listOf(2.0, 2.0, 2.0), last("""{"reducer":"count"}"""))
    }

    @Test
    fun calculatesOverWindows() {
        val data = frame(numbers("a", 1, 2, 3, 4, null, 6))
        fun last(options: String) = run("calculateField", """{"mode":"windowFunctions","window":$options}""", data).single().fields.last()
        fun check(expected: List<Double>, options: String) = expected.zip(last(options).numbers.toList()).forEach { (a, b) -> assertEquals(a, b, 1e-9) }
        check(listOf(1.0, 1.5, 2.5, 3.5, 4.0, 6.0), """{"windowSizeMode":"fixed","windowSize":2}""")
        check(listOf(1.5, 2.0, 3.0, 3.5, 5.0, 6.0), """{"windowSizeMode":"fixed","windowSize":3,"windowAlignment":"centered"}""")
        check(listOf(0.0, 0.25, 0.25, 0.25, 0.0, 0.0), """{"windowSizeMode":"percentage","windowSize":0.3,"reducer":"variance"}""")
        assertEquals("trailing moving stdDev(a)", last("""{"reducer":"stdDev","field":"a"}""").name)
        assertThrows(IllegalArgumentException::class.java) { last("""{"windowSize":0}""") }
    }

    @Test
    fun findsTrends() {
        val data = frame(time(1000, 2000, 3000, 4000), numbers("v", 1, 3, null, 7))
        val trend = run("regression", """{"xFieldName":"time","yFieldName":"v","predictionCount":4}""", data)
        assertEquals(2, trend.size)
        assertEquals("Linear regression", trend[1].name)
        assertEquals("Linear regression v", trend[1].fields[1].config.displayNameFromDS)
        assertEquals(listOf(1000L, 2000L, 3000L, 4000L), trend[1].fields[0].values)
        listOf(1.0, 3.0, 5.0, 7.0).zip(trend[1].fields[1].numbers.toList()).forEach { (a, b) -> assertEquals(a, b, 1e-9) }
        val x = DoubleArray(9) { it / 4.0 - 1 }
        listOf(2.0, -1.0, 0.5, 3.0).zip(leastSquares(x, DoubleArray(9) { 2 - x[it] + 0.5 * x[it] * x[it] + 3 * x[it] * x[it] * x[it] }, 3).toList())
            .forEach { (a, b) -> assertEquals(a, b, 1e-9) }
        assertEquals("Cubic polynomial regression", run("regression", """{"xFieldName":"time","yFieldName":"v","modelType":"polynomial","degree":3}""", data)[1].name)
        assertEquals(1, run("regression", """{"xFieldName":"time","yFieldName":"nope"}""", data).size)
    }

    // Grouping

    @Test
    fun reducesToRows() {
        val last = calcName("lastNotNull")
        check("Field x y | $last 2 3", "reduce", """{"reducers":["lastNotNull"]}""", frame(time(1, 2), numbers("x", 1, 2)), frame(numbers("y", 3)))
        check(
            "Field x x | host a b | $last 1 2", "reduce", """{"reducers":["lastNotNull"],"labelsToFields":true}""",
            frame(numbers("x", 1, labels = mapOf("host" to "a"))), frame(numbers("x", 2, labels = mapOf("host" to "b"))),
        )
        check("x 1", "reduce", """{"reducers":[]}""", frame(numbers("x", 1)))
        check("Field y | $last 2", "reduce", """{"reducers":["lastNotNull"],"fields":{"id":"byName","options":"y"}}""", frame(numbers("x", 1), numbers("y", 2)))
    }

    @Test
    fun reducesFieldsInPlace() {
        val data = frame(time(1, 2), numbers("x", 1, 2))
        check("x 2", "reduce", """{"mode":"reduceFields","reducers":["lastNotNull"]}""", data)
        val twice = run("reduce", """{"mode":"reduceFields","reducers":["lastNotNull","max"]}""", data).single()
        assertEquals(listOf(calcName("lastNotNull"), calcName("max")), twice.fields.map { it.labels["reducer"] })
    }

    @Test
    fun groups() {
        val data = frame(texts("host", "b", "a", "b", null), texts("zone", "x", "x", "x", "y"), numbers("cpu", 1, 2, 3, 4))
        check(
            "host b a - | cpu (lastNotNull) 3 2 4", "groupBy",
            """{"fields":{"host":{"operation":"groupby","aggregations":[]},"cpu":{"operation":"aggregate","aggregations":["lastNotNull"]}}}""", data,
        )
        val both = run("groupBy", """{"fields":{"host":{"operation":"groupby"},"zone":{"operation":"groupby"},"cpu":{"operation":"aggregate","aggregations":["max","mean"]}}}""", data)
        assertEquals("host b a - | zone x x y", show(both.map { it.copy(fields = it.fields.take(2)) }))
        listOf("max", "mean").forEachIndexed { i, calc -> assertEquals(reduce(numbers("cpu", 1, 3), calc), both.single().fields[2 + i].values[0]) }
        assertSame(data, run("groupBy", """{"fields":{}}""", data).single())
        check("", "groupBy", """{"fields":{"nope":{"operation":"groupby"}}}""", data)
    }

    @Test
    fun nestsTables() {
        val data = frame(texts("host", "b", "a", "b"), numbers("cpu", 1, 2, 3), numbers("mem", 4, 5, 6))
        val old = run("groupToNestedTable", """{"showSubframeHeaders":false,"fields":{"host":{"operation":"groupby","aggregations":[]},"mem":{"operation":"aggregate","aggregations":["lastNotNull"]}}}""", data)
        assertEquals("host b a | mem (lastNotNull) 6 5 | __nestedFrames [cpu 1 3] [cpu 2]", show(old))
        val nested = (old.single().fields.last().values[0] as List<*>).single() as Frame
        assertTrue(nested.meta.custom.getBoolean("noHeader"))
        val rules = run(
            "groupToNestedTable",
            """{"expandAllRows":true,"rules":[{"matcher":{"id":"byName","options":"host"},"operation":"groupby","aggregations":[]},{"matcher":{"id":"byType","options":"number"},"operation":"aggregate","aggregations":["lastNotNull"],"keepNestedField":true}]}""",
            data,
        )
        assertEquals("host b a | cpu (lastNotNull) 3 2 | mem (lastNotNull) 6 5 | __nestedFrames [cpu 1 3 | mem 4 6] [cpu 2 | mem 5]", show(rules))
        assertTrue(rules.single().meta.custom.getBoolean("expandAllRows"))
    }

    @Test
    fun makesAMatrix() {
        val data = frame(texts("host", "a", "a", "b"), texts("day", "mo", "tu", "tu"), numbers("n", 1, 2, 3))
        check("host\\day a b | mo 1 - | tu 2 3", "groupingToMatrix", """{"rowField":"host","columnField":"day","valueField":"n"}""", data)
        check("host\\day a b | mo 1 0 | tu 2 3", "groupingToMatrix", """{"rowField":"host","columnField":"day","valueField":"n","emptyValue":"zero"}""", data)
        assertSame(data, run("groupingToMatrix", "{}", data).single())
    }

    @Test
    fun partitions() {
        val data = frame(texts("host", "b", "a", "b"), texts("zone", "x", "y", "y"), numbers("cpu", 1, 2, 3))
        check("zone{host=b} x y | cpu{host=b} 1 3\nzone{host=a} y | cpu{host=a} 2", "partitionByValues", """{"fields":["host"]}""", data)
        val named = run("partitionByValues", """{"fields":["host","zone"],"keepFields":true,"naming":{"asLabels":false,"withNames":true}}""", data)
        assertEquals(listOf("host=b zone=x", "host=b zone=y", "host=a zone=y"), named.map { it.name })
        assertEquals("host b | zone x | cpu 1", show(named.take(1)))
        assertSame(data, run("partitionByValues", """{"fields":["nope"]}""", data).single())
    }

    @Test
    fun makesTablesOfSeries() {
        fun series(host: String, vararg values: Int?) = frame(time(1, 2), numbers("v", *values, labels = mapOf("host" to host)))
        val others = frame(numbers("x", 1), refId = "B")
        val (rest, table) = run("timeSeriesTable", """{"A":{"stat":"lastNotNull"}}""", series("a", 1, 2), series("b", 3, null), others)
        assertSame(others, rest)
        assertEquals("host a b | Trend #A [time 1 2 | v{host=a} 1 2] [time 1 2 | v{host=b} 3 -]", show(listOf(table)))
        assertEquals(listOf(2.0, 3.0), table.fields[1].values.map { ((it as List<*>).single() as Frame).meta.custom.getDouble("value") })
    }

    // Form

    @Test
    fun turnsLabelsIntoFields() {
        val data = frame(time(1, 2), numbers("v", 1, 2, labels = linkedMapOf("host" to "a", "job" to "j")).let { it.copy(config = FieldConfig(displayNameFromDS = "old")) })
        check("time 1 2 | v 1 2 | host a a | job j j", "labelsToFields", "{}", data)
        assertNull(run("labelsToFields", "{}", data).single().fields[1].config.displayNameFromDS)
        check("time 1 2 | v 1 2 | host a a", "labelsToFields", """{"keepLabels":["host"]}""", data)
        check("time 1 2 | j 1 2 | host a a", "labelsToFields", """{"valueLabel":"job"}""", data)
        check("label host job | value a j", "labelsToFields", """{"mode":"rows"}""", data)
    }

    @Test
    fun preparesTimeSeries() {
        val long = frame(time(1, 1, 2), texts("host", "a", "b", "a"), numbers("v", 1, 2, 3))
        check("time 1 2 | v{host=a} 1 3\ntime 1 | v{host=b} 2", "prepareTimeSeries", """{"format":"multi"}""", long)
        assertEquals("timeseries-multi", run("prepareTimeSeries", """{"format":"many"}""", long)[0].meta.type)
        val marked = long.copy(meta = FrameMeta(type = "timeseries-long"))
        check("time{host=a} 1 2 | v{host=a} 1 3 | v{host=b} 2 -", "prepareTimeSeries", """{"format":"wide"}""", marked)
        val wide = frame(time(2, 1), numbers("v", 1, 2, labels = mapOf("host" to "a")), numbers("v", 3, 4, labels = mapOf("host" to "b")))
        check("time 1 1 2 2 | v 2 4 1 3 | host a b a b", "prepareTimeSeries", """{"format":"long"}""", wide)
        check("", "prepareTimeSeries", """{"format":"long"}""", frame(numbers("x", 1)))
    }

    @Test
    fun transposes() {
        val data = frame(texts("host", "a", "b"), numbers("cpu", 1, 2), numbers("mem", 3, null))
        check("Field cpu mem | Value{host=a} 1 3 | Value{host=b} 2 -", "transpose", "{}", data)
        check("F x | R{row=1} 1 | R{row=2} 2", "transpose", """{"firstFieldName":"F","restFieldsName":"R"}""", frame(numbers("x", 1, 2)))
        assertEquals(FieldType.STRING, run("transpose", "{}", frame(texts("a", "x"), numbers("b", 1), texts("c", "y"))).single().fields[1].type)
    }

    @Test
    fun makesFieldsOfRowsWithSettings() {
        val data = frame(texts("Name", "cpu", "mem"), numbers("Value", 1, 2), texts("Unit", "percent", null), numbers("Max", 100, null), texts("Zone", "x", "y"))
        val result = run("rowsToFields", "{}", data).single()
        assertEquals("cpu{Zone=x} 1 | mem{Zone=y} 2", show(listOf(result)))
        assertEquals(FieldConfig(unit = "percent", max = 100.0).toString().substringBefore("custom"), result.fields[0].config.toString().substringBefore("custom"))
        val mapped = run("rowsToFields", """{"mappings":[{"fieldName":"Zone","handlerKey":"field.name"},{"fieldName":"Max","handlerKey":"threshold1"},{"fieldName":"Unit","handlerKey":"__ignore"}]}""", data).single()
        assertEquals("x{Name=cpu} 1 | y{Name=mem} 2", show(listOf(mapped)))
        assertEquals(listOf(ThresholdStep(100.0, "red")), mapped.fields[0].config.thresholds?.steps)
    }

    @Test
    fun takesSettingsFromData() {
        val settings = frame(numbers("Max", 10, 20), texts("Color", "blue", "red"), texts("Text", "low", "high"), refId = "config")
        val data = frame(time(1), numbers("x", 5))
        val config = run("configFromData", """{"mappings":[{"fieldName":"Color","handlerKey":"__ignore"}]}""", settings, data).single().fields[1].config
        assertEquals(20.0, config.max!!, 0.0)
        val mappings = run(
            "configFromData",
            """{"configRefId":"config","applyTo":{"id":"byName","options":"x"},"mappings":[{"fieldName":"Max","handlerKey":"mappings.value"},{"fieldName":"Color","handlerKey":"mappings.color"},{"fieldName":"Text","handlerKey":"mappings.text"}]}""",
            settings, data,
        ).single().fields[1].config.mappings
        assertEquals(listOf(ValueMapping.Values(mapOf("10" to MappingResult("low", "blue", index = 0), "20" to MappingResult("high", "red", index = 1)))), mappings)
        val byName = frame(texts("field", "x", "y"), texts("color", "blue", "no color!"), numbers("min", 1, 2), refId = "config")
        val named = run("configFromData", """{"applyTo":{"id":"dynamic_field_name","options":"field"}}""", byName, frame(numbers("x", 1), numbers("y", 2))).single()
        assertEquals(listOf(FieldColor("fixed", "blue"), null), named.fields.map { it.config.color })
        assertEquals(listOf(1.0, 2.0), named.fields.map { it.config.min })
    }

    // Values

    @Test
    fun convertsTypes() {
        fun convert(field: Field, options: String) = run("convertFieldType", """{"conversions":[{"targetField":"f",$options}]}""", frame(field)).single().fields.single()
        fun check(type: FieldType, expected: List<Any?>, field: Field, options: String) = convert(field, options).let {
            assertEquals(type, it.type)
            assertEquals(expected, it.values)
        }
        check(FieldType.NUMBER, listOf(1234.5, null, null, -2.0), texts("f", "1,234.5", "x", "", "-2"), """"destinationType":"number"""")
        check(FieldType.NUMBER, listOf(1.0, null), flags("f", true, null), """"destinationType":"number"""")
        check(FieldType.STRING, listOf("5", "0.25", null), numbers("f", 5, 0.25, null), """"destinationType":"string"""")
        check(FieldType.STRING, listOf("a|1", "x"), other("f", JSONArray("""["a",1]"""), "x"), """"destinationType":"string","joinWith":"|"""")
        check(FieldType.BOOLEAN, listOf(false, true, false), numbers("f", 0, 3, null), """"destinationType":"boolean"""")
        check(FieldType.TIME, listOf(1709107200000, 1709186400000, null), texts("f", "2024-02-28T08:00:00Z", "2024-02-29T08:00:00+02:00", "no"), """"destinationType":"time"""")
        check(FieldType.TIME, listOf(1700000000000), numbers("f", 1700000000), """"destinationType":"time","dateFormat":"X"""")
        check(FieldType.TIME, listOf(1709139600000), texts("f", "28/02/2024 5PM"), """"destinationType":"time","dateFormat":"DD/MM/YYYY hA"""")
        check(FieldType.STRING, listOf("2024-02-28 03:00"), time(1709107200000, name = "f"), """"destinationType":"string","dateFormat":"YYYY-MM-DD HH:mm","timezone":"America/New_York"""")
        assertEquals(7, (convert(texts("f", """{"a":7}""", "no"), """"destinationType":"other"""").values[0] as JSONObject).getInt("a"))
        val states = convert(texts("f", "ON", "?"), """"destinationType":"enum","enumConfig":{"text":["OFF","ON"],"color":["red","green"]}""")
        assertEquals(listOf("ON", null), states.values)
        assertEquals(MappingResult("ON", "green", index = 1), (states.config.mappings.single() as ValueMapping.Values).results["ON"])
    }

    @Test
    fun formats() {
        check("t 2024 | x 1", "formatTime", """{"timeField":"t","outputFormat":"YYYY"}""", frame(time(1709107200000, name = "t"), numbers("x", 1)))
        fun text(format: String) = show(run("formatString", """{"stringField":"s","outputFormat":"$format","substringStart":1,"substringEnd":4}""", frame(texts("s", "hello Big world", null))))
        assertEquals("s HELLO BIG WORLD -", text("Upper Case"))
        assertEquals("s Hello Big World -", text("Title Case"))
        assertEquals("s Hello Big world -", text("Sentence Case"))
        assertEquals("s HelloBigWorld -", text("Pascal Case"))
        assertEquals("s helloBigWorld -", text("Camel Case"))
        assertEquals("s hello_big_world -", text("Snake Case"))
        assertEquals("s hello-big-world -", text("Kebab Case"))
        assertEquals("s ell -", text("Substring"))
    }

    @Test
    fun knowsDateFormats() {
        val ms = 1709107384005 // Wednesday, 28 February 2024, 08:03:04.005 UTC
        fun format(pattern: String, zone: ZoneId = UTC) = MomentFormat(pattern, zone).format(ms)
        assertEquals("24-2-28 8:3:4", format("YY-M-D H:m:s"))
        assertEquals("Wednesday, 28th Feb 2024 at 08:03 AM", format("dddd, Do MMM YYYY [at] hh:mm A"))
        assertEquals("February 28, 2024 8:03 AM", format("LLL"))
        assertEquals("005 +00:00 9 9 59 1", format("SSS Z w W DDD Q"))
        assertEquals("1709107384 1709107384005", format("X x"))
        assertEquals("2024-02-28T08:03:04Z", format(""))
        assertEquals("2024-02-28T17:03:04+09:00", format("", ZoneId.of("Asia/Tokyo")))
        fun parse(text: String, pattern: String, zone: ZoneId = UTC) = MomentFormat(pattern, zone).parse(text)?.let { MomentFormat("YYYY-MM-DD HH:mm:ss.SSS", UTC).format(it) }
        assertEquals("2024-02-28 14:01:02.000", parse("2024-02-28 14:01:02", "YYYY-MM-DD hh:mm:ss"))
        assertEquals("2024-02-28 00:00:00.000", parse("2024/2/28", "YYYY-MM-DD HH:mm:ss"))
        assertEquals("2021-03-05 12:30:00.000", parse("Mar 5th, 2021 12:30 pm", "MMM Do YYYY h:mm a"))
        assertEquals("2024-02-27 22:00:00.000", parse("2024-02-28", "YYYY-MM-DD", ZoneId.of("Asia/Jerusalem")))
        assertNull(parse("2024-13-45", "YYYY-MM-DD"))
        assertNull(parse("nothing", "YYYY-MM-DD"))
    }

    @Test
    fun extractsFields() {
        val logs = frame(time(1, 2), texts("line", "level=info msg=\"all is well\"", "level=warn n:5"))
        fun fields(options: String, data: Frame = logs) = run("extractFields", options, data).single().fields.associate { it.name to it.values }
        assertEquals(
            mapOf("time" to listOf(1L, 2L), "level" to listOf("info", "warn"), "msg" to listOf("all is well", null), "n" to listOf(null, "5")),
            fields("""{"source":"line","replace":true,"keepTime":true}"""),
        )
        assertEquals(listOf("time", "line", "level", "msg", "n"), fields("""{"source":"line","format":"kvp"}""").keys.toList())
        val json = frame(numbers("a", 0), texts("json", """{"a":1,"b":{"c":[4,{"d":true}]},"s":"x"}"""))
        val parsed = fields("""{"source":"json","format":"json"}""", json)
        assertEquals(listOf(1.0), parsed["a 1"])
        assertEquals(listOf("x"), parsed["s"])
        assertEquals(
            mapOf("b.c[0]" to listOf(4.0), "deep" to listOf(true), "none" to listOf("Not Found")),
            fields("""{"source":"json","format":"json","replace":true,"jsonPaths":[{"path":"b.c[0]"},{"path":"b[\"c\"][1].d","alias":"deep"},{"path":"x.y","alias":"none"}]}""", json),
        )
        assertEquals(mapOf("lev_el" to listOf("info", "warn")), fields("""{"source":"line","format":"regexp","replace":true,"regExp":"/level=(?<lev_el>\\w+)/"}"""))
        assertEquals(mapOf("x" to listOf(1.0, null), "y" to listOf(1.0, 1.0)), fields("""{"source":"t","format":"delimiter","replace":true}""", frame(texts("t", "x , y", "y"))))
        assertSame(logs, run("extractFields", """{"source":"nope"}""", logs).single())
    }

    @Test
    fun findsPairs() {
        assertEquals(mapOf("a" to "b", "c" to "d e", "f" to ""), keyValuePairs("a=b, c: 'd e' f"))
        assertEquals(mapOf("q" to "say \"hi\"", "plain" to ""), keyValuePairs("q=\"say \\\"hi\\\"\" plain"))
        assertEquals(emptyMap<String, String>(), keyValuePairs(""))
        assertEquals(mapOf("a" to "x"), keyValuePairs("a=\"x\""))
    }

    // Counting

    @Test
    fun makesHistograms() {
        val data = frame(numbers("a", 1, 2, 2, 11, null), numbers("b", 25))
        check("xMin 0 10 20 | xMax 10 20 30 | a 3 1 0 | b 0 0 1", "histogram", """{"bucketSize":10}""", data)
        check("xMin 0 10 20 | xMax 10 20 30 | count 3 1 1", "histogram", """{"bucketSize":"10","combine":true}""", data)
        check("xMin -5 5 25 | xMax 5 15 35 | a 3 1 1", "histogram", """{"bucketSize":10,"bucketOffset":5}""", frame(numbers("a", 1, 2, 2, 11, 25)))
        assertEquals("histogram", run("histogram", "{}", data).single().meta.type)
        assertEquals(2, run("histogram", """{"bucketSize":0.25}""", data).single().fields[0].config.decimals)
        check("", "histogram", "{}", frame(texts("a", "x")))
        check("xMin | xMax | a", "histogram", "{}", frame(numbers("a", null)))
    }

    @Test
    fun makesHeatmaps() {
        val minute = 60_000L
        val data = frame(time(0, minute, 2 * minute, 3 * minute), numbers("v", 1, 12, 13, null))
        val map = run("heatmap", """{"xBuckets":{"mode":"size","value":"2m"},"yBuckets":{"mode":"size","value":"10"}}""", data).single()
        assertEquals("xMin 0 0 120000 120000 | yMin 0 10 0 10 | Count 1 1 0 1", show(listOf(map)))
        assertEquals("heatmap-cells", map.meta.type)
        val log = run("heatmap", """{"xBuckets":{"mode":"size","value":"1h"},"yBuckets":{"scale":{"type":"log","log":2}}}""", frame(time(1, 2, 3), numbers("v", 1, 5, -2)))
        assertEquals("yMin 1 2 4 | Count 1 0 1", show(log.map { it.copy(fields = it.fields.drop(1)) }))
        assertEquals(2, run("heatmap", """{"keepOriginalData":true}""", data).size)
        assertThrows(IllegalArgumentException::class.java) { run("heatmap", "{}", frame(numbers("x", 1))) }
        assertThrows(IllegalArgumentException::class.java) { run("heatmap", """{"yBuckets":{"mode":"size","value":"0.0000001"}}""", data) }
    }

    // Odds and ends

    @Test
    fun survivesOddData() {
        val odd = listOf(
            emptyList(), listOf(Frame()), listOf(frame(time())), listOf(frame(numbers("x"))), listOf(frame(time(null, null), numbers("x", null, null))),
            listOf(frame(time(1), numbers("x", Double.NaN)), frame(time(1), numbers("x", Double.POSITIVE_INFINITY))), listOf(table, Frame(), frame(numbers("Value", 1), name = "n")),
        )
        val ids = listOf(
            "organize", "order", "rename", "renameByRegex", "filterFieldsByName", "filterFields", "filterFrames", "filterByRefId", "filterByValue", "sortBy", "limit", "merge",
            "joinByField", "ensureColumns", "concatenate", "seriesToRows", "calculateField", "regression", "reduce", "groupBy", "groupToNestedTable", "groupingToMatrix",
            "partitionByValues", "timeSeriesTable", "labelsToFields", "prepareTimeSeries", "transpose", "convertFieldType", "convertFrameType", "formatTime", "formatString",
            "extractFields", "configFromData", "rowsToFields", "histogram", "noop",
        )
        for (data in odd) for (id in ids) show(run(id, "{}", *data.toTypedArray()))
        for (data in odd) for (mode in listOf("binary", "unary", "index", "cumulativeFunctions", "windowFunctions", "template")) show(run("calculateField", """{"mode":"$mode"}""", *data.toTypedArray()))
        for (data in odd) for (format in listOf("multi", "long", "wide")) show(run("prepareTimeSeries", """{"format":"$format"}""", *data.toTypedArray()))
        for (data in odd) for (mode in listOf("inner", "outer", "outerTabular")) show(run("joinByField", """{"mode":"$mode","byField":"x"}""", *data.toTypedArray()))
    }

    @Test
    fun knowsPatternsOfJavaScript() {
        assertTrue(jsPattern("/a[[]b{x}/")!!.matcher("a[b{x}").find())
        assertTrue(jsPattern("/^\\d{2,}$/")!!.matcher("123").find())
        assertTrue(jsPattern("/ABC/i")!!.matcher("xabcx").find())
        assertTrue(!jsPattern("abc")!!.matcher("xabcx").find())
        assertNull(jsPattern("/(/"))
        assertEquals("b\$a1", jsReplace("ab1", jsPattern("/(a)(b)/")!!, "$2\$$$1", false))
    }

    @Test
    fun writesNumbersAsJavaScript() = assertEquals(
        listOf("5", "-0.5", "1e+21", "1e-7", "0.000001", "100000000000000000000", "NaN", "Infinity"),
        listOf(5.0, -0.5, 1e21, 1e-7, 1e-6, 1e20, Double.NaN, Double.POSITIVE_INFINITY).map(::jsText),
    )
}
