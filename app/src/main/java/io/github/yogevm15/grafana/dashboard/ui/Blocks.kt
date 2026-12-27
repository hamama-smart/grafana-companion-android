package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.PlacedSection
import io.github.yogevm15.grafana.dashboard.load.allPanels
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.panels.PanelType

// Turns the layout of a dashboard into the items of one lazy list, for the width there is.
// Nothing here draws anything, so all of it can be tested with plain numbers.

/** The space for panels, and how large its text is. */
internal data class Room(val width: Dp, val fontScale: Float = 1f) {
    /** One chart next to another would be too small to read. */
    val isNarrow: Boolean get() = width < 600.dp
    val gap: Dp get() = if (isNarrow) 8.dp else 12.dp
    /** What one unit of the dashboard's grid is worth in height, with the gap below it. */
    val unit: Dp get() = if (width < 1000.dp) 36.dp else 38.dp
}

/** A panel and its place within its block. */
internal data class Cell(val placed: PlacedPanel, val x: Dp, val y: Dp, val width: Dp, /** As high as its content when unspecified. */ val height: Dp)

/** One item of the list. */
internal sealed interface Block {
    /** Unique in the list, and the same after a refresh. */
    val key: String

    /** Panels that are scrolled into view together. */
    data class Panels(
        override val key: String, val cells: List<Cell>, /** Unspecified when the only cell is as high as its content. */ val height: Dp,
    ) : Block

    data class RowTitle(
        val section: PlacedSection, val isOpen: Boolean, val panels: Int, val depth: Int,
        /** Its place among closed rows right below each other, which are drawn as one group. */
        val index: Int = 0, val count: Int = 1,
    ) : Block {
        override val key get() = "row:${section.id}"
    }

    data class TabTitles(val group: String, val tabs: List<PlacedSection>, val selected: Int) : Block {
        override val key get() = "tabs:$group"
    }

    /** Variables that only exist in this row or tab. */
    data class SectionVariables(val section: PlacedSection) : Block {
        override val key get() = "variables:${section.id}"
    }
}

/** As high as its content is, instead of scrolling. */
internal val PanelType.growsFreely: Boolean get() = hugsContent && maxHeight == Dp.Infinity

internal fun PlacedSection.isOpen(collapsed: Map<String, Boolean>): Boolean = hideHeader || !(collapsed[id] ?: isCollapsed)

/** The place of the selected one among [tabs]. */
internal fun selectedTab(tabs: List<PlacedSection>, selected: Map<String, String>): Int =
    tabs.firstOrNull()?.let { first -> tabs.indexOfFirst { it.id == selected[first.id] } }?.coerceAtLeast(0) ?: 0

/** The panels in reading order that aren't in a closed row or another tab. */
internal fun Placed.openPanels(collapsed: Map<String, Boolean>, tabs: Map<String, String>): List<PlacedPanel> = when (this) {
    is Placed.Grid, is Placed.Auto -> allPanels()
    is Placed.Rows -> rows.filter { it.isOpen(collapsed) }.flatMap { it.content.openPanels(collapsed, tabs) }
    is Placed.Tabs -> this.tabs.getOrNull(selectedTab(this.tabs, tabs))?.content?.openPanels(collapsed, tabs).orEmpty()
}

/** Every row that can be closed, at any depth. */
internal fun Placed.rows(): List<PlacedSection> = when (this) {
    is Placed.Grid, is Placed.Auto -> emptyList()
    is Placed.Rows -> rows.flatMap { listOfNotNull(it.takeIf { r -> !r.hideHeader }) + it.content.rows() }
    is Placed.Tabs -> tabs.flatMap { it.content.rows() }
}

internal fun arrangeBlocks(
    layout: Placed, room: Room, collapsed: Map<String, Boolean>, tabs: Map<String, String>, hidden: Set<String> = emptySet(),
): List<Block> {
    val blocks = ArrayList<Block>()
    fun add(content: Placed, depth: Int) {
        when (content) {
            is Placed.Grid -> blocks += Packer(room).grid(content.panels.filter { it.id !in hidden })
            is Placed.Auto -> blocks += Packer(room).auto(content.copy(panels = content.panels.filter { it.id !in hidden }))
            is Placed.Rows -> content.rows.forEach { row ->
                val isOpen = row.isOpen(collapsed)
                if (!row.hideHeader) blocks += Block.RowTitle(row, isOpen, row.content.allPanels().count { it.id !in hidden }, depth)
                if (isOpen) {
                    if (row.variables.isNotEmpty()) blocks += Block.SectionVariables(row)
                    add(row.content, depth + 1)
                }
            }
            is Placed.Tabs -> if (content.tabs.isNotEmpty()) {
                val selected = selectedTab(content.tabs, tabs)
                val tab = content.tabs[selected]
                blocks += Block.TabTitles(content.tabs.first().id, content.tabs, selected)
                if (tab.variables.isNotEmpty()) blocks += Block.SectionVariables(tab)
                add(tab.content, depth + 1)
            }
        }
    }
    add(layout, 0)
    // The list would crash if two items had the same key.
    return groupClosedRows(blocks).distinctBy { it.key }
}

