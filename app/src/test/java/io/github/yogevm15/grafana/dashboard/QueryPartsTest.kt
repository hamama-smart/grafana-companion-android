package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.load.weekStart
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.LokiDialect
import io.github.yogevm15.grafana.dashboard.query.PrometheusDialect
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.query.calculateInterval
import io.github.yogevm15.grafana.dashboard.query.panelWindow
import io.github.yogevm15.grafana.dashboard.query.timeRegions
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.util.TimeRange
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The parts of running queries that need no server. */
class QueryPartsTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2024-05-15T10:20:30Z") // a Wednesday, 12:20:30 in Berlin

    @Test
    fun `a panel can have its own time`() {
        fun window(from: String?, shift: String?, range: TimeRange = TimeRange("now-6h", "now")) =
            panelWindow(QueryOptions(timeFrom = from, timeShift = shift), range, now, zone, Interpolator.None).let { "${Instant.ofEpochMilli(it.from)} ${Instant.ofEpochMilli(it.to)}" }
        val plain = "2024-05-15T04:20:30Z 2024-05-15T10:20:30Z"
        assertEquals(plain, window(null, null))
        assertEquals("2024-05-15T09:20:30Z 2024-05-15T10:20:30Z", window("1h", null))
        assertEquals("2024-05-14T22:00:00Z 2024-05-15T10:20:30Z", window("now/d", null))
        assertEquals("2024-03-31T22:00:00Z 2024-05-15T10:20:30Z", window("now/fQ", null))
        assertEquals("2024-05-15T10:20:30Z 2024-05-15T11:20:30Z", window("+1h", null))
        assertEquals("2024-05-14T04:20:30Z 2024-05-14T10:20:30Z", window(null, "1d"))
        assertEquals("2024-05-13T22:00:00Z 2024-05-14T21:59:59.999Z", window("1h", "1d/d"))
        for (bad in listOf("nonsense", "\$var", "-")) assertEquals(plain, window(bad, bad))
        assertEquals("2023-11-14T22:13:20Z 2023-11-14T22:13:21Z", window("1h", null, TimeRange("1700000000000", "1700000001000")))
    }

    @Test
    fun `weeks start on Sunday, unless the dashboard says so`() {
        fun start(from: String, first: String? = null, own: String? = null) =
            Instant.ofEpochMilli(panelWindow(QueryOptions(timeFrom = own), TimeRange(from, "now"), now, zone, Interpolator.None, weekStart(first) ?: DayOfWeek.SUNDAY).from).toString()
        assertEquals("2024-05-11T22:00:00Z", start("now/w"))
        assertEquals("2024-05-04T22:00:00Z", start("now-1w/w"))
        assertEquals("2024-05-12T22:00:00Z", start("now/w", "monday"))
        assertEquals("2024-05-10T22:00:00Z", start("now/w", "saturday"))
        assertEquals("2024-05-12T22:00:00Z", start("now-1h", "monday", own = "now/w"))
        assertEquals("2024-03-31T22:00:00Z", start("now/fQ"))
    }

    @Test
    fun `asks for as many points as there's room for`() {
        val hour = TimeWindow(0, 3_600_000)
        assertEquals(5_000, calculateInterval(hour, 800, null))
        assertEquals(15_000, calculateInterval(hour, 800, "15s"))
        assertEquals(60_000, calculateInterval(hour, 800, ">1m"))
        assertEquals(30_000, calculateInterval(hour, 800, "30"))
        assertEquals(3_600_000, calculateInterval(hour, 1, "?"))
        assertEquals(1, calculateInterval(TimeWindow(5, 5), 0, null))
        assertEquals(31_536_000_000, calculateInterval(TimeWindow(0, 400 * 86_400_000L), 1, null))
    }

    @Test
    fun `adds filters to PromQL`() {
        fun filtered(expr: String, vararg filters: AdHocFilter = arrayOf(AdHocFilter("a", "=", "b"))) = PrometheusDialect.withFilters(expr, filters.toList())
        assertEquals("""up{a="b"}""", filtered("up"))
        assertEquals("""up{job="x", a="b"}""", filtered("""up{job="x"}"""))
        assertEquals("""up{a="b"}""", filtered("up{}"))
        assertEquals("""{__name__="up", a="b"}""", filtered("""{__name__="up",}"""))
        assertEquals("""sum by (job) (rate(http_total{code=~"}5.."}[5m]))""".replace("""5.."}""", """5..", a="b"}"""), filtered("""sum by (job) (rate(http_total{code=~"}5.."}[5m]))"""))
        assertEquals("""sum(x{a="b"}) by (job, up) / on (job) group_left count without(z) (y{a="b"} offset 5m) > bool 1e3""", filtered("sum(x) by (job, up) / on (job) group_left count without(z) (y offset 5m) > bool 1e3"))
        assertEquals("""a:b:c{a="b"} and d{a="b"} or vector(1) # up""", filtered("a:b:c and d or vector(1) # up"))
        assertEquals("""max_over_time(x{a="b"}[${'$'}__range:${'$'}__interval]) * ${'$'}__interval_ms + ${'$'}{n} @ start()""", filtered("max_over_time(x[\$__range:\$__interval]) * \$__interval_ms + \${n} @ start()"))
        assertEquals("""label_replace(up{a="b"}, "x", "${'$'}1", 'job', "(.*)")""", filtered("""label_replace(up, "x", "${'$'}1", 'job', "(.*)")"""))
        assertEquals(
            """up{b!~"c\\d\"", "d.e"=~"1\\.5|x"}""",
            filtered("up", AdHocFilter("b", "!~", """c\d""""), AdHocFilter("d.e", "=|", "1.5", listOf("1.5", "x")), AdHocFilter("n", ">", "5")),
        )
        assertEquals("up", filtered("up", *emptyArray()))
        for (odd in listOf("up{", "sum(", "\"", "up[", "\${", "by (", "")) filtered(odd)
    }

    @Test
    fun `adds filters to LogQL`() {
        fun filtered(expr: String) = LokiDialect.withFilters(expr, listOf(AdHocFilter("a", "=", "b")))
        assertEquals("""{job="{x}", a="b"} |= "{" """, filtered("""{job="{x}"} |= "{" """))
        assertEquals("""{j="x"} |= `err` | json | a="b" | level="x"""", filtered("""{j="x"} |= `err` | json | level="x""""))
        assertEquals("""sum(rate({j="x"} | logfmt | a="b" [5m])) / count_over_time({k="y", a="b"}[1m])""", filtered("""sum(rate({j="x"} | logfmt [5m])) / count_over_time({k="y"}[1m])"""))
        assertEquals("""{j="x"} | pattern `<_> <x>` | a="b"""", filtered("""{j="x"} | pattern `<_> <x>`"""))
        for (odd in listOf("{", "", "| json", "{a=\"")) filtered(odd)
    }

    @Test
    fun `finds data sources`() {
        val sources = DataSources.parse(
            JSONObject(
                """{"defaultDatasource":"Prom","datasources":{
                "-- Dashboard --":{"type":"datasource","name":"-- Dashboard --","meta":{"id":"dashboard"}},
                "-- Grafana --":{"id":-1,"uid":"grafana","type":"datasource","name":"-- Grafana --","meta":{"backend":true}},
                "Loki":{"uid":"l","type":"loki","name":"Loki","meta":{"backend":true}},
                "Prom":{"uid":"p","type":"prometheus","name":"Prom","isDefault":true,"meta":{"backend":true},"jsonData":{"timeInterval":"5s"}},
                "Old":{"uid":"o","type":"old","name":"Old","meta":{}}}}""",
            ),
        )
        fun find(type: String?, uid: String?) = sources.resolve(DataSourceRef(type, uid))?.name
        assertEquals("Prom", sources.resolve(null)?.name)
        assertEquals("Prom", find(null, "default"))
        assertEquals("Loki", find("loki", null))
        assertEquals("Loki", find("prometheus", "l"))
        assertEquals("Prom", find(null, "Prom"))
        assertEquals("-- Dashboard --", find("datasource", "-- Dashboard --"))
        assertEquals("-- Grafana --", find("grafana", null))
        assertEquals("-- Grafana --", find("datasource", "-- Grafana --"))
        assertNull(find("mysql", null))
        assertNull(find("prometheus", "gone"))
        assertEquals(listOf(false, true, true, true, false), listOf("-- Dashboard --", "-- Grafana --", "Loki", "Prom", "Old").map { find(null, it); sources.resolve(DataSourceRef(null, it))!!.hasBackend })
    }

    @Test
    fun `finds times that come back`() {
        val utc = ZoneId.of("UTC")
        val week = TimeWindow(Instant.parse("2024-05-13T00:00:00Z").toEpochMilli(), Instant.parse("2024-05-20T00:00:00Z").toEpochMilli() - 1)
        fun regions(json: String) = timeRegions(JSONObject(json), week, utc).map { "${Instant.ofEpochMilli(it.from)}/${Instant.ofEpochMilli(it.to)}" }
        assertEquals(5, regions("""{"mode":"cron","cronExpr":"0 9 * * 1-5","duration":"8h"}""").size)
        assertEquals("2024-05-13T09:00:00Z/2024-05-13T17:30:00Z", regions("""{"mode":"cron","cronExpr":"0 9 * * MON-FRI","duration":"8h30m"}""").first())
        assertEquals(listOf("2024-05-15T00:00:00Z/2024-05-18T00:00:00Z"), regions("""{"fromDayOfWeek":3,"toDayOfWeek":5}"""))
        assertEquals("2024-05-12T22:00:00Z/2024-05-13T02:00:00Z", regions("""{"from":"22:00","to":"02:00"}""").first())
        assertEquals(listOf("2024-05-19T10:00:00Z/2024-05-20T12:00:00Z"), regions("""{"fromDayOfWeek":7,"from":"10:00","toDayOfWeek":1,"to":"12:00"}""").filter { "05-19T10" in it })
        for (bad in listOf("{}", """{"mode":"cron"}""", """{"mode":"cron","cronExpr":"x y","duration":"1h"}""", """{"mode":"cron","cronExpr":"99 * * * *","duration":"1h"}""", """{"from":"noon"}""")) {
            assertEquals(bad, emptyList<String>(), regions(bad))
        }
    }
}
