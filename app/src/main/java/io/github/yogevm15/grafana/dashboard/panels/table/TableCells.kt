package io.github.yogevm15.grafana.dashboard.panels.table

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.ui.markdown.Inline
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What all cells of a table share. */
@Immutable
class TableStyle(val type: TableType, val colors: ColorScheme, val isDark: Boolean, val window: TimeWindow, val host: PanelHost) {
    val surface: Color get() = colors.surfaceContainerLow
}

/** A color for text on top of [fill]. White while it can be read, as on the web. */
internal fun textOn(fill: Color): Color = if (fill.luminance() > 0.26f) Color(0xFF1B1B1F) else Color.White

/** [color], moved towards the color of text until it can be read on [surface]. */
internal fun readable(color: Color, surface: Color, text: Color): Color {
    var result = color.compositeOver(surface)
    repeat(8) {
        val a = result.luminance() + 0.05f
        val b = surface.luminance() + 0.05f
        if (maxOf(a, b) / minOf(a, b) >= 3.2f) return result
        result = lerp(result, text, 0.15f)
    }
    return result
}

/** Where the gradient of a tile begins. */
private fun shadeOf(color: Color, isDark: Boolean): Color =
    lerp(color, if (isDark) Color.Black else Color.White, if (isDark) 0.22f else 0.2f).copy(alpha = color.alpha)

/** The background of a cell or a whole row in the color of a value. */
internal fun DrawScope.drawTile(color: Color, isGradient: Boolean, isDark: Boolean, start: Dp = 2.dp, end: Dp = 2.dp) {
    val (left, right) = if (layoutDirection == LayoutDirection.Ltr) start.toPx() to end.toPx() else end.toPx() to start.toPx()
    val size = Size((size.width - left - right).coerceAtLeast(0f), (size.height - 4.dp.toPx()).coerceAtLeast(0f))
    val topLeft = Offset(left, 2.dp.toPx())
    val radius = CornerRadius(8.dp.toPx())
    if (!isGradient) return drawRoundRect(color, topLeft, size, radius)
    drawRoundRect(Brush.linearGradient(listOf(shadeOf(color, isDark), color), topLeft, Offset(topLeft.x + size.width, topLeft.y + size.height)), topLeft, size, radius)
}

internal fun fillOf(column: TableColumn, row: Int): Color? =
    if (column.look is CellLook.Filled) column.field.at(row).color.takeIf { it != Color.Unspecified && it.alpha > 0.01f } else null

