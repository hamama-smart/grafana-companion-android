package io.github.yogevm15.grafana.dashboard.panels.table

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import kotlin.math.ceil
import kotlin.math.roundToInt

internal val CELL_PADDING = 10.dp

/** In front of the first column and behind the last, to line up with the title of the card. */
internal val EDGE_PADDING = 16.dp
internal val ARROW_ROOM = 18.dp
internal val FILTER_ROOM = 28.dp
internal val PILL_PADDING = 8.dp
internal val PILL_GAP = 4.dp

/** The text styles of a table, and how wide texts are in them. */
class TableType(val measurer: TextMeasurer, val density: Density, val body: TextStyle, val mono: TextStyle, val header: TextStyle, val label: TextStyle) {
    fun width(text: String, style: TextStyle = body): Int =
        if (text.isEmpty()) 0 else ceil(measurer.measure(text.take(MAX_MEASURED), style, softWrap = false, maxLines = 1).multiParagraph.intrinsics.maxIntrinsicWidth).toInt()

    fun height(text: AnnotatedString, style: TextStyle, width: Int, maxLines: Int): Int =
        measurer.measure(text, style, maxLines = maxLines, constraints = Constraints(maxWidth = width.coerceAtLeast(1))).size.height

    fun lineHeight(style: TextStyle = body): Dp = with(density) { style.lineHeight.toDp() }
    fun px(dp: Dp): Int = with(density) { dp.roundToPx() }

    /** Limits for texts grow with large fonts, but not without end. */
    fun textPx(dp: Dp): Int = px(dp * density.fontScale.coerceIn(1f, 1.5f))

    fun style(look: CellLook): TextStyle = if (look == CellLook.Json) mono else body
}

private const val MAX_MEASURED = 120

/** Which rows to look at for the widths, so that a long table is ready as fast as a short one. */
internal fun sampleRows(count: Int, limit: Int): IntArray {
    if (count <= limit) return IntArray(count) { it }
    val first = limit / 2
    return IntArray(limit) { i -> if (i < first) i else ((i - first).toLong() * (count - 1) / (limit - first - 1)).toInt() }
}

/** How wide a column wants to be, and the room its values need next to a gauge or a small chart. In px. */
class NaturalWidth(val cell: Int, val value: Int = 0)

internal fun naturalWidth(column: TableColumn, count: Int, type: TableType, footer: List<FooterLine>?): NaturalWidth {
    val sample = sampleRows(count, SAMPLE)
    fun widest(limit: Int = Int.MAX_VALUE, texts: (Int) -> String): Int =
        sample.map(texts).distinct().sortedByDescending { it.length }.take(CANDIDATES).maxOfOrNull { type.width(it, type.style(column.look)) }?.coerceAtMost(limit) ?: 0

    val cap = type.textPx(240.dp)
    var value = 0
    val content = when (val look = column.look) {
        is CellLook.Gauge -> {
            value = if (look.hasValue) widest(type.textPx(120.dp)) { column.value(it).full } else 0
            type.px(88.dp) + value
        }
        is CellLook.Spark -> {
            value = if (look.hasValue) widest(type.textPx(120.dp)) { column.value(it).full } else 0
            type.px(112.dp) + value
        }
        CellLook.Pills -> sample.map { row -> column.pills(row).map { it.text } }.distinct().sortedByDescending { p -> p.sumOf { it.length + 3 } }.take(CANDIDATES)
            .maxOfOrNull { pills -> pills.sumOf { type.width(it, type.label) + type.px(PILL_PADDING * 2 + PILL_GAP) } }?.coerceAtMost(cap) ?: 0
        is CellLook.Picture -> type.px(28.dp) + widest(type.textPx(140.dp)) { pictureLabel(look, column.value(it).full) }
        CellLook.Links -> sample.map { row -> column.field.links(row) }.maxOfOrNull { links -> links.sumOf { type.width(it.title.ifEmpty { it.url }) + type.px(16.dp) } }?.coerceAtMost(cap) ?: 0
        else -> widest(if (column.wraps) cap * 5 / 6 else cap) { column.text(it) }
    }
    val room = (if (column.isSortable) type.px(ARROW_ROOM) else 0) + if (column.isFilterable) type.px(FILTER_ROOM) else 0
    val title = when {
        !column.hasHeader -> 0
        // Two or three lines of words are as wide as the longest of them, or a part of all.
        column.wrapsHeader -> maxOf(column.name.split(' ').maxOf { type.width(it, type.header) }, type.width(column.name, type.header) / 3)
        else -> type.width(column.name, type.header)
    }.coerceAtMost(type.textPx(150.dp))
    val below = footer.orEmpty().maxOfOrNull { line ->
        line.value?.let { type.width(it) + type.width(line.name, type.label).coerceAtMost(type.textPx(72.dp)) + type.px(8.dp) } ?: 0
    }?.coerceAtMost(type.textPx(200.dp)) ?: 0
    return NaturalWidth(maxOf(content, title + room, below, type.px(28.dp)) + type.px(CELL_PADDING * 2), value)
}

