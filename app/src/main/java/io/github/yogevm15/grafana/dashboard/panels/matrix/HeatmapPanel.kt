package io.github.yogevm15.grafana.dashboard.panels.matrix

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.chart.axisLabels
import io.github.yogevm15.grafana.assistant.ui.chart.fullTime
import io.github.yogevm15.grafana.assistant.ui.chart.timeRange
import io.github.yogevm15.grafana.dashboard.chart.Diamond
import io.github.yogevm15.grafana.dashboard.chart.Mark
import io.github.yogevm15.grafana.dashboard.chart.OpenMarks
import io.github.yogevm15.grafana.dashboard.chart.drawDiamonds
import io.github.yogevm15.grafana.dashboard.chart.marksOf
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import org.json.JSONObject

/** How often values fall into buckets over time, as colored cells. */
@Composable
fun HeatmapPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val heat = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, options, props.window, props.isDark) {
        heatGrid(props.frames, options, props.window)?.let { Heat(it, options, props.isDark) }
    } ?: return
    val picked = rememberPicked<TouchedCell>(props, heat)
    val isMine by remember(props.cursor, props.id) { derivedStateOf { props.cursor.source == props.id || !heat.grid.isTime } }
    val openMarks = remember { OpenMarks() }
    val description = stringResource(R.string.dash_matrix_heatmap_description, heat.format(heat.range.min), heat.format(heat.range.max))
    Column(modifier.semantics { contentDescription = description }) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Cells(heat, props, { picked.now?.takeIf { isMine } }, picked, openMarks, Modifier.fillMaxSize())
            }
            openMarks.Card(props.zone, props.host) { heat.formatBucket(it) }
            val now = picked.now
            if (now != null && isMine && options.obj("tooltip")?.text("mode") != "none") CellTip(heat, now, props) {
                picked.close()
                props.cursor.leave(props.id)
            }
        }
        if (options.obj("legend")?.optBoolean("show", true) != false) {
            ColorBar(
                heat.colors, heat.format(heat.range.min), heat.format(heat.range.max), Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp),
                marked = { picked.now?.takeIf { isMine }?.let { heat.part(heat.grid.value(it.column, it.row)) } },
            )
        }
    }
}

private data class TouchedCell(val column: Int, val row: Int, val at: Offset)

/** Everything about the picture that doesn't depend on its size. */
private class Heat(val grid: HeatGrid, val options: JSONObject, isDark: Boolean) {
    val range = HeatRange(options, grid)
    val palette = heatPalette(options.obj("color"), isDark)
    val colors = palette.map { Color(it) }
    private val cellFormat = options.obj("cellValues").let { o ->
        val unit = o?.text("unit")
        val decimals = o?.opt("decimals").asDouble()?.toInt()
        ValueFormat(unit ?: grid.valueConfig.unit ?: "short", decimals ?: grid.valueConfig.decimals)
    }

    fun format(v: Double): String = cellFormat.format(v)

    /** A value on the vertical axis, unlike [format], which is for how often there was one. */
    fun formatBucket(v: Double): String = heatAxis(grid, options).let { ValueFormat(it.unit ?: "short", it.decimals).format(v) }
    fun color(v: Double): Color = colors[range.step(v, palette.size)]
    /** Where on the color bar a value is. */
    fun part(v: Double): Float = if (range.max > range.min) ((v - range.min) / (range.max - range.min)).coerceIn(0.0, 1.0).toFloat() else 1f
}

/** The vertical axis: a scale for the edges of the buckets, and what to write where. */
private class HeatAxis(val scale: NumberScale, val isReversed: Boolean, val labels: List<Pair<Double, String>>, val unit: String?, val decimals: Int?)

private fun heatAxis(grid: HeatGrid, options: JSONObject): HeatAxis {
    val axis = options.obj("yAxis")
    val isReversed = axis?.optBoolean("reverse") == true
    val unit = axis?.text("unit")
    val decimals = axis?.opt("decimals").asDouble()?.toInt()
    if (grid.names != null) {
        val labels = grid.names.mapIndexed { i, name -> (if (grid.bound == Bound.UPPER) i + 1.0 else if (grid.bound == Bound.LOWER) i.toDouble() else i + 0.5) to name }
        return HeatAxis(NumberScale(0.0, grid.rows.toDouble()), isReversed, if (grid.lowest != null) listOf(0.0 to grid.lowest) + labels else labels, unit, decimals)
    }
    var min = grid.lows.first()
    var max = grid.highs.maxOrNull() ?: 1.0
    val from = axis?.opt("min").asDouble()
    val to = axis?.opt("max").asDouble()
    if (grid.log > 0) {
        val base = grid.log.toDouble()
        fun power(v: Double, up: Boolean) = base.pow((ln(v) / ln(base)).let { if (up) ceil(it - 1e-9) else floor(it + 1e-9) })
        if (min <= 0) min = (grid.lows.firstOrNull { it > 0 } ?: 1.0) / base
        if (from != null && from > 0) min = power(from, false)
        if (to != null && to > 0) max = power(to, true)
    } else {
        min = from ?: min
        max = to ?: max
    }
    return HeatAxis(NumberScale(min, if (max > min) max else min + 1, grid.log), isReversed, emptyList(), unit, decimals)
}

