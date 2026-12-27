package io.github.yogevm15.grafana.dashboard.panels.trace

import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import io.github.yogevm15.grafana.dashboard.chart.ChartTouch
import io.github.yogevm15.grafana.dashboard.chart.chartTouch
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import kotlin.math.floor

/** Which part of a [flame] is on the screen. */
@Stable
internal class FlameView(flame: Flame) : Zoom(flame.sum) {
    var flame by mutableStateOf(flame)
        private set
    /** How far it's scrolled down, in pixels. */
    var down by mutableFloatStateOf(0f)
        private set
    var size by mutableStateOf(Size.Zero)
    /** How tall a row is at least, for its text to fit. */
    var leastRow by mutableFloatStateOf(1f)
    /** On a card, few rows share all the room there is. */
    var fillsHeight by mutableStateOf(false)
    val rowHeight: Float get() = if (!fillsHeight || flame.height == 0) leastRow else (size.height / flame.height).coerceIn(leastRow, leastRow * 1.45f)
    private val lowest: Float get() = (flame.height * rowHeight - size.height).coerceAtLeast(0f)
    val hasMore: Boolean get() = down < lowest - 1

    /** Returns by how much it really moved. */
    fun scrollBy(pixels: Float): Float {
        val before = down
        down = (down + pixels).coerceIn(0f, lowest)
        return down - before
    }

    fun zoom(centroid: Offset, pan: Offset, zoom: Float) {
        zoom(centroid.x, pan.x, zoom, size.width)
        scrollBy(-pan.y)
    }

    /** Shows newer data of the same kind, still at the same place, or something else from its start. */
    fun replace(flame: Flame, block: Int?, isSame: Boolean) {
        val factor = if (this.flame.sum > 0) flame.sum / this.flame.sum else 0.0
        val fromNow = from * factor
        val toNow = to * factor
        this.flame = flame
        all = flame.sum
        if (block != null || !isSame || toNow <= fromNow) jumpTo(block) else show(fromNow, toNow)
        scrollBy(0f)
    }

    /** Lets a [block] fill the width, with what called it above; null shows all. */
    fun jumpTo(block: Int?) {
        down = topOf(block)
        show(block?.let { flame.start[it] } ?: 0.0, block?.let(flame::end) ?: flame.sum)
    }

    private fun topOf(block: Int?) = ((flame.rowOf(block ?: flame.rows.getOrElse(flame.middle) { 0 }) - 2) * rowHeight).coerceIn(0f, lowest)

    suspend fun moveTo(block: Int?) {
        val fromFrom = from
        val fromTo = to
        val fromDown = down
        val toFrom = block?.let { flame.start[it] } ?: 0.0
        val toTo = block?.let(flame::end) ?: flame.sum
        val toDown = topOf(block)
        animate(0f, 1f, animationSpec = tween(320, easing = FastOutSlowInEasing)) { t, _ ->
            show(fromFrom + (toFrom - fromFrom) * t, fromTo + (toTo - fromTo) * t)
            down = fromDown + (toDown - fromDown) * t
        }
        jumpTo(block)
    }

    fun blockAt(at: Offset, slop: Float): Int? {
        val row = floor((at.y + down) / rowHeight).toInt()
        fun near(x: Float) = flame.blockAt(row, from + x / size.width.coerceAtLeast(1f) * span)
        return near(at.x) ?: near(at.x - slop) ?: near(at.x + slop)
    }
}

/** It grows with the text. */
private fun Density.flameRow(isExpanded: Boolean): Float = maxOf((if (isExpanded) 28.dp else 25.dp).toPx(), 11.sp.toPx() * 1.75f)

/**
 * The blocks of a profile. Only what can be seen is drawn, and what is too narrow to see becomes one grey block with its neighbors, so
 * the size of the profile hardly matters.
 */
