package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.UTC
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.numbers
import io.github.yogevm15.grafana.dashboard.texts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogTest {
    private fun times(vararg at: Long?) = Field("timestamp", FieldType.TIME, at.map { it?.let { NOW + it } })
    private fun labels(vararg json: String?) = Field("labels", FieldType.OTHER, json.map { it?.let(::JSONObject) })
    private fun read(vararg fields: Field, newestFirst: Boolean = true, dedup: String = "none") = readAll(listOf(Frame(fields = fields.toList())), newestFirst, dedup)
    private fun readAll(frames: List<Frame>, newestFirst: Boolean = true, dedup: String = "none") =
        readLogs(processFields(frames, FieldConfigSource(), FieldEnv(false, UTC)), newestFirst, dedup)

    private fun LogList.text() = rows.map { it.message }

    @Test fun readsTheUsualFrames() {
        val loki = read(labels("""{"app":"a","level":"warn"}""", """{"app":"a"}"""), times(0, -5), texts("Line", "one", "two error"), texts("id", "x", "y"))
        assertEquals(listOf("one", "two error"), loki.text())
        assertEquals(listOf(LogLevel.WARNING, LogLevel.ERROR), loki.rows.map { it.level })
        assertEquals(mapOf("app" to "a"), loki.common)
        assertTrue(loki.rows[0].extras.isEmpty())

        val lines = read(times(0), texts("severity", "critical"), texts("id", "z"), texts("body", "x"))
        assertEquals(LogLevel.CRITICAL, lines.rows.single().level)

        // The first text when no column is called anything known.
        val generic = read(times(0), texts("host", "srv"), numbers("bytes", 12))
        assertEquals("srv", generic.rows.single().message)
        assertEquals("12", generic.rows.single().extras["bytes"])
        assertTrue(read(times(0), numbers("x", 1)).rows.isEmpty())
        assertTrue(readAll(emptyList()).rows.isEmpty())
        assertEquals(listOf(""), read(times(null), Field("body", FieldType.STRING, listOf(null))).text())
        assertEquals(listOf("no time"), read(texts("message", "no time")).text())
    }

    @Test fun sorts() {
        val shuffled = arrayOf(times(-5, 0, -9), texts("body", "b", "a", "c"))
        assertEquals(listOf("a", "b", "c"), read(*shuffled).text())
        assertEquals(listOf("c", "b", "a"), read(*shuffled, newestFirst = false).text())
        // Lines of the same moment keep the order the data source gave them.
        val same = arrayOf(times(0, 0, -1), texts("body", "3", "2", "1"))
        assertEquals(listOf("3", "2", "1"), read(*same).text())
        assertEquals(listOf("1", "2", "3"), read(*same, newestFirst = false).text())
        val nanos = arrayOf(times(0, 0), texts("body", "old", "new"), texts("tsNs", "${NOW}000001", "${NOW}000002"))
        assertEquals(listOf("new", "old"), read(*nanos).text())
        val two = listOf(Frame(fields = listOf(times(0, -10), texts("body", "a", "c"))), Frame(fields = listOf(times(-5), texts("body", "b"))))
        assertEquals(listOf("a", "b", "c"), readAll(two).text())
    }

    @Test fun leavesOutRepeats() {
        fun left(strategy: String, vararg lines: String) = read(times(*LongArray(lines.size) { -it.toLong() }.toTypedArray()), texts("body", *lines), dedup = strategy).rows.map { it.message to it.repeats }
        assertEquals(listOf("a" to 1, "b" to 0, "a" to 0), left("exact", "a", "a", "b", "a"))
        assertEquals(listOf("2026-01-01T10:00:00.123Z x" to 1), left("exact", "2026-01-01T10:00:00.123Z x", "2026-01-01T10:00:01.456Z x"))
        assertEquals(listOf("took 12 ms" to 2, "gave up" to 0), left("numbers", "took 12 ms", "took 3 ms", "took 45 ms", "gave up"))
        assertEquals(listOf("a=b, c" to 1), left("signature", "a=b, c", "xy=z, wq"))
        assertEquals(2, left("none", "a", "a").size)
    }

    @Test fun findsTheLevel() {
        assertEquals(LogLevel.ERROR, guessLevel("t=1 level=error msg=\"info about it\""))
        assertEquals(LogLevel.WARNING, guessLevel("""{"msg":"x","severity":"WARN"}"""))
        assertEquals(LogLevel.INFO, guessLevel("[INFO] an error was fixed"))
        assertEquals(LogLevel.UNKNOWN, guessLevel("terrorism, informed, tracer"))
        assertEquals(LogLevel.CRITICAL, levelOf("EMERG"))
        assertEquals(LogLevel.INFO, levelOf("30"))
        assertEquals(LogLevel.UNKNOWN, levelOf("whatever"))
        assertNull(levelOf(""))
        assertNull(levelOf(null))
    }

    @Test fun findsFields() {
        assertEquals(mapOf("t" to "1", "msg" to "a \"b\" c", "empty" to ""), parseFields("t=1 msg=\"a \\\"b\\\" c\" empty="))
        assertEquals(mapOf("a" to "1", "b.c" to "x"), parseFields("""{"a":1,"b":{"c":"x"}}"""))
        assertTrue(parseFields("just a=b here").isEmpty())
        assertTrue(parseFields("{not json}").isEmpty())
        assertTrue(parseFields("").isEmpty())
    }

    @Test fun writesJsonNicely() {
        assertEquals("{\n  \"z\": 1,\n  \"a\": [\n    \"x, {y}\",\n    {}\n  ],\n  \"e\": []\n}", prettyJson("""{"z":1,"a":["x, {y}",{ }],"e":[]}"""))
        assertEquals("[\n  \"a\\\"b\"\n]", prettyJson("""["a\"b"]"""))
        listOf("", "x", "{", "{a:1}", "{\"a\":1} x").forEach { assertNull(it, prettyJson(it)) }
    }

    @Test fun readsTerminalColors() {
        val raw = "\u001B[31mred\u001B[0m plain \u001B[1;38;2;1;2;3mown\u001B[0m \u001B[48;5;196mg\u001B[K"
        assertEquals("red plain own g", stripAnsi(raw))
        val spans = ansiSpans(raw)
        assertEquals(listOf(0 to 3, 10 to 13, 14 to 15), spans.map { it.start to it.end })
        assertEquals(Color(1, 2, 3), spans[1].style.color)
        assertTrue(spans[1].style.bold)
        assertEquals(Color(255, 0, 0), spans[2].style.ground)
        assertTrue(ansiSpans("none").isEmpty())
        listOf("\u001B", "\u001B[", "\u001B[m", "\u001B[38m", "\u001B[38;5m", "\u001B[999;;m", "a\u001B[31m").forEach { ansiSpans(it); stripAnsi(it) }
    }

    @Test fun manyLines() {
        val n = 100_000
        val list = read(Field("ts", FieldType.TIME, List(n) { NOW - it * 10L }), Field("body", FieldType.STRING, List(n) { "line $it" }), newestFirst = false, dedup = "exact")
        assertEquals(n, list.rows.size)
        assertEquals("line 99999", list.rows.first().message)
    }
}