/** Where everything is, in pixels. */
private class HeatLayout(
    val plot: Rect, val from: Double, val to: Double, val axis: HeatAxis,
    val yLabels: List<Pair<Float, TextLayoutResult>>, val xLabels: List<AxisLabel>, val isRight: Boolean,
    val marks: List<Mark> = emptyList(), val diamonds: List<Diamond> = emptyList(),
) {
    fun x(v: Double): Float = plot.left + plot.width * ((v - from) / (to - from)).coerceIn(-10.0, 11.0).toFloat()
    fun y(v: Double): Float = axis.scale.at(v).let { if (axis.isReversed) plot.top + plot.height * it else plot.bottom - plot.height * it }

    fun cellAt(at: Offset, grid: HeatGrid): Pair<Int, Int>? {
        if (plot.width < 1 || plot.height < 1) return null
        val v = from + (at.x.coerceIn(plot.left, plot.right - 0.5f) - plot.left) / plot.width.toDouble() * (to - from)
        val part = ((at.y.coerceIn(plot.top + 0.5f, plot.bottom - 0.5f) - plot.top) / plot.height).let { if (axis.isReversed) it else 1 - it }
        val w = axis.scale.valueAt(part)
        val column = grid.lefts.binarySearch(v).let { if (it >= 0) it else -it - 2 }.takeIf { it >= 0 && v <= grid.rights[it] } ?: return null
        val row = (0 until grid.rows).firstOrNull { w >= grid.lows[it] && w < grid.highs[it] } ?: return null
        return column to row
    }
}

private fun CacheDrawScope.layOut(heat: Heat, props: PanelProps, measurer: TextMeasurer, style: TextStyle): HeatLayout {
    val grid = heat.grid
    val axis = heatAxis(grid, heat.options)
    val from = if (grid.isTime) props.window.from.toDouble() else grid.lefts.first()
    val to = if (grid.isTime && props.window.span > 0) props.window.to.toDouble() else grid.rights.last()
    val lineHeight = measurer.measure("0", style).size.height
    val placement = heat.options.obj("yAxis")?.text("axisPlacement")
    val top = lineHeight / 2f
    val bottom = (size.height - lineHeight - 6.dp.toPx()).coerceAtLeast(top + 1)
    val all = if (grid.names != null) axis.labels
    else axis.scale.labels(((bottom - top) / (lineHeight * 1.6f)).toInt().coerceIn(2, 8), axis.unit, axis.decimals).map { it.value to it.label }
    // Every second one goes until the rest have room.
    var labels = if (placement == "hidden") emptyList() else all
    while (labels.size > 2 && (bottom - top) / (labels.size - 1) < lineHeight * 1.3f) labels = labels.filterIndexed { i, _ -> i % 2 == 0 }
    val widest = Constraints(maxWidth = (size.width * 0.3f).roundToInt().coerceAtLeast(0))
    val measured = labels.map { (v, text) -> v to measurer.measure(text, style, TextOverflow.Ellipsis, maxLines = 1, constraints = widest) }
    val room = if (measured.isEmpty()) 0f else measured.maxOf { it.second.size.width } + 8.dp.toPx()
    val isRight = placement == "right"
    val plot = Rect(if (isRight) 0f else room, top, maxOf(if (isRight) size.width - room else size.width, room + 1), bottom)
    val scaled = HeatLayout(plot, from, if (to > from) to else from + 1, axis, emptyList(), emptyList(), isRight)
    val xLabels = if (grid.isTime) timeAxis(measurer, style, from.toLong(), scaled.to.toLong(), props.zone, plot.left, plot.right, 20.dp.toPx()) else {
        // Buckets of plain numbers are few or round, so their own values make the best labels.
        val count = (plot.width / 48.dp.toPx()).toInt().coerceAtLeast(2)
        val ticks = if (grid.bound == Bound.MIDDLE && grid.columns <= count) grid.lefts.indices.map { (grid.lefts[it] + grid.rights[it]) / 2 }
        else NumberScale(from, scaled.to).ticks(count, null)
        spread(ticks.zip(axisLabels(ticks, null, null)) { v, text -> AxisLabel(scaled.x(v), measurer.measure(text, style, maxLines = 1)) }, 6.dp.toPx())
    }
    val marks = if (grid.isTime) marksOf(props.annotations, from, scaled.to, props.isDark) else emptyList()
    val diamonds = if (!grid.isTime) emptyList() else props.exemplars.filter { it.time >= from && it.time <= scaled.to }.mapNotNull { e ->
        val value = e.exemplar!!.value
        // Buckets with names go by the first one the value fits into.
        val at = if (grid.names == null) value else grid.names.indexOfFirst { name -> name.toDoubleOrNull()?.let { it >= value } ?: ("Inf" in name) }.takeIf { it >= 0 }?.let { it + 0.5 }
        at?.let { Diamond(e, Offset(scaled.x(e.time.toDouble()), scaled.y(it).coerceIn(plot.top, plot.bottom)), style.color) }
    }
    return HeatLayout(
        plot, from, scaled.to, axis, measured.map { (v, text) -> scaled.y(v) to text }.filter { it.first in plot.top - 1..plot.bottom + 1 }, xLabels, isRight,
        marks, diamonds,
    )
}

