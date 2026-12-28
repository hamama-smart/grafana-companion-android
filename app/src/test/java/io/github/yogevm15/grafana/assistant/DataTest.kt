package io.github.yogevm15.grafana.assistant

import io.github.yogevm15.grafana.assistant.data.*
import io.github.yogevm15.grafana.assistant.engine.*
import io.github.yogevm15.grafana.assistant.ui.chart.nearestIndex
import io.github.yogevm15.grafana.assistant.ui.chart.axisLabels
import io.github.yogevm15.grafana.assistant.ui.chart.fullTime
import io.github.yogevm15.grafana.assistant.ui.chart.timeRange
import io.github.yogevm15.grafana.assistant.ui.chart.timeTicks
import io.github.yogevm15.grafana.assistant.ui.chart.valueAxis
import io.github.yogevm15.grafana.assistant.ui.chart.within
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule as JUnitRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class UnitsTest {
    private fun f(v: Double, unit: String?, decimals: Int? = null) = ValueFormat(unit, decimals).format(v)

    @Test
    fun `formats like Grafana`() {
        assertEquals("62.3 MiB", f(62.3 * 1024 * 1024, "bytes"))
        assertEquals("1.5 GB", f(1.5e9, "decbytes"))
        assertEquals("73.4%", f(73.4, "percent"))
        assertEquals("73.4%", f(0.734, "percentunit"))
        assertEquals("21.5°C", f(21.5, "celsius"))
        assertEquals("250 ms", f(0.25, "s"))
        assertEquals("2 min", f(120.0, "s"))
        assertEquals("1.2 Mil", f(1.2e6, "short"))
        assertEquals("$1,234", f(1234.0, "currencyUSD"))
        assertEquals("-$5", f(-5.0, "currencyUSD"))
        assertEquals("3 widgets", f(3.0, "widgets"))
        assertEquals("0.00123", f(0.00123, null))
        assertEquals("3.14", f(3.14159, null))
        assertEquals("3.1416", f(3.14159, null, 4))
        assertEquals("a number of digits that makes no sense", listOf("3", "0.50000000000000000000"), listOf(f(3.14159, null, -1), f(0.5, null, 100_000)))
        assertEquals("–", f(Double.NaN, "s"))
        assertEquals("0", f(-0.0, null))
    }
}

class TimeTest {
    private val utc = ZoneId.of("UTC")
    private val now = Instant.parse("2026-03-18T13:45:30Z")
    private fun t(text: String, up: Boolean = false, zone: ZoneId = utc) = parseTime(text, now, zone, up)?.let { Instant.ofEpochMilli(it).toString() }

    @Test
    fun `reads Grafana's times`() {
        assertEquals("2026-03-18T13:45:30Z", t("now"))
        assertEquals("2026-03-18T07:45:30Z", t("now-6h"))
        assertEquals("2026-03-17T00:00:00Z", t("now-1d/d"))
        assertEquals("2026-03-17T23:59:59.999Z", t("now-1d/d", up = true))
        assertEquals("2026-03-15T00:00:00Z", t("now/w"))
        assertEquals("2026-03-31T23:59:59.999Z", t("now/fQ", up = true))
        assertEquals("2026-01-01T00:00:00Z", t("now/Q"))
        assertEquals("2026-03-01T10:00:00Z", t("2026-03-01T10:00:00Z"))
        assertEquals("2026-02-28T22:00:00Z", t("2026-03-01", zone = ZoneId.of("Europe/Helsinki")))
        assertEquals("2026-03-17T22:00:00Z", t("now/d", zone = ZoneId.of("Europe/Helsinki")))
        assertEquals("2026-03-18T13:45:30Z", t(now.toEpochMilli().toString()))
        assertNull(t("yesterday"))
        assertNull(t("now-6x"))
    }
}

class ChartTest {
    private val now = Instant.parse("2026-03-18T13:45:30Z")
    private val utc = ZoneId.of("UTC")
    private fun spec(args: String, type: String? = "prometheus") = chartFromArgs(JSONObject(args), { type }, now, utc)