/** One cell of a row that is [height] high. [rowFill] is the color behind the whole row, when there's one. */
@Composable
internal fun TableCell(grid: Grid, index: Int, row: Int, style: TableStyle, rowFill: Color?, height: Dp) {
    val column = grid.columns[index]
    val look = column.look
    val isFirst = index == 0
    val isLast = index == grid.columns.lastIndex
    val fill = remember(column, row) { fillOf(column, row) }?.takeIf { !(look as CellLook.Filled).fillsRow }
    val links = remember(column, row) { if (look == CellLook.Links) emptyList() else column.field.links(row) }
    val behind = fill ?: rowFill
    fun lines(each: Dp) = if (column.wraps) ((height - ROW_PADDING) / each).roundToInt().coerceAtLeast(1) else 1
    val lines = lines(style.type.lineHeight(style.type.style(look)))
    val isGradient = grid.columns.any { it.look is CellLook.Filled && it.look.isGradient && (it === column || rowFill != null) }
    val plain = if (behind == null) style.colors.onSurface
    else textOn((if (isGradient) lerp(behind, shadeOf(behind, style.isDark), 0.5f) else behind).compositeOver(style.surface))
    val room = Modifier.padding(start = if (isFirst) EDGE_PADDING else CELL_PADDING, end = if (isLast) EDGE_PADDING else CELL_PADDING)
    val tile = if (fill == null) Modifier else Modifier.drawBehind {
        drawTile(fill, (look as CellLook.Filled).isGradient, style.isDark, if (isFirst) 8.dp else 2.dp, if (isLast) 8.dp else 2.dp)
    }
    val tap = if (links.isEmpty()) Modifier
    else Modifier.clickable(role = Role.Button) { style.host.openLinks(column.text(row).ifEmpty { column.title }, links) }
    Box(tile.then(tap).then(room).fillMaxSize(), contentAlignment = column.align.box) {
        // What has a color of its own is only underlined.
        val linked = if (links.isEmpty()) null else if (behind == null && look != CellLook.ColoredText) style.colors.primary else Color.Unspecified
        when (look) {
            is CellLook.Gauge -> GaugeCell(column, look, row, grid.natural[index].value, style)
            is CellLook.Spark -> SparkCell(column, look, row, grid.natural[index].value, style)
            CellLook.Pills -> PillCell(column, row, style, lines(pillHeight(style.type)))
            is CellLook.Picture -> PictureCell(column, look, row, style, linked)
            CellLook.Links -> LinksCell(column, row, style)
            CellLook.Rich -> {
                val text = remember(column, row, style) { richText(column.field.at(row).full.take(MAX_TEXT), style.colors) }
                CellText(text, column, plain, style, lines)
            }
            else -> {
                val value = remember(column, row) { if (look == CellLook.Json) null else column.value(row) }
                val color = when {
                    look == CellLook.ColoredText && value != null && value.color != Color.Unspecified ->
                        if (behind == null) readable(value.color, style.surface, style.colors.onSurface) else plain
                    linked != null -> linked.takeOrElse { plain }
                    else -> plain
                }
                CellText(AnnotatedString((value?.full?.trim() ?: column.text(row)).take(MAX_TEXT)), column, color, style, lines, isUnderlined = linked == Color.Unspecified, isStrong = behind != null)
            }
        }
    }
}

private val CellAlign.box: Alignment
    get() = when (this) {
        CellAlign.START -> Alignment.CenterStart
        CellAlign.CENTER -> Alignment.Center
        CellAlign.END -> Alignment.CenterEnd
    }

/** The side a text stands on, whichever way its own words run. */
@Composable
internal fun textAlign(align: CellAlign): TextAlign {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return when (align) {
        CellAlign.CENTER -> TextAlign.Center
        CellAlign.START -> if (isRtl) TextAlign.Right else TextAlign.Left
        CellAlign.END -> if (isRtl) TextAlign.Left else TextAlign.Right
    }
}

@Composable
private fun CellText(text: AnnotatedString, column: TableColumn, color: Color, style: TableStyle, lines: Int = 1, isUnderlined: Boolean = false, isStrong: Boolean = false) {
    if (text.isEmpty()) return
    BasicText(
        text,
        style = style.type.style(column.look).copy(
            color = color, textAlign = textAlign(column.align),
            textDecoration = if (isUnderlined) TextDecoration.Underline else null,
            fontWeight = if (isStrong) FontWeight.Medium else null,
        ),
        overflow = TextOverflow.Ellipsis,
        softWrap = column.wraps,
        maxLines = lines,
    )
}

/** More than this is for the sheet with the whole row. */
private const val MAX_LINES = 8

/** No cell shows more letters. Some hold a whole file, and laying that out for each row would stop the scrolling. */
private const val MAX_TEXT = 4000
private const val MAX_PILLS = 200

/** What can't be seen at first doesn't make rows much higher. */
private const val MAX_LINES_ASIDE = 3

/** Above and below wrapped text, together. */
internal val ROW_PADDING = 16.dp

private fun pillHeight(type: TableType): Dp = type.lineHeight(type.label) + 6.dp + PILL_GAP

/** The words of a Markdown text. */
internal fun richText(text: String, colors: ColorScheme): AnnotatedString = buildAnnotatedString {
    fun add(nodes: List<Inline>) {
        for (n in nodes) when (n) {
            is Inline.Text -> append(n.text)
            is Inline.Code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceContainerHighest)) { append(n.text) }
            is Inline.Strong -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { add(n.children) }
            is Inline.Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { add(n.children) }
            is Inline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { add(n.children) }
            is Inline.Link -> withStyle(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)) { add(n.children) }
        }
    }
    paragraphs(text).forEachIndexed { i, line ->
        if (i > 0) append('\n')
        add(line)
    }
}

