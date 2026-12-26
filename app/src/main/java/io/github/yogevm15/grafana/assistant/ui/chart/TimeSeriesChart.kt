package io.github.yogevm15.grafana.assistant.ui.chart

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.engine.Series
import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import java.time.ZoneId
import kotlin.math.abs

/**
 * Lines over time. Dragging sideways moves a crosshair that snaps to the
 * nearest point in time; [onPick] tells which, and the legend shows the values.
 */
@Composable
fun TimeSeriesChart(
    series: List<Series>,
    colors: List<androidx.compose.ui.graphics.Color>,
    /** Series the user hid in the legend. */
    hidden: Set<Int>,
    from: Long,
    to: Long,
    format: ValueFormat,
    unit: String?,
    stacked: Boolean,
    zone: ZoneId,
    picked: Long?,
    onPick: (Long?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelMedium.copy(color = scheme.onSurfaceVariant, textDirection = TextDirection.Ltr)
    val haptics = LocalHapticFeedback.current
    val shown = remember(series, hidden) { series.indices.filter { it !in hidden } }
    val lines = remember(series, shown, stacked) { if (stacked) stack(shown.map { series[it] }) else shown.map { series[it].values } }
    val times = remember(series, shown) { shown.flatMapTo(sortedSetOf()) { series[it].times.asIterable() }.filter { it in from..to }.toLongArray() }
    val axis = remember(lines, unit, stacked) {
        val all = lines.flatMap { l -> l.filter { it.isFinite() } }
        valueAxis(all.minOrNull()?.let { if (stacked) minOf(0.0, it) else it } ?: 0.0, all.maxOrNull() ?: 1.0, unit)
    }
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, tween(600, easing = FastOutSlowInEasing)) }
    val currentTimes by rememberUpdatedState(times)
    val currentPick by rememberUpdatedState(onPick)
    val currentPicked by rememberUpdatedState(picked)

    // Time runs left to right in every language.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        val tickLabels = remember(axis, format, label) { axis.ticks.map { measurer.measure(format.format(it), label, maxLines = 1) } }
        Spacer(
            modifier
                .pointerInput(from, to) {
                    fun pick(x: Float) {
                        val left = (tickLabels.maxOfOrNull { it.size.width } ?: 0) + 8.dp.toPx()
                        val t = from + ((x - left) / (size.width - left - 8.dp.toPx())).coerceIn(0f, 1f).toDouble() * (to - from)
                        val nearest = currentTimes.minByOrNull { abs(it - t) } ?: return
                        if (nearest != currentPicked) {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                            currentPick(nearest)
                        }
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var moved = false
                        // Up and down still scrolls the chat.
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume(); moved = true }
                        if (drag != null) {
                            pick(drag.position.x)
                            horizontalDrag(drag.id) { it.consume(); pick(it.position.x) }
                        } else if (!moved && currentEvent.changes.all { !it.pressed && !it.isConsumed && abs(it.position.y - down.position.y) < viewConfiguration.touchSlop }) {
                            // A tap picks a point, or puts the crosshair away.
                            if (currentPicked == null) pick(down.position.x) else currentPick(null)
                        }
                    }
                }
                .drawWithCache {
                    val left = (tickLabels.maxOfOrNull { it.size.width } ?: 0) + 8.dp.toPx()
                    val right = size.width - 8.dp.toPx()
                    val textHeight = tickLabels.firstOrNull()?.size?.height ?: 0
                    val top = textHeight / 2f
                    val bottom = size.height - textHeight - 8.dp.toPx()
                    val span = (to - from).coerceAtLeast(1)
                    fun x(t: Long) = left + (right - left) * ((t - from).toDouble() / span).toFloat()
                    fun y(v: Double) = bottom - (bottom - top) * ((v - axis.min) / (axis.max - axis.min)).toFloat()
                    val timeStyle = label
                    val widest = measurer.measure(timeLabel(from, span, zone), timeStyle).size.width
                    val ticks = timeTicks(from, to, ((right - left) / (widest + 24.dp.toPx())).toInt().coerceIn(2, 8), zone)
                        .map { it to measurer.measure(timeLabel(it, span, zone), timeStyle, maxLines = 1) }
                    val width = 2.dp.toPx()
                    val stroke = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val paths = lines.mapIndexed { n, values ->
                        val s = series[shown[n]]
                        val path = Path()
                        var points = 0
                        var firstX = 0f
                        var lastX = 0f
                        // Missing values leave a gap, unless they are most of the series (queries on different steps).
                        val gaps = !stacked && values.count { !it.isFinite() } * 3 < values.size
                        var broken = false
                        val base = y(axis.min.coerceAtLeast(0.0).coerceIn(axis.min, axis.max))
                        val fill = if (stacked || lines.size == 1) Path() else null
                        for (i in values.indices) {
                            val v = values[i]
                            if (!v.isFinite() || i >= s.times.size) { broken = gaps; continue }
                            val px = x(s.times[i])
                            val py = y(v)
                            if (points == 0 || broken) {
                                if (points > 0 && !stacked) fill?.run { lineTo(lastX, base); lineTo(firstX, base); close() }
                                // A point on its own shows as a dot: the line's round ends.
                                path.moveTo(px, py)
                                path.lineTo(px, py)
                                fill?.moveTo(px, py)
                                firstX = px
                                broken = false
                            } else {
                                path.lineTo(px, py)
                                fill?.lineTo(px, py)
                            }
                            lastX = px
                            points++
                        }
                        val area = if (points > 1 && fill != null) {
                            fill.apply {
                                if (stacked && n > 0) {
                                    val below = lines[n - 1]
                                    for (i in below.indices.reversed()) if (below[i].isFinite()) lineTo(x(series[shown[n - 1]].times[i]), y(below[i]))
                                } else {
                                    lineTo(lastX, base)
                                    lineTo(firstX, base)
                                }
                                close()
                            }
                        } else null
                        Line(path, area, points, Offset(lastX, if (points == 1) values.first { it.isFinite() }.let(::y) else 0f))
                    }
                    onDrawBehind {
                        axis.ticks.forEachIndexed { i, v ->
                            val ty = y(v)
                            drawLine(scheme.outlineVariant.copy(alpha = 0.6f), Offset(left, ty), Offset(right, ty), 1.dp.toPx())
                            val t = tickLabels[i]
                            drawText(t, topLeft = Offset(left - 8.dp.toPx() - t.size.width, ty - t.size.height / 2f))
                        }
                        for ((t, text) in ticks) {
                            val tx = (x(t) - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
                            drawText(text, topLeft = Offset(tx, bottom + 8.dp.toPx()))
                        }
                        clipRect(right = left + (size.width - left) * reveal.value) {
                            paths.forEachIndexed { n, line ->
                                val color = colors[shown[n]]
                                line.area?.let { area ->
                                    if (stacked) drawPath(area, color.copy(alpha = 0.25f))
                                    else drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.22f), color.copy(alpha = 0.02f)), top, bottom))
                                }
                            }
                            // Lines of the first series on top, so the ones with a color win over the neutral ones.
                            for (n in paths.indices.reversed()) {
                                val color = colors[shown[n]]
                                if (paths[n].points == 1) drawCircle(color, 4.dp.toPx(), paths[n].last) else drawPath(paths[n].line, color, style = stroke)
                            }
                        }
                        val at = picked ?: return@onDrawBehind
                        val px = x(at)
                        drawLine(scheme.onSurfaceVariant, Offset(px, top), Offset(px, bottom), 1.dp.toPx())
                        lines.forEachIndexed { n, values ->
                            val i = nearestIndex(series[shown[n]].times, at)
                            val v = values.getOrNull(i) ?: return@forEachIndexed
                            if (!v.isFinite()) return@forEachIndexed
                            val p = Offset(x(series[shown[n]].times[i]), y(v))
                            drawCircle(scheme.surfaceContainerLow, 6.dp.toPx(), p)
                            drawCircle(colors[shown[n]], 4.dp.toPx(), p)
                        }
                    }
                },
        )
    }
}

private class Line(val line: Path, val area: Path?, val points: Int, val last: Offset)

/** The index of the point closest to [t], or -1 when the series has none near it. */
fun nearestIndex(times: LongArray, t: Long): Int {
    if (times.isEmpty()) return -1
    val at = times.binarySearch(t)
    if (at >= 0) return at
    val next = -at - 1
    val best = when {
        next == 0 -> 0
        next == times.size -> times.size - 1
        else -> if (t - times[next - 1] <= times[next] - t) next - 1 else next
    }
    // A series that ended long before isn't "at" this time.
    val step = if (times.size > 1) (times.last() - times.first()) / (times.size - 1) else Long.MAX_VALUE / 4
    return if (abs(times[best] - t) <= step * 2) best else -1
}

/** Each series added to the ones below it, matched by time. */
private fun stack(series: List<Series>): List<DoubleArray> {
    val sums = HashMap<Long, Double>()
    return series.map { s ->
        DoubleArray(s.values.size) { i ->
            val v = s.values[i]
            if (!v.isFinite()) sums[s.times[i]] ?: Double.NaN else ((sums[s.times[i]] ?: 0.0) + v).also { sums[s.times[i]] = it }
        }
    }
}
