package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.panels.trace.FlameColors
import io.github.yogevm15.grafana.dashboard.panels.trace.FlameScheme
import io.github.yogevm15.grafana.dashboard.panels.trace.Profile
import io.github.yogevm15.grafana.dashboard.panels.trace.SpanFilter
import io.github.yogevm15.grafana.dashboard.panels.trace.Trace
import io.github.yogevm15.grafana.dashboard.panels.trace.Zoom
import io.github.yogevm15.grafana.dashboard.panels.trace.change
import io.github.yogevm15.grafana.dashboard.panels.trace.changeText
import io.github.yogevm15.grafana.dashboard.panels.trace.criticalPath
import io.github.yogevm15.grafana.dashboard.panels.trace.flameAround
import io.github.yogevm15.grafana.dashboard.panels.trace.flameOf
import io.github.yogevm15.grafana.dashboard.panels.trace.lengthText
import io.github.yogevm15.grafana.dashboard.panels.trace.packageOf
import io.github.yogevm15.grafana.dashboard.panels.trace.percentText
import io.github.yogevm15.grafana.dashboard.panels.trace.search
import io.github.yogevm15.grafana.dashboard.panels.trace.shortName
import io.github.yogevm15.grafana.dashboard.panels.trace.valueOf
import io.github.yogevm15.grafana.dashboard.panels.trace.visibleSpans
import io.github.yogevm15.grafana.dashboard.query.jaegerTrace
import io.github.yogevm15.grafana.dashboard.query.madeUpProfile
import io.github.yogevm15.grafana.dashboard.query.madeUpTrace
import io.github.yogevm15.grafana.dashboard.query.traceFrame
import io.github.yogevm15.grafana.dashboard.query.zipkinTrace
import java.util.Random
import kotlin.system.measureTimeMillis
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How profiles and traces are read and put in order. */
class TraceTest {
    private fun shown(frame: Frame): DisplayFrame = processFields(listOf(frame), FieldConfigSource(), FieldEnv(true, UTC)).single()

    // Profiles

    /** Each line: level, total, self, name. */
    private fun profile(vararg lines: String, right: List<Double>? = null): Profile {
        val parts = lines.map { it.split(' ', limit = 4) }
        fun numbers(name: String, at: Int) = Field(name, FieldType.NUMBER, parts.map { it[at].toDouble() })
        val more = right?.let { listOf(Field("valueRight", FieldType.NUMBER, it), Field("selfRight", FieldType.NUMBER, it.map { 0.0 })) }.orEmpty()
        return Profile.of(shown(Frame(fields = listOf(numbers("level", 0), numbers("value", 1), numbers("self", 2), Field("label", FieldType.STRING, parts.map { it[3] })) + more)))!!
    }

    private val simple = profile("0 100 0 all", "1 60 10 a", "2 50 50 b", "1 30 30 b", "1 10 4 a", "2 6 1 b", "3 5 5 a")

    @Test fun `calls become rows, and the same call from the same place is one block`() {
        val flame = flameOf(simple, hidesChains = false)
        fun row(r: Int) = (flame.rows[r] until flame.rows[r + 1]).map { "${simple.names[flame.label[it]]} ${flame.start[it].toInt()} ${flame.total[it].toInt()} ${flame.self[it].toInt()}" }
        assertEquals(listOf("all 0 100 0"), row(0))
        assertEquals(listOf("a 0 70 14", "b 70 30 30"), row(1))
        assertEquals(listOf("b 0 56 51"), row(2))
        assertEquals(listOf("a 0 5 5"), row(3))
        assertEquals(4, flame.height)
        assertEquals(1, flame.parent[3])
        assertEquals(listOf(0, 1, 1, 2, 3), (0 until flame.size).map(flame::rowOf))
        assertEquals(1, flame.blockAt(1, 69.9))
        assertEquals(2, flame.blockAt(1, 70.0))
        assertNull(flame.blockAt(2, 60.0))
        assertNull(flame.blockAt(9, 0.0))
        val path = flame.pathOf(4, simple.names)
        assertEquals(4, path.size)
        assertEquals(4, flame.find(path, simple.names))
        assertNull(flame.find(listOf(1, 2), simple.names))
    }

    @Test fun `a chain of calls that only pass on is one block`() {
        val chain = profile("0 1000 0 main", "1 1000 1 run", "2 999 0 loop", "3 500 500 work", "3 499 499 wait")
        val flame = flameOf(chain, hidesChains = true)
        assertEquals(2, flame.height)
        assertEquals(listOf("run", "loop"), flame.hidden[0]!!.map { chain.names[it] })
        assertEquals(1.0, flame.self[0], 0.0)
        assertEquals(4, flameOf(chain, hidesChains = false).height)
    }

