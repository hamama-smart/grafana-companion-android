package io.github.yogevm15.grafana.dashboard.panels.matrix

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.chart.fullTime
import io.github.yogevm15.grafana.assistant.ui.chart.timeRange
import io.github.yogevm15.grafana.dashboard.chart.ChartLegend
import io.github.yogevm15.grafana.dashboard.chart.LegendItem
import io.github.yogevm15.grafana.dashboard.chart.OpenMarks
import io.github.yogevm15.grafana.dashboard.chart.marksOf
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.isolate
import io.github.yogevm15.grafana.dashboard.chart.toggle
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

/** Which stretch of which row is touched, and where the finger is. */
private data class Touched(val row: Int, val index: Int, val at: Offset)

/** Where time is on the screen, the same for all rows. */
private class TimeAxis(val from: Long, val to: Long, val left: Float, val right: Float) {
    fun x(t: Long): Float = left + (right - left) * ((t - from).toDouble() / (to - from)).toFloat()
    fun time(x: Float): Long = from + (((x - left) / (right - left)).coerceIn(0f, 1f).toDouble() * (to - from)).toLong()
}

/** Rows of colored bars over one time axis, for [StateTimelinePanel] and [StatusHistoryPanel]. Scrolls when there are many. */
@Composable
internal fun TimelineChart(timeline: Timeline, props: PanelProps, isSamples: Boolean, modifier: Modifier = Modifier) {
    if (timeline.rows.isEmpty()) return
    val options = props.panel.options
    val legend = remember(options) { LegendOptions.of(options) }
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    val names = remember(timeline) { timeline.rows.take(5).joinToString { it.name } }
    val zone = props.zone
    val description = stringResource(
        if (isSamples) R.string.dash_matrix_history_description else R.string.dash_matrix_timeline_description, timeRange(props.window.from, props.window.to, zone), names,
    )
    PanelWithLegend(modifier.semantics { contentDescription = description }) { most ->
        Rows(timeline, props, isSamples, { hidden }, Modifier.weight(1f).fillMaxWidth())
        if (legend.isShown && timeline.legend.isNotEmpty()) {
            ChartLegend(
                timeline.legend.map { (name, color) -> LegendItem(name, color, isHidden = name in hidden) }, legend,
                onIsolate = { hidden = isolate(it, timeline.legend.map { l -> l.first }, hidden) }, onToggle = { hidden = toggle(it, hidden) },
                modifier = Modifier.padding(top = 4.dp), maxHeight = most,
            )
        }
        if (legend.isShown && timeline.bar != null) ColorBar(timeline.bar, timeline.barFrom, timeline.barTo, Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Rows(timeline: Timeline, props: PanelProps, isSamples: Boolean, hidden: () -> Set<String>, modifier: Modifier) = BoxWithConstraints(modifier) {
    val options = props.panel.options
    val scheme = MaterialTheme.colorScheme
    val rows = timeline.rows
    val measurer = rememberTextMeasurer(64)
    val nameStyle = MaterialTheme.typography.labelMedium.copy(color = scheme.onSurfaceVariant, textDirection = TextDirection.ContentOrLtr)
    val timeStyle = axisStyle()
    val barStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum", textDirection = TextDirection.ContentOrLtr)
    val density = LocalDensity.current
    val width = constraints.maxWidth.toFloat()
    val height = constraints.maxHeight.toFloat()

    val layout = remember(timeline, props.window, constraints, density, nameStyle, timeStyle) {
        with(density) {
            // Enough to know the widest one, without measuring thousands.
            val widest = rows.map { it.name }.distinct().sortedByDescending { it.length }.take(8).maxOf { measurer.measure(it, nameStyle, maxLines = 1).size.width }
            val nameHeight = measurer.measure("Ag", nameStyle).size.height
            val timeHeight = measurer.measure("00:00", timeStyle).size.height
            val isWide = width >= 560.dp.toPx()
            // Long names would leave no room for the bars on a phone.
            val isBeside = isWide || widest <= width * 0.22f
            val names = if (isBeside) minOf(widest.toFloat(), width * 0.3f) else 0f
            val left = if (isBeside) names + 10.dp.toPx() else 0f
            val step = if (isSamples) timeline.step else 0L
            // Boxes at both ends of the range are whole.
            val first = if (isSamples) rows.minOf { it.starts.firstOrNull() ?: Long.MAX_VALUE } else Long.MAX_VALUE
            val last = if (isSamples) rows.maxOf { it.ends.lastOrNull() ?: Long.MIN_VALUE } else Long.MIN_VALUE
            val from = maxOf(minOf(props.window.from, first), props.window.from - step)
            val to = minOf(maxOf(props.window.to, last), props.window.to + step)
            val axis = TimeAxis(from, maxOf(to, from + 1), left, width)
            val foot = timeHeight + 8.dp.toPx()
            val above = if (isBeside) 0f else nameHeight + 3.dp.toPx()
            val room = (height - foot).coerceAtLeast(1f)
            val least = above + maxOf((if (isBeside) 24 else 20).dp.toPx(), nameHeight + 4.dp.toPx()) + (if (isBeside) 4 else 6).dp.toPx()
            // The rows share all the height, but bars don't become blocks and keep close to the axis.
            val most = when (rows.size) { 1 -> 140.dp; 2 -> 96.dp; else -> 72.dp }.toPx()
            val each = maxOf(minOf(room / rows.size, above + most * 1.4f), least)
            RowLayout(axis, names, above, each, most, minOf(each * rows.size, room), foot, isBeside, least * rows.size > room + 1)
        }
    }
    val labels = remember(layout, timeStyle, props.zone) {
        with(density) { timeAxis(measurer, timeStyle, layout.axis.from, layout.axis.to, props.zone, layout.axis.left, layout.axis.right, 20.dp.toPx()) }
    }
    val texts = remember(timeline, barStyle, density) { HashMap<Pair<String, Int>, TextLayoutResult>() }
    val showValue = options.text("showValue") ?: "auto"
    val align = if (isSamples) "center" else options.text("alignValue") ?: "left"
    val rowPart = (options.opt("rowHeight").asDouble() ?: 0.9).coerceIn(0.05, 1.0).toFloat()
    val look = remember(showValue, align, rowPart, scheme, isSamples, barStyle, nameStyle, layout) {
        val texts = if (isSamples && showValue == "auto") with(density) { fitting(rows, layout.axis, barStyle, measurer, 3.dp.toPx()) } else barStyle
        BarLook(texts, showValue, align, rowPart, scheme.surfaceContainerLow, scheme.onSurface, scheme.outlineVariant.copy(alpha = 0.5f), isSamples, nameStyle)
    }

    val list = rememberLazyListState()
    val picked = remember(timeline) { Picked<Touched>() }
    /** While a held finger moves over the rows, they don't scroll with it. */
    var isHeld by remember { mutableStateOf(false) }
    val isMine by remember(props.cursor, props.id) { derivedStateOf { props.cursor.source == props.id } }
    val reveal = rememberReveal()
    val marks = remember(props.annotations, layout, props.isDark) {
        marksOf(props.annotations, layout.axis.from.toDouble(), layout.axis.to.toDouble(), props.isDark)
    }
    val openMarks = remember { OpenMarks() }
    val current by rememberUpdatedState(Triple(rows, layout, props))
    val currentMarks by rememberUpdatedState(marks)
    fun openMark(at: Offset): Boolean {
        val (_, l, _) = current
        val top = (height - l.rows - l.foot) / 2
        return openMarks.tap(at, currentMarks, Rect(l.axis.left, top, l.axis.right, top + l.rows), with(density) { 24.dp.toPx() }) { l.axis.x(it.toLong()) }
    }
    fun find(at: Offset): Touched? {
        val (all, l, _) = current
        val y = at.y - (height - l.rows - l.foot) / 2
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size } ?: return null
        val row = all.getOrNull(item.index) ?: return null
        val t = l.axis.time(at.x)
        val reach = ((l.axis.to - l.axis.from) * with(density) { 12.dp.toPx() } / (l.axis.right - l.axis.left).coerceAtLeast(1f)).toLong()
        return row.near(t, if (isSamples) maxOf(reach, timeline.step) else reach).takeIf { it >= 0 }?.let { Touched(item.index, it, at) }
    }
    fun point(at: Offset, found: Touched?) {
        val (all, l, p) = current
        picked.pick(found)
        val t = if (isSamples && found != null) all[found.row].times[found.index] else l.axis.time(at.x)
        p.cursor.point(p.id, t.coerceIn(p.window.from, maxOf(p.window.from, p.window.to)))
    }
    val direction = LocalLayoutDirection.current
    // Time runs from left to right in every language.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier.fillMaxSize().pointing(
                onTap = onTap@{ at ->
                    if (openMark(at)) {
                        picked.pick(null)
                        return@onTap current.third.cursor.leave(current.third.id)
                    }
                    val found = find(at)
                    val before = picked.recent()
                    if (found == null || before != null && before.row == found.row && before.index == found.index) {
                        picked.pick(null)
                        current.third.cursor.leave(current.third.id)
                    } else {
                        point(at, found)
                        val row = current.first[found.row]
                        val link = row.field.links(row.rows[found.index]).firstOrNull { it.oneClick }
                        if (link != null) current.third.host.openLinks(row.name, listOf(link))
                    }
                },
                onPoint = { at ->
                    val before = picked.now
                    val found = find(at)
                    point(at, found)
                    found != null && (before == null || before.row != found.row || before.index != found.index)
                },
                onHold = { isHeld = it },
            ),
        ) {
            Column(Modifier.align(Alignment.Center).fillMaxWidth()) {
                Box(Modifier.height(with(density) { layout.rows.toDp() }).fillMaxWidth()) {
                    val rowHeight = with(density) { layout.each.toDp() }
                    LazyColumn(Modifier.fillMaxSize().then(if (layout.scrolls) Modifier.fadingEnd(list, scheme.surfaceContainerLow) else Modifier), list, userScrollEnabled = layout.scrolls && !isHeld) {
                        itemsIndexed(rows) { i, row ->
                            Bars(row, layout, labels, look, measurer, texts, hidden, { picked.now?.takeIf { it.row == i && isMine }?.index ?: -1 }, reveal, Modifier.fillMaxWidth().height(rowHeight))
                        }
                    }
                }
                Spacer(
                    Modifier.fillMaxWidth().height(with(density) { layout.foot.toDp() }).drawBehind {
                        drawLine(scheme.outlineVariant, Offset(layout.axis.left, 0f), Offset(layout.axis.right, 0f), 1.dp.toPx())
                        drawAxisLabels(labels, 6.dp.toPx())
                    },
                )
            }
            Spacer(
                Modifier.align(Alignment.Center).fillMaxWidth().height(with(density) { (layout.rows + layout.foot).toDp() }).drawBehind {
                    drawAnnotations(marks, layout.rows, layout.axis::x, layout.axis.left, layout.axis.right)
                    val t = props.cursor.shownIn(props.id)?.takeIf { it in layout.axis.from..layout.axis.to } ?: return@drawBehind
                    val x = layout.axis.x(t)
                    drawLine(scheme.onSurface.copy(alpha = 0.7f), Offset(x, 0f), Offset(x, layout.rows), 1.dp.toPx())
                },
            )
            openMarks.Card(props.zone, props.host, direction)
        }
    }
    val now = picked.now
    if (now != null && isMine && options.obj("tooltip")?.text("mode") != "none") TimelineTip(timeline, now, props, isSamples) {
        picked.close()
        props.cursor.leave(props.id)
    }
}