@Composable
private fun Cells(heat: Heat, props: PanelProps, touched: () -> TouchedCell?, picked: Picked<TouchedCell>, openMarks: OpenMarks, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(32)
    val style = axisStyle()
    val reveal = rememberReveal()
    val density = LocalDensity.current
    val grid = heat.grid
    val options = heat.options
    /** Written while drawing, read by touches. */
    val shown = remember { arrayOfNulls<HeatLayout>(1) }
    val current by rememberUpdatedState(heat to props)

    fun find(at: Offset): TouchedCell? {
        val (h, _) = current
        val (column, row) = shown[0]?.cellAt(at, h.grid) ?: return null
        return if (h.range.isShown(h.grid.value(column, row))) TouchedCell(column, row, at) else null
    }
    fun point(at: Offset, cell: TouchedCell?) {
        val (h, p) = current
        picked.pick(cell)
        if (!h.grid.isTime) return
        val layout = shown[0] ?: return
        val t = if (cell != null) (h.grid.lefts[cell.column] + h.grid.rights[cell.column]) / 2
        else layout.from + ((at.x - layout.plot.left) / layout.plot.width).coerceIn(0f, 1f) * (layout.to - layout.from)
        p.cursor.point(p.id, t.toLong().coerceIn(p.window.from, maxOf(p.window.from, p.window.to)))
    }
    Spacer(
        modifier.pointing(
            onTap = onTap@{ at ->
                val layout = shown[0]
                if (layout != null && openMarks.tap(at, layout.marks, layout.plot, with(density) { 24.dp.toPx() }, layout.diamonds, layout::x)) {
                    picked.pick(null)
                    return@onTap current.second.cursor.leave(current.second.id)
                }
                val cell = find(at)
                val before = picked.recent()
                if (cell == null || before != null && before.column == cell.column && before.row == cell.row) {
                    picked.pick(null)
                    current.second.cursor.leave(current.second.id)
                } else {
                    point(at, cell)
                    val links = cellLinks(current.first, cell).filter { it.oneClick }
                    if (links.isNotEmpty()) current.second.host.openLinks(current.second.panel.title, links.take(1))
                }
            },
            onPoint = { at ->
                val before = touched()
                val cell = find(at)
                point(at, cell)
                cell != null && (before == null || before.column != cell.column || before.row != cell.row)
            },
        ).drawWithCache {
            val layout = layOut(heat, props, measurer, style)
            shown[0] = layout
            val plot = layout.plot
            val gap = (options.opt("cellGap").asDouble() ?: 1.0).coerceIn(0.0, 25.0).toFloat().dp.toPx()
            val columns = edges(grid.lefts, grid.rights, gap, layout::x)
            val rows = edges(grid.lows, grid.highs, gap, layout::y)
            val cell = Size(columns.smallest(), rows.smallest())
            val radius = (options.opt("cellRadius").asDouble()?.toFloat() ?: if (cell.minDimension > 14.dp.toPx()) 2f else 0f).dp.toPx().coerceAtMost(cell.minDimension / 2)
            // Rounded corners need cells that can be seen, and of those there are never many.
            val isFew = cell.minDimension >= 5 && grid.columns * grid.rows <= 6000
            val picture = if (isFew) null else picture(heat, columns, rows, plot)
            val numbers = if (isFew) cellTexts(heat, options, cell, measurer, style) else null
            onDrawBehind {
                val grey = scheme.outlineVariant.copy(alpha = 0.5f)
                for ((y, text) in layout.yLabels) {
                    drawLine(grey, Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx())
                    drawText(text, topLeft = Offset(if (layout.isRight) plot.right + 8.dp.toPx() else plot.left - 8.dp.toPx() - text.size.width, y - text.size.height / 2f))
                }
                for (l in layout.xLabels) drawLine(grey, Offset(l.at, plot.top), Offset(l.at, plot.bottom), 1.dp.toPx())
                drawAxisLabels(layout.xLabels, plot.bottom + 6.dp.toPx())
                val visible = reveal()
                clipRect(plot.left, plot.top, plot.left + plot.width * visible, plot.bottom) {
                    if (picture != null) drawImage(picture, dstOffset = IntOffset(plot.left.roundToInt(), plot.top.roundToInt()), filterQuality = FilterQuality.None)
                    else for (c in 0 until grid.columns) for (r in 0 until grid.rows) {
                        val v = grid.value(c, r)
                        if (!heat.range.isShown(v)) continue
                        val topLeft = Offset(columns.start[c], rows.start[r])
                        val size = Size(columns.end[c] - topLeft.x, rows.end[r] - topLeft.y)
                        val color = heat.color(v)
                        if (radius > 0) drawRoundRect(color, topLeft, size, CornerRadius(radius)) else drawRect(color, topLeft, size)
                        val text = numbers?.get(v)?.takeIf { topLeft.x >= plot.left && columns.end[c] <= plot.right } ?: continue
                        drawText(text, color.readable(scheme.surfaceContainerLow), Offset(topLeft.x + (size.width - text.size.width) / 2, topLeft.y + (size.height - text.size.height) / 2))
                    }
                    if (grid.isTime) drawAnnotations(layout.marks, plot.bottom, { layout.x(it.toDouble()) }, plot.left, plot.right)
                    drawDiamonds(layout.diamonds, scheme.surfaceContainerLow)
                    val mine = touched()
                    if (mine != null && mine.column < grid.columns && mine.row < grid.rows) {
                        val outline = 2.dp.toPx()
                        val topLeft = Offset(columns.start[mine.column] - outline / 2, rows.start[mine.row] - outline / 2)
                        val size = Size(columns.end[mine.column] + outline / 2 - topLeft.x, rows.end[mine.row] + outline / 2 - topLeft.y)
                        drawRoundRect(scheme.surfaceContainerLow, topLeft, size, CornerRadius(radius + outline / 2), Stroke(outline * 2))
                        drawRoundRect(scheme.onSurface, topLeft, size, CornerRadius(radius + outline / 2), Stroke(outline))
                    } else if (grid.isTime) {
                        val t = props.cursor.shownIn(props.id) ?: return@clipRect
                        val x = layout.x(t.toDouble())
                        drawLine(scheme.onSurface.copy(alpha = 0.7f), Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
                    }
                }
            }
        },
    )
}

/** Pixels from which to which something goes, on whole ones so edges are sharp. */
private class Edges(val start: FloatArray, val end: FloatArray) {
    fun smallest(): Float = start.indices.minOfOrNull { end[it] - start[it] } ?: 0f
}

private fun edges(from: DoubleArray, to: DoubleArray, gap: Float, place: (Double) -> Float): Edges {
    val start = FloatArray(from.size)
    val end = FloatArray(from.size)
    for (i in from.indices) {
        val a = place(from[i])
        val b = place(to[i])
        val low = minOf(a, b)
        val high = maxOf(a, b)
        // Small cells keep most of their size.
        val between = if (high - low < 3) 0f else minOf(gap, (high - low) / 4).roundToInt().toFloat()
        start[i] = floor(low + 0.5f)
        end[i] = maxOf(floor(high + 0.5f) - between, start[i] + 1)
    }
    return Edges(start, end)
}

/** Paints many cells pixel by pixel. Where several share one, the highest value wins, so nothing rare gets lost. */
private fun picture(heat: Heat, columns: Edges, rows: Edges, plot: Rect): ImageBitmap {
    val width = plot.width.roundToInt().coerceAtLeast(1)
    val height = plot.height.roundToInt().coerceAtLeast(1)
    val left = plot.left.roundToInt()
    val top = plot.top.roundToInt()
    val grid = heat.grid
    val steps = heat.palette.size
    val found = ShortArray(width * height) { -1 }
    for (c in 0 until grid.columns) {
        val x0 = (columns.start[c].toInt() - left).coerceAtLeast(0)
        val x1 = (columns.end[c].toInt() - left).coerceAtMost(width)
        if (x0 >= x1) continue
        for (r in 0 until grid.rows) {
            val v = grid.value(c, r)
            if (!heat.range.isShown(v)) continue
            val step = heat.range.step(v, steps).toShort()
            for (y in (rows.start[r].toInt() - top).coerceAtLeast(0) until (rows.end[r].toInt() - top).coerceAtMost(height)) {
                val line = y * width
                for (i in line + x0 until line + x1) if (found[i] < step) found[i] = step
            }
        }
    }
    val pixels = IntArray(found.size) { if (found[it] < 0) 0 else heat.palette[found[it].toInt()] }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** The number of every cell, or null when they don't all fit. */
private fun cellTexts(heat: Heat, options: JSONObject, cell: Size, measurer: TextMeasurer, style: TextStyle): Map<Double, TextLayoutResult>? {
    val mode = options.text("showValue") ?: "auto"
    if (mode == "never" || cell.width < 16 || cell.height < 16) return null
    val texts = heat.grid.values.filter(heat.range::isShown).distinct().take(2000).associateWith { measurer.measure(heat.format(it), style, maxLines = 1) }
    return texts.takeIf { mode == "always" || texts.values.all { it.size.width <= cell.width * 0.9f && it.size.height <= cell.height * 0.9f } }
}

/** What a data source linked the number in a cell to. */
private fun cellLinks(heat: Heat, cell: TouchedCell): List<ResolvedLink> {
    val source = heat.grid.sourceRows.getOrNull(cell.column)?.takeIf { it >= 0 } ?: return emptyList()
    return heat.grid.fields.getOrNull(cell.row)?.links(source).orEmpty()
}

private fun bucketName(heat: Heat, row: Int, options: JSONObject): String {
    val grid = heat.grid
    val names = grid.names
    if (names != null) return when (grid.bound) {
        Bound.UPPER -> "${if (row == 0) grid.lowest.orEmpty() else names[row - 1]} – ${names[row]}"
        Bound.LOWER -> if (row + 1 < names.size) "${names[row]} – ${names[row + 1]}" else "≥ ${names[row]}"
        Bound.MIDDLE -> names[row]
    }
    val axis = options.obj("yAxis")
    val format = ValueFormat(axis?.text("unit") ?: "short", axis?.opt("decimals").asDouble()?.toInt())
    return "${format.format(grid.lows[row])} – ${format.format(grid.highs[row])}"
}

@Composable
private fun CellTip(heat: Heat, cell: TouchedCell, props: PanelProps, onClose: () -> Unit) {
    val grid = heat.grid
    if (cell.column >= grid.columns || cell.row >= grid.rows) return
    val options = heat.options
    val from = grid.lefts[cell.column]
    val to = grid.rights[cell.column]
    val title = when {
        !grid.isTime -> if (grid.bound == Bound.MIDDLE) ValueFormat(null).format((from + to) / 2) else "${ValueFormat(null).format(from)} – ${ValueFormat(null).format(to)}"
        to - from < 60_000 -> fullTime(to.toLong(), 0, props.zone)
        else -> timeRange(from.toLong(), to.toLong(), props.zone)
    }
    val tooltip = options.obj("tooltip")
    val rows = if (tooltip?.text("mode") == "multi") (grid.rows - 1 downTo 0).filter { heat.range.isShown(grid.value(cell.column, it)) } else listOf(cell.row)
    val most = if (props.isExpanded) 12 else 5
    val first = (rows.indexOf(cell.row) - most / 2).coerceIn(0, (rows.size - most).coerceAtLeast(0))
    val tips = rows.drop(first).take(most).map { r ->
        val v = grid.value(cell.column, r)
        TooltipRow(bucketName(heat, r, options), heat.format(v), heat.color(v), isEmphasized = rows.size > 1 && r == cell.row)
    }
    val links = remember(heat, cell.column, cell.row) { cellLinks(heat, cell) }
    val hasHistogram = tooltip?.optBoolean("yHistogram") == true && grid.rows > 2
    Tip(
        title, tips, cell.at, onClose, links, { props.host.openLinks(bucketName(heat, cell.row, options), links) }, (rows.size - most).coerceAtLeast(0),
        extra = if (!hasHistogram) null else ({
            val values = remember(heat, cell.column) { DoubleArray(grid.rows) { grid.value(cell.column, it) } }
            ColumnHistogram(values, cell.row, remember(values) { values.map { heat.color(it) } })
        }),
    )
}