private fun groupClosedRows(blocks: List<Block>): List<Block> {
    val out = ArrayList<Block>(blocks.size)
    var i = 0
    while (i < blocks.size) {
        val first = blocks[i]
        var end = i
        while (first is Block.RowTitle && !first.isOpen && (blocks.getOrNull(end) as? Block.RowTitle)?.let { !it.isOpen && it.depth == first.depth } == true) end++
        if (end - i < 2) {
            out += first
            i++
        } else {
            for (n in i until end) out += (blocks[n] as Block.RowTitle).copy(index = n - i, count = end - i)
            i = end
        }
    }
    return out
}

/** Places the panels of one grid. */
private class Packer(private val room: Room) {
    private val gap = room.gap
    private val text = 1 + (room.fontScale - 1) * 0.5f

    private fun type(p: PlacedPanel) = PANEL_TYPES[p.panel.type] ?: UNKNOWN

    fun grid(panels: List<PlacedPanel>): List<Block> {
        val sorted = panels.filter { it.w > 0 && it.h > 0 }.sortedWith(compareBy({ it.y }, { it.x }))
        if (room.isNarrow) return flow(sorted)
        return bands(sorted).flatMap { band -> if (band.all { width(it) >= minWidth(it) }) listOf(asOnTheWeb(band)) else flow(band) }
    }

    fun auto(content: Placed.Auto): List<Block> {
        val most = content.maxColumns.coerceIn(1, 24)
        if (room.isNarrow) {
            // The same rules as for a grid, as if it was laid out on a large screen.
            return flow(
                content.panels.mapIndexed { i, p -> p.copy(
                    x = i % most * (24 / most), y = i / most, w = 24 / most, h = (content.rowHeight + 8) / 38,
                ) },
            )
        }
        val columns = ((room.width + gap) / (content.minColumnWidth.dp.coerceAtLeast(120.dp) + gap)).toInt().coerceIn(1, most)
        val width = (room.width - gap * (columns - 1)) / columns
        val height = content.rowHeight.dp.coerceIn(80.dp, 1000.dp)
        return content.panels.chunked(columns).map { row -> block(row.mapIndexed { i, p -> Cell(p, (width + gap) * i, 0.dp, width, height) }) }
    }

    private fun width(p: PlacedPanel): Dp = (room.width + gap) * (p.w / 24f) - gap

    /** Narrower than this, it can't be read. */
    private fun minWidth(p: PlacedPanel): Dp {
        val type = type(p)
        return when {
            type.canShareRow -> 104.dp * room.fontScale
            p.panel.type == "text" -> 160.dp
            type.isFullBleed -> 260.dp * text
            else -> 232.dp * text
        }.coerceAtMostWidth()
    }

    private fun Dp.coerceAtMostWidth() = min(this, room.width)

    /** Parts of the grid that no panel reaches out of. Each is an item of its own, so that long dashboards stay lazy. */
    private fun bands(panels: List<PlacedPanel>): List<List<PlacedPanel>> {
        val bands = ArrayList<MutableList<PlacedPanel>>()
        var bottom = Int.MIN_VALUE
        panels.forEach { p ->
            if (p.y >= bottom) bands += mutableListOf<PlacedPanel>()
            bands.last() += p
            bottom = maxOf(bottom, p.y + p.h)
        }
        return bands
    }

    /** The proportions of the web page, only higher when something would be too low to read. */
    private fun asOnTheWeb(band: List<PlacedPanel>): Block {
        if (band.size == 1 && type(band[0]).growsFreely) return row(band)
        val top = band.minOf { it.y }
        val unit = band.maxOf { p ->
            val type = type(p)
            val least = when {
                p.panel.type == "text" -> 0.dp
                type.canShareRow -> (if (p.panel.title.isBlank()) 64.dp else 88.dp) * text
                p.panel.type !in PANEL_TYPES -> 184.dp * text
                else -> 160.dp * text
            }
            (least + gap) / p.h
        }.coerceIn(room.unit, room.unit * 1.6f)
        return block(band.map { p -> Cell(p, (room.width + gap) * (p.x / 24f), unit * (p.y - top), width(p), unit * p.h - gap) })
    }

    /** Rows without holes, in reading order. What is small stands side by side, everything else gets the whole width of a phone. */
    private fun flow(sorted: List<PlacedPanel>): List<Block> {
        val panels = gatherSmall(sorted)
        val out = ArrayList<Block>()
        var i = 0
        while (i < panels.size) {
            var end = i + 1
            if (canShare(panels[i])) while (end < panels.size && canShare(panels[end])) end++
            out += pack(panels.subList(i, end)).map(::row)
            i = end
        }
        return out
    }

