package io.github.yogevm15.grafana.dashboard.panels.matrix

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.chart.timeLabel
import io.github.yogevm15.grafana.assistant.ui.chart.timeTicks
import io.github.yogevm15.grafana.dashboard.chart.ChartTooltip
import io.github.yogevm15.grafana.dashboard.chart.LocalAllowsPopups
import io.github.yogevm15.grafana.dashboard.chart.ChartTouch
import io.github.yogevm15.grafana.dashboard.chart.Mark
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.chartTouch
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.state.ChartCursor
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Works out what to draw at once when it's little, else away from the main thread. Null until it's ready the first time. */
@Composable
internal fun <T> rememberPrepared(size: Int, vararg keys: Any?, prepare: () -> T): T? {
    if (size < 20_000) return remember(*keys) { prepare() }
    var result by remember { mutableStateOf<T?>(null) }
    LaunchedEffect(*keys) { result = withContext(Dispatchers.Default) { prepare() } }
    return result
}

/** A chart and what's below it, which gets no more than its share of the height. */
@Composable
internal fun PanelWithLegend(modifier: Modifier, content: @Composable ColumnScope.(maxLegendHeight: Dp) -> Unit) = BoxWithConstraints(modifier) {
    val most = (maxHeight * 0.3f).coerceIn(30.dp, 88.dp)
    Column(Modifier.fillMaxSize()) { content(most) }
}

/** Goes from 0 to 1 when the chart is first seen. Read it only while drawing. */
@Composable
internal fun rememberReveal(): () -> Float {
    // Not again for a chart that comes back from the full screen or scrolls into view.
    var wasSeen by rememberSaveable { mutableStateOf(false) }
    val reveal = remember { Animatable(if (wasSeen) 1f else 0f) }
    LaunchedEffect(Unit) { wasSeen = true; reveal.animateTo(1f, tween(600, easing = FastOutSlowInEasing)) }
    return remember { { reveal.value } }
}

/** The style of everything written on an axis. Digits are equally wide. */
@Composable
internal fun axisStyle(): TextStyle = MaterialTheme.typography.labelSmall.copy(
    color = MaterialTheme.colorScheme.onSurfaceVariant, textDirection = TextDirection.ContentOrLtr, fontFeatureSettings = "tnum",
)

/**
 * What was picked in a chart. A tap somewhere else first closes the window of the tooltip and then arrives at the chart, which has to
 * know what was open.
 */
@Stable
internal class Picked<T : Any> {
    private var last: T? = null
    private var closedAt = -10_000L
    var now: T? by mutableStateOf(null)
        private set

    fun pick(to: T?) { now = to; last = null }
    fun close() { last = now; closedAt = SystemClock.uptimeMillis(); now = null }
    /** What is, or a moment ago was, picked. */
    fun recent(): T? = now ?: last?.takeIf { SystemClock.uptimeMillis() - closedAt < 600 }
}

/** Nothing is picked anymore when there is other [data], and then the other charts have nothing to mark either. */
@Composable
internal fun <T : Any> rememberPicked(props: PanelProps, data: Any): Picked<T> {
    val picked = remember(data) { Picked<T>() }
    DisposableEffect(picked, props.cursor) { onDispose { props.cursor.leave(props.id) } }
    return picked
}

/** Takes back the moment [panel] pointed at, unless another one does now. */
internal fun ChartCursor.leave(panel: String) { if (source == panel) point(panel, null) }

/** Hands touches of a chart on: [onPoint] is for a finger that moves over it and returns whether it's a new place, for a little tick. */
@Composable
internal fun Modifier.pointing(onTap: (Offset) -> Unit, onPoint: (Offset) -> Boolean, onHold: (Boolean) -> Unit = {}): Modifier {
    val haptics = LocalHapticFeedback.current
    return chartTouch(object : ChartTouch {
        override fun onTap(at: Offset) = onTap(at)
        override fun onScrubEnd() = onHold(false)
        override fun onScrub(at: Offset, isStart: Boolean) {
            if (isStart) onHold(true)
            if (onPoint(at)) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        }
    })
}

