package io.github.yogevm15.grafana.dashboard.panels.matrix

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.chart.timeLabel
import io.github.yogevm15.grafana.assistant.ui.chart.timeTicks
import io.github.yogevm15.grafana.dashboard.chart.ChartTooltip
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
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
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, tween(600, easing = FastOutSlowInEasing)) }
    return remember { { reveal.value } }
}

/** The style of everything written on an axis. Digits are equally wide. */
@Composable
internal fun axisStyle(): TextStyle = MaterialTheme.typography.labelSmall.copy(
    color = MaterialTheme.colorScheme.onSurfaceVariant, textDirection = TextDirection.ContentOrLtr, fontFeatureSettings = "tnum",
)

/**
 * Points at a place by a tap, by holding and then moving anywhere, or by dragging sideways. Moving up and down scrolls the
 * page. [onPoint] returns whether it's a new place, for a little tick under the finger.
 */
@Composable
internal fun Modifier.pointing(onTap: (Offset) -> Unit, onPoint: (Offset) -> Boolean): Modifier {
    val haptics = LocalHapticFeedback.current
    val tap by rememberUpdatedState(onTap)
    val point by rememberUpdatedState(onPoint)
    return pointerInput(Unit) {
        fun move(at: Offset) { if (point(at)) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var isHeld = false
            val drag = try {
                withTimeout(viewConfiguration.longPressTimeoutMillis) { awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() } }
            } catch (_: PointerEventTimeoutCancellationException) {
                val now = currentEvent.changes.firstOrNull { it.id == down.id }
                isHeld = now != null && now.pressed && !now.isConsumed && (now.position - down.position).getDistance() < viewConfiguration.touchSlop
                if (!isHeld) return@awaitEachGesture
                null
            }
            when {
                drag != null -> {
                    move(drag.position)
                    horizontalDrag(drag.id) { it.consume(); move(it.position) }
                }
                isHeld -> {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    point(down.position)
                    // Taken before anything that scrolls sees it.
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                        move(change.position)
                    }
                }
                else -> {
                    val up = currentEvent.changes.firstOrNull { it.id == down.id }
                    if (up != null && !up.pressed && !up.isConsumed && (up.position - down.position).getDistance() < viewConfiguration.touchSlop) {
                        up.consume()
                        tap(up.position)
                    }
                }
            }
        }
    }
}

/** Puts [content] near the finger without covering what it points at, and inside the panel. */
@Composable
internal fun NearFinger(at: () -> Offset, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Layout(content, modifier) { measurables, constraints ->
            val placeables = measurables.map { it.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = constraints.maxHeight)) }
            layout(constraints.maxWidth, constraints.maxHeight) {
                val finger = at()
                val gap = 20.dp.toPx()
                for (p in placeables) {
                    val roomX = (constraints.maxWidth - p.width).toFloat().coerceAtLeast(0f)
                    val roomY = (constraints.maxHeight - p.height).toFloat().coerceAtLeast(0f)
                    val isAbove = finger.y - gap >= p.height
                    val x = when {
                        isAbove -> finger.x - p.width / 2f
                        finger.x + gap + p.width <= constraints.maxWidth -> finger.x + gap
                        finger.x - gap - p.width >= 0 -> finger.x - gap - p.width
                        else -> finger.x - p.width / 2f
                    }
                    val besideFits = finger.x + gap + p.width <= constraints.maxWidth || finger.x - gap - p.width >= 0
                    val y = if (isAbove) finger.y - gap - p.height else if (besideFits) finger.y - p.height / 2f else finger.y + gap
                    p.place(x.coerceIn(0f, roomX).roundToInt(), y.coerceIn(0f, roomY).roundToInt())
                }
            }
        }
    }
}

/** The values at the finger, and where they lead to. */
@Composable
internal fun Tip(
    title: String?, rows: List<TooltipRow>, at: () -> Offset, links: List<ResolvedLink> = emptyList(), onOpen: () -> Unit = {}, more: Int = 0,
    extra: (@Composable () -> Unit)? = null,
) {
    val direction = LocalLayoutDirection.current
    NearFinger(at) {
        // Only the place is counted from the left; the text runs as everywhere else.
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            Column(horizontalAlignment = Alignment.Start) {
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

/** What happened, as dashed lines with a small flag on the axis. Periods are shaded. */
internal fun DrawScope.drawAnnotations(props: PanelProps, bottom: Float, x: (Long) -> Float, left: Float, right: Float) {
    if (props.annotations.isEmpty()) return
    val width = 1.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
    for (a in props.annotations) {
        val color = namedColor(a.color, props.isDark).orElse(Color(0xFF00D3FF))
        val from = x(a.time)
        val to = if (a.timeEnd > a.time) x(a.timeEnd) else from
        if (to < left || from > right) continue
        if (to > from) drawRect(color.copy(alpha = 0.12f), Offset(maxOf(from, left), 0f), Size(minOf(to, right) - maxOf(from, left), bottom))
        for (at in if (to > from) listOf(from, to) else listOf(from)) if (at in left..right) drawLine(color, Offset(at, 0f), Offset(at, bottom), width, pathEffect = dash)
        drawRect(color, Offset(maxOf(from, left) - 3.dp.toPx(), bottom), Size(maxOf(minOf(to, right) - maxOf(from, left), 0f) + 6.dp.toPx(), 2.dp.toPx()))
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