    @Test fun `callers and callees of a function`() {
        val flame = flameAround(simple, simple.names.indexOf("b"))
        fun row(r: Int) = (flame.rows[r] until flame.rows[r + 1]).map { "${simple.names[flame.label[it]]} ${flame.start[it].toInt()} ${flame.total[it].toInt()}" }
        // b takes 50 + 6 when a calls it, and 30 when it's called from the top.
        assertEquals(listOf("all 0 56"), row(0))
        assertEquals(listOf("a 0 56", "all 56 30"), row(1))
        assertEquals(listOf("b 0 86"), row(2))
        assertEquals(listOf("a 0 5"), row(3))
        assertEquals(2, flame.middle)
        assertEquals(86.0, flame.sum, 0.0)
        assertEquals(-1, flame.parent[flame.rows[2]])
        assertEquals(flame.rows[2], flame.parent[flame.rows[1]])
        assertEquals(1, flameAround(simple, simple.names.indexOf("all")).middle + flameAround(simple, simple.names.indexOf("all")).rows[1])
    }

    @Test fun `functions that call themselves count once`() {
        val a = simple.functions.first { simple.names[it.label] == "a" }
        assertEquals(70.0, a.total, 0.0)
        assertEquals(19.0, a.self, 0.0)
    }

    @Test fun `search and its share`() {
        val names = listOf("net/http.Serve", "runtime.gc", "net/http.Read")
        assertEquals(listOf(true, false, true), search(names, "HTTP")!!.toList())
        assertEquals(listOf(true, true, false), search(names, "http serve, gc")!!.toList())
        assertNull(search(names, " , "))
        assertEquals(86.0 + 4 + 10, valueOf(simple, BooleanArray(3) { simple.names[it] != "all" }), 0.0)
        assertEquals(86.0, valueOf(simple, BooleanArray(3) { simple.names[it] == "b" }), 0.0)
    }

    @Test fun `two runs`() {
        val both = profile("0 100 0 all", "1 50 50 a", "1 50 50 b", right = listOf(200.0, 150.0, 50.0))
        assertTrue(both.isDiff)
        assertEquals(300.0, both.sum, 0.0)
        assertEquals(50.0 to 75.0, both.share(200.0, 150.0))
        assertEquals(50.0, change(both, 200.0, 150.0), 1e-9)
        assertEquals("+50%", changeText(50.0))
        assertEquals("−12%", changeText(-12.0))
        assertEquals("+∞", changeText(Double.POSITIVE_INFINITY))
        val colors = FlameColors(both, FlameScheme.DIFF, true)
        val more = colors.ofChange(80.0)
        val less = colors.ofChange(-80.0)
        assertTrue(more.red > more.green && less.green > less.red)
        assertTrue(change(simple, 1.0, 0.0).isNaN())
    }

    @Test fun `names and packages`() {
        assertEquals("net/http", packageOf("net/http.(*conn).serve"))
        assertEquals("github.com/a/b", packageOf("github.com/a/b.(*T).Do"))
        assertEquals("app/models", packageOf("app/models/user.rb:12 find"))
        assertEquals("tokio", packageOf("tokio::runtime::park"))
        assertEquals("frontend", packageOf("frontend:GET /"))
        assertEquals("main", packageOf("main"))
        assertEquals("", packageOf(""))
        assertEquals("http.(*conn).serve", shortName("net/http.(*conn).serve"))
        assertEquals("0%", percentText(0.0))
        assertEquals("<0.1%", percentText(0.01))
        assertEquals("3.4%", percentText(3.42))
        assertEquals("3%", percentText(3.01))
        assertEquals("57%", percentText(56.7))
    }

    @Test fun `odd and big profiles`() {
        assertNull(Profile.of(shown(Frame(fields = listOf(numbers("level", 0))))))
        assertEquals(0, flameOf(profile(), true).size)
        // Several at the top, levels left out, no value at all.
        val odd = profile("0 1 1 a", "0 2 2 b", "3 1 1 c", "1 NaN 0 d")
        assertEquals(3.0, odd.sum, 0.0)
        assertEquals(2, flameOf(odd, false).height)
        val random = Random(1)
        val levels = IntArray(200_000)
        for (i in 1 until levels.size) levels[i] = random.nextInt(minOf(levels[i - 1] + 1, 60)) + 1
        val totals = DoubleArray(levels.size) { 1.0 }
        val big = Profile(List(500) { "f$it" }, IntArray(levels.size) { random.nextInt(500) }, levels, totals, totals, null, null, null) { error("") }
        val time = measureTimeMillis {
            flameOf(big, true)
            flameAround(big, 3)
            big.functions
        }
        assertTrue("$time ms", time < 5000)
    }