private class RowLayout(
    val axis: TimeAxis, val names: Float, /** The height of the name above the bars, or 0. */ val above: Float, val each: Float, /** The height of the thickest bar. */ val most: Float,
    val rows: Float, val foot: Float, val isBeside: Boolean, val scrolls: Boolean,
)

private class BarLook(
    /** Null when no text fits. */ val text: TextStyle?, val showValue: String, val align: String, val rowPart: Float, val behind: Color, val mark: Color, val grid: Color, val isSamples: Boolean, val name: TextStyle,
)

/** Shows that there's more below. */
private fun Modifier.fadingEnd(list: LazyListState, behind: Color): Modifier = drawWithContent {
    drawContent()
    val height = 20.dp.toPx()
    if (list.canScrollForward) drawRect(Brush.verticalGradient(listOf(behind.copy(alpha = 0f), behind), size.height - height, size.height), Offset(0f, size.height - height), Size(size.width, height))
}

private class Bar(val left: Float, val right: Float, val index: Int, val text: TextLayoutResult?, val textAt: Offset)

@Composable
private fun Bars(
    row: StateRow, layout: RowLayout, ticks: List<AxisLabel>, look: BarLook, measurer: TextMeasurer, texts: HashMap<Pair<String, Int>, TextLayoutResult>,
    hidden: () -> Set<String>, touched: () -> Int, reveal: () -> Float, modifier: Modifier,
) {
    val custom = row.field.config.custom
    val fill = ((custom.opt("fillOpacity").asDouble() ?: 70.0) / 100).coerceIn(0.0, 1.0).toFloat()
    val border = (custom.opt("lineWidth").asDouble() ?: if (look.isSamples) 1.0 else 0.0).coerceIn(0.0, 10.0).toFloat()
    val last = row.states.lastOrNull()?.text.orEmpty()
    val description = stringResource(R.string.dash_matrix_row_description, row.name, last)
    Spacer(
        modifier.clipToBounds().semantics { contentDescription = description }.drawWithCache {
            // Below a bar there's enough room to see that the next name belongs to the next bar.
            val space = size.height - layout.above - if (layout.isBeside) 0f else 6.dp.toPx()
            val height = (minOf(space, layout.most) * look.rowPart).coerceIn(1f, (space - 2.dp.toPx()).coerceAtLeast(1f))
            // In the middle, together with the name above it.
            val nameTop = if (layout.isBeside) 0f else maxOf(0f, (space - height) / 2)
            val top = if (layout.isBeside) (space - height) / 2 else nameTop + layout.above
            val nameWidth = if (layout.isBeside) layout.names else size.width
            val name = measurer.measure(row.name, look.name, TextOverflow.MiddleEllipsis, maxLines = 1, constraints = Constraints(maxWidth = nameWidth.roundToInt().coerceAtLeast(0)))
            val gap = if (look.isSamples) 0f else 1.dp.toPx()
            val bars = pieces(row, layout.axis, gap).map { (left, right, index) ->
                val text = if (look.showValue == "never") null else barText(row.states[index], right - left, height, look, measurer, texts, this)
                val free = right - left - (text?.size?.width ?: 0)
                val x = left + when (look.align) {
                    "center" -> free / 2
                    "right" -> maxOf(free - 6.dp.toPx(), free / 2)
                    else -> minOf(6.dp.toPx(), free / 2)
                }
                Bar(left, right, index, text, Offset(x, top + (height - (text?.size?.height ?: 0)) / 2))
            }
            // Around boxes of a few pixels there would be more border than box.
            val stroke = if (bars.size > 1 && bars.sumOf { (it.right - it.left).toDouble() } / bars.size < 4) 0f else border.dp.toPx()
            onDrawBehind {
                if (layout.isBeside) drawText(name, topLeft = Offset(layout.names - name.size.width, top + (height - name.size.height) / 2)) else drawText(name, topLeft = Offset(0f, nameTop))
                // Not through the names above the bars.
                for (t in ticks) drawLine(look.grid, Offset(t.at, if (layout.isBeside) 0f else top), Offset(t.at, if (layout.isBeside) size.height else top + height), 1.dp.toPx())
                val off = hidden()
                val marked = touched()
                clipRect(layout.axis.left, 0f, layout.axis.left + (layout.axis.right - layout.axis.left) * reveal(), size.height) {
                    for (bar in bars) {
                        val state = row.states[bar.index]
                        val alpha = if (state.key != null && state.key in off) 0.12f else 1f
                        drawBar(bar, top, height, state.color, fill, stroke, alpha)
                        if (bar.text != null) drawText(bar.text, state.color.copy(alpha = state.color.alpha * fill).readable(look.behind), bar.textAt, alpha = if (alpha < 1f) 0.3f else 1f)
                    }
                    bars.firstOrNull { it.index == marked }?.let {
                        val round = CornerRadius(minOf(4.dp.toPx(), (it.right - it.left) / 2))
                        drawRoundRect(look.mark, Offset(it.left, top), Size(it.right - it.left, height), round, style = Stroke(2.dp.toPx()))
                    }
                }
            }
        },
    )
}

