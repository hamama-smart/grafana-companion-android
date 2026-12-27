package io.github.yogevm15.grafana.dashboard.panels.canvas

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.util.lerp
import io.github.yogevm15.grafana.dashboard.chart.ScreenEdges
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow

/** Which part of a canvas is seen, and how large. */
@Stable
internal class Viewport(zoom: Float = 1f, center: Offset = Offset.Unspecified) {
    /** 1 when all of it fits. */
    var zoom by mutableFloatStateOf(zoom)
        private set
    /** The px of the web page in the middle, once it was moved. */
    private var center by mutableStateOf(center)
    private var view by mutableStateOf(Rect.Zero)
    private var size by mutableStateOf(Size.Zero)
    private var density = 1f
    private var hasPicture by mutableStateOf(false)

    val isZoomed: Boolean get() = zoom > 1.01f

    /** Pixels for each px of the web page when all of it fits. A small canvas isn't blown up. */
    private val fit: Float get() = minOf(size.width / view.width, size.height / view.height).let {
        // A picture behind everything goes up to the edges when almost nothing is lost by it.
        val most = maxOf(size.width / view.width, size.height / view.height)
        if (hasPicture && most < it * 1.05f) most else it
    }.coerceAtMost(density * 1.6f).takeIf { it.isFinite() && it > 0 } ?: 1f
    val scale: Float get() = fit * zoom
    private val most: Float get() = maxOf(4f, 3 * density / fit)

    /** [scale] in steps, for what takes long to lay out again. */
    val steadyScale: Float get() = 2f.pow(floor(log2(scale) * 4 + 0.5f) / 4)

    /** The px at the upper left corner. */
    val origin: Offset get() = middle - Offset(size.width, size.height) / (2 * scale)
    private val middle: Offset get() = if (center == Offset.Unspecified) view.center else center

    fun toCanvas(at: Offset): Offset = origin + at / scale
    fun toScreen(at: Offset): Offset = (at - origin) * scale

    fun measure(view: Rect, size: Size, density: Float, hasPicture: Boolean) {
        this.density = density
        this.hasPicture = hasPicture
        if (this.view == view && this.size == size) return
        this.view = view
        this.size = size
        if (center != Offset.Unspecified) settle(zoom, center)
    }

    /** Keeps what is at the edge from going further in than the edge of the panel. */
    private fun settle(zoom: Float, center: Offset) {
        this.zoom = zoom.coerceIn(1f, most)
        val scale = scale
        fun within(at: Float, low: Float, high: Float, room: Float): Float {
            val half = room / scale / 2
            return if (high - low <= half * 2) (low + high) / 2 else at.coerceIn(low + half, high - half)
        }
        this.center = Offset(within(center.x, view.left, view.right, size.width), within(center.y, view.top, view.bottom, size.height))
    }

    /** The point below [at] stays there. */
    fun change(at: Offset, pan: Offset, by: Float) {
        val point = toCanvas(at)
        val next = (zoom * by).coerceIn(1f, most)
        settle(next, point - (at + pan - Offset(size.width, size.height) / 2f) / (fit * next))
    }

    /** Closer to [at] until text can be read, or back to where all is seen. */
    suspend fun toggle(at: Offset) {
        val from = zoom
        val to = if (isZoomed) 1f else maxOf(2f, density / fit).coerceAtMost(most)
        val start = middle
        val end = if (to == 1f) view.center else toCanvas(at)
        if (!ValueAnimator.areAnimatorsEnabled()) return settle(to, end)
        Animatable(0f).animateTo(1f, tween(320, easing = FastOutSlowInEasing)) { settle(lerp(from, to, value), lerp(start, end, value)) }
    }

    companion object {
        val Saver: Saver<Viewport, Any> = listSaver(
            { listOf(it.zoom, it.center.takeIf { c -> c != Offset.Unspecified }?.x, it.center.takeIf { c -> c != Offset.Unspecified }?.y) },
            { (zoom, x, y) -> Viewport(zoom ?: 1f, if (x == null || y == null) Offset.Unspecified else Offset(x, y)) },
        )
    }
}

/** For the full screen, where nothing else wants the finger: one moves, two zoom. */
internal suspend fun PointerInputScope.moveAround(edges: ScreenEdges, onMove: (at: Offset, pan: Offset, zoom: Float) -> Unit, onTap: (Offset) -> Unit, onDoubleTap: (Offset) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    var isMoving = false
    var way = Offset.Zero
    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.any { it.isConsumed }) return@awaitEachGesture
        val fingers = event.changes.count { it.pressed }
        if (fingers == 0) break
        val pan = event.calculatePan()
        way += pan
        if (!isMoving && fingers == 1 && way.getDistance() < viewConfiguration.touchSlop) continue
        if (!isMoving && fingers == 1 && edges.isLeaving(down.position, way)) return@awaitEachGesture
        isMoving = true
        val at = event.calculateCentroid(useCurrent = false)
        if (at != Offset.Unspecified) onMove(at, pan, event.calculateZoom())
        event.changes.forEach { if (it.positionChanged()) it.consume() }
    }
    if (isMoving) return@awaitEachGesture
    val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() }
    if (second == null) return@awaitEachGesture onTap(down.position)
    second.consume()
    while (true) {
        val event = awaitPointerEvent()
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) break
    }
    onDoubleTap(second.position)
}