    private fun canShare(p: PlacedPanel) = !room.isNarrow || type(p).canShareRow && p.w <= 12

    /** Moves small panels that stand beside a tall one next to each other, instead of one before it and the rest behind. */
    private fun gatherSmall(sorted: List<PlacedPanel>): List<PlacedPanel> {
        val out = ArrayList<PlacedPanel>(sorted.size)
        /** Where the last run of small panels ends in [out]. */
        var end = -1
        sorted.forEach { p ->
            if (type(p).canShareRow && p.w <= 12) {
                val skipped = if (end < 0) null else out.subList(end, out.size)
                if (skipped != null && skipped.all { it.y + it.h > p.y }) out.add(end++, p) else {
                    out += p
                    end = out.size
                }
            } else {
                out += p
            }
        }
        return out
    }

    /** The part of the row a panel would like to have. */
    private fun share(p: PlacedPanel): Float = when {
        !room.isNarrow -> maxOf(p.w / 24f, minWidth(p) / room.width)
        !canShare(p) -> 1f
        p.w <= 3 -> 1 / 3f
        else -> 0.5f
    }.coerceAtMost(1f)

    private fun height(p: PlacedPanel): Dp {
        val type = type(p)
        // The title comes on top of it.
        if (type.ratio != null && room.isNarrow) return (room.width / type.ratio(p.panel, p.w, p.h) + 44.dp).coerceIn(type.minHeight, type.maxHeight)
        // With more width, less height will do.
        val least = (if (room.isNarrow) type.minHeight else minOf(type.minHeight, 200.dp)) * text
        // Only a number, without its trend.
        val isPlain = p.panel.type == "stat" && p.panel.options.text("graphMode") == "none"
        val most = if (isPlain) 124.dp * text else type.maxHeight
        return (room.unit.coerceAtLeast(38.dp) * p.h - 8.dp).coerceIn(least, most.coerceAtLeast(least))
    }

    /** Splits a run of panels into full rows: neither squeezed, nor stretched, nor of very different heights. */
    private fun pack(run: List<PlacedPanel>): List<List<PlacedPanel>> {
        if (run.size == 1) return listOf(run)
        val best = FloatArray(run.size + 1) { Float.MAX_VALUE }
        val from = IntArray(run.size + 1)
        best[0] = 0f
        for (end in 1..run.size) {
            var wanted = 0f
            var least = -gap
            for (start in end - 1 downTo maxOf(0, end - 8)) {
                wanted += share(run[start])
                least += minWidth(run[start]) + gap
                if (end - start > 1 && least > room.width) break
                val row = run.subList(start, end)
                val tallest = row.maxOf { height(it).value }
                val uneven = row.sumOf { 1.0 - height(it).value / tallest }.toFloat() / row.size
                val deviation = 1 - wanted
                val cost = best[start] + deviation * deviation * (if (deviation < 0) 0.6f else 1f) + uneven * 0.4f +
                    // Prefers to break where the web page does.
                    (if (start > 0 && run[start].y == run[start - 1].y) 0.02f else 0f)
                if (cost < best[end]) {
                    best[end] = cost
                    from[end] = start
                }
            }
        }
        val rows = ArrayList<List<PlacedPanel>>()
        var end = run.size
        while (end > 0) {
            rows += run.subList(from[end], end)
            end = from[end]
        }
        return rows.asReversed()
    }

    private fun row(panels: List<PlacedPanel>): Block {
        if (panels.size == 1 && type(panels[0]).growsFreely) return block(listOf(Cell(panels[0], 0.dp, 0.dp, room.width, Dp.Unspecified)))
        val space = room.width - gap * (panels.size - 1)
        // What is narrow isn't tall either, or a gauge would hang in an empty tower.
        val most = if (panels.size > 1 && room.isNarrow) maxOf(
            panels.maxOf { type(it).minHeight * text }, 110.dp * text + space / panels.size * 0.3f,
        ) else Dp.Infinity
        val height = minOf(panels.maxOf { height(it) }, most)
        // Side by side on a phone, all are as wide as each other: it looks calmer.
        val shares = panels.map { if (room.isNarrow) 1f else share(it) }
        val sum = shares.sum()
        var x = 0.dp
        return block(panels.mapIndexed { i, p ->
            val width = space * (shares[i] / sum)
            Cell(p, x, 0.dp, width, height).also { x += width + gap }
        })
    }

    private fun block(cells: List<Cell>) = Block.Panels(
        "panels:${cells.first().placed.id}", cells,
        if (cells.all { it.height.isSpecified }) cells.fold(0.dp) { h, c -> max(h, c.y + c.height) } else Dp.Unspecified,
    )

    private companion object {
        /** For panels that only Grafana's own page can show. */
        val UNKNOWN = PanelType(minHeight = 184.dp, maxHeight = 184.dp) { _, _ -> }
    }
}