    @Test
    fun `turns arguments into a request`() {
        val s = spec("""{"title":"Memory","datasourceUid":"prom","queries":[{"expr":"up"}],"from":"now-6h","type":"bargauge","unit":"bytes"}""")
        assertEquals(ChartType.of("bargauge"), s.type)
        val r = chartRequest(s)
        val q = r.getJSONArray("queries").getJSONObject(0)
        assertEquals("A", q.getString("refId"))
        assertEquals("prom", q.getJSONObject("datasource").getString("uid"))
        assertTrue(q.getBoolean("range"))
        assertEquals(6 * 3600_000L, r.getString("to").toLong() - r.getString("from").toLong())
        assertTrue(explorePath(1, s).startsWith("/explore?schemaVersion=1&orgId=1&panes=%7B"))
    }

    @Test
    fun `says what is wrong with the arguments`() {
        assertThrows(BadChartException::class.java) { spec("""{"datasourceUid":"x","queries":[{}]}""", type = null) }
        assertThrows(BadChartException::class.java) { spec("""{"datasourceUid":"prom","queries":[]}""") }
        assertThrows(BadChartException::class.java) { spec("""{"datasourceUid":"prom","queries":[{"expr":"up"}],"from":"now","to":"now-1h"}""") }
    }

    @Test
    fun `reads series with labels, gaps and special values`() {
        val data = ChartData(parseFrames(FakeGrafana.TIME_SERIES()))
        assertEquals(listOf("api-1", "api-2", "worker-1"), data.series.map { it.name })
        assertTrue(data.series[1].values.any { it.isNaN() })
        val s = ChartData(parseFrames("""{"results":{"A":{"frames":[{"schema":{"fields":[{"name":"t","type":"time"},{"name":"v","type":"number"}]},
            "data":{"values":[[3,1,2],[30,null,20]],"entities":[null,{"Inf":[1]}]}}]}}}""")).series.single()
        assertEquals(listOf(1L, 2L, 3L), s.times.toList())
        assertEquals(listOf(Double.POSITIVE_INFINITY, 20.0, 30.0), s.values.toList())
        assertEquals("v", s.name)
    }

    @Test
    fun `reads a table in long format as one series per name`() {
        val body = """{"results":{"A":{"frames":[{"schema":{"fields":[{"name":"time","type":"time"},{"name":"metric","type":"string"},{"name":"value","type":"number"}]},
            "data":{"values":[[1,1,2,2],["a","b","a","b"],[1,10,2,20]]}}]}}}"""
        val data = ChartData(parseFrames(body))
        assertEquals(listOf("a", "b"), data.series.map { it.name })
        assertEquals(listOf(10.0, 20.0), data.series[1].values.toList())
        assertEquals(4, data.table!!.rows)
    }

    @Test
    fun `passes on the data source's error`() {
        val e = assertThrows(QueryFailedException::class.java) { parseFrames("""{"results":{"A":{"error":"no such column","status":400}}}""") }
        assertEquals("no such column", e.message)
    }

    @Test
    fun `picks round axis values`() {
        val a = valueAxis(0.0, 97.0, "percent")
        assertEquals(listOf(0.0, 25.0, 50.0, 75.0, 100.0), a.ticks)
        assertEquals(0.0, valueAxis(12.0, 60.0, null).min, 0.0)
        assertTrue(valueAxis(990.0, 1000.0, null).min >= 985)
        assertEquals(0.0, valueAxis(1.2e9, 3.1e9, "bytes").ticks[1] % (512.0 * 1024 * 1024), 1.0)
        val flat = valueAxis(5.0, 5.0, null)
        assertTrue(flat.min < 5 && flat.max > 5)
    }

    @Test
    fun `puts time ticks on round local times`() {
        val zone = ZoneId.of("Asia/Kolkata")
        val from = Instant.parse("2026-03-18T07:10:00Z").toEpochMilli()
        val ticks = timeTicks(from, from + 6 * 3600_000L, 5, zone)
        assertTrue(ticks.size in 2..5)
        ticks.forEach { assertTrue(it.label.endsWith(":00")) }
    }

