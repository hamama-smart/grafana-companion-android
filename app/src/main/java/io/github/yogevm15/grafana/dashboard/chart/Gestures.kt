package io.github.yogevm15.grafana.dashboard.chart

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs

/** What a chart does when it's touched. Offsets are in pixels from its top left corner. */
interface ChartTouch {
    /** The finger moves along the chart, after a long press or sideways. [isStart] for the first time. */
    fun onScrub(at: Offset, isStart: Boolean)
    fun onScrubEnd()
    fun onTap(at: Offset)
    /** Null when a double tap means nothing now, so that a tap doesn't have to wait for a second one. */
    val onDoubleTap: ((Offset) -> Unit)? get() = null
    /** Whether two fingers zoom. */
    val canZoom: Boolean get() = false
    /** Two fingers moved around [centroid]. */
    fun onZoom(centroid: Offset, pan: Offset, zoom: Float) = Unit
    fun onZoomEnd() = Unit
}

/**
 * The sides of the screen, where the system waits for its back gesture. A chart sees the start of it as well, and has to leave what goes
 * sideways from there alone. [place] goes to the chart itself.
 */
internal class ScreenEdges(private val insets: WindowInsets, private val density: Density, private val direction: LayoutDirection) {
    private var chart: LayoutCoordinates? = null
    val place = Modifier.onPlaced { chart = it }

    operator fun contains(at: Offset): Boolean {
        val here = chart?.takeIf { it.isAttached } ?: return false
        val x = here.localToRoot(at).x
        return x < insets.getLeft(density, direction) || x > here.findRootCoordinates().size.width - insets.getRight(density, direction)
    }

    /** Whether a finger that went down [from] there has moved like someone who goes back. */
    fun isLeaving(from: Offset, moved: Offset): Boolean = abs(moved.x) > abs(moved.y) && from in this
}

@Composable
internal fun rememberScreenEdges(): ScreenEdges {
    val insets = WindowInsets.systemGestures
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    return remember(insets, density, direction) { ScreenEdges(insets, density, direction) }
}

/** Reports touches to [touch], but leaves everything that may be scrolling up and down to the page. */
@Composable
fun Modifier.chartTouch(touch: ChartTouch): Modifier {
    val current by rememberUpdatedState(touch)
    val edges = rememberScreenEdges()
    return then(edges.place).pointerInput(edges) {
        awaitEachGesture {
            // One that stops a moving page is already consumed.
            val down = awaitFirstDown()
            when (val start = awaitStart(down, canMoveSideways = down.position !in edges)) {
                Start.Lifted -> {
                    val double = current.onDoubleTap
                    val second = double?.let { withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() } }
                    if (second == null) current.onTap(down.position) else {
                        second.consume()
                        double(second.position)
                        while (currentEvent.changes.any { it.pressed }) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
                is Start.Scrub -> {
                    current.onScrub(start.at, true)
                    var second = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) break
                        if (current.canZoom && event.changes.count { it.pressed } > 1) { second = true; break }
                        current.onScrub(change.position, false)
                    }
                    current.onScrubEnd()
                    if (second) zoom(current)
                }
                Start.Two -> zoom(current)
                Start.NotOurs -> Unit
            }
        }
    }
}

private sealed interface Start {
    data object Lifted : Start
    class Scrub(val at: Offset) : Start
    data object Two : Start
    data object NotOurs : Start

}

/** Waits until it's clear what a gesture is. */
private suspend fun AwaitPointerEventScope.awaitStart(down: PointerInputChange, canMoveSideways: Boolean): Start {
    var last = down.position
    return try {
        withTimeout(viewConfiguration.longPressTimeoutMillis) {
            var result: Start? = null
            while (result == null) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                result = when {
                    change == null || event.changes.any { it.isConsumed } -> Start.NotOurs
                    event.changes.count { it.pressed } > 1 -> Start.Two
                    !change.pressed -> { change.consume(); Start.Lifted }
                    else -> {
                        last = change.position
                        val moved = last - down.position
                        when {
                            moved.getDistance() <= viewConfiguration.touchSlop -> null
                            // Clearly sideways. Anything else is the page's.
                            canMoveSideways && abs(moved.x) > abs(moved.y) * 1.5f -> { change.consume(); Start.Scrub(last) }
                            else -> Start.NotOurs
                        }
                    }
                }
            }
            result
        }
    } catch (_: PointerEventTimeoutCancellationException) {
        Start.Scrub(last)
    }
}

private suspend fun AwaitPointerEventScope.zoom(touch: ChartTouch) {
    if (!touch.canZoom) return
    var event: PointerEvent = currentEvent
    while (event.changes.count { it.pressed } > 1) {
        event.changes.forEach { it.consume() }
        event = awaitPointerEvent()
        val centroid = event.calculateCentroid(useCurrent = false)
        if (centroid != Offset.Unspecified) touch.onZoom(centroid, event.calculatePan(), event.calculateZoom())
    }
    touch.onZoomEnd()
    // The finger that stays longer doesn't start something else.
    while (event.changes.any { it.pressed }) {
        event.changes.forEach { it.consume() }
        event = awaitPointerEvent()
    }
}
