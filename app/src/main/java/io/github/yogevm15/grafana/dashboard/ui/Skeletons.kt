package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** How strong skeletons are right now. One for the whole screen, so that all of them breathe together. */
@Stable
internal class Pulse {
    var skeletons by mutableIntStateOf(0)
    var strength by mutableStateOf<State<Float>?>(null)
}

private val LocalPulse = compositionLocalOf<Pulse?> { null }

@Composable
internal fun ProvidePulse(content: @Composable () -> Unit) {
    val pulse = remember { Pulse() }
    // An animation keeps the phone awake for each frame of the screen, also when nobody sees it.
    if (pulse.skeletons > 0) {
        pulse.strength = rememberInfiniteTransition(label = "skeletons").animateFloat(
            1f, 0.45f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha",
        )
    }
    CompositionLocalProvider(LocalPulse provides pulse, content)
}

/** For a part of a skeleton. */
@Composable
internal fun Modifier.breathing(): Modifier {
    val pulse = LocalPulse.current
    DisposableEffect(pulse) {
        pulse?.run { skeletons++ }
        onDispose { pulse?.run { skeletons-- } }
    }
    return graphicsLayer { alpha = pulse?.strength?.value ?: 1f }
}

/** A sketch of what a panel of this [type] will look like. */
@Composable
internal fun PanelSkeleton(type: String, modifier: Modifier = Modifier) {
    val loading = stringResource(R.string.page_loading)
    val ink = MaterialTheme.colorScheme.surfaceContainerHighest
    Spacer(
        modifier.breathing().clearAndSetSemantics { contentDescription = loading }.drawWithCache {
            val wave = if (type in SKETCHES) null else wave(size)
            onDrawBehind {
                if (size.minDimension > 8.dp.toPx()) {
                    if (wave != null) chart(wave, ink) else sketch(type, ink)
                }
            }
        },
    )
}

private val SKETCHES = setOf(
    "stat", "gauge", "bargauge", "piechart", "table", "logs", "text", "dashlist", "alertlist", "annolist", "heatmap", "status-history",
    "state-timeline", "barchart", "histogram",
)

private fun wave(size: Size) = Path().apply {
    val bottom = size.height * 0.86f
    fun y(t: Float) = bottom * (0.5f - 0.2f * sin(t * 2.6f * PI.toFloat() + 0.6f) - 0.09f * sin(t * 7.3f * PI.toFloat()))
    moveTo(0f, y(0f))
    for (i in 1..60) lineTo(size.width * i / 60, y(i / 60f))
}

