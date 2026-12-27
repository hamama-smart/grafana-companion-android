package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import io.github.yogevm15.grafana.assistant.ui.markdown.plainText
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.panels.content.prettyJson
import io.github.yogevm15.grafana.dashboard.panels.table.CellAlign
import io.github.yogevm15.grafana.dashboard.panels.table.CellLook
import io.github.yogevm15.grafana.dashboard.panels.table.GaugeMode
import io.github.yogevm15.grafana.dashboard.panels.table.Grid
import io.github.yogevm15.grafana.dashboard.panels.table.NaturalWidth
import io.github.yogevm15.grafana.dashboard.panels.table.RowSize
import io.github.yogevm15.grafana.dashboard.panels.table.SidewaysScroll
import io.github.yogevm15.grafana.dashboard.panels.table.SortBy
import io.github.yogevm15.grafana.dashboard.panels.table.SparkStyle
import io.github.yogevm15.grafana.dashboard.panels.table.TableColumn
import io.github.yogevm15.grafana.dashboard.panels.table.TableOptions
import io.github.yogevm15.grafana.dashboard.panels.table.arrange
import io.github.yogevm15.grafana.dashboard.panels.table.compareNaturally
import io.github.yogevm15.grafana.dashboard.panels.table.filterChoices
import io.github.yogevm15.grafana.dashboard.panels.table.fitColumns
import io.github.yogevm15.grafana.dashboard.panels.table.footerOf
import io.github.yogevm15.grafana.dashboard.panels.table.isNested
import io.github.yogevm15.grafana.dashboard.panels.table.nextSort
import io.github.yogevm15.grafana.dashboard.panels.table.paragraphs
import io.github.yogevm15.grafana.dashboard.panels.table.pillTexts
import io.github.yogevm15.grafana.dashboard.panels.table.readable
import io.github.yogevm15.grafana.dashboard.panels.table.sampleRows
import io.github.yogevm15.grafana.dashboard.panels.table.searchChoices
import io.github.yogevm15.grafana.dashboard.panels.table.sparkGeometry
import io.github.yogevm15.grafana.dashboard.panels.table.tableColumns
import io.github.yogevm15.grafana.dashboard.panels.table.tableSources
import io.github.yogevm15.grafana.dashboard.panels.table.textOn
import io.github.yogevm15.grafana.dashboard.panels.table.trendOf
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TableTest {
    private fun shown(field: Field, custom: String = "{}") = DisplayField(field, field.name, FieldConfig(custom = JSONObject(custom)), Color.Unspecified, { v ->
        DisplayValue(if (v is Double && v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v?.toString().orEmpty(), (v as? Number)?.toDouble() ?: Double.NaN)
    })

    private fun column(field: Field, custom: String = "{}") = TableColumn(shown(field, custom))
    private fun look(custom: String, field: Field = numbers("a", 1)) = column(field, custom).look

    @Test fun readsOptions() {
        val none = TableOptions.of(JSONObject())
        assertTrue(none.hasHeader)
        assertEquals(RowSize.SMALL, none.rowSize)
        assertEquals(0, none.pinned)
        val some = TableOptions.of(JSONObject("""{"frameIndex": 2, "showHeader": false, "cellHeight": "lg", "frozenColumns": {"left": 2}, "enablePagination": true,
            "sortBy": [{"displayName": "A", "desc": true}, {}]}"""))
        assertEquals(2, some.frameIndex)
        assertFalse(some.hasHeader)
        assertEquals(RowSize.LARGE, some.rowSize)
        assertEquals(listOf(SortBy("A", true)), some.sortBy)
        assertTrue(some.showsCount)
    }

    @Test fun readsCellTypes() {
        assertEquals(CellLook.Plain, look("{}"))
        assertEquals(CellLook.Plain, look("""{"cellOptions": {"type": "geo"}}"""))
        assertEquals(CellLook.Filled(true, false), look("""{"cellOptions": {"type": "color-background"}}"""))
        assertEquals(CellLook.ColoredText, look("""{"cellOptions": {"type": "color-text"}}"""))
        assertEquals(CellLook.Filled(false, true), look("""{"cellOptions": {"type": "color-background", "mode": "basic", "applyToRow": true}}"""))
        assertEquals(GaugeMode.LCD, (look("""{"cellOptions": {"type": "gauge", "mode": "lcd"}}""") as CellLook.Gauge).mode)
        assertEquals(GaugeMode.BASIC, (look("""{"cellOptions": {"type": "gauge", "mode": "basic"}}""") as CellLook.Gauge).mode)
        assertEquals(GaugeMode.GRADIENT, (look("""{"cellOptions": {"type": "gauge"}}""") as CellLook.Gauge).mode)
        assertFalse((look("""{"cellOptions": {"type": "gauge", "valueDisplayMode": "hidden"}}""") as CellLook.Gauge).hasValue)
        // Settings for all columns don't make sense for each.
        assertEquals(CellLook.Plain, look("""{"cellOptions": {"type": "gauge"}}""", texts("a", "x")))
        assertEquals(CellLook.Plain, look("""{"cellOptions": {"type": "sparkline"}}""", texts("a", "x")))
        assertEquals(CellLook.Plain, look("""{"cellOptions": {"type": "pill"}}"""))
        assertEquals(CellLook.Json, look("{}", Field("a", FieldType.OTHER, listOf(null, JSONObject()))))
        val bars = """{"cellOptions": {"type": "sparkline", "drawStyle": "bars", "hideValue": true, "fillOpacity": 50}}"""
        val spark = look(bars, Field("a", FieldType.FRAMES, listOf(null))) as CellLook.Spark
        assertEquals(SparkStyle.BARS, spark.style)
        assertFalse(spark.hasValue)
        assertEquals(0.5f, spark.fill)
    }

    @Test fun alignsNumbersAtTheEnd() {
        assertEquals(CellAlign.END, column(numbers("a", 1)).align)
        assertEquals(CellAlign.START, column(texts("a", "x")).align)
        assertEquals(CellAlign.START, column(numbers("a", 1), """{"cellOptions": {"type": "gauge"}}""").align)
        assertEquals(CellAlign.CENTER, column(numbers("a", 1), """{"align": "center"}""").align)
        assertEquals(CellAlign.START, column(numbers("a", 1), """{"align": "left"}""").align)
        assertEquals(CellAlign.END, column(numbers("a", 1), """{"align": "auto"}""").align)
    }

    @Test fun leavesOutHiddenColumns() {
        val frame = DisplayFrame(Frame(), listOf(
            shown(numbers("a")), shown(numbers("c"), """{"hideFrom": {"viz": true}}"""),
            shown(numbers("d"), """{"hideFrom": {"viz": false}}"""),
        ))
        assertEquals(listOf("a", "d"), tableColumns(frame).map { it.name })
    }

    @Test fun splitsPills() {
        assertEquals(listOf("a", "b c"), pillTexts("a , b c"))
        assertEquals(listOf("1", "foo"), pillTexts("""[1, "foo"]"""))
        assertEquals(listOf("[broken", "x"), pillTexts("[broken, x"))
        assertEquals(listOf("a"), pillTexts(JSONArray("""["a", null]""")))
        assertEquals(emptyList<String>(), pillTexts(""))
        assertEquals(emptyList<String>(), pillTexts(null))
        // Android's parser would stop after the bracket and forget the rest.
        assertEquals(listOf("[prod] web", "db"), pillTexts("[prod] web, db"))
    }

    @Test fun writesOutOnlyWhatIsJsonAsAWhole() {
        assertNull(prettyJson("[ERROR] disk full, 3 GB left"))
        assertNull(prettyJson("{a} b"))
        assertNull(prettyJson("[1] [2]"))
        assertNull(prettyJson("plain"))
        // As it was written, for whoever copies it.
        assertEquals("{\n  \"price\": 1.10,\n  \"id\": 12345678901234567890\n}", prettyJson("""{"price":1.10,"id":12345678901234567890}"""))
    }

    @Test fun readsMarkdownAsLines() {
        fun lines(text: String) = paragraphs(text).map { plainText(it) }
        assertEquals(listOf("Title", "a b", "• x", "• y"), lines("# Title\n\na **b**\n\n- x\n- y"))
        assertEquals(listOf("One", "Two", "c.png"), lines("<style>td { x }</style><p>One</p>Two<br><img src='https://a/b/c.png?d'>"))
        assertEquals(listOf("A  B", "1  2"), lines("| A | B |\n| - | - |\n| 1 | 2 |"))
        assertEquals(emptyList<String>(), lines(""))
    }

    @Test fun sorts() {
        val names = column(texts("name", "node10", "Node9", null, "node9", "alpha"))
        val values = column(numbers("value", 2, null, 1, Double.NaN, 2))
        val columns = listOf(names, values)
        fun order(vararg by: SortBy) = arrange(columns, 5, by.toList(), emptyMap()).toList()
        assertEquals(listOf(0, 1, 2, 3, 4), order())
        assertEquals(listOf(4, 1, 3, 0, 2), order(SortBy("name", false)))
        assertEquals(listOf(0, 1, 3, 4, 2), order(SortBy("name", true)))
        assertEquals(listOf(2, 0, 4, 1, 3), order(SortBy("value", false)))
        assertEquals(listOf(0, 4, 2, 1, 3), order(SortBy("value", true)))
        assertEquals(listOf(4, 0, 2, 1, 3), order(SortBy("value", true), SortBy("name", false)))
        assertEquals(listOf(0, 1, 2, 3, 4), order(SortBy("gone", true)))
    }

    @Test fun sortsLongTablesFast() {
        val columns = listOf(column(Field("a", FieldType.STRING, List(100_000) { "host-${it * 7919L % 100_003}" })))
        val rows = arrange(columns, 100_000, listOf(SortBy("a", false)), emptyMap())
        assertEquals("host-0", columns[0].text(rows[0]))
        assertTrue(compareNaturally(columns[0].text(rows[500]), columns[0].text(rows[501])) < 0)
    }

    @Test fun comparesNaturally() {
        assertTrue(compareNaturally("a2", "a10") < 0)
        assertTrue(compareNaturally("a02", "a2") == 0)
        assertTrue(compareNaturally("B", "a") > 0)
        assertTrue(compareNaturally("a", "a1") < 0)
        assertTrue(compareNaturally("10.2.0", "10.10.0") < 0)
    }

    @Test fun cyclesSorting() {
        val up = nextSort(emptyList(), "a")
        assertEquals(listOf(SortBy("a", false)), up)
        val down = nextSort(up, "a")
        assertEquals(listOf(SortBy("a", true)), down)
        assertEquals(emptyList<SortBy>(), nextSort(down, "a"))
        assertEquals(listOf(SortBy("b", false)), nextSort(down, "b"))
    }

    @Test fun filters() {
        val names = column(texts("name", "a", "b", null, "a"))
        val tags = column(texts("tags", "x, y", "y", "z", ""), """{"cellOptions": {"type": "pill"}}""")
        val columns = listOf(names, tags)
        assertEquals(listOf("" to 1, "a" to 2, "b" to 1), filterChoices(names, 4))
        assertEquals(listOf("" to 1, "x" to 1, "y" to 2, "z" to 1), filterChoices(tags, 4))
        assertEquals(listOf(0, 1), arrange(columns, 4, emptyList(), mapOf("tags" to setOf("y"))).toList())
        assertEquals(listOf(0), arrange(columns, 4, emptyList(), mapOf("tags" to setOf("y"), "name" to setOf("a"))).toList())
        assertEquals(4, arrange(columns, 4, emptyList(), mapOf("name" to emptySet(), "gone" to setOf("a"))).size)
        val numbers = filterChoices(column(numbers("n", 100, 20, 3)), 3)
        assertEquals(listOf("3", "20", "100"), numbers.map { it.first })
        assertEquals(listOf("20", "100"), searchChoices(numbers, "> 5").map { it.first })
        assertEquals(listOf("3"), searchChoices(numbers, "<=3").map { it.first })
        assertEquals(listOf("20", "100"), searchChoices(numbers, "0").map { it.first })
        assertEquals(3, searchChoices(numbers, " ").size)
    }

    @Test fun calculatesFooters() {
        val name = column(texts("name", "a", "b"), """{"footer": {"reducers": ["countAll"]}}""")
        val value = column(numbers("value", 1, 2), """{"footer": {"reducers": ["countAll", "lastNotNull"]}}""")
        val text = column(texts("text", "a", "b"), """{"footer": {"reducers": ["sum"]}}""")
        assertNull(footerOf(listOf(column(numbers("a"))), intArrayOf()) { it })
        val footer = footerOf(listOf(name, value, text), intArrayOf(1, 0)) { it }!!
        assertEquals("2", footer[0].single().value)
        assertEquals(listOf(null, "2"), footer[1].map { it.value })
        assertTrue(footer[2].isEmpty())
    }

    @Test fun tellsTrendsFromTables() {
        fun field(name: String, vararg frames: Any?) = shown(Field(name, FieldType.FRAMES, frames.toList()))
        val series = Frame(fields = listOf(times(3), numbers("Value", 1, 2, 3)))
        assertFalse(isNested(field("Trend", null, listOf(series))))
        assertTrue(isNested(field("__nestedFrames", listOf(series))))
        assertTrue(isNested(field("x", listOf(Frame(fields = listOf(texts("a", "b")))))))
        assertFalse(isNested(shown(numbers("a", 1))))
        assertEquals(3.0, trendOf(listOf(series))?.value)
        assertEquals(7.0, trendOf(listOf(series.copy(meta = FrameMeta(custom = JSONObject("""{"value": 7}""")))))?.value)
        assertNull(trendOf(listOf(Frame())))
        assertNull(trendOf("x"))
    }

    @Test fun findsRowsOfOlderNestedTables() {
        val main = Frame(refId = "A", fields = listOf(texts("a", "x", "y")))
        val child = Frame(refId = "A", fields = listOf(texts("b", "z")), meta = FrameMeta(custom = JSONObject("""{"parentRowIndex": 1}""")))
        val sources = tableSources(listOf(main, child).map { f -> DisplayFrame(f, f.fields.map { shown(it) }) })
        assertEquals(setOf(1), sources.single().children.keys)
        assertTrue(sources.single().isNested)
    }

    @Test fun samplesFromEverywhere() {
        assertEquals(listOf(0, 1, 2), sampleRows(3, 10).toList())
        val rows = sampleRows(100_000, 10)
        assertEquals(10, rows.size)
        assertEquals(99_999, rows.last())
        assertTrue(rows.all { it in 0 until 100_000 })
    }

    private fun widths(available: Int, vararg columns: Pair<TableColumn, Int>) =
        fitColumns(columns.map { it.first }, columns.map { NaturalWidth(it.second) }, available, Density(1f)).toList()

    @Test fun fitsColumns() {
        val text = column(texts("t", "x"))
        val number = column(numbers("n", 1))
        // Room is shared out.
        assertEquals(400, widths(400, text to 100, number to 60).sum())
        // A set width stays as it is while others can grow.
        assertEquals(206, widths(400, column(numbers("n", 1), """{"width": 200}""") to 60, text to 100)[0])
        assertEquals(400, widths(400, column(numbers("n", 1), """{"width": 100}""") to 60).sum())
        // No column takes the whole screen for itself.
        assertTrue(widths(400, column(numbers("n", 1), """{"width": 900}""") to 60, text to 100)[0] <= 306)
        // A little too much shortens texts, a lot scrolls.
        assertEquals(400, widths(400, text to 220, text to 220).sum())
        assertEquals(706, widths(400, text to 300, number to 300, number to 200).sum())
        // The third column peeks out.
        assertEquals(352, widths(400, text to 194, text to 300, number to 500).take(2).sum())
        assertTrue(widths(0, text to 100).all { it >= 0 })
    }

    @Test fun showsOnlyColumnsOnTheScreen() {
        val columns = List(60) { column(numbers("n$it", 1), """{"width": 100}""") }
        val scroll = SidewaysScroll()
        val grid = Grid.of(columns, columns.map { NaturalWidth(50) }, 400, 1, scroll, Density(1f))
        assertEquals(1, grid.pinned)
        assertEquals(5612, grid.overflow)
        assertEquals(1..3, grid.visible)
        scroll.limit(grid.overflow)
        assertEquals(1000f, scroll.state.dispatchRawDelta(1000f))
        assertEquals(11..13, grid.visible)
        scroll.state.dispatchRawDelta(1e6f)
        assertEquals(59, grid.visible.last)
        assertEquals(0, Grid.of(columns.take(2), List(2) { NaturalWidth(50) }, 400, 1, SidewaysScroll(), Density(1f)).pinned)
        assertTrue(Grid.of(emptyList(), emptyList(), 400, 0, SidewaysScroll(), Density(1f)).visible.isEmpty())
    }

    @Test fun choosesColorsThatCanBeRead() {
        assertEquals(Color.White, textOn(Color(0xFFC4162A)))
        assertEquals(Color(0xFF1B1B1F), textOn(Color(0xFFFADE2A)))
        assertEquals(Color(0xFFC4162A), readable(Color(0xFFC4162A), Color.White, Color.Black))
        assertTrue(readable(Color(0xFFFADE2A), Color.White, Color.Black) != Color(0xFFFADE2A))
    }

    @Test fun noChartInNoRoom() {
        val look = CellLook.Spark(SparkStyle.LINE, 1f, 0.2f, 2f, true)
        val trend = trendOf(listOf(1.0, 2.0))!!
        assertNull(sparkGeometry(trend, look, Size.Zero, TimeWindow(0, 0), null, null, 1f).line)
    }
}