    @Test fun zoom() {
        val zoom = Zoom(100.0)
        assertFalse(zoom.isZoomed)
        zoom.zoom(x = 50f, pan = 0f, zoom = 2f, width = 100f)
        assertEquals(25.0, zoom.from, 1e-9)
        assertEquals(75.0, zoom.to, 1e-9)
        zoom.panBy(1f)
        assertEquals(100.0, zoom.to, 1e-9)
        zoom.zoom(0f, 0f, 0.2f, 100f)
        assertFalse(zoom.isZoomed)
        zoom.zoom(0f, 0f, 2f, 0f)
        assertFalse(zoom.isZoomed)
    }

    // Traces

    private class Row(val id: String, val parent: String?, val start: Double, val length: Double, val service: String = "s", val tags: JSONArray? = null)

    private fun trace(vararg rows: Row): Trace? = Trace.of(shown(traceFrame(rows.toList(), "A") { r ->
        listOf("t1", r.id, r.parent, "op ${r.id}", r.service, null, r.start, r.length, null, null, r.tags, null)
    }))

    private fun Trace.outline() = spans.map { "${it.depth}${it.id}" }

    @Test fun `spans are a tree in the order of time`() {
        val trace = trace(Row("c", "a", 160.0, 20.0), Row("b", "a", 110.0, 30.0), Row("a", null, 100.0, 100.0), Row("d", "b", 120.0, 5.0))!!
        assertEquals(listOf("0a", "1b", "2d", "1c"), trace.outline())
        assertEquals(listOf(4, 3, 3, 4), trace.spans.map { it.behind })
        assertEquals(100.0, trace.duration, 0.0)
        assertEquals("a", trace.root.id)
        assertEquals(listOf(0, 1, 3), visibleSpans(trace, setOf(1), null, false).toList())
        val matches = BooleanArray(4) { it == 2 }
        assertEquals(listOf(0, 1, 2), visibleSpans(trace, setOf(1), matches, false).toList())
        assertEquals(listOf(2), visibleSpans(trace, setOf(1), matches, true).toList())
        // From the end back: a waits for c, before that for b, and within b for d.
        assertEquals(
            mapOf(0 to listOf(180.0, 200.0, 140.0, 160.0, 100.0, 110.0), 3 to listOf(160.0, 180.0), 1 to listOf(125.0, 140.0, 110.0, 120.0), 2 to listOf(120.0, 125.0)),
            criticalPath(trace),
        )
    }

    @Test fun `parents that are missing, circles, shared spans and nothing at all`() {
        val lost = trace(Row("b", "x", 10.0, 5.0), Row("a", null, 20.0, 5.0), Row("c", "x", 12.0, 0.0))!!
        assertEquals(listOf("0b", "0c", "0a"), lost.outline())
        assertEquals("a", lost.root.id)
        assertTrue(lost.isLost(lost.spans[0]))
        assertEquals(listOf("0a", "1b"), trace(Row("a", "b", 1.0, 1.0), Row("b", "a", 2.0, 1.0))!!.outline())
        assertEquals(listOf("0a"), trace(Row("a", "a", 1.0, 1.0))!!.outline())
        val shared = trace(Row("a", null, 1.0, 9.0, "web"), Row("b", "a", 2.0, 7.0, "web"), Row("b", "a", 3.0, 5.0, "api"), Row("c", "b", 4.0, 1.0, "api"))!!
        assertEquals(listOf("0a", "1b", "2b", "3c"), shared.outline())
        assertNull(trace())
        val odd = trace(Row("a", "", Double.NaN, Double.NaN), Row("b", "0000", 0.0, -5.0))!!
        assertEquals(0.0, odd.duration, 0.0)
        assertTrue(criticalPath(odd).isEmpty())
        // Its clock is behind that of its caller, and it ends later.
        val skewed = trace(Row("a", null, 100.0, 10.0), Row("b", "a", 90.0, 30.0))!!
        assertEquals(30.0, skewed.duration, 0.0)
        assertEquals(mapOf(1 to listOf(100.0, 110.0)), criticalPath(skewed))
    }

    @Test fun `deep and big traces`() {
        val deep = trace(*Array(10_000) { Row("n$it", if (it == 0) null else "n${it - 1}", it.toDouble(), 20_000.0 - 2 * it) })!!
        assertEquals(9_999, deep.depth)
        assertEquals(10_000, criticalPath(deep).size)
        assertEquals(10_000, Trace.of(shown(madeUpTrace("A", 20_000, NOW)))!!.spans.size)
    }

