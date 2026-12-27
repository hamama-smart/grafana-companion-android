package io.github.yogevm15.grafana.dashboard

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.PlacedSection
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.ui.Block
import io.github.yogevm15.grafana.dashboard.ui.Cell
import io.github.yogevm15.grafana.dashboard.ui.Room
import io.github.yogevm15.grafana.dashboard.ui.arrangeBlocks
import io.github.yogevm15.grafana.dashboard.ui.heightFor
import io.github.yogevm15.grafana.dashboard.ui.openPanels
import io.github.yogevm15.grafana.dashboard.ui.rows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlocksTest {
    private val phone = Room(387.dp)
    private val tablet = Room(1232.dp)

    private fun p(id: String, type: String, x: Int, y: Int, w: Int, h: Int) = PlacedPanel(id, Panel(id, 1, type, id), x = x, y = y, w = w, h = h)

    private fun blocks(layout: Placed, room: Room = phone, collapsed: Map<String, Boolean> = emptyMap(), tabs: Map<String, String> = emptyMap(), hidden: Set<String> = emptySet()) =
        arrangeBlocks(layout, room, collapsed, tabs, hidden)

    /** The ids of the panels in each block. */
    private fun lines(room: Room, vararg panels: PlacedPanel) = blocks(Placed.Grid(panels.toList()), room).map { b -> (b as Block.Panels).cells.joinToString(" ") { it.placed.id } }

    @Test fun `charts get the whole width of a phone, in reading order`() {
        val blocks = blocks(Placed.Grid(listOf(p("b", "timeseries", 12, 0, 12, 8), p("c", "table", 0, 8, 24, 8), p("a", "timeseries", 0, 0, 12, 8))))
        assertEquals(listOf("panels:a", "panels:b", "panels:c"), blocks.map { it.key })
        blocks.forEach { b -> assertEquals(387.dp, (b as Block.Panels).cells.single().width) }
    }

    @Test fun `small panels fill rows without holes`() {
        fun stats(count: Int, w: Int) = Array(count) { p("$it", "stat", it * w % 24, it * w / 24 * 4, w, 4) }
        assertEquals(listOf("0 1", "2 3"), lines(phone, *stats(4, 6)))
        assertEquals(listOf(2, 3), lines(phone, *stats(5, 4)).map { it.split(" ").size }.sorted())
        assertEquals(listOf("0 1 2", "3 4 5"), lines(phone, *stats(6, 3)))
        assertEquals(listOf("0 1 2"), lines(phone, *stats(3, 8)))
        assertEquals(listOf("0"), lines(phone, *stats(1, 4)))
        assertEquals(listOf("0 1"), lines(phone, *stats(2, 12)))
        assertEquals("as wide as the web page is a row of its own", listOf("0", "1"), lines(phone, *stats(2, 24)))
        // Large text needs room.
        lines(Room(387.dp, 1.6f), *stats(6, 3)).forEach { assertTrue(it.split(" ").size <= 2) }
        for (n in 1..12) for (w in listOf(2, 3, 4, 6, 8, 12)) {
            val rows = blocks(Placed.Grid(stats(n, w).toList())).map { (it as Block.Panels).cells }
            assertEquals(n, rows.sumOf { it.size })
            rows.forEach { row -> assertEquals(387f, row.last().let { it.x + it.width }.value, 0.1f) }
            if (n > 1) assertTrue("$n of $w: ${rows.map { it.size }}", rows.all { it.size > 1 })
        }
    }

    @Test fun `small panels beside a tall one come together`() {
        assertEquals(
            listOf("s1 s2", "chart", "after"),
            lines(phone, p("s1", "stat", 0, 0, 4, 4), p("chart", "timeseries", 4, 0, 20, 8), p("s2", "stat", 0, 4, 4, 4), p("after", "timeseries", 0, 8, 24, 8)),
        )
        // But not from below it.
        assertEquals(listOf("s1", "chart", "s2"), lines(phone, p("s1", "stat", 0, 0, 24, 4), p("chart", "timeseries", 0, 4, 24, 8), p("s2", "stat", 0, 12, 6, 4)))
    }

    @Test fun `heights on a phone stay readable`() {
        fun height(type: String, h: Int) = (blocks(Placed.Grid(listOf(p("a", type, 0, 0, 24, h)))).single() as Block.Panels).height
        assertEquals(240.dp, height("timeseries", 3))
        assertEquals(296.dp, height("timeseries", 8))
        assertEquals(400.dp, height("timeseries", 40))
        assertEquals(104.dp, height("stat", 2))
        assertFalse("a text is as high as it needs", height("text", 3).isSpecified)
        assertTrue(height("some-plugin", 8).isSpecified)
    }

    @Test fun `several numbers in a third of a phone all have their room`() {
        // The title, and tiles of 58 dp with 6 dp between and 8 dp below them.
        for (count in 2..4) assertTrue("$count", heightFor(Cell(p("a", "stat", 0, 0, 8, 4), 0.dp, 0.dp, 124.dp, 104.dp), count) >= 38.dp + 58.dp * count + 6.dp * (count - 1) + 8.dp)
        assertEquals(0.dp, heightFor(Cell(p("a", "stat", 0, 0, 8, 4), 0.dp, 0.dp, 124.dp, 104.dp), 1))
    }

    @Test fun `a tablet keeps the places of the web page`() {
        val block = blocks(
            Placed.Grid(listOf(p("tall", "timeseries", 0, 0, 12, 16), p("top", "timeseries", 12, 0, 12, 8), p("bottom", "timeseries", 12, 8, 12, 8), p("next", "table", 0, 16, 24, 8))), tablet,
        )
        assertEquals("what overlaps is one block", listOf(3, 1), block.map { (it as Block.Panels).cells.size })
        val (tall, top, bottom) = (block[0] as Block.Panels).cells
        assertEquals(tall.height, bottom.y + bottom.height)
        assertEquals(top.x, tall.width + 12.dp)
        assertEquals(1232f, (top.x + top.width).value, 0.1f)
    }

    @Test fun `empty space above a panel is left out`() {
        val block = blocks(Placed.Grid(listOf(p("a", "timeseries", 0, 50, 24, 8))), tablet).single() as Block.Panels
        assertEquals(0.dp, block.cells.single().y)
    }

    @Test fun `charts that would be too narrow stand in fewer columns`() {
        val four = Array(4) { p("$it", "timeseries", it * 6, 0, 6, 8) }
        assertEquals(1, lines(tablet, *four).size)
        assertEquals(listOf("0 1", "2 3"), lines(Room(640.dp), *four))
        assertEquals(listOf("0 1", "2 3"), lines(Room(820.dp), *four))
    }

    @Test fun `an automatic grid has as many columns as fit`() {
        val auto = Placed.Auto(List(5) { p("$it", "timeseries", 0, 0, 24, 8) }, maxColumns = 3, minColumnWidth = 400, rowHeight = 320)
        assertEquals(listOf(3, 2), blocks(auto, tablet).map { (it as Block.Panels).cells.size })
        assertEquals(listOf(2, 2, 1), blocks(auto, Room(840.dp)).map { (it as Block.Panels).cells.size })
        assertEquals(5, blocks(auto).size)
        val stats = Placed.Auto(List(4) { p("$it", "stat", 0, 0, 24, 8) }, 4, 200, 160)
        assertEquals(listOf(2, 2), blocks(stats).map { (it as Block.Panels).cells.size })
    }

    private fun section(id: String, content: Placed, isCollapsed: Boolean = false, hideHeader: Boolean = false) = PlacedSection(id, id, content, isCollapsed, hideHeader)
    private fun grid(vararg ids: String) = Placed.Grid(ids.mapIndexed { i, id -> p(id, "timeseries", 0, i * 8, 24, 8) })

    @Test fun `rows open and close`() {
        val rows = Placed.Rows(listOf(section("top", grid("a"), hideHeader = true), section("r1", grid("b", "c")), section("r2", grid("d"), isCollapsed = true), section("r3", grid("e"), isCollapsed = true)))
        assertEquals(listOf("panels:a", "row:r1", "panels:b", "panels:c", "row:r2", "row:r3"), blocks(rows).map { it.key })
        assertEquals(listOf("panels:a", "row:r1", "row:r2", "panels:d", "row:r3"), blocks(rows, collapsed = mapOf("r1" to true, "r2" to false)).map { it.key })
        assertEquals(listOf("a", "b", "c"), rows.openPanels(emptyMap(), emptyMap()).map { it.id })
        assertEquals(3, rows.rows().size)
        val closed = blocks(rows).takeLast(2).map { it as Block.RowTitle }
        assertEquals("closed rows are drawn as a group", listOf(0 to 2, 1 to 2), closed.map { it.index to it.count })
        assertEquals(1, closed[0].panels)
    }

    @Test fun `tabs and rows nest`() {
        val inner = Placed.Tabs(listOf(section("t1", grid("a")), section("t2", Placed.Rows(listOf(section("deep", grid("b")))))))
        val layout = Placed.Rows(listOf(section("r", inner)))
        assertEquals(listOf("row:r", "tabs:t1", "panels:a"), blocks(layout).map { it.key })
        assertEquals(listOf("row:r", "tabs:t1", "row:deep", "panels:b"), blocks(layout, tabs = mapOf("t1" to "t2")).map { it.key })
        assertEquals("a tab that is gone", listOf("row:r", "tabs:t1", "panels:a"), blocks(layout, tabs = mapOf("t1" to "gone")).map { it.key })
        assertEquals(listOf("b"), layout.openPanels(emptyMap(), mapOf("t1" to "t2")).map { it.id })
    }

    @Test fun `odd layouts do no harm`() {
        for (room in listOf(phone, tablet, Room(0.dp), Room(100.dp), Room(620.dp, 2f))) {
            assertTrue(blocks(Placed.Grid(emptyList()), room).isEmpty())
            assertTrue(blocks(Placed.Tabs(emptyList()), room).isEmpty())
            assertTrue(blocks(Placed.Rows(emptyList()), room).isEmpty())
            blocks(Placed.Grid(listOf(p("a", "stat", 30, -4, 0, 0), p("b", "stat", 20, 1, 24, 1), p("b", "stat", 0, 1, 24, 1000))), room)
            blocks(Placed.Auto(listOf(p("a", "stat", 0, 0, 1, 1)), 0, 0, 0), room)
        }
        assertEquals(listOf("panels:b"), blocks(grid("a", "b"), hidden = setOf("a")).map { it.key })
    }
}