/** How high a row must be for its wrapped texts, in px. 0 when it has none. */
internal fun wrappedHeight(grid: Grid, row: Int, style: TableStyle): Int = grid.columns.indices.filter { grid.columns[it].wraps }.maxOfOrNull { i ->
    val column = grid.columns[i]
    val type = style.type
    val last = grid.columns.lastIndex
    val sides = (if (i == 0) EDGE_PADDING else CELL_PADDING) + if (i == last) EDGE_PADDING else CELL_PADDING
    val width = grid.widths[i] - type.px(sides)
    val most = if (grid.start(i) < grid.viewport) MAX_LINES else MAX_LINES_ASIDE
    when (column.look) {
        CellLook.Pills -> {
            var lines = 1
            var used = 0
            column.pills(row).take(MAX_PILLS).forEach { pill ->
                val pillWidth = (type.width(pill.text, type.label) + type.px(PILL_PADDING * 2)).coerceAtMost(width)
                if (used > 0 && used + pillWidth > width) {
                    lines++
                    used = 0
                }
                used += pillWidth + type.px(PILL_GAP)
            }
            lines.coerceAtMost(most) * type.px(pillHeight(type))
        }
        CellLook.Rich -> type.height(richText(column.field.at(row).full.take(MAX_TEXT), style.colors), type.body, width, most)
        is CellLook.Gauge, is CellLook.Spark, is CellLook.Picture, CellLook.Links -> 0
        else -> type.height(AnnotatedString(column.text(row).take(MAX_TEXT)), type.style(column.look), width, most)
    }
} ?: 0

/** The value next to a gauge or a small chart, as wide in every row. */
@Composable
private fun SideValue(text: String, width: Int, color: Color, style: TableStyle, align: CellAlign) {
    BasicText(
        text, Modifier.width(with(LocalDensity.current) { width.toDp() }),
        style = style.type.body.copy(color = color, textAlign = textAlign(align)), maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun GaugeCell(column: TableColumn, look: CellLook.Gauge, row: Int, valueWidth: Int, style: TableStyle) {
    val value = remember(column, row) { column.value(row) }
    if (value.numeric.isNaN()) return CellText(AnnotatedString(value.full), column, style.colors.onSurface, style)
    val fraction by animateFloatAsState(column.fraction(value.numeric), MaterialTheme.motionScheme.defaultSpatialSpec(), label = "gauge")
    val color = value.color.takeOrElse { style.colors.primary }
    val scale = remember(column, style) { column.scale.map { it.takeOrElse { style.colors.primary } } }
    val track = style.colors.surfaceContainerHighest
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        val bar = Modifier.weight(1f).height(if (look.mode == GaugeMode.LCD) 18.dp else 10.dp)
        Spacer(
            when (look.mode) {
                GaugeMode.LCD -> bar.drawBehind {
                    val step = 7.dp.toPx()
                    val gap = 2.dp.toPx()
                    val count = ((size.width + gap) / step).toInt().coerceAtLeast(1)
                    val width = (size.width + gap) / count - gap
                    val lit = (fraction * count).roundToInt()
                    for (i in 0 until count) {
                        val x = i * (width + gap)
                        val own = scale[(i + 0.5f).div(count).times(scale.lastIndex).roundToInt()]
                        drawRoundRect(
                            if (i < lit) own else own.copy(alpha = own.alpha * 0.16f),
                            Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x - width else x, 0f), Size(width, size.height), CornerRadius(1.5.dp.toPx()),
                        )
                    }
                }
                else -> bar.drawWithCache {
                    val radius = CornerRadius(size.height / 2)
                    val isRtl = layoutDirection == LayoutDirection.Rtl
                    val whole = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), radius)) }
                    val colors = if (isRtl) scale.asReversed() else scale
                    val brush = if (look.mode == GaugeMode.GRADIENT && scale.distinct().size > 1) Brush.horizontalGradient(colors) else null
                    onDrawBehind {
                        drawPath(whole, track)
                        val width = (size.width * fraction.coerceIn(0f, 1f)).let { if (it > 0) it.coerceAtLeast(size.height) else it }
                        val topLeft = Offset(if (isRtl) size.width - width else 0f, 0f)
                        clipPath(whole) {
                            if (brush != null) drawRoundRect(brush, topLeft, Size(width, size.height), radius) else drawRoundRect(color, topLeft, Size(width, size.height), radius)
                        }
                    }
                }
            },
        )
        if (look.hasValue) {
            val text = if (look.hasColoredValue) readable(color, style.surface, style.colors.onSurface) else style.colors.onSurface
            SideValue(value.full, valueWidth, text, style, CellAlign.END)
        }
    }
}