    @Test
    fun `every time tick has a label of its own`() {
        val from = Instant.parse("2026-03-05T07:10:00Z").toEpochMilli()
        val day = 86400_000L
        for (zone in listOf("UTC", "America/New_York", "Asia/Kolkata", "America/Santiago")) for (days in listOf(0.01, 0.2, 1.0, 1.6, 2.0, 3.0, 5.0, 7.0, 12.0, 30.0, 45.0, 90.0, 200.0, 365.0, 800.0, 4000.0)) for (max in 2..8) {
            val ticks = timeTicks(from, from + (days * day).toLong(), max, ZoneId.of(zone), Locale.US)
            val what = "$days days, at most $max, $zone: ${ticks.map { it.label }}"
            assertTrue(what, ticks.size in 1..max + 1)
            if (max >= 4 && days >= 1) assertTrue(what, ticks.size >= 2)
            // A time of day comes back the next day; what is next to each other always differs.
            assertTrue(what, ticks.zipWithNext().all { (a, b) -> a.label != b.label })
            if (days > 1.5) assertEquals(what, ticks.count { ':' !in it.label }, ticks.map { it.label }.filter { ':' !in it }.toSet().size)
        }
        val year = timeTicks(Instant.parse("2026-02-10T00:00:00Z").toEpochMilli(), Instant.parse("2027-02-10T00:00:00Z").toEpochMilli(), 5, ZoneId.of("UTC"), Locale.US)
        assertEquals(listOf("Apr 2026", "Jul 2026", "Oct 2026", "Jan 2027"), year.map { it.label })
    }

    @Test
    fun `time ticks say the time on the clock when it's put forward or back`() {
        val zone = ZoneId.of("Europe/Berlin")
        val clock = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        fun labels(from: String, to: String, max: Int): List<String> {
            val ticks = timeTicks(Instant.parse(from).toEpochMilli(), Instant.parse(to).toEpochMilli(), max, zone, Locale.US)
            for (tick in ticks) assertEquals(clock.format(Instant.ofEpochMilli(tick.at).atZone(zone)), tick.label)
            return ticks.map { it.label }
        }
        // There was no 02:00 to 02:59 on this day, and twice on the other one.
        assertEquals(listOf("00:00", "01:00", "03:00", "04:00", "05:00"), labels("2026-03-28T23:00:00Z", "2026-03-29T03:00:00Z", 6))
        assertEquals(listOf("01:50", "03:00", "03:10"), labels("2026-03-29T00:45:00Z", "2026-03-29T01:15:00Z", 4))
        assertEquals(listOf("02:10", "02:20", "02:30", "02:40", "02:50"), labels("2026-10-25T01:05:00Z", "2026-10-25T01:55:00Z", 6))
        assertEquals(listOf("01:00", "02:00", "02:00", "03:00"), labels("2026-10-24T23:00:00Z", "2026-10-25T02:00:00Z", 5))
        assertEquals(listOf("00:00", "06:00", "12:00", "18:00"), labels("2026-10-24T22:00:00Z", "2026-10-25T20:00:00Z", 5))
    }

    @Test
    fun `the year is said when it isn't this one`() {
        val utc = ZoneId.of("UTC")
        fun t(s: String) = Instant.parse(s).toEpochMilli()
        assertEquals("3 Mar, 10:00 – 12:00", timeRange(t("2026-03-03T10:00:00Z"), t("2026-03-03T12:00:00Z"), utc, Locale.US, 2026))
        assertEquals("3 Mar 2025, 10:00 – 12:00", timeRange(t("2025-03-03T10:00:00Z"), t("2025-03-03T12:00:00Z"), utc, Locale.US, 2026))
        assertEquals("3 Mar 2025, 10:00 – 3 Mar 2026, 10:00", timeRange(t("2025-03-03T10:00:00Z"), t("2026-03-03T10:00:00Z"), utc, Locale.US, 2026))
        assertEquals("3 Mar 2025, 10:00", fullTime(t("2025-03-03T10:00:00Z"), 86400_000, utc, Locale.US, 2026))
        assertEquals("3 Mar, 10:00", fullTime(t("2026-03-03T10:00:00Z"), 86400_000, utc, Locale.US, 2026))
    }