/** Above the finger when there's room, else beside it. */
private class NearFinger(val at: Offset, val density: Density) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val gap = with(density) { 14.dp.toPx() }
        val x = anchorBounds.left + at.x
        val y = anchorBounds.top + at.y
        val width = popupContentSize.width
        val height = popupContentSize.height
        val isAbove = y - gap - height >= with(density) { 32.dp.toPx() }
        val left = when {
            isAbove -> x - width / 2f
            x + gap + width <= windowSize.width -> x + gap
            x - gap - width >= 0 -> x - gap - width
            else -> x - width / 2f
        }
        val top = if (isAbove) y - gap - height else if (width + gap <= maxOf(x, windowSize.width - x)) y - height / 2f else y + gap
        return IntOffset(
            left.roundToInt().coerceIn(0, (windowSize.width - width).coerceAtLeast(0)), top.roundToInt().coerceIn(0, (windowSize.height - height).coerceAtLeast(0)),
        )
    }
}

/** The values at the finger, and where they lead to. */
@Composable
internal fun Tip(
    title: String?, rows: List<TooltipRow>, at: Offset, onClose: () -> Unit, links: List<ResolvedLink> = emptyList(), onOpen: () -> Unit = {}, more: Int = 0,
    extra: (@Composable () -> Unit)? = null,
) {
    if (!LocalAllowsPopups.current) return
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(120)) }
    Popup(remember(at, density) { NearFinger(at, density) }, onClose, PopupProperties(focusable = false, dismissOnBackPress = false)) {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            // The margin leaves room for the shadow, which a window would cut.
            Column(Modifier.graphicsLayer { alpha = appear.value }.padding(8.dp), horizontalAlignment = Alignment.Start) {
                ChartTooltip(title, rows, more = more)
                extra?.invoke()
                if (links.isNotEmpty()) Surface(
                    onOpen, Modifier.minimumInteractiveComponentSize(), shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary, shadowElevation = 6.dp,
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 220.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(16.dp))
                        Text(
                            links.singleOrNull()?.title?.ifBlank { null } ?: pluralStringResource(R.plurals.dash_matrix_links, links.size, links.size),
                            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** What the colors stand for: from [low] to [high], with a mark at [marked] (0 to 1) while something is touched. */
@Composable
internal fun ColorBar(colors: List<Color>, low: String, high: String, modifier: Modifier = Modifier, marked: () -> Float? = { null }) {
    if (colors.isEmpty()) return
    val mark = MaterialTheme.colorScheme.onSurface
    val outline = MaterialTheme.colorScheme.outlineVariant
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(low, style = axisStyle(), maxLines = 1)
            Spacer(
                Modifier.weight(1f, fill = false).widthIn(max = 280.dp).fillMaxWidth().height(20.dp).drawWithCache {
                    val brush = if (colors.size > 1) Brush.horizontalGradient(colors) else Brush.horizontalGradient(colors + colors)
                    val height = 8.dp.toPx()
                    val top = (size.height - height) / 2
                    val round = CornerRadius(height / 2)
                    val arrow = Path().apply { moveTo(-4.dp.toPx(), 0f); lineTo(4.dp.toPx(), 0f); lineTo(0f, 5.dp.toPx()); close() }
                    onDrawBehind {
                        drawRoundRect(brush, Offset(0f, top), Size(size.width, height), round)
                        drawRoundRect(outline, Offset(0f, top), Size(size.width, height), round, style = Stroke(1f))
                        val at = marked()?.takeIf { it.isFinite() } ?: return@onDrawBehind
                        drawContext.canvas.save()
                        drawContext.canvas.translate(at.coerceIn(0f, 1f) * size.width, 0f)
                        drawPath(arrow, mark)
                        drawContext.canvas.restore()
                    }
                },
            )
            Text(high, style = axisStyle(), maxLines = 1)
        }
    }
}

internal class AxisLabel(val at: Float, val text: TextLayoutResult)

/** The labels of a time axis from [left] to [right]. None overlap. */
internal fun timeAxis(measurer: TextMeasurer, style: TextStyle, from: Long, to: Long, zone: ZoneId, left: Float, right: Float, gap: Float): List<AxisLabel> {
    if (right - left < 1 || to <= from) return emptyList()
    val widest = measurer.measure(timeLabel(from, to - from, zone), style).size.width
    val ticks = timeTicks(from, to, ((right - left) / (widest + gap)).toInt().coerceIn(2, 12), zone)
    return spread(ticks.map { AxisLabel(left + (right - left) * ((it.at - from).toDouble() / (to - from)).toFloat(), measurer.measure(it.label, style, maxLines = 1)) }, gap / 3)
}

/** Leaves out labels that would touch the one before. */
internal fun spread(labels: List<AxisLabel>, gap: Float): List<AxisLabel> {
    var end = Float.NEGATIVE_INFINITY
    return labels.filter { l -> (l.at - l.text.size.width / 2f >= end + gap).also { if (it) end = l.at + l.text.size.width / 2f } }
}

internal fun DrawScope.drawAxisLabels(labels: List<AxisLabel>, top: Float) {
    for (l in labels) drawText(l.text, topLeft = Offset((l.at - l.text.size.width / 2f).coerceIn(0f, (size.width - l.text.size.width).coerceAtLeast(0f)), top))
}

/** What happened, as dashed lines with a small flag on the axis. The cells and bars need all the color, so periods aren't shaded. */
internal fun DrawScope.drawAnnotations(marks: List<Mark>, bottom: Float, x: (Long) -> Float, left: Float, right: Float) {
    if (marks.isEmpty()) return
    val width = 1.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
    // Hundreds of lines would hide the data.
    val alpha = if (marks.size > 30) 0.35f else 0.8f
    for (mark in marks) {
        val from = x(mark.annotation.time)
        val to = if (mark.isRegion) x(mark.annotation.timeEnd) else from
        for (at in if (mark.isRegion) listOf(from, to) else listOf(from)) {
            if (at in left..right) drawLine(mark.color.copy(alpha = alpha), Offset(at, 0f), Offset(at, bottom), width, pathEffect = dash)
        }
        val start = maxOf(from, left)
        drawRect(mark.color, Offset(start - 3.dp.toPx(), bottom), Size(maxOf(minOf(to, right) - start, 0f) + 6.dp.toPx(), 2.dp.toPx()))
    }
}

/** Black or white, whichever is easier to read on [this], which may let [behind] through. */
internal fun Color.readable(behind: Color): Color = if (compositeOver(behind).luminance() > 0.24f) Color.Black.copy(alpha = 0.87f) else Color.White

/** "1h 20m", "3d", "45s". */
internal fun durationText(ms: Long): String {
    if (ms < 1000) return "${ms.coerceAtLeast(0)}ms"
    val seconds = ms / 1000
    val parts = listOf(seconds / 86400 to "d", seconds / 3600 % 24 to "h", seconds / 60 % 60 to "m", seconds % 60 to "s")
    val first = parts.indexOfFirst { it.first > 0 }
    return parts.drop(first).take(2).filter { it.first > 0 }.joinToString(" ") { "${it.first}${it.second}" }
}

/** Small bars for how the values of one column are spread, the touched one in full color. */
@Composable
internal fun ColumnHistogram(values: DoubleArray, active: Int, colors: List<Color>) {
    val quiet = MaterialTheme.colorScheme.outlineVariant
    Surface(Modifier.padding(top = 4.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 6.dp) {
        Spacer(
            Modifier.padding(10.dp).size(200.dp, 48.dp).drawBehind {
                val most = values.filter { it.isFinite() }.maxOrNull()?.takeIf { it > 0 } ?: return@drawBehind
                val step = size.width / values.size
                drawLine(quiet, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                values.forEachIndexed { i, v ->
                    if (!v.isFinite() || v <= 0) return@forEachIndexed
                    val height = (v / most * size.height).toFloat().coerceAtLeast(1f)
                    drawRect(colors[i], Offset(i * step, size.height - height), Size((step - 1.dp.toPx()).coerceAtLeast(1f), height), alpha = if (i == active) 1f else 0.45f)
                }
            },
        )
    }
}