@Composable
private fun SparkCell(column: TableColumn, look: CellLook.Spark, row: Int, valueWidth: Int, style: TableStyle) {
    val trend = remember(column, row) { trendOf(column.field.field.values.getOrNull(row)) }
    val value = remember(column, row) { column.value(row) }
    if (trend == null || trend.values.none { it.isFinite() }) {
        return CellText(AnnotatedString(column.field.config.noValue ?: value.full), column, style.colors.onSurfaceVariant, style)
    }
    val color = value.color.takeOrElse { column.field.color }.takeOrElse { style.colors.primary }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Spacer(Modifier.weight(1f).height(28.dp).drawWithCache {
            val chart = sparkGeometry(trend, look, size, style.window, column.field.config.min, column.field.config.max, density)
            val stroke = Stroke(look.lineWidth.coerceAtLeast(1.5f).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val fill = Brush.verticalGradient(listOf(color.copy(alpha = (look.fill * 1.6f).coerceAtMost(1f) * color.alpha), color.copy(alpha = look.fill * 0.15f * color.alpha)))
            onDrawBehind {
                chart.area?.let { if (look.fill > 0) drawPath(it, fill) }
                chart.line?.let { drawPath(it, color, style = stroke) }
                chart.shapes?.let { drawPath(it, color) }
            }
        })
        if (look.hasValue) SideValue(value.full, valueWidth, style.colors.onSurface, style, CellAlign.END)
    }
}

/** What a small chart is drawn with, in px. Time always runs from left to right. */
internal class SparkGeometry(val line: Path? = null, val area: Path? = null, /** Bars and dots. */ val shapes: Path? = null)