private fun DrawScope.drawBar(bar: Bar, top: Float, height: Float, color: Color, fill: Float, border: Float, alpha: Float) {
    val width = bar.right - bar.left
    val round = if (width < MIN_GAPPED) CornerRadius.Zero else CornerRadius(minOf(4.dp.toPx(), width / 3, height / 3))
    if (fill > 0) drawRoundRect(color, Offset(bar.left, top), Size(width, height), round, alpha = color.alpha * fill * alpha)
    if (border > 0 && width > border * 2) {
        drawRoundRect(color, Offset(bar.left + border / 2, top + border / 2), Size(width - border, height - border), round, Stroke(border), color.alpha * alpha)
    }
}

/** The size at which the texts of all boxes fit, or null when it would be too small to read: a text here and there looks like more than it is. */
private fun fitting(rows: List<StateRow>, axis: TimeAxis, style: TextStyle, measurer: TextMeasurer, padding: Float): TextStyle? {
    val first = rows.firstOrNull { it.size > 0 } ?: return style
    val width = axis.x(first.ends[0]) - axis.x(first.starts[0]) - padding
    val texts = rows.flatMapTo(HashSet()) { row -> row.states.map { it.text } }.sortedByDescending { it.length }.take(6)
    fun part(s: TextStyle) = width / (texts.maxOfOrNull { measurer.measure(it, s, maxLines = 1).size.width } ?: 1).coerceAtLeast(1)
    if (part(style) >= 1) return style
    val tight = style.copy(letterSpacing = 0.sp)
    return part(tight).takeIf { it >= 0.72f }?.let { tight.copy(fontSize = tight.fontSize * minOf(it, 1f) * 0.98f) }
}

