package io.github.yogevm15.grafana.dashboard.panels.trace

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.chart.valueAxis
import io.github.yogevm15.grafana.dashboard.chart.ChartTouch
import io.github.yogevm15.grafana.dashboard.chart.chartTouch
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.contrast
import io.github.yogevm15.grafana.dashboard.field.contrastText
import io.github.yogevm15.grafana.dashboard.panels.matrix.axisStyle
import kotlin.math.abs

/** The colors of services, one after the other. Without reds, which mean errors, and without those too close to the background. */
internal fun serviceColors(isDark: Boolean, background: Color): List<Color> = (0 until 40).map { classicColor(it, isDark) }.filter { color ->
    !(color.red > 0.6f && color.green < 0.45f && color.blue < 0.45f) && contrast(color, background) > 2
}

/** What all rows share. */
@Stable
internal class RowStyle(
    val trace: Trace, val colors: List<Color>, val path: Map<Int, List<Double>>, /** The time on the screen, from the start of the trace. */ val zoom: Zoom,
    /** Names stand beside the bars and not above them. */
    val isWide: Boolean,
) {
    /** How far a level goes to the right, in dp. All levels together never take more than a part of the width. */
    val step: Float = minOf(if (isWide) 14f else 12f, (if (isWide) 150f else 110f) / trace.depth.coerceAtLeast(1))
    fun color(span: Span) = colors[trace.serviceIndex(span) % colors.size]

    /** Round numbers in the time on the screen. */
    fun ticks(count: Int): List<Double> = valueAxis(zoom.from, zoom.to, null, count).ticks.filter { it in zoom.from..zoom.to }
}

/** The part of the width that names take when they stand beside the bars. */
internal const val NAMES = 0.42f

