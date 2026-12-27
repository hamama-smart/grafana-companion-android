package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.frameOfObjects
import io.github.yogevm15.grafana.dashboard.frame.parseAnswers
import io.github.yogevm15.grafana.dashboard.frame.parseFrame
import io.github.yogevm15.grafana.dashboard.frame.parseFrameList
import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.data.TooMuchDataException
import java.io.InputStream
import kotlin.system.measureTimeMillis
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FramesTest {
    private fun parse(json: String) = parseAnswers(json.byteInputStream())

    private fun one(schema: String, data: String): Frame =
        parse("""{"results":{"A":{"status":200,"frames":[{"schema":$schema,"data":$data}]}}}""").byRefId.getValue("A").frames.single()

    @Test
    fun `reads every type of field`() {
        val frame = one(
            """{"name":"f","meta":{"type":"table","preferredVisualisationType":"table","dataTopic":"annotations","executedQueryString":"q","custom":{"a":1},
                "notices":[{"severity":"warning","text":"careful"},{"severity":0,"text":"by the way","link":"/x"}]},
              "fields":[{"name":"t","type":"time","config":{"interval":1000}},{"name":"n","type":"number","labels":{"a":"b"},"config":{"unit":"s","displayNameFromDS":"N"}},
                {"name":"s","type":"string"},{"name":"b","type":"boolean"},{"name":"o","type":"other"},{"name":"nested","type":"nestedFrames"},
                {"name":"e","type":"enum","config":{"type":{"enum":{"text":["Up","Down"],"color":["green",""]}}}}]}""",
            """{"values":[[1700000000000,null,1700000000001],[1,null,-2.5e-3],["a","\u00e9\n\"\\/",null],[true,false,null],[{"k":1},null,[1]],
                [[{"schema":{"fields":[{"name":"x","type":"number"}]},"data":{"values":[[7]]}}],null,[]],[1,0,5]]}""",
        )
        assertEquals("f", frame.name)
        assertEquals("A", frame.refId)
        assertEquals(3, frame.rows)
        val (t, n, s, b, o) = frame.fields
        assertEquals(listOf(1700000000000L, null, 1700000000001L), t.values)
        assertArrayEquals(longArrayOf(1700000000000L, 0, 1700000000001L), t.times)
        assertEquals(1000.0, t.config.interval!!, 0.0)
        assertEquals(listOf(1.0, null, -0.0025), n.values)
        assertTrue(n.numbers[1].isNaN())
        assertEquals(mapOf("a" to "b"), n.labels)
        assertEquals("N", n.config.displayNameFromDS)
        assertEquals(listOf("a", "é\n\"\\/", null), s.values)
        assertEquals(listOf(true, false, null), b.values)
        assertEquals(1, (o.values[0] as JSONObject).getInt("k"))
        assertTrue(o.values[2] is JSONArray)
        @Suppress("UNCHECKED_CAST")
        val nested = frame.fields[5].values[0] as List<Frame>
        assertEquals(FieldType.FRAMES, frame.fields[5].type)
        assertEquals(listOf<Any?>(7.0), nested.single().fields.single().values)
        assertEquals(FieldType.STRING, frame.fields[6].type)
        assertEquals(listOf("Down", "Up", "5"), frame.fields[6].values)
        assertEquals(listOf(ValueMapping.Values(mapOf("Up" to MappingResult("Up", "green"), "Down" to MappingResult("Down", "semi-dark-yellow", index = 1)))), frame.fields[6].config.mappings)
        val meta = frame.meta
        assertEquals(listOf("table", "table", "annotations", "q"), listOf(meta.type, meta.preferredVisualization, meta.topic, meta.executedQuery))
        assertEquals(listOf("warning careful null", "info by the way /x"), meta.notices.map { "${it.severity} ${it.text} ${it.link}" })
    }

    @Test
    fun `puts in what JSON can't say, and fills up short columns`() {
        val frame = one(
            """{"fields":[{"name":"t","type":"time"},{"name":"v","type":"number"}]}""",
            """{"values":[[1,2,3,4,5],[null,null,null,4]],"entities":[null,{"NaN":[0],"Inf":[1],"NegInf":[2,99]}],"nanos":[[0,1,2,3,4],null]}""",
        )
        assertEquals(listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 4.0, null), frame.fields[1].values)
        assertEquals(5, frame.rows)
    }

    @Test
    fun `reads numbers like the platform does`() {
        val texts = listOf(
            "0", "-0", "1", "0.1", "0.19999999999999998", "123456789012345678", "1.7976931348623157e308", "5e-324", "1e22", "1E+3", "-12.5e-7",
            "9007199254740993", "0.000001", "100000000000000000000", "3.141592653589793", "77.25829142178081", "1798359315000", "0.00000000000000000012345678901234567",
        )
        val field = one("""{"fields":[{"name":"v","type":"number"}]}""", """{"values":[[${texts.joinToString(" , ")}]]}""").fields.single()
        texts.forEachIndexed { i, text -> assertEquals(text, text.toDouble(), field.numbers[i], 0.0) }
        val random = java.util.Random(1)
        val many = List(5000) { random.nextGaussian() * Math.pow(10.0, random.nextInt(30) - 15.0) }
        assertEquals(many, one("""{"fields":[{"name":"v","type":"number"}]}""", """{"values":[$many]}""").fields.single().values)
    }

    @Test
    fun `keeps good data next to errors`() {
        val answers = parse("""{"results":{"A":{"error":"no","status":400,"frames":[{"schema":{"fields":[]},"data":{"values":[]}}]},"B":{"frames":[]}, "C":{"error":"half","frames":[{"schema":{"fields":[{"name":"x"}]},"data":{"values":[["1"]]}}]}}}""")
        assertEquals("no", answers.byRefId.getValue("A").error)
        assertEquals(400, answers.byRefId.getValue("A").status)
        assertTrue(answers.byRefId.getValue("A").frames.isEmpty())
        assertNull(answers.byRefId.getValue("B").error)
        assertEquals(listOf<Any?>(1.0), answers.byRefId.getValue("C").frames.single().fields.single().values)
        assertEquals("nope", parse("""{"message":"nope"}""").message)
        for (broken in listOf("", "[]", "<html>", """{"results":{"A":""", """{"a":1}x""", """{"results":{"A":{"frames":[{"data":{"values":[[1,}""")) {
            assertThrows(broken, JSONException::class.java) { parse(broken) }
        }
    }

    @Test
    fun `reads frames as people paste them`() {
        val frames = parseFrameList(
            JSONArray(
                """[{"fields":[{"name":"time","values":["2024-01-01T00:00:00Z",5]},{"name":"v","values":["1","x",null]},{"name":"ok","values":["true"]},{"name":"s","type":"string","values":[1,2.5]}]},
                    {"target":"cpu","datapoints":[[1.5,1000],[null,2000]],"tags":{"h":"a"}},
                    {"columns":[{"text":"Time","type":"time"},{"text":"Name"},{"text":"Load","unit":"percent"}],"rows":[[1000,"a",5],[2000,"b",null]],"type":"table"},
                    {"schema":{"fields":[{"name":"x","type":"number"}]}}, {"what":1}, 5]""",
            ),
            "Z",
        )
        assertEquals(4, frames.size)
        assertEquals(listOf(FieldType.TIME, FieldType.NUMBER, FieldType.BOOLEAN, FieldType.STRING), frames[0].fields.map { it.type })
        assertEquals(listOf(1704067200000L, 5L, null), frames[0].fields[0].values)
        assertEquals(listOf(1.0, null, null), frames[0].fields[1].values)
        assertEquals(listOf("1", "2.5", null), frames[0].fields[3].values)
        assertEquals("cpu", frames[1].name)
        assertEquals(listOf(1.5, null), frames[1].fields[1].values)
        assertEquals(mapOf("h" to "a"), frames[1].fields[1].labels)
        assertEquals(listOf(FieldType.TIME, FieldType.STRING, FieldType.NUMBER), frames[2].fields.map { it.type })
        assertEquals("percent", frames[2].fields[2].config.unit)
        assertEquals(0, frames[3].rows)
        assertTrue(frames.all { it.refId == "Z" })
        assertNull(parseFrame(JSONObject()))
        val objects = frameOfObjects(JSONArray("""[{"a":1,"b":"x"},{"a":2},null]"""))
        assertEquals(listOf(1.0, 2.0, null), objects.fields.first { it.name == "a" }.values)
        assertEquals(0, frameOfObjects(JSONArray()).fields.size)
    }

    /** As a network does, but worse. */
    private class Drops(private val bytes: ByteArray, private val most: Int) : InputStream() {
        private var at = 0
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at == bytes.size) return -1
            val count = minOf(most, len, bytes.size - at)
            bytes.copyInto(b, off, at, at + count)
            at += count
            return count
        }
    }

    @Test
    fun `reads an answer that comes in small pieces`() {
        val long = "é\uD83D\uDE00x".repeat(20_000)
        val numbers = List(9000) { it * 1.5 - 1e-9 }
        val json = """ {"results":{"A":{"frames":[{"schema":{"fields":[{"name":"t","type":"string"},{"name":"v","type":"number"}]},""" +
            """"data":{"values":[["$long","a\\b\"c\u00e9\ud83d\ude00\é",null,"","\n"],$numbers]}}]}}} """
        for (size in listOf(1, 3, 7, 16 * 1024 - 1, 1 shl 20)) {
            val (text, value) = parseAnswers(Drops(json.encodeToByteArray(), size)).byRefId.getValue("A").frames.single().fields
            assertEquals("$size", listOf(long, "a\\b\"cé\uD83D\uDE00é", null, "", "\n"), text.values.take(5))
            assertEquals("$size", numbers, value.values)
        }
    }

    /** Never ends by itself. */
    private class Endless(start: String, private val more: String) : InputStream() {
        private var now = start.encodeToByteArray()
        private var at = 0
        var given = 0L
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at == now.size) now = more.encodeToByteArray().also { at = 0 }
            val count = minOf(len, now.size - at)
            now.copyInto(b, off, at, at + count)
            at += count
            given += count
            return count
        }
    }

    @Test
    fun `gives up on more than the phone can hold`() {
        val start = """{"results":{"A":{"frames":[{"schema":{},"data":{"values":[["""
        for (more in listOf("1,".repeat(4000), "\"a\",".repeat(4000), "{\"a\":[1]},".repeat(1000))) {
            val body = Endless(start, more)
            assertThrows(TooMuchDataException::class.java) { parseAnswers(body) }
            assertTrue("read ${body.given}", body.given < Runtime.getRuntime().maxMemory() / 6)
        }
        assertThrows(TooMuchDataException::class.java) { parseAnswers(Endless("{\"", "a".repeat(8000))) }
    }

    @Test
    fun `is quick with a lot of data`() {
        val rows = 100_000
        val body = """{"results":{"A":{"frames":[{"schema":{"fields":[{"name":"t","type":"time"},{"name":"v","type":"number"},{"name":"s","type":"string"}]},"data":{"values":[""" +
            (0 until rows).joinToString(",", "[", "]") { "${1_700_000_000_000 + it}" } + "," + (0 until rows).joinToString(",", "[", "]") { "${it / 7.0}" } + "," +
            (0 until rows).joinToString(",", "[", "]") { "\"host-$it\"" } + "]}}]}}}"
        repeat(3) { parse(body) }
        val took = measureTimeMillis { assertEquals(rows, parse(body).byRefId.getValue("A").frames.single().rows) }
        // Usually below 50 ms. This only finds something that takes many times longer the more there is.
        assertTrue("took $took ms", took < 1_000)
    }
}