private const val MIN_GAPPED = 4f

/** The stretches as they fit on the screen. Where many share a pixel, the longest one of them shows. */
private fun pieces(row: StateRow, axis: TimeAxis, gap: Float): List<Triple<Float, Float, Int>> {
    val pieces = ArrayList<Triple<Float, Float, Int>>()
    var longest = 0L
    for (i in 0 until row.size) {
        if (row.ends[i] < axis.from || row.starts[i] > axis.to) continue
        var left = axis.x(maxOf(row.starts[i], axis.from))
        var right = axis.x(minOf(row.ends[i], axis.to))
        if (right - left < MIN_GAPPED && i + 1 < row.size) {
            // Gaps and edges between pixels would only make the colors pale.
            val next = axis.x(row.starts[i + 1])
            if (next - right < 1.5f) { left = left.roundToInt().toFloat(); right = next.roundToInt().toFloat() }
        }
        val length = row.ends[i] - row.starts[i]
        val before = pieces.lastOrNull()
        if (right - left < 1.5f && before != null && left < before.first + 1.5f && before.second - before.first <= 2f) {
            pieces[pieces.lastIndex] = Triple(before.first, maxOf(before.second, right), if (length > longest) i else before.third)
            longest = maxOf(longest, length)
            continue
        }
        // Neighbours keep a hairline between them while they're wide enough for it.
        val isNext = i + 1 < row.size && row.starts[i + 1] <= row.ends[i]
        pieces += Triple(left, maxOf(left + 1.5f, if (isNext && right - left > 4 * gap) right - gap else right), i)
        longest = length
    }
    return pieces
}