private const val SAMPLE = 120
private const val CANDIDATES = 4

/** The width of every column in px: as the dashboard says or as the content wants, sharing out the room that's left. */
internal fun fitColumns(columns: List<TableColumn>, natural: List<NaturalWidth>, available: Int, density: Density): IntArray {
    fun px(dp: Float) = with(density) { dp.dp.roundToPx() }
    val edge = with(density) { (EDGE_PADDING - CELL_PADDING).roundToPx() }
    // Widths were chosen for a computer's screen; no column may push all others off a phone's.
    val most = (available * 0.75f).toInt().coerceAtLeast(px(120f))
    val fixed = BooleanArray(columns.size) { columns[it].width != null }
    val widths = IntArray(columns.size) { i ->
        val column = columns[i]
        val wanted = column.width?.let { px(it) } ?: maxOf(natural[i].cell, minOf(column.minWidth?.let { px(it) } ?: 0, px(200f)))
        wanted.coerceIn(minOf(px(40f), most), most) + (if (i == 0) edge else 0) + (if (i == columns.lastIndex) edge else 0)
    }
    val spare = available - widths.sum()
    if (spare > 0) {
        val stretchable = widths.indices.filter { !fixed[it] }.ifEmpty { widths.indices.toList() }
        val weights = stretchable.map { i -> widths[i].toDouble() * if (columns[i].look is CellLook.Gauge || columns[i].look is CellLook.Spark) 2 else 1 }
        var left = spare
        stretchable.forEachIndexed { n, i ->
            val part = if (n == stretchable.lastIndex) left else (spare * weights[n] / weights.sum()).toInt()
            widths[i] += part
            left -= part
        }
    } else if (spare < 0) {
        // Rather shorten the longest texts than scroll sideways for a small rest.
        val shrinkable = widths.indices.filter { !fixed[it] && isText(columns[it]) }
        val least = shrinkable.associateWith { maxOf(px(120f), widths[it] * 3 / 5).coerceAtMost(widths[it]) }
        fun cut(level: Int) = shrinkable.sumOf { (widths[it] - maxOf(level, least.getValue(it))).coerceAtLeast(0) }
        if (cut(0) >= -spare) {
            var level = 0
            var above = most * 2
            while (above - level > 1) {
                val middle = (level + above) / 2
                if (cut(middle) >= -spare) level = middle else above = middle
            }
            shrinkable.forEach { widths[it] = minOf(widths[it], maxOf(level, least.getValue(it))) }
            // The last pixel or two.
            widths[shrinkable.maxBy { widths[it] }] += (available - widths.sum()).coerceAtLeast(0)
        } else {
            // It scrolls anyway: no text hides what is next to it.
            shrinkable.forEach { if (!columns[it].wraps) widths[it] = minOf(widths[it], maxOf(px(120f), available / 2)) }
            // When a column happens to end at the edge nothing would show that there are more, so the next one peeks out.
            val ends = widths.runningReduce(Int::plus)
            val last = ends.indexOfLast { it <= available + px(8f) }
            val lack = if (last in 0 until widths.lastIndex) ends[last] - available + px(48f) else 0
            if (lack > 0) (0..last).filter { it in shrinkable && widths[it] - lack >= px(120f) }.maxByOrNull { widths[it] }?.let { widths[it] -= lack }
        }
    }
    return widths
}