internal fun sparkGeometry(trend: Trend, look: CellLook.Spark, size: Size, window: TimeWindow, configMin: Double?, configMax: Double?, density: Float): SparkGeometry {
    if (size.width <= 0 || size.height <= 0) return SparkGeometry()
    val values = trend.values
    val finite = values.filter { it.isFinite() }
    if (finite.isEmpty()) return SparkGeometry()
    var min = configMin ?: finite.min()
    var max = configMax ?: finite.max()
    if (max <= min) {
        // A flat line runs through the middle.
        min -= 1
        max = min + 2
    }
    val times = trend.times?.takeIf { t -> t.size == values.size && t.isNotEmpty() && t.last() > t.first() }
    // The time range of the dashboard when the data lies in it, so that all rows can be compared.
    val step = times?.let { (it.last() - it.first()) / (it.size - 1).coerceAtLeast(1) } ?: 0
    val from = times?.let { if (window.span > 0 && it.first() >= window.from - step && it.last() <= window.to + step) window.from else it.first() } ?: 0
    val to = times?.let { if (window.span > 0 && it.first() >= window.from - step && it.last() <= window.to + step) window.to else it.last() } ?: 0
    val inset = maxOf(look.lineWidth.coerceAtLeast(1.5f), if (look.style == SparkStyle.POINTS) look.pointSize else 0f) * density / 2 + density
    fun x(i: Int): Float {
        val part = if (times != null && to > from) (times[i] - from).toDouble() / (to - from) else i.toDouble() / (values.size - 1).coerceAtLeast(1)
        return (inset + part.coerceIn(0.0, 1.0) * (size.width - 2 * inset)).toFloat()
    }
    fun y(v: Double) = (inset + (1 - ((v - min) / (max - min)).coerceIn(0.0, 1.0)) * (size.height - 2 * inset)).toFloat()

    // The lowest and highest point of every pixel say all that can be seen.
    val points = if (values.size <= size.width * 2) values.indices.toList() else buildList {
        val perBucket = values.size / size.width.coerceAtLeast(1f)
        var start = 0
        while (start < values.size) {
            val end = (start + perBucket).toInt().coerceIn(start + 1, values.size)
            val bucket = (start until end).filter { values[it].isFinite() }
            if (bucket.isEmpty()) add(start) else setOf(bucket.minBy { values[it] }, bucket.maxBy { values[it] }).sorted().forEach { add(it) }
            start = end
        }
    }
    val base = y(min.coerceAtLeast(0.0).coerceAtMost(max))
    return when (look.style) {
        SparkStyle.POINTS -> SparkGeometry(shapes = Path().apply {
            val r = look.pointSize.coerceAtLeast(2.5f) * density / 2
            points.forEach { if (values[it].isFinite()) addOval(Rect(Offset(x(it), y(values[it])), r)) }
        })
        SparkStyle.BARS -> SparkGeometry(shapes = Path().apply {
            val wide = ((size.width - 2 * inset) / points.size * 0.7f).coerceAtLeast(density)
            points.forEach {
                if (!values[it].isFinite()) return@forEach
                val top = y(values[it])
                val middle = x(it).coerceIn(wide / 2, (size.width - wide / 2).coerceAtLeast(wide / 2))
                val radius = CornerRadius((wide / 3).coerceAtMost(2 * density))
                val low = if (min >= 0 || max <= 0) size.height else base
                addRoundRect(RoundRect(Rect(middle - wide / 2, minOf(top, low - density), middle + wide / 2, maxOf(top, low)), radius))
            }
        })
        SparkStyle.LINE -> {
            val line = Path()
            val area = Path()
            val dots = Path()
            var startY = 0f
            var startX = Float.NaN
            var lastX = 0f
            fun close() {
                if (startX.isNaN()) return
                // A lone point between gaps still shows.
                if (lastX == startX) dots.addOval(Rect(Offset(startX, startY), 1.5f * density))
                area.lineTo(lastX, size.height)
                area.lineTo(startX, size.height)
                area.close()
                startX = Float.NaN
            }
            points.forEach { i ->
                val v = values[i]
                if (!v.isFinite()) return@forEach close()
                val px = x(i)
                val py = y(v)
                if (startX.isNaN()) {
                    startX = px
                    startY = py
                    line.moveTo(px, py)
                    area.moveTo(px, py)
                } else {
                    line.lineTo(px, py)
                    area.lineTo(px, py)
                }
                lastX = px
            }
            close()
            SparkGeometry(line, area, dots)
        }
    }
}

@Composable
private fun PillCell(column: TableColumn, row: Int, style: TableStyle, lines: Int) {
    val pills = remember(column, row) { column.pills(row) }
    if (column.wraps) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(PILL_GAP), verticalArrangement = Arrangement.spacedBy(PILL_GAP), maxLines = lines) {
            pills.take(MAX_PILLS).forEach { PillView(it, style) }
        }
    } else {
        PillRow(pills, style)
    }
}

