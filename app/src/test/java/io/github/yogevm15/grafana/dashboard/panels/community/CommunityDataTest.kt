package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.UTC
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.numbers
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.panels.content.Element
import io.github.yogevm15.grafana.dashboard.panels.content.TextNode
import io.github.yogevm15.grafana.dashboard.panels.content.parseHtml
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.texts
import io.github.yogevm15.grafana.dashboard.times
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.time.Instant
import java.time.ZoneId
import kotlin.math.hypot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityDataTest {
    private fun series(vararg lines: Pair<String, List<Double?>>) = lines.map { (name, values) -> Frame(name, "A", listOf(times(values.size), Field("Value", FieldType.NUMBER, values))) }
    private fun shown(frames: List<Frame>, type: String = "x", options: String = "{}", fields: String = "{}"): List<DisplayFrame> = props(panel(type, options, fields), frames).frames

    // Polystat

    private val env = PolyEnv(Interpolator.None, UTC, isDark = false, now = NOW)
    private fun polys(options: String, vararg lines: Pair<String, List<Double?>>) = polystats(shown(series(*lines)), JSONObject(options), FieldConfig(), env)
    private val steps = """"globalThresholdsConfig":[{"value":0,"state":0,"color":"green"},{"value":50,"state":1,"color":"orange"},{"value":80,"state":2,"color":"red"}]"""

    @Test fun polystatsHaveLevelsAndUnits() {
        val all = polys("{$steps,\"globalOperator\":\"max\",\"globalUnitFormat\":\"percent\",\"globalDecimals\":1}", "b" to listOf(10.0, 60.0), "a" to listOf(90.0, 1.0), "c" to listOf(null))
        assertEquals(listOf("a", "b", "c"), all.map { it.name })
        assertEquals(listOf(2, 1, 3), all.map { it.level })
        assertEquals(listOf("90.0%", "60.0%", "–"), all.map { it.text })
        assertEquals(listOf("b"), polys("{$steps,\"globalDisplayMode\":\"triggered\"}", "a" to listOf(1.0), "b" to listOf(60.0)).map { it.name })
        assertEquals(listOf("b", "a"), polys("""{"sortByField":"value","sortByDirection":4}""", "a" to listOf(1.0), "b" to listOf(60.0)).map { it.name })
        assertEquals(listOf("n2", "n10"), polys("""{"sortByDirection":7}""", "n10" to listOf(1.0), "n2" to listOf(6.0)).map { it.name })
        assertEquals(1, polys("""{"layoutDisplayLimit":1}""", "a" to listOf(1.0), "b" to listOf(6.0)).size)
        assertEquals("web 1", polys("""{"globalRegexPattern":"/(\\w+)-(\\d)/"}""", "x-web-1" to listOf(1.0)).single().label)
    }

    @Test fun overridesHaveSettingsOfTheirOwn() {
        val all = polys(
            """{$steps,"globalUnitFormat":"short","globalClickthrough":"/d/all?n=${"\${__cell_name}"}","overrideConfig":{"overrides":[{"metricName":"/^cpu (.*)/","alias":"CPU","unitFormat":"percent","decimals":"0","operatorName":"max","prefix":"~",
            "clickThrough":"/d/x?host=$1&v=${"\${__cell}"}","thresholds":[{"value":0,"state":2,"color":"red"},{"value":95,"state":0,"color":"green"}]}]}}""",
            "cpu web" to listOf(70.0, 10.0), "disk" to listOf(3.0),
        )
        val (cpu, disk) = all
        assertEquals(listOf("CPU", "~ 70%", 2), listOf(cpu.label, cpu.text, cpu.level))
        assertEquals("/d/x?host=web&v=~%2070%25", cpu.link)
        assertEquals("/d/all?n=disk", disk.link)
    }

    @Test fun compositesLookLikeTheirWorstMember() {
        val all = polys(
            """{$steps,"compositeConfig":{"enabled":true,"composites":[{"name":"Shop","showComposite":true,"displayMode":"triggered","metrics":[{"seriesMatch":"/^web-(\\d)/","alias":"Web $1"}]},
            {"name":"Off","showComposite":false,"metrics":[{"seriesMatch":"/db/"}]}]}}""",
            "web-1" to listOf(10.0), "web-2" to listOf(85.0), "db" to listOf(55.0),
        )
        assertEquals(listOf("Shop", "db"), all.map { it.name })
        val shop = all[0]
        assertEquals(2, shop.level)
        assertEquals(2, shop.members.size)
        assertEquals(listOf("web-2"), shop.turns.map { it.name })
    }

    @Test fun tablesGiveAShapeForEachRow() {
        val table = Frame(fields = listOf(texts("host", "a", "b"), numbers("load", 1, 2)))
        assertEquals(listOf("a" to 1.0, "b" to 2.0), polystats(shown(listOf(table)), JSONObject(), FieldConfig(), env).map { it.name to it.value })
    }

    @Test fun shapesStayInsideAndAreFound() {
        for (shape in PolyShape.entries) for (count in listOf(1, 2, 7, 40, 100)) {
            val grid = polyGrid(count, shape, 380f, 220f, null, null, null, 20f)
            for (i in 0 until count) {
                val c = grid.center(i)
                assertTrue("$shape $count $i", c.x - grid.cell.width / 2 >= -0.5f && c.x + grid.cell.width / 2 <= 380.5f && c.y - grid.cell.height / 2 >= -0.5f && c.y + grid.cell.height / 2 <= 220.5f)
                assertEquals(i, grid.at(c))
            }
        }
        assertEquals(3, polyGrid(9, PolyShape.SQUARE, 300f, 300f, 3, null, null, 20f).columns)
        assertNull(polyGrid(1, PolyShape.SQUARE, 300f, 100f, null, null, null, 20f).at(Offset(5f, 50f)))
    }

    // Clock

    private val day = 24 * HOUR

    @Test fun durationsAreDividedAsInMoment() {
        val parts = partsOf(400 * day + 3 * HOUR + 65_000)
        assertEquals(listOf(1L, 1L, 4L, 3L, 1L, 5L), parts.shown.map { it.second })
        assertEquals(listOf(TimeUnit.SECONDS to 0L), partsOf(0).shown)
    }

    @Test fun durationsHavePatterns() {
        assertEquals("2 days 03:04:05", formatDuration(2 * day + 3 * HOUR + 245_000, "d [days] hh:mm:ss"))
        assertEquals("3:04:05", formatDuration(3 * HOUR + 245_000, "d[d] h:mm:ss"))
        assertEquals("51:04", formatDuration(2 * day + 3 * HOUR + 245_000, "h:mm"))
        assertEquals("00:07", formatDuration(7_000, "*mm:ss"))
        assertEquals("7", formatDuration(7_000, "h:m:s"))
        assertEquals("text", formatDuration(7_000, "[text]"))
    }

    private fun clock(options: String, frames: List<Frame> = emptyList()) = Clock(JSONObject(options), shown(frames), Interpolator.None, UTC, ZoneId.of("Europe/Berlin"))

    @Test fun clocksTellTheTimeSomewhere() {
        val face = clock("""{"clockType":"12 hour","timezone":"Asia/Tokyo","timezoneSettings":{"showTimezone":true,"zoneFormat":"offset"},"dateSettings":{"showDate":true,"dateFormat":"YYYY-MM-DD"}}""").at(NOW)
        assertEquals(listOf("9:00:00 PM", "+09:00", "2026-12-27"), listOf(face.time?.replace('\u202f', ' '), face.zone, face.date))
        assertEquals("13:00:00", clock("{}").at(NOW).time)
        assertEquals("12:00", clock("""{"timezone":"dashboard","clockType":"custom","timeSettings":{"customFormat":"HH:mm"}}""").at(NOW).time)
    }

    @Test fun countdownsEnd() {
        // A time of day without a zone is one where the clock is.
        val set = """{"mode":"countdown","countdownSettings":{"source":"input","endCountdownTime":"2026-12-27T15:00:00","customFormat":"h:mm","endText":"Now!"}}"""
        assertEquals("2:00", clock(set).at(NOW).time)
        assertEquals("Now!", clock(set).at(NOW + 3 * HOUR).time)
        assertTrue(clock("""{"mode":"countdown","countdownSettings":{}}""").at(NOW).isMissing)
        assertEquals("1:30", clock("""{"mode":"countup","countupSettings":{"beginCountupTime":"2026-12-27T12:30:00+01:00","customFormat":"h:mm"}}""").at(NOW + HOUR).time)
    }

    @Test fun countdownsTakeTimesFromQueries() {
        val table = Frame(fields = listOf(Field("due", FieldType.TIME, listOf(NOW - HOUR, null, NOW + 5 * HOUR, NOW + 2 * HOUR)), texts("what", "past", "none", "late", "soon")))
        fun face(calc: String) = clock("""{"mode":"countdown","countdownSettings":{"source":"query","queryField":"due","queryCalculation":"$calc","customFormat":"h"},"descriptionSettings":{"source":"query","queryField":"what"}}""", listOf(table)).at(NOW)
        assertEquals("2" to "soon", face("minFuture").let { it.time to it.description })
        assertEquals("5" to "late", face("max").let { it.time to it.description })
        assertEquals("00:00:00" to "past", face("min").let { it.time to it.description })
    }

    // Trees

    @Test fun tilesShareTheRoom() {
        val root = TreeNode("").apply { listOf(6.0, 6.0, 4.0, 3.0, 2.0, 2.0, 1.0, 0.0).forEachIndexed { i, v -> child("$i").value = v } }
        for (tiling in listOf(null, "treemapDice", "treemapSlice")) {
            val tiles = treemap(root, Rect(0f, 0f, 600f, 400f), tiling, 0f, 20f, 40f)
            assertEquals(7, tiles.size)
            assertEquals(240_000f, tiles.sumOf { it.at.width.toDouble() * it.at.height }.toFloat(), 200f)
            for (t in tiles) assertEquals(t.node.value * 10_000, t.at.width.toDouble() * t.at.height, 60.0)
        }
        assertTrue(treemap(TreeNode(""), Rect(0f, 0f, 1f, 1f), null, 0f, 20f, 40f).isEmpty())
    }

    @Test fun treesComeFromTablesAndPaths() {
        val table = Frame(fields = listOf(texts("path", "a/b", "a/c", "d"), numbers("size", 1, 2, 3), texts("team", "x", "x", "y")))
        val plain = treeOf(shown(listOf(table), fields = """{"defaults":{"custom":{"separator":"/"}}}"""), JSONObject(), false)
        assertEquals(listOf("a", "d"), plain.children.map { it.name })
        assertEquals(3.0, plain.children[0].size, 0.0)
        val grouped = treeOf(shown(listOf(table)), JSONObject("""{"groupByField":"team"}"""), false)
        assertEquals(listOf("x", "y"), grouped.children.map { it.name })
        assertEquals(listOf("one", "two"), treeOf(shown(series("one" to listOf(1.0, 5.0), "two" to listOf(2.0))), JSONObject(), false).leaves().map { it.name }.toList())
    }

    @Test fun bubblesDontOverlap() {
        val root = TreeNode("").apply { repeat(60) { child("$it").value = 1.0 + (it * 37 % 50) } }
        val all = pack(root)
        assertEquals(60, all.size)
        for (i in all.indices) for (j in 0 until i) assertTrue(hypot(all[i].x - all[j].x, all[i].y - all[j].y) >= (all[i].r + all[j].r) * 0.999)
        for (b in all) assertTrue(hypot(b.x, b.y) + b.r <= 1.0001)
        // Not just in a long row.
        assertTrue(all.sumOf { it.r * it.r } > 0.55)
    }

    // Days, tasks, states and causes

    @Test fun hoursAreGrouped() {
        val frame = Frame(fields = listOf(Field("Time", FieldType.TIME, listOf(NOW, NOW + 60_000, NOW - day)), numbers("v", 1, 3, 10)))
        val hours = hoursOf(shown(listOf(frame), fields = """{"defaults":{"custom":{"groupBy":60}}}""").single(), JSONObject(), TimeWindow(NOW - day, NOW), UTC)!!
        assertEquals(listOf(2, 24), listOf(hours.days, hours.rows))
        assertEquals(listOf(10.0, 2.0), listOf(hours.value(0, 12), hours.value(1, 12)))
        assertFalse(hours.has(1, 13))
        assertEquals(12, hoursOf(shown(listOf(frame)).single(), JSONObject("""{"from":"8","to":"20"}"""), TimeWindow(NOW - day, NOW), UTC)!!.rows)
    }

    @Test fun rowsWithTheSameNameAreOneTile() {
        val table = Frame(fields = listOf(texts("host", "web", "web", "db"), numbers("used", 10, 30, 20)))
        assertEquals(listOf("web" to 10.0, "db" to 20.0), treeOf(shown(listOf(table)), JSONObject(), false).leaves().map { it.name to it.value }.toList())
    }

    @Test fun tasksAreInOrder() {
        val frame = Frame(fields = listOf(texts("name", "b", "a", "b", "old"), Field("from", FieldType.TIME, listOf(NOW - 1, NOW - 9, NOW - 20, NOW - day)), Field("to", FieldType.TIME, listOf(null, NOW, NOW - 15, NOW - day + 1))))
        val tasks = tasksOf(shown(listOf(frame)).single(), JSONObject("""{"sortBy":"startTime"}"""), false)!!
        assertEquals(listOf("b" to 2, "a" to 1), tasks.rows(null, TimeWindow(NOW - 100, NOW)).map { it.first().name to it.size })
        assertNull(tasksOf(shown(listOf(Frame(fields = listOf(texts("name", "b"))))).single(), JSONObject(), false))
    }

    @Test fun statesGoByThresholds() {
        val fields = """{"defaults":{"custom":{"displayAliasType":"Warning / Critical"}},"overrides":[{"matcher":{"id":"byFrameRefID","options":"A"},"properties":[{"id":"custom.thresholds","value":{"valueHandler":"Number Threshold","warn":10,"crit":5}}]}]}"""
        val lines = statusLines(shown(series("low" to listOf(3.0), "mid" to listOf(8.0), "high" to listOf(20.0)), fields = fields), UTC)
        assertEquals(listOf("low" to Health.CRITICAL, "mid" to Health.WARNING), lines.map { it.name to it.health })
    }

    @Test fun oldStatesMayHaveOneThreshold() {
        fun health(thresholds: String, value: Double) = statusLines(
            shown(series("a" to listOf(value)), fields = """{"defaults":{"custom":{"thresholds":{"valueHandler":"Number Threshold"$thresholds}}},"overrides":[]}"""), UTC,
        ).map { it.health }
        assertEquals(emptyList<Health>(), health(""","crit":80""", 50.0))
        assertEquals(listOf(Health.CRITICAL), health(""","crit":80""", 90.0))
        assertEquals(listOf(Health.WARNING), health(""","warn":1""", 3.0))
        assertEquals(emptyList<Health>(), health("", 3.0))
        // Left empty, it's zero.
        assertEquals(listOf(Health.WARNING), health(""","crit":80,"warn":""""", 50.0))
    }

    @Test fun causesAddUp() {
        val table = Frame(fields = listOf(texts("why", "a", "b", "c", "d"), numbers("n", 10, 60, 25, 5)))
        val all = causesOf(shown(listOf(table)), JSONObject("""{"vitalBreakpointVal":80}"""))
        assertEquals(listOf("b", "c", "a", "d"), all.map { it.name })
        assertEquals(listOf(60.0, 85.0, 95.0, 100.0), all.map { it.sum })
        assertEquals(listOf(true, false, false, false), all.map { it.isVital })
    }

    @Test fun boomTablesPutSeriesIntoCells() {
        val options = JSONObject("""{"default_title_for_rows":"Host","patterns":[{"pattern":"cpu","delimiter":":","row_name":"_1_","col_name":"CPU","valueName":"current","format":"percent","decimals":0,"thresholds":"50,80","bgColors":"green|orange|red","enable_bgColor":true},
            {"pattern":"state","delimiter":":","row_name":"_1_","col_name":"State","valueName":"current","enable_transform_overrides":true,"transform_values_overrides":"0->down|1->up"}]}""")
        val table = boomTable(shown(series("cpu:a" to listOf(66.0), "state:a" to listOf(0.0), "cpu:b" to listOf(null))), options, false, Interpolator.None)!!
        assertEquals(listOf("Host", "CPU", "State"), table.fields.map { it.name })
        assertEquals(listOf("a", "b"), table.fields[0].field.values)
        assertEquals(listOf("66%", "No data", "down", ""), listOf(table.fields[1].at(0).full, table.fields[1].at(1).full, table.fields[2].at(0).full, table.fields[2].at(1).full))
    }

    @Test fun boomTablesDontShowTags() {
        val table = boomTable(shown(series("<b>Total</b>" to listOf(1.0))), JSONObject("""{"patterns":[{"pattern":"Total","row_name":"_series_","col_name":"<i>N</i>","displayTemplate":"<u>_value_</u>"}]}"""), false, Interpolator.None)!!
        assertEquals(listOf("Total", "N", "1.00"), listOf(table.fields[0].field.values[0], table.fields[1].name, table.fields[1].at(0).full))
    }

    @Test fun tracksPairLatitudesWithLongitudes() {
        val time = Field("Time", FieldType.TIME, listOf(1L, 2L, 3L))
        val track = trackOf(shown(listOf(Frame(fields = listOf(time, numbers("a", 0, 50, 51))), Frame(fields = listOf(time, numbers("b", 0, 8, null))))))!!
        assertEquals(listOf(listOf(2L), listOf(50.0), listOf(8.0)), track.fields.map { it.values })
        assertNull(trackOf(emptyList()))
    }

    // Texts

    private fun text(options: String, frames: List<Frame>) = TextWriter(JSONObject(options), Interpolator.None, UTC, TimeWindow(NOW - HOUR, NOW)).write(shown(frames), 0, emptyMap())
    private fun words(node: Element): String =
        node.children.joinToString("") { if (it is TextNode) it.text else words(it as Element) }

    @Test fun wholePagesLeaveNoTraceOfTheirHead() {
        val page = "<!DOCTYPE html>\\n<html lang=\\\"en\\\">\\n\\n<head>\\n  <title>Page</title>\\n</head>\\n\\n<body>\\n  <div>{{host}}</div>\\n</body>\\n\\n</html>"
        assertEquals("a", words(text("""{"renderMode":"everyRow","content":"$page"}""", listOf(Frame(fields = listOf(texts("host", "a")))))).trim())
    }

    @Test fun textsAreFilledForEachRow() {
        val table = Frame(fields = listOf(texts("host", "a", "<b>"), numbers("load", 1, 2)))
        assertEquals("a1<b>2", words(text("""{"renderMode":"everyRow","content":"<div>{{host}}{{load}}</div>"}""", listOf(table))).replace(Regex("\\s"), ""))
        assertEquals("2", words(text("""{"renderMode":"allRows","content":"{{data.length}}"}""", listOf(table))).trim())
        assertEquals("1", words(text("""{"renderMode":"data","content":"{{data.[0].[0].load}}"}""", listOf(table))).trim())
        assertEquals("Nothing", words(text("""{"content":"x","defaultContent":"Nothing"}""", emptyList())).trim())
        assertEquals(Instant.ofEpochMilli(NOW).toString().take(10), words(text("""{"renderMode":"allRows","content":"{{date $NOW 'YYYY-MM-DD'}}"}""", listOf(table))).trim())
    }

    @Test fun scriptsAreLeftToTheWeb() {
        fun needs(json: String) = TextWriter.needsScript(JSONObject(json))
        assertFalse(needs("""{"content":"{{#each data}}{{toFixed x 1}}{{/each}}","helpers":"// document.getElementById('a').innerHTML"}"""))
        assertTrue(needs("""{"content":"{{myOwn x}}"}"""))
        assertTrue(needs("""{"content":"<div id='a'></div>","afterRender":"document.getElementById('a').innerHTML = 'x'"}"""))
    }

    @Test fun styleSheetsReachTheirElements() {
        val css = "/* c */ .card { color: red; .big, h2 { font-size: 20px } &.new { color: blue } } #x > b { color: green } .card:hover { color: pink } @media print { b { color: black } } body { color: gray }"
        val html = Stylesheet.parse(css).applyTo(parseHtml("<div class='card new'><span class=big style='color:white'>a</span></div><p id=x><b>c</b><i><b>d</b></i></p>"))
        val (card, p) = html.elements()
        assertEquals(mapOf("color" to "blue"), card.style)
        assertEquals(mapOf("font-size" to "20px", "color" to "white"), card.elements().single().style)
        assertEquals("green", p.elements()[0].style["color"])
        assertNull(p.elements()[1].elements().single().style["color"])
    }

    // Diagrams

    @Test fun flowchartsAreRead() {
        val chart = parseFlowchart(
            """
            flowchart LR
              %% a comment
              a{"Total<br/>mails"} --> b(("Queue")) & c-1["Web; one"]
              b -- "why not" --> c-1 -.-> d{{Deferred}}; d ==>|again| a
              subgraph one[Edge side]
                e([Pill]) --- f[(Db)]
              end
              classDef hot fill:#f00,stroke:#333
              class e hot
              1.1([Up]):::hot --INTERNET:https--> 1.2
            """,
        )!!
        assertEquals("LR", chart.direction)
        assertEquals(listOf("a", "b", "c-1", "d", "e", "f", "1.1", "1.2"), chart.nodes.map { it.id })
        assertEquals(listOf("Total\nmails", "Queue", "Web; one", "Deferred", "Pill", "Db", "Up", "1.2"), chart.nodes.map { it.text })
        assertEquals(listOf("a>b", "a>c-1", "b>c-1", "c-1>d", "d>a", "e>f", "1.1>1.2"), chart.edges.map { "${it.from.id}>${it.to.id}" })
        assertEquals(listOf(null, null, "why not", null, "again", null, "INTERNET:https"), chart.edges.map { it.text })
        assertEquals(listOf(false, false, false, true, false, false, false), chart.edges.map { it.isDotted })
        assertEquals(listOf(true, true, true, true, true, false, true), chart.edges.map { it.hasEnd })
        assertEquals("Edge side", chart.nodes[4].group?.title)
        assertEquals("#f00", chart.nodes[4].style["fill"])
        assertEquals("#f00", chart.nodes[6].style["fill"])
        assertNull(parseFlowchart("sequenceDiagram\n a->>b: hi"))
        assertTrue(isFlowchart("graph TD;a-->b"))
        assertFalse(isFlowchart("gantt\n title x"))
        assertNotNull(parseFlowchart("graph TD;a-->b;b-->a;a-->a"))
    }

    @Test fun nodesOfAPlanDontOverlap() {
        val chart = parseFlowchart("graph TB\n" + (0..30).joinToString("\n") { "n$it --> n${(it * 7 + 3) % 31}\nn$it --> n${(it * 3 + 1) % 31}" })!!
        val sizes = chart.nodes.associateWith { Size(60f + it.id.length * 10, 30f) }
        for (isAcross in listOf(true, false)) {
            val plan = plan(chart, sizes, isAcross, false, 30f, 10f, 8f, 16f)
            val all = plan.nodes.values.toList()
            for (i in all.indices) for (j in 0 until i) assertFalse(all[i].deflate(0.5f).overlaps(all[j].deflate(0.5f)))
            assertTrue(all.all { it.left >= -0.5f && it.top >= -0.5f && it.right <= plan.size.width + 0.5f && it.bottom <= plan.size.height + 0.5f })
            assertEquals(chart.edges.size, plan.edges.size)
        }
    }
}
