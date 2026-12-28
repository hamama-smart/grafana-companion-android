package io.github.yogevm15.grafana.dashboard.panels.geomap

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import io.github.yogevm15.grafana.dashboard.chart.rememberScreenEdges
import kotlin.math.abs
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Moves a camera on its own: after a fling, or to where a button leads. A touch stops it. */
internal class CameraMotion(private val camera: Camera, private val scope: CoroutineScope) {
    private var job: Job? = null

    fun stop() { job?.cancel() }

    fun fling(velocity: Offset) {
        stop()
        job = scope.launch {
            var before = Offset.Zero
            Animatable(Offset.Zero, Offset.VectorConverter).animateDecay(velocity, exponentialDecay(frictionMultiplier = 1.6f)) { camera.pan(value - before); before = value }
        }
    }

    fun zoomTo(zoom: Double, around: Offset) {
        stop()
        val from = camera.zoom
        job = scope.launch { Animatable(0f).animateTo(1f, tween(260)) { camera.zoomTo(from + (zoom - from) * value, around) } }
    }

    fun moveTo(x: Double, y: Double, zoom: Double) {
        stop()
        val fromX = camera.x
        val fromY = camera.y
        val from = camera.zoom
        job = scope.launch {
            Animatable(0f).animateTo(1f, tween(420)) {
                // Going by the size of the world, places move evenly while it zooms.
                val now = from + (zoom - from) * value
                val part = if (abs(zoom - from) < 1e-3) value.toDouble() else (2.0.pow(-from) - 2.0.pow(-now)) / (2.0.pow(-from) - 2.0.pow(-zoom))
                camera.moveTo(fromX + (x - fromX) * part, fromY + (y - fromY) * part, now)
            }
        }
    }
}

/**
 * Two fingers move and zoom the map, a double tap zooms in, and dragging right after the second tap zooms with one finger. One finger moves the
 * map only when [isExpanded]; on a card it belongs to the page, and [onStray] hears about one that seems to mean the map. [onTap] tells
 * whether there was something, else the tap can still become a double one.
 */
@Composable
internal fun Modifier.mapTouch(
    camera: Camera, motion: CameraMotion, isExpanded: Boolean, onTap: (Offset) -> Boolean, onStray: () -> Unit, onMove: () -> Unit,
): Modifier {
    val tap by rememberUpdatedState(onTap)
    val stray by rememberUpdatedState(onStray)
    val moves by rememberUpdatedState(onMove)
    val edges = rememberScreenEdges()
    return then(edges.place).pointerInput(camera, motion, isExpanded, edges) {
        awaitEachGesture {
            val down = awaitFirstDown()
            motion.stop()
            val tracker = VelocityTracker()
            var isPanning = false
            var isPinching = false
            fun begin() { camera.isMoved = true; moves() }
            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                // The page around has taken it.
                if (!isPanning && !isPinching && event.changes.any { it.isConsumed }) return@awaitEachGesture
                if (pressed.size > 1) {
                    if (!isPinching) begin()
                    isPinching = true
                    camera.pan(event.calculatePan())
                    val center = event.calculateCentroid(useCurrent = true)
                    if (center != Offset.Unspecified) camera.zoomBy(event.calculateZoom(), center)
                    event.changes.forEach { it.consume() }
                    tracker.resetTracking()
                } else if (pressed.size == 1) {
                    val finger = pressed[0]
                    val moved = finger.position - down.position
                    if (isPanning || isPinching) {
                        // The finger that stays longer goes on moving the map where it could have started to.
                        if (isExpanded) { camera.pan(event.calculatePan()); tracker.addPosition(finger.uptimeMillis, finger.position) }
                        finger.consume()
                    } else if (moved.getDistance() > viewConfiguration.touchSlop) {
                        if (edges.isLeaving(down.position, moved)) return@awaitEachGesture
                        if (!isExpanded) {
                            if (abs(moved.x) > abs(moved.y) * 1.5f) stray()
                            return@awaitEachGesture
                        }
                        isPanning = true
                        begin()
                        finger.consume()
                    }
                } else {
                    event.changes.forEach { it.consume() }
                    if (isPanning && !isPinching) tracker.calculateVelocity().let { if (kotlin.math.hypot(it.x, it.y) > 300) motion.fling(Offset(it.x, it.y)) }
                    if (isPanning || isPinching || event.changes[0].uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) return@awaitEachGesture
                    if (tap(down.position)) return@awaitEachGesture
                    val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() } ?: return@awaitEachGesture
                    second.consume()
                    begin()
                    val from = camera.zoom
                    var isDragging = false
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == second.id } ?: break
                        change.consume()
                        val way = change.position.y - second.position.y
                        if (abs(way) > viewConfiguration.touchSlop) isDragging = true
                        if (isDragging) camera.zoomTo(from + way / (120.0 * density), second.position)
                        if (!change.pressed) break
                    }
                    if (!isDragging) motion.zoomTo(Math.floor(from + 1.01), second.position)
                    return@awaitEachGesture
                }
            }
        }
    }
}