private fun isText(column: TableColumn) = column.align != CellAlign.END && column.field.type != FieldType.TIME && when (column.look) {
    is CellLook.Gauge, is CellLook.Spark -> false
    else -> true
}

/** How far a table is scrolled sideways. All its rows move together. */
@Stable
class SidewaysScroll {
    var offset by mutableFloatStateOf(0f)
        private set
    var max by mutableIntStateOf(0)
        private set

    fun limit(to: Int) {
        max = to
        if (offset > to) offset = to.toFloat()
    }

    val state = ScrollableState { delta ->
        val before = offset
        offset = (before + delta).coerceIn(0f, max.toFloat())
        offset - before
    }
}

/** Where the columns are. */
@Stable
class Grid(val columns: List<TableColumn>, val natural: List<NaturalWidth>, val widths: IntArray, val viewport: Int, val pinned: Int, val scroll: SidewaysScroll) {
    /** Where each column starts, and the end of the last. */
    private val starts = widths.runningFold(0, Int::plus).toIntArray()
    val pinnedWidth: Int = starts[pinned]

    /** How far it can be scrolled. */
    val overflow: Int = (starts.last() - viewport).coerceAtLeast(0)
    fun start(column: Int): Int = starts[column]

    /** The columns that aren't pinned and are on the screen: only those exist. */
    val visible: IntRange by derivedStateOf { visibleAt(scroll.offset) }

    internal fun visibleAt(offset: Float): IntRange {
        val from = pinnedWidth + offset.toInt()
        val to = offset.toInt() + viewport
        val first = starts.binarySearch(from).let { if (it >= 0) it else -it - 2 }.coerceIn(pinned, widths.size)
        val last = starts.binarySearch(to).let { if (it >= 0) it - 1 else -it - 2 }.coerceAtMost(widths.size - 1)
        return first..last
    }

    companion object {
        fun of(columns: List<TableColumn>, natural: List<NaturalWidth>, viewport: Int, pinned: Int, scroll: SidewaysScroll, density: Density): Grid {
            val widths = fitColumns(columns, natural, viewport, density)
            val total = widths.sum()
            var count = 0
            if (total > viewport && pinned > 0) {
                // At least half of the room stays for what moves.
                widths[0] = widths[0].coerceAtMost((viewport * 0.45f).toInt())
                var width = 0
                while (count < minOf(pinned, columns.size - 1) && width + widths[count] <= viewport / 2) width += widths[count++]
            }
            return Grid(columns, natural, widths, viewport, count, scroll)
        }
    }
}

/** One row of cells: the pinned ones, and next to them the others, moved by [Grid.scroll]. */
@Composable
internal fun CellStrip(grid: Grid, modifier: Modifier = Modifier, cell: @Composable (column: Int) -> Unit) {
    val density = LocalDensity.current
    Row(modifier) {
        for (i in 0 until grid.pinned) key(i) {
            Box(Modifier.width(with(density) { grid.widths[i].toDp() }).fillMaxHeight()) { cell(i) }
        }
        Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
            val visible = grid.visible
            Layout(
                content = { for (i in visible) key(i) { Box(propagateMinConstraints = true) { cell(i) } } },
                modifier = Modifier.fillMaxSize(),
            ) { measurables, constraints ->
                val placeables = measurables.mapIndexed { n, m -> m.measure(Constraints.fixed(grid.widths[visible.first + n], constraints.maxHeight)) }
                layout(constraints.maxWidth, constraints.maxHeight) {
                    // Each in its own layer, so that they only move. One layer for all would lose shortened texts beyond its edge.
                    val moved = grid.pinnedWidth + grid.scroll.offset.roundToInt()
                    placeables.forEachIndexed { n, p -> p.placeRelativeWithLayer(grid.start(visible.first + n) - moved, 0) }
                }
            }
        }
    }
}