@Composable
internal fun FlameChart(
    view: FlameView, names: List<String>, colors: FlameColors, found: BooleanArray?, selected: Int?, isExpanded: Boolean,
    onSelect: (block: Int?, at: Offset) -> Unit, modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val reveal = rememberReveal()
    val pen = remember(names) { Pen(names) }
    val touch = remember(view, onSelect, isExpanded) {
        object : ChartTouch {
            var last: Int? = null
            override val canZoom = true
            var x = 0f
            override fun onTap(at: Offset) = onSelect(view.blockAt(at, with(density) { 8.dp.toPx() }), at)
            override fun onZoom(centroid: Offset, pan: Offset, zoom: Float) {
                onSelect(null, centroid)
                view.zoom(centroid, pan, zoom)
            }
            override fun onScrub(at: Offset, isStart: Boolean) {
                if (isExpanded && view.isZoomed) {
                    if (!isStart) view.panBy((x - at.x) / view.size.width.coerceAtLeast(1f)) else onSelect(null, at)
                    x = at.x
                    return
                }
                val block = view.blockAt(at, 0f)
                if (block != null && (isStart || block != last)) {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                    onSelect(block, at)
                }
                last = block
            }
            override fun onScrubEnd() = Unit
        }
    }
    val scroll = rememberScrollableState { -view.scrollBy(-it) }
    Spacer(
        modifier.clipToBounds().onSizeChanged {
            view.size = it.toSize()
            view.leastRow = density.flameRow(isExpanded)
            view.fillsHeight = !isExpanded
            view.scrollBy(0f)
        }.then(if (isExpanded) Modifier.scrollable(scroll, Orientation.Vertical) else Modifier).chartTouch(touch).drawWithCache {
            val rowHeight = view.rowHeight
            val gap = 1.dp.toPx()
            val round = 3.dp.toPx()
            val padding = 5.dp.toPx()
            val least = 2.5f * density.density
            pen.textSize = 11.sp.toPx()
            val baseline = (rowHeight - gap) / 2 - (pen.text.ascent() + pen.text.descent()) / 2
            val quiet = scheme.surfaceContainerHighest.toArgb()
            val grouped = scheme.outlineVariant.toArgb()
            val hit = scheme.primary.toArgb()
            val quietText = scheme.onSurfaceVariant.toArgb()
            val outline = scheme.onSurface.toArgb()
            val ink = colors.ink.toArgb()
            val box = RectF()
            onDrawBehind {
                val flame = view.flame
                val canvas = drawContext.canvas.nativeCanvas
                val shown = reveal()
                val down = view.down
                val span = view.span
                if (span <= 0 || size.width <= 0) return@onDrawBehind
                val scale = size.width / span
                val firstRow = (down / rowHeight).toInt()
                val lastRow = ((down + size.height) / rowHeight).toInt().coerceAtMost(flame.height - 1)
                for (row in firstRow..lastRow) {
                    val alpha = (shown * (lastRow - firstRow + 5) - (row - firstRow)).div(5).coerceIn(0f, 1f)
                    if (alpha <= 0f) break
                    val top = row * rowHeight - down
                    val end = flame.rows[row + 1]
                    var i = flame.firstBehind(row, view.from)
                    while (i < end && flame.start[i] < view.to) {
                        val left = ((flame.start[i] - view.from) * scale).toFloat()
                        var right = left + (flame.total[i] * scale).toFloat()
                        val isFound = found == null || flame.isOneOf(i, found)
                        if (right - left < least) {
                            var hasFound = found != null && isFound
                            i++
                            while (i < end && flame.total[i] * scale < least) {
                                val next = ((flame.start[i] - view.from) * scale).toFloat()
                                if (next > right + gap) break
                                right = next + (flame.total[i] * scale).toFloat()
                                hasFound = hasFound || found != null && flame.isOneOf(i, found)
                                i++
                            }
                            pen.fill.color = if (hasFound) hit else grouped
                            pen.fill.alpha = (alpha * 255).toInt()
                            canvas.drawRect(left, top, maxOf(right - gap, left + gap), top + rowHeight - gap, pen.fill)
                            continue
                        }
                        box.set(maxOf(left, -round * 2), top, minOf(right - gap, size.width + round * 2), top + rowHeight - gap)
                        pen.fill.color = if (isFound) colors.of(flame, i, span).toArgb() else quiet
                        pen.fill.alpha = (alpha * 255).toInt()
                        canvas.drawRoundRect(box, round, round, pen.fill)
                        if (i == selected) {
                            pen.line.color = outline
                            pen.line.strokeWidth = 2.dp.toPx()
                            box.inset(gap, gap)
                            canvas.drawRoundRect(box, round, round, pen.line)
                        }
                        // Names stay in view when their block starts further to the left.
                        val from = maxOf(left, 0f) + padding
                        val room = minOf(right, size.width) - padding - from
                        if (room > pen.textSize * 1.5f) {
                            pen.text.color = if (isFound) ink else quietText
                            pen.text.alpha = (alpha * 255).toInt()
                            pen.write(canvas, flame.label[i], flame.hidden[i]?.size ?: 0, from, top + baseline, room)
                        }
                        i++
                    }
                }
            }
        },
    )
}

/** Writes names as long as there's room. Knows how wide each is, since measuring is what takes long. */
private class Pen(private val names: List<String>) {
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val widths = FloatArray(names.size)

    var textSize: Float
        get() = text.textSize
        set(value) {
            if (value != text.textSize) widths.fill(0f)
            text.textSize = value
        }

    fun write(canvas: android.graphics.Canvas, label: Int, hidden: Int, x: Float, y: Float, room: Float) {
        val name = names[label]
        if (widths[label] == 0f) widths[label] = text.measureText(name)
        var shown = name
        var width = widths[label]
        if (width > room) {
            // The path is in the color, the end of the name is what counts.
            shown = shortName(name)
            if (shown.length < name.length) width = text.measureText(shown)
        }
        if (width > room) {
            val dots = text.measureText("…")
            val fits = text.breakText(shown, true, room - dots, null)
            if (fits < 2) return
            canvas.drawText(shown.substring(0, fits).trimEnd('.', '(', '*', ' ') + "…", x, y, text)
            return
        }
        canvas.drawText(shown, x, y, text)
        if (hidden > 0) {
            val more = "+$hidden"
            val gap = text.textSize * 0.7f
            if (width + gap + text.measureText(more) > room) return
            val alpha = text.alpha
            text.alpha = (alpha * 0.6f).toInt()
            canvas.drawText(more, x + width + gap, y, text)
            text.alpha = alpha
        }
    }
}