/** As many as fit, and how many more there are. */
@Composable
private fun PillRow(pills: List<Pill>, style: TableStyle) {
    val density = LocalDensity.current
    BoxWithConstraints {
        val room = constraints.maxWidth
        val shown = remember(pills, room, style) {
            val gap = with(density) { PILL_GAP.roundToPx() }
            var used = 0
            var count = 0
            for ((i, pill) in pills.withIndex()) {
                val width = style.type.width(pill.text, style.type.label) + with(density) { (PILL_PADDING * 2).roundToPx() }
                val rest = pills.size - i - 1
                val more = if (rest > 0) gap + style.type.width("+$rest", style.type.label) else 0
                if (count > 0 && used + width + more > room) break
                used += width + gap
                count++
            }
            count
        }
        Row(horizontalArrangement = Arrangement.spacedBy(PILL_GAP), verticalAlignment = Alignment.CenterVertically) {
            pills.take(shown).forEachIndexed { i, pill -> PillView(pill, style, if (i == 0) Modifier.weight(1f, fill = false) else Modifier) }
            if (shown < pills.size) BasicText("+${pills.size - shown}", style = style.type.label.copy(color = style.colors.onSurfaceVariant, textDirection = TextDirection.Ltr), maxLines = 1)
        }
    }
}

/** A tint of [color] that also shows when it's nearly the color of the card. */
private fun pillFill(color: Color, style: TableStyle): Color {
    var fill = color.copy(alpha = color.alpha * if (style.isDark) 0.28f else 0.24f + 0.4f * color.luminance()).compositeOver(style.surface)
    val surface = style.surface.luminance() + 0.05f
    repeat(6) {
        val own = fill.luminance() + 0.05f
        if (maxOf(own, surface) / minOf(own, surface) >= 1.2f) return fill
        fill = lerp(fill, style.colors.onSurface, 0.05f)
    }
    return fill
}

@Composable
internal fun PillView(pill: Pill, style: TableStyle, modifier: Modifier = Modifier) {
    val back = remember(pill, style) { pillFill(pill.color, style) }
    BasicText(
        pill.text.ifEmpty { " " }, modifier.background(back, CircleShape).padding(horizontal = PILL_PADDING, vertical = 3.dp),
        style = style.type.label.copy(color = lerp(pill.color.copy(alpha = 1f), style.colors.onSurface, if (style.isDark) 0.7f else 0.75f)),
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

internal fun pictureLabel(look: CellLook.Picture, url: String): String = when {
    url.isEmpty() -> ""
    look.alt != null -> look.alt
    url.startsWith("data:") -> ""
    else -> fileName(url)
}

/** Pictures that are part of the data are shown. Others only by name: this app never calls on foreign servers by itself. */
@Composable
private fun PictureCell(column: TableColumn, look: CellLook.Picture, row: Int, style: TableStyle, linked: Color?) {
    val url = remember(column, row) { column.value(row).full }
    if (url.isEmpty()) return
    val picture by produceState<ImageBitmap?>(null, url) { value = if (url.startsWith("data:image/")) withContext(Dispatchers.Default) { decode(url) } else null }
    val label = pictureLabel(look, url)
    val open = if (linked != null || !url.startsWith("http")) Modifier
    else Modifier.clickable(role = Role.Button) { style.host.openLinks(label, listOf(ResolvedLink(label, url, opensOutside = true))) }
    Row(open.fillMaxHeight(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        val shown = picture
        if (shown != null) Image(shown, look.alt, Modifier.fillMaxHeight().padding(vertical = 4.dp).clip(MaterialTheme.shapes.extraSmall))
        else {
            Icon(Icons.Outlined.Image, null, Modifier.size(20.dp), tint = style.colors.onSurfaceVariant)
            BasicText(label, style = style.type.body.copy(color = style.colors.primary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun decode(url: String): ImageBitmap? = try {
    if (";base64," !in url || url.length > MAX_PICTURE) null
    else Base64.decode(url.substringAfter(','), Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
} catch (_: IllegalArgumentException) {
    null
}

private const val MAX_PICTURE = 2_000_000

@Composable
private fun LinksCell(column: TableColumn, row: Int, style: TableStyle) {
    val links = remember(column, row) { column.field.links(row) }
    Row(Modifier.fillMaxHeight(), Arrangement.spacedBy(16.dp)) {
        links.forEach { link ->
            BasicText(
                link.title.ifEmpty { link.url },
                Modifier.weight(1f, fill = false).clickable(role = Role.Button) { style.host.openLinks(link.title, listOf(link)) }.fillMaxHeight().wrapContentHeight(),
                style = style.type.body.copy(color = style.colors.primary), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