private const val SMALL = 0.78f

/** The text of a state, shortened when that still says something, or null when there's no room. */
private fun barText(
    state: State, width: Float, height: Float, look: BarLook, measurer: TextMeasurer, texts: HashMap<Pair<String, Int>, TextLayoutResult>,
    density: Density,
): TextLayoutResult? = with(density) {
    if (look.text == null || state.text.isEmpty() || width < 8.dp.toPx()) return null
    val room = (width - (if (look.isSamples) 3 else 6).dp.toPx()).toInt()
    val whole = texts.getOrPut(state.text to 0) { measurer.measure(state.text, look.text, maxLines = 1) }
    if (whole.size.height > height && look.showValue != "always") return null
    if (whole.size.width <= room) return whole
    if (state.isNumber) return null
    // A word that is a little too long is better small than cut.
    val small = texts.getOrPut(state.text to -1) { measurer.measure(state.text, look.text.copy(fontSize = look.text.fontSize * SMALL, letterSpacing = 0.sp), maxLines = 1) }
    if (small.size.width <= room) return small
    // What many states start with says nothing about this one.
    if (state.common > 0) {
        val rest = "…" + state.text.drop(state.common)
        return texts.getOrPut(rest to -1) { measurer.measure(rest, small.layoutInput.style, maxLines = 1) }.takeIf { it.size.width <= room }
    }
    // A letter or two could be anything.
    if (measurer.measure(state.text.take(4) + "…", look.text, maxLines = 1).size.width > room) return null
    texts.getOrPut(state.text to room) { measurer.measure(state.text, look.text, TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = room)) }
}