    @Test fun filters() {
        val trace = Trace.of(shown(madeUpTrace("A", 60, NOW)))!!
        fun count(filter: SpanFilter) = trace.spans.indices.count { filter.matches(trace, it, criticalPath(trace)) }
        assertEquals(60, count(SpanFilter()))
        assertEquals(trace.errors.size, count(SpanFilter(onlyErrors = true)))
        assertEquals(trace.services[0].spans, count(SpanFilter(service = trace.services[0].name)))
        assertEquals(trace.errors.size, count(SpanFilter(words = listOf("REFUSED"))))
        fun preset(json: String) = SpanFilter(conditions = SpanFilter.conditions(JSONObject(json)) { it.replace("\$code", "500") })
        assertEquals(trace.errors.size, count(preset("""{"adhocFilters":[{"key":"http.status_code","operator":"=","value":"${'$'}code"}]}""")))
        assertEquals(60 - trace.errors.size, count(preset("""{"tags":[{"key":"http.status_code","operator":"!=","value":"500"}]}""")))
        assertEquals(trace.services[0].spans, count(preset("""{"serviceName":"${trace.services[0].name}"}""")))
        assertEquals(1, count(preset("""{"adhocFilters":[{"key":"duration","operator":">","value":"0.4s"}]}""")))
        assertTrue(preset("""{"spanName":""}""").isEmpty)
        assertEquals("500", trace.tags(trace.spans[trace.errors[0]]).first { it.first == "http.status_code" }.second)
        assertTrue(trace.events(trace.spans[trace.errors[0]]).single().fields.contains("event" to "exception"))
    }

    @Test fun lengths() {
        assertEquals("0 ms", lengthText(0.0))
        assertEquals("12.3 µs", lengthText(0.0123))
        assertEquals("735 ms", lengthText(735.0))
        assertEquals("1.23 s", lengthText(1230.0))
        assertEquals("250 ns", lengthText(0.00025))
    }

    @Test fun `traces of data sources that the page used to ask itself`() {
        val jaeger = jaegerTrace(
            JSONObject(
                """{"data":[{"traceID":"t","spans":[{"traceID":"t","spanID":"1","operationName":"GET","references":[],"startTime":1000000,"duration":5000,"tags":[],"logs":[],"processID":"p1"},
                {"traceID":"t","spanID":"2","operationName":"SELECT","references":[{"refType":"CHILD_OF","traceID":"t","spanID":"1"},{"refType":"FOLLOWS_FROM","traceID":"u","spanID":"9"}],
                "startTime":1001000,"duration":2000,"tags":[{"key":"error","type":"bool","value":true}],"logs":[{"timestamp":1002000,"fields":[{"key":"event","value":"oops"}]}],"processID":"p2"}],
                "processes":{"p1":{"serviceName":"web","tags":[{"key":"ip","value":"10.0.0.1"}]},"p2":{"serviceName":"db"}}}]}""",
            ),
            "A",
        )
        val trace = Trace.of(shown(jaeger))!!
        assertEquals(listOf("01", "12"), trace.outline())
        assertEquals(5.0, trace.duration, 0.0)
        assertEquals(listOf(1), trace.errors)
        assertEquals(listOf("ip" to "10.0.0.1"), trace.process(trace.spans[0]))
        assertEquals(1002.0, trace.events(trace.spans[1]).single().time, 0.0)
        assertEquals("9", trace.references(trace.spans[1]).single().spanId)
        val zipkin = zipkinTrace(
            JSONArray(
                """[{"traceId":"t","id":"1","name":"get","timestamp":1000000,"duration":5000,"kind":"SERVER","localEndpoint":{"serviceName":"web","port":80},"tags":{"path":"/"}},
                {"traceId":"t","id":"2","parentId":"1","name":"query","timestamp":1001000,"duration":100,"remoteEndpoint":{"serviceName":"db"},"annotations":[{"timestamp":1001050,"value":"sent"}],"tags":{"error":"no"}}]""",
            ),
            "A",
        )
        val other = Trace.of(shown(zipkin))!!
        assertEquals(listOf("web", "db"), other.services.map { it.name })
        assertEquals(listOf("kind" to "SERVER", "path" to "/"), other.tags(other.spans[0]))
        assertEquals("sent", other.events(other.spans[1]).single().fields.single().second)
        assertEquals(listOf(1), other.errors)
        assertNull(Trace.of(shown(jaegerTrace(JSONObject(), "A"))))
    }

    @Test fun `made-up profile adds up`() {
        val profile = Profile.of(shown(madeUpProfile("A", isDiff = true)))!!
        assertEquals(profile.sum, profile.self.sum(), 1.0)
        assertNotNull(profile.totalRight)
        assertEquals("total", profile.names[profile.label[0]])
    }
}