@Composable
internal fun SpanRow(
    style: RowStyle, index: Int, isOpen: Boolean, isQuiet: Boolean, isFocused: Boolean, onToggle: (() -> Unit)?, onOpen: () -> Unit,
) {
    val trace = style.trace
    val span = trace.spans[index]
    val colors = MaterialTheme.colorScheme
    val indent = (span.depth * style.step).dp
    val toggleLabel = stringResource(if (isOpen) R.string.dash_trace_close else R.string.dash_trace_open)
    Box(Modifier.fillMaxWidth().then(if (isFocused) Modifier.background(colors.secondaryContainer.copy(alpha = 0.6f)) else Modifier).clickable(onClick = onOpen)) {
        val names: @Composable RowScope.() -> Unit = {
            Box(Modifier.padding(start = indent).size(24.dp), Alignment.Center) {
                val side = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 90f else -90f
                if (onToggle != null) Icon(
                    Icons.Rounded.KeyboardArrowDown, null, Modifier.size(20.dp).rotate(if (isOpen) 0f else side),
                    tint = colors.onSurfaceVariant,
                )
                else Spacer(Modifier.size(5.dp).background(style.color(span), CircleShape))
            }
            if (span.isError) Icon(
                Icons.Rounded.Error, stringResource(R.string.dash_trace_error), Modifier.padding(end = 4.dp).size(16.dp), tint = colors.error,
            )
            val ltr = TextStyle(textDirection = TextDirection.Content)
            Text(
                span.operation.ifEmpty { "–" }, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium.merge(ltr),
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            // The color says it too. Only written down where it changes.
            if (span.parent < 0 || trace.spans[span.parent].service != span.service) Text(
                span.service, Modifier.padding(start = 8.dp).weight(0.7f, fill = false), style = MaterialTheme.typography.labelMedium.merge(ltr),
                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (onToggle != null && !isOpen) Surface(Modifier.padding(start = 8.dp), CircleShape, colors.secondaryContainer) {
                Text("+${span.behind - index - 1}", Modifier.padding(horizontal = 7.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall.tabular)
            }
        }
        val length = @Composable { modifier: Modifier ->
            Text(
                remember(span) { lengthText(span.duration) }, modifier, style = MaterialTheme.typography.labelMedium.tabular.copy(textDirection = TextDirection.Ltr),
                color = colors.onSurfaceVariant, maxLines = 1,
            )
        }
        val shade = Modifier.fillMaxWidth().alpha(if (isQuiet) 0.5f else 1f)
        if (style.isWide) Row(shade.height(40.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(NAMES).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) { names() }
            Box(Modifier.weight(1 - NAMES).fillMaxHeight()) { Bar(style, index, Modifier.fillMaxHeight().fillMaxWidth(), withLength = true) }
        }
        else Column(shade.heightIn(min = 48.dp), Arrangement.Center) {
            Row(Modifier.padding(start = 12.dp, end = 16.dp, top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { names() }
                length(Modifier.padding(start = 12.dp))
            }
            Bar(style, index, Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(16.dp), withLength = false)
        }
        if (onToggle != null) Box(
            Modifier.matchParentSize(), Alignment.CenterStart,
        ) { Spacer(Modifier.width((40.dp + indent).coerceAtLeast(48.dp)).fillMaxHeight().clickable(onClick = onToggle).semantics { contentDescription = toggleLabel }) }
    }
}

/** When a span ran, on the time of the whole trace, with a line below for what the trace had to wait for. */
@Composable
private fun Bar(style: RowStyle, index: Int, modifier: Modifier, withLength: Boolean) {
    val span = style.trace.spans[index]
    val scheme = MaterialTheme.colorScheme
    val color = style.color(span)
    val path = style.path[index]
    val measurer = rememberTextMeasurer(2)
    val text = MaterialTheme.typography.labelMedium.tabular.copy(color = scheme.onSurfaceVariant, textDirection = TextDirection.Ltr)
    val reveal = LocalReveal.current
    Spacer(modifier.drawWithCache {
        val length = if (withLength) measurer.measure(lengthText(span.duration), text) else null
        val height = (if (withLength) 16.dp else 7.dp).toPx()
        // Closer to its own name than to the next one.
        val top = if (withLength) (size.height - height) / 2 else 2.dp.toPx()
        onDrawBehind {
            val zoom = style.zoom
            fun x(time: Double) = ((time - style.trace.start - zoom.from) / zoom.span * size.width).toFloat()
            val from = x(span.start)
            val to = from + maxOf((span.duration / zoom.span * size.width * reveal()).toFloat(), 3.dp.toPx())
            val left = from.coerceIn(0f, size.width)
            val right = to.coerceIn(0f, size.width)
            if (right > left) drawRoundRect(color, Offset(left, top), Size(right - left, height), CornerRadius(3.dp.toPx()))
            else {
                // It's somewhere else: a small arrow tells on which side.
                val side = if (to <= 0) 0f else size.width
                val inward = if (to <= 0) 5.dp.toPx() else -5.dp.toPx()
                val middle = top + height / 2
                drawLine(color, Offset(side, middle), Offset(side + inward, middle - 4.dp.toPx()), 1.5.dp.toPx())
                drawLine(color, Offset(side, middle), Offset(side + inward, middle + 4.dp.toPx()), 1.5.dp.toPx())
            }
            if (path != null) for (i in path.indices step 2) {
                val a = x(path[i]).coerceIn(0f, size.width)
                val b = x(path[i + 1]).coerceIn(0f, size.width)
                if (b > a) drawRect(scheme.onSurface, Offset(a, top + height + 1.dp.toPx()), Size(maxOf(b - a, 1.dp.toPx()), 1.5.dp.toPx()), alpha = reveal())
            }
            if (length != null) {
                val gap = 8.dp.toPx()
                val width = length.size.width
                val at = when {
                    right + gap + width <= size.width -> right + gap
                    left - gap - width >= 0 -> left - gap - width
                    else -> right - gap - width
                }
                if (at + width <= right) drawText(length, contrastText(color), Offset(at, (size.height - length.size.height) / 2))
                else drawText(length, topLeft = Offset(at, (size.height - length.size.height) / 2))
            }
        }
    })
}

/** How much of the bars is there yet, from 0 to 1. */
internal val LocalReveal = staticCompositionLocalOf { { 1f } }

/**
 * All spans at a glance, and which of them the list shows. A drag to the side picks a part of the time, two fingers zoom, and a tap goes to
 * a place in the list.
 */
@Composable
internal fun Overview(style: RowStyle, rows: IntArray, list: LazyListState, modifier: Modifier, onGo: (row: Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val trace = style.trace
    val haptics = LocalHapticFeedback.current
    var size by remember { mutableStateOf(Size.Zero) }
    // While a part of the time is being picked.
    var pickFrom by remember { mutableFloatStateOf(Float.NaN) }
    var pickTo by remember { mutableFloatStateOf(Float.NaN) }
    val slop = with(LocalDensity.current) { 12.dp.toPx() }
    val zoom = style.zoom
    val reveal = LocalReveal.current
    Spacer(
        modifier.onSizeChanged { size = Size(it.width.toFloat(), it.height.toFloat()) }.chartTouch(object : ChartTouch {
            override val canZoom = true
            override fun onTap(at: Offset) = onGo((at.y / size.height * rows.size).toInt().coerceIn(0, rows.lastIndex.coerceAtLeast(0)))
            override fun onScrub(at: Offset, isStart: Boolean) {
                if (isStart) {
                    pickFrom = at.x
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                }
                pickTo = at.x.coerceIn(0f, size.width)
            }
            override fun onScrubEnd() {
                if (abs(pickTo - pickFrom) > slop) {
                    val a = minOf(pickFrom, pickTo) / size.width * trace.duration
                    zoom.show(a, a + abs(pickTo - pickFrom) / size.width * trace.duration)
                    // The list goes to what began in that time.
                    rows.indexOfFirst { trace.spans[it].start - trace.start in zoom.from..zoom.to && it > 0 }.takeIf { it >= 0 }?.let(onGo)
                }
                pickFrom = Float.NaN
            }
            override fun onZoom(centroid: Offset, pan: Offset, zoom: Float) = style.zoom.zoom(centroid.x, pan.x, zoom, size.width)
        }).graphicsLayer {}.drawWithCache {
            // As many lines as there's room for. The longest span stands for those in between.
            val lines = minOf(rows.size, (this.size.height / 2.dp.toPx()).toInt().coerceAtLeast(1))
            val shown = IntArray(lines) { line ->
                val from = (line.toLong() * rows.size / lines).toInt()
                val until = ((line + 1L) * rows.size / lines).toInt().coerceAtLeast(from + 1)
                (from until until).maxByOrNull { trace.spans[rows[it]].duration }?.let { rows[it] } ?: 0
            }
            onDrawBehind {
                if (rows.isEmpty() || trace.duration <= 0) return@onDrawBehind
                val height = this.size.height
                val width = this.size.width
                val room = height / lines
                shown.forEachIndexed { line, index ->
                    val span = trace.spans[index]
                    val x = ((span.start - trace.start) / trace.duration * width).toFloat()
                    val length = maxOf((span.duration / trace.duration * width * reveal()).toFloat(), 2.dp.toPx())
                    drawRect(
                        if (span.isError) scheme.error else style.color(span), Offset(minOf(x, width - 2.dp.toPx()), line * room),
                        Size(length, (room * 0.7f).coerceIn(1f, 3.dp.toPx())),
                    )
                }
            }
        }.drawBehind {
            // What the list shows: the rows, and the part of the time.
            if (rows.isEmpty()) return@drawBehind
            val width = this.size.width
            val height = this.size.height
            val visible = list.layoutInfo.visibleItemsInfo
            val first = visible.firstOrNull()?.index ?: 0
            val last = visible.lastOrNull()?.index ?: 0
            val from = (zoom.from / trace.duration.coerceAtLeast(1e-9) * width).toFloat()
            val to = (zoom.to / trace.duration.coerceAtLeast(1e-9) * width).toFloat().coerceIn(from, width)
            val isAll = last - first + 1 >= rows.size && !zoom.isZoomed
            if (!isAll) {
                val top = height * first / rows.size
                val bottom = (height * (last + 1) / rows.size).coerceIn(top, height)
                drawRoundRect(scheme.primary, Offset(from, top), Size(to - from, maxOf(bottom - top, 6.dp.toPx())), CornerRadius(4.dp.toPx()), alpha = 0.16f)
            }
            if (!pickFrom.isNaN()) drawRect(scheme.primary, Offset(minOf(pickFrom, pickTo), 0f), Size(abs(pickTo - pickFrom), height), alpha = 0.3f)
        },
    )
}

/** Lines at the times of [TimeAxis], behind the rows. */
@Composable
internal fun Modifier.timeGrid(style: RowStyle): Modifier {
    val color = MaterialTheme.colorScheme.outlineVariant
    return drawBehind {
        val side = 16.dp.toPx()
        val width = (size.width - side * 2) * (if (style.isWide) 1 - NAMES else 1f)
        // Beside the names, which are on the right in a language from there.
        val left = if (style.isWide && layoutDirection == LayoutDirection.Ltr) size.width - side - width else side
        for (tick in style.ticks(4)) {
            val at = left + ((tick - style.zoom.from) / style.zoom.span * width).toFloat()
            drawLine(color, Offset(at, 0f), Offset(at, size.height), alpha = 0.5f)
        }
    }
}

/** Times since the start of the trace. */
@Composable
internal fun TimeAxis(style: RowStyle, modifier: Modifier) {
    val measurer = rememberTextMeasurer(16)
    val text = axisStyle()
    Spacer(modifier.height(with(LocalDensity.current) { text.lineHeight.toDp() } + 4.dp).drawBehind {
        val zoom = style.zoom
        var end = Float.NEGATIVE_INFINITY
        for (tick in style.ticks(4)) {
            val label = measurer.measure(lengthText(tick), text)
            val x = ((tick - zoom.from) / zoom.span * size.width).toFloat()
            val left = (x - label.size.width / 2f).coerceIn(0f, (size.width - label.size.width).coerceAtLeast(0f))
            if (left < end + 8.dp.toPx()) continue
            drawText(label, topLeft = Offset(left, 0f))
            end = left + label.size.width
        }
    })
}