    @Test
    fun `axis labels tell their values apart`() {
        assertEquals(listOf("99.50%", "99.55%", "99.60%"), axisLabels(listOf(99.5, 99.55, 99.6), "percent", null))
        assertEquals(listOf("1012.0", "1012.5", "1013.0"), axisLabels(listOf(1012.0, 1012.5, 1013.0), null, null))
        assertEquals(listOf("0", "2.5", "5", "7.5"), axisLabels(listOf(0.0, 2.5, 5.0, 7.5), null, null))
        assertEquals(listOf("0 B", "512 MiB", "1 GiB", "1.5 GiB"), axisLabels((0..3).map { it * 512.0 * 1024 * 1024 }, "bytes", null))
        // The user's own choice stands.
        assertEquals(listOf("1%", "1%"), axisLabels(listOf(1.1, 1.2), "percent", 0))
        for (low in listOf(0.0, 3.0, 99.0, 1012.0, 5e6)) for (range in listOf(0.004, 0.3, 2.0, 70.0, 1e4)) for (unit in listOf(null, "percent", "bytes", "s", "short", "currencyUSD")) {
            val labels = axisLabels(valueAxis(low, low + range, unit).ticks, unit, null)
            assertEquals("$low + $range $unit: $labels", labels.size, labels.toSet().size)
        }
    }

    @Test
    fun `keeps to the time range`() {
        val s = Series("a", longArrayOf(1, 2, 3, 4, 5, 6), doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0))
        assertEquals(listOf(3L, 4L), s.within(3, 4).times.toList())
        assertEquals(listOf(2.0, 3.0, 4.0, 5.0), s.within(3, 4, 1).values.toList())
        assertTrue(s === s.within(0, 9))
        assertEquals(0, s.within(7, 9, 1).times.size)
        assertEquals(0, s.within(-3, 0, 1).times.size)
        assertEquals(listOf(10L, 20L), Series("b", longArrayOf(10, 20), doubleArrayOf(1.0, 2.0)).within(12, 15, 1).times.toList())
        assertEquals(0, Series("b", longArrayOf(10, 20), doubleArrayOf(1.0, 2.0)).within(12, 15).times.size)
    }

    @Test
    fun `finds the nearest point`() {
        val t = longArrayOf(10, 20, 40)
        assertEquals(0, nearestIndex(t, 1))
        assertEquals(1, nearestIndex(t, 29))
        assertEquals(2, nearestIndex(t, 31))
        assertEquals(2, nearestIndex(t, 60))
        assertEquals(-1, nearestIndex(t, 99))
    }
}

class ConversationTest {
    @get:JUnitRule
    val tmp = TemporaryFolder()

    private val spec = ChartSpec("C", ChartType.of("pie"), "prom", "prometheus", """[{"expr":"up"}]""", 1, 2, "bytes", 1, true)
    private val exchange = Exchange(
        user = "Question",
        steps = listOf(
            Step.Thinking("hm", 1200), Step.Tool("1", "show_chart", "{}", ToolStatus.Done, "ok", chart = spec, link = StepLink(StepLink.Kind.Dashboard, "D", "/d/x")),
            Step.Text("Answer"),
        ),
        failure = Failure(FailureKind.Provider, "broke"), context = AssistantPageContext("abc", "Server health", "/d/abc?from=now-1h", "2"),
        panelTitle = "Memory", model = "m", usage = Usage(1, 2, 3, 0.5, 4, 5, 6, 7, 8, 9), cutOff = true,
    )
    private val conversation = Conversation(
        "id-1", "Title", 5,
        listOf(ChatMessage.User("Question"), ChatMessage.Assistant("", listOf(ToolCall("1", "show_chart", "{}"))), ChatMessage.Tool("1", "ok"), ChatMessage.Assistant("Answer")),
        listOf(exchange.copy(versions = listOf(Version(exchange, emptyList()), Version(exchange, listOf(ChatMessage.Assistant("Answer")))), version = 1)),
        Compaction("S", 1, 2, 3),
    )

    @Test
    fun `a conversation survives saving`() {
        assertEquals(conversation, conversationFrom(JSONObject(conversation.toJson().toString())))
    }

    @Test
    fun `lists, searches and deletes`() {
        val store = ConversationStore(tmp.newFolder())
        store.save(conversation)
        store.save(conversation.copy(id = "id-2", title = "Later", updatedAt = 9, exchanges = listOf(Exchange("Hi"))))
        store.save(Conversation.new())
        assertEquals(listOf("id-2", "id-1"), store.list().map { it.id })
        assertEquals(listOf("id-1"), store.search("ANSWER").map { it.id })
        assertEquals(listOf("id-2"), store.delete("id-1").map { it.id })
        assertNull(store.load("id-1"))
        assertTrue(store.search("answer").isEmpty())
    }