@Composable
private fun TimelineTip(timeline: Timeline, touched: Touched, props: PanelProps, isSamples: Boolean, onClose: () -> Unit) {
    val row = timeline.rows.getOrNull(touched.row) ?: return
    val i = touched.index.takeIf { it in 0 until row.size } ?: return
    val zone = props.zone
    val start = row.starts[i]
    val end = row.ends[i]
    val title = if (isSamples) fullTime(row.times[i], props.window.span, zone) else if (end - start < 60_000) {
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM)
        fullTime(start, 0, zone) + " – " + time.format(Instant.ofEpochMilli(end).atZone(zone))
    } else timeRange(start, end, zone)
    val isMulti = props.panel.options.obj("tooltip")?.text("mode") == "multi"
    val tips = if (!isMulti) listOf(TooltipRow(row.name, row.states[i].sentence, row.states[i].color, isEmphasized = false)) else {
        timeline.rows.mapNotNull { r ->
            val n = if (r === row) i else if (isSamples) r.near(row.times[i], timeline.step / 2) else r.at(props.cursor.time ?: start)
            if (n < 0 || r.field.hides("tooltip")) null else TooltipRow(r.name, r.states[n].sentence, r.states[n].color, isEmphasized = r === row)
        }
    }
    // The touched one is never among those that don't fit.
    val most = if (props.isExpanded) 12 else 5
    val from = (tips.indexOfFirst { it.isEmphasized } - most / 2).coerceIn(0, (tips.size - most).coerceAtLeast(0))
    val duration = if (isSamples) emptyList() else listOf(TooltipRow(stringResource(R.string.dash_matrix_duration), durationText(end - start)))
    val links = remember(row, i) { row.field.links(row.rows[i]) }
    Tip(title, tips.drop(from).take(most) + duration, touched.at, onClose, links, { props.host.openLinks(row.name, links) }, more = (tips.size - most).coerceAtLeast(0))
}