private fun DrawScope.chart(wave: Path, ink: Color) {
    val hair = 1.dp.toPx()
    val bottom = size.height * 0.86f
    for (i in 0..3) (bottom * i / 3).coerceAtLeast(hair).let { drawLine(ink, Offset(0f, it), Offset(size.width, it), hair) }
    drawPath(wave, ink, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
    val label = Size(28.dp.toPx(), 7.dp.toPx())
    for (i in 0..3) bar(ink, Offset(size.width * (i + 0.5f) / 4 - label.width / 2, size.height - label.height), label)
}

private fun DrawScope.bar(ink: Color, at: Offset, size: Size, radius: Float = min(size.width, size.height) / 2) =
    drawRoundRect(ink, at, size, CornerRadius(radius))

private fun DrawScope.sketch(type: String, ink: Color) {
    val pad = 16.dp.toPx()
    val gap = 6.dp.toPx()
    when (type) {
        "stat" -> {
            val height = min(28.dp.toPx(), size.height * 0.5f)
            bar(ink, Offset(12.dp.toPx(), (size.height - height) / 2), Size(min(size.width * 0.55f, 120.dp.toPx()), height), 8.dp.toPx())
        }
        "gauge" -> {
            val stroke = min(size.width, size.height) * 0.13f
            val d = min(size.width - stroke, (size.height - stroke) * 1.15f)
            drawArc(ink, 160f, 220f, false, Offset((size.width - d) / 2, stroke / 2), Size(d, d), style = Stroke(stroke, cap = StrokeCap.Round))
        }
        "piechart" -> {
            val d = min(size.width, size.height) * 0.72f
            drawCircle(ink, d * 0.39f, style = Stroke(d * 0.22f))
        }
        "bargauge" -> {
            val rows = (size.height / 34.dp.toPx()).toInt().coerceIn(1, 6)
            for (i in 0 until rows) {
                val h = size.height / rows - gap
                bar(ink, Offset(0f, i * (h + gap)), Size(size.width * WIDTHS[i % WIDTHS.size], h), 6.dp.toPx())
            }
        }
        "barchart", "histogram" -> {
            val count = 9
            val w = size.width / count
            for (i in 0 until count) {
                val h = size.height * WIDTHS[(i * 3 + 1) % WIDTHS.size]
                bar(ink, Offset(i * w + gap / 2, size.height - h), Size(w - gap, h), 4.dp.toPx())
            }
        }
        "heatmap", "status-history" -> {
            val side = 22.dp.toPx()
            val columns = (size.width / side).toInt().coerceIn(1, 60)
            val rows = (size.height / side).toInt().coerceIn(1, 30)
            val cell = Size(size.width / columns - 2.dp.toPx(), size.height / rows - 2.dp.toPx())
            for (x in 0 until columns) for (y in 0 until rows) {
                val strength = 0.35f + 0.65f * ((x * 7 + y * 11) % 10) / 10f
                bar(ink.copy(alpha = strength), Offset(x * size.width / columns, y * size.height / rows), cell, 3.dp.toPx())
            }
        }
        "state-timeline" -> {
            val rows = (size.height / 34.dp.toPx()).toInt().coerceIn(1, 8)
            val h = size.height / rows - gap
            for (y in 0 until rows) {
                val split = size.width * WIDTHS[(y + 2) % WIDTHS.size]
                bar(ink, Offset(0f, y * (h + gap)), Size(split - 2.dp.toPx(), h), 4.dp.toPx())
                bar(ink.copy(alpha = 0.55f), Offset(split, y * (h + gap)), Size(size.width - split, h), 4.dp.toPx())
            }
        }
        else -> {
            // Lines of a table, a list or a text.
            val step = (if (type == "text" || type == "logs") 22 else 40).dp.toPx()
            val h = 10.dp.toPx()
            val side = if (type == "text") 0f else pad
            var y = step / 2 - h / 2
            var i = 0
            while (y + h <= size.height) {
                val width = (size.width - 2 * side) * WIDTHS[i % WIDTHS.size]
                if (type == "table") {
                    bar(ink, Offset(side, y), Size(width * 0.6f, h))
                    val end = 44.dp.toPx()
                    bar(ink, Offset(size.width - side - end, y), Size(end, h))
                } else {
                    bar(ink, Offset(side, y), Size(width, h))
                }
                y += step
                i++
            }
        }
    }
}

private val WIDTHS = floatArrayOf(0.82f, 0.64f, 0.9f, 0.48f, 0.72f, 0.38f, 0.58f)

/** Stands for a whole dashboard until it's loaded. */
@Composable
internal fun DashboardSkeleton(room: Room, modifier: Modifier = Modifier) {
    val loading = stringResource(R.string.page_loading)
    Column(modifier.fillMaxSize().clearAndSetSemantics { contentDescription = loading }, Arrangement.spacedBy(room.gap)) {
        val small = if (room.isNarrow) 2 else 4
        val large = if (room.isNarrow) 1 else 2
        SkeletonLine(List(small) { "stat" }, 104.dp, room)
        SkeletonLine(List(large) { "timeseries" }, 260.dp, room)
        SkeletonLine(if (room.isNarrow) listOf("gauge", "gauge") else listOf("bargauge", "gauge", "table"), 160.dp, room)
        SkeletonLine(List(large) { "timeseries" }, 260.dp, room)
    }
}

@Composable
private fun SkeletonLine(types: List<String>, height: Dp, room: Room) = Row(Modifier.fillMaxWidth().height(height), Arrangement.spacedBy(room.gap)) {
    types.forEachIndexed { i, type ->
        Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column {
                Box(
                    Modifier.padding(start = 16.dp, top = 16.dp).breathing()
                        .width((72 + 24 * (i % 2)).dp).height(10.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                )
                PanelSkeleton(type, Modifier.weight(1f).fillMaxWidth().padding(if (type == "stat") 4.dp else 16.dp))
            }
        }
    }
}