    @Test
    fun `finds conversations again without its index, and survives broken files`() {
        val dir = tmp.newFolder()
        ConversationStore(dir).save(conversation)
        dir.resolve("index.json").writeText("{broken")
        dir.resolve("c-bad.json").writeText("nope")
        assertEquals(listOf("id-1"), ConversationStore(dir).list().map { it.id })
        assertNull(ConversationStore(dir).load("bad"))
    }

    @Test
    fun `a list that can't be written is made from the files`() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        fun chat(id: String) = Conversation(id, id, 1, exchanges = listOf(Exchange("Hi")))
        store.save(chat("a"))
        // Nothing can be written where a folder with something in it is.
        File(dir, "index.json").delete()
        File(dir, "index.json/x").mkdirs()
        assertEquals(listOf("a"), store.list().map { it.id })
        assertEquals(setOf("a", "b"), store.save(chat("b")).mapTo(HashSet()) { it.id })
        assertEquals(listOf("b"), store.delete("a").map { it.id })
        assertEquals(listOf("b"), store.list().map { it.id })
        assertTrue(dir.list()!!.none { it.endsWith(".tmp") })
    }

    @Test
    fun `an interrupted second answer leaves the first one in reach`() {
        val asked = ChatMessage.User("Why?")
        val first = Version(Exchange("Why?", listOf(Step.Text("Because."))), listOf(asked, ChatMessage.Assistant("Because.")))
        val c = Conversation(
            "x", "Why?", 1, listOf(asked, ChatMessage.Assistant("Half")),
            listOf(Exchange("Why?", listOf(Step.Text("Half")), pending = true, versions = listOf(first), version = 1)),
        )
        val e = conversationFrom(JSONObject(c.toJson().toString()))!!.exchanges.single()
        assertEquals(listOf("Because.", "Half"), e.versions.map { it.exchange.answer })
        assertEquals(1, e.version)
        assertTrue(e.pending)
        assertEquals(c.messages, e.versions[1].messages)
        // A finished one is left alone.
        val done = c.copy(exchanges = listOf(e.copy(pending = false)))
        assertEquals(2, conversationFrom(JSONObject(done.toJson().toString()))!!.exchanges.single().versions.size)
    }

    @Test
    fun `keeps settings and separates users`() {
        val dir = tmp.newFolder()
        ConversationStore(dir).setSetting("mode", "investigation")
        assertEquals("investigation", ConversationStore(dir).settings().getString("mode"))
        val a = ConversationStore.folder(dir, "https://grafana.example.com/", 1, "demo")
        assertTrue(a != ConversationStore.folder(dir, "https://grafana.example.com/", 2, "demo"))
        assertTrue(a != ConversationStore.folder(dir, "https://grafana.example.com/", 1, "other"))
        assertTrue("example" !in a.path.removePrefix(dir.path))
    }

    @Test
    fun `long tool results are saved shorter`() {
        val big = exchange.copy(steps = listOf(Step.Tool("1", "t", "{}", ToolStatus.Done, "x".repeat(20000))))
        assertTrue(conversation.copy(exchanges = listOf(big)).toJson().toString().length < 8000)
    }

    @Test
    fun `makes a title from the first message`() {
        assertEquals("One two", titleFrom(" One\n two "))
        assertEquals(58, titleFrom("a".repeat(100)).length)
    }

    @Test
    fun `an array of queries stays JSON`() = assertEquals("up", JSONArray(spec.queries).getJSONObject(0).getString("expr"))
}

class DeleteTest {
    @get:JUnitRule
    val tmp = TemporaryFolder()

    @Test
    fun `deletes what is kept of every user`() {
        val folders = listOf("a", "b").map { ConversationStore.folder(tmp.root, "https://grafana.example.com/", 1, it) }
        folders.forEach { ConversationStore(it).save(Conversation("1", "Hi", 1, emptyList(), listOf(Exchange("Hi", listOf(Step.Text("Hello")))))) }
        assertTrue(folders.all { it.exists() })
        ConversationStore.deleteAll(tmp.root)
        assertTrue(folders.none { it.exists() })
        assertEquals(emptyList<ConversationSummary>(), ConversationStore(folders[0]).list())
    }
}
