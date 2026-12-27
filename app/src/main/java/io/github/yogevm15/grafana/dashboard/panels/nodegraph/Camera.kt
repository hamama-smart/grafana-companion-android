package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.util.lerp
import io.github.yogevm15.grafana.dashboard.chart.rememberScreenEdges
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What part of the graph is seen: [center] is in the middle of the view, and a unit is [zoom] dp. */
@Stable
internal class Camera(center: Offset = Offset.Zero, zoom: Float = 0f, isMoved: Boolean = false) {
    var center: Offset by mutableStateOf(center)
        private set
    var zoom: Float by mutableFloatStateOf(zoom)
        private set

    /** Whether someone moved it, so that it stays there when the data or the size changes. */
    var isMoved: Boolean by mutableStateOf(isMoved)
        private set
    var view: Size by mutableStateOf(Size.Zero)
    var density = 1f
    private var bounds = Rect.Zero
    private var kind: LayoutKind? = null
    private var job: Job? = null

    /** Pixels per unit. */
    val scale: Float get() = zoom * density

    fun toView(at: Offset): Offset = (at - center) * scale + Offset(view.width / 2, view.height / 2)
    fun toGraph(at: Offset): Offset = center + (at - Offset(view.width / 2, view.height / 2)) / scale.coerceAtLeast(0.001f)

    fun stop() = job?.cancel()

    fun drag(by: Offset) {
        isMoved = true
        moveTo(center - by / scale)
    }

    fun zoom(by: Float, around: Offset, pan: Offset = Offset.Zero) {
        isMoved = true
        val fixed = toGraph(around)
        zoom = (zoom * by).coerceIn(min(whole(bounds).second * 0.7f, 0.35f), MAX_ZOOM)
        moveTo(fixed - (around + pan - Offset(view.width / 2, view.height / 2)) / scale)
    }

    /** The graph never gets lost outside. */
    private fun moveTo(to: Offset) {
        center = Offset(to.x.coerceIn(bounds.left, max(bounds.left, bounds.right)), to.y.coerceIn(bounds.top, max(bounds.top, bounds.bottom)))
    }

    private fun whole(of: Rect): Pair<Offset, Float> =
        of.center to min((view.width / density - 32) / max(of.width, 1f), (view.height / density - 56) / max(of.height, 1f)).coerceIn(0.02f, LARGEST)

    /** Shows [scene] from its start position, unless it's in use. */
    fun open(scene: Scene, scope: CoroutineScope, spec: AnimationSpec<Float>) {
        bounds = scene.bounds
        // In another layout, nothing is where it was.
        if (kind != null && kind != scene.kind) isMoved = false
        kind = scene.kind
        if (isMoved && zoom > 0) return moveTo(center)
        val (at, size) = startOf(scene, view, density)
        if (zoom == 0f) { center = at; zoom = size } else glide(at, size, scope, spec)
    }

    /** All of the graph, however small that gets. */
    fun fit(scene: Scene, scope: CoroutineScope, spec: AnimationSpec<Float>) {
        val all = fitOf(scene, view, density)
        isMoved = all.second < startOf(scene, view, density).second
        glide(all.first, all.second, scope, spec)
    }

    fun zoomIn(around: Offset, scope: CoroutineScope, spec: AnimationSpec<Float>) {
        isMoved = true
        val next = if (zoom >= 1.4f) startZoom else min(zoom * 2, 1.6f)
        val fixed = toGraph(around)
        glide(fixed - (around - Offset(view.width / 2, view.height / 2)) / (next * density), next, scope, spec)
    }

    private val startZoom: Float get() = max(whole(bounds).second, READABLE)

    /** Moves as little as possible, so that [area] is inside [free], which is in pixels of the view. If it's too large, [at] is in the middle. */
    fun reveal(area: Rect, at: Offset, free: Rect, scope: CoroutineScope, spec: AnimationSpec<Float>) {
        val from = toView(area.topLeft)
        val to = toView(area.bottomRight)
        val middle = toView(at)
        fun move(low: Float, high: Float, middle: Float, first: Float, last: Float) = when {
            high - low <= last - first -> if (low < first) first - low else if (high > last) last - high else 0f
            else -> (first + last) / 2 - middle
        }
        val by = Offset(move(from.x, to.x, middle.x, free.left, free.right), move(from.y, to.y, middle.y, free.top, free.bottom))
        if (by != Offset.Zero) { isMoved = true; glide(center - by / scale, zoom, scope, spec) }
    }

    private fun glide(to: Offset, size: Float, scope: CoroutineScope, spec: AnimationSpec<Float>) {
        stop()
        val from = center
        val was = zoom
        if (from == to && was == size) return
        job = scope.launch { animate(0f, 1f, animationSpec = spec) { t, _ -> center = lerp(from, to, t); zoom = lerp(was, size, t).coerceAtLeast(0.02f) } }
    }

    fun fling(velocity: Velocity, scope: CoroutineScope) {
        stop()
        job = scope.launch {
            var last = Offset.Zero
            Animatable(Offset.Zero, Offset.VectorConverter).animateDecay(Offset(velocity.x, velocity.y), exponentialDecay(1.6f)) { drag(value - last); last = value }
        }
    }

    companion object {
        val Saver = listSaver<Camera, Any>(
            { listOf(it.center.x, it.center.y, it.zoom, it.isMoved) },
            { Camera(Offset(it[0] as Float, it[1] as Float), if (it[3] as Boolean) it[2] as Float else 0f, it[3] as Boolean) },
        )
    }
}

/** What a scene takes at a zoom, in dp, with the texts, which are wider than small circles. Relative to the graph's own start. */
private fun extent(scene: Scene, zoom: Float, density: Float): Rect {
    val by = textScale(zoom) / density
    var left = scene.bounds.left * zoom
    var top = scene.bounds.top * zoom
    var right = scene.bounds.right * zoom
    var bottom = scene.bounds.bottom * zoom
    for (i in 0 until scene.size) {
        if (scene.titleFrom[i] > zoom) continue
        val half = scene.texts[i].width * by / 2
        left = min(left, scene.placement.xs[i] * zoom - half)
        right = max(right, scene.placement.xs[i] * zoom + half)
        val high = (if (scene.subtitleFrom[i] > zoom) scene.texts[i].high else scene.texts[i].higher) * by
        bottom = max(bottom, (scene.placement.ys[i] + scene.graph.nodes[i].radius) * zoom + TEXT_GAP + high)
        top = min(top, (scene.placement.ys[i] - scene.graph.nodes[i].radius) * zoom)
    }
    return Rect(left, top, right, bottom)
}

private const val MARGIN = 14f

/** A few nodes don't have to fill the whole view. */
private const val LARGEST = 0.85f

/** The middle and zoom with which all of it is seen, as large as possible. */
internal fun fitOf(scene: Scene, view: Size, density: Float): Pair<Offset, Float> {
    val width = view.width / density - 2 * MARGIN
    val height = view.height / density - 2 * MARGIN
    var low = 0.02f
    var high = LARGEST
    if (extent(scene, high, density).let { it.width <= width && it.height <= height }) low = high else repeat(14) {
        val zoom = (low + high) / 2
        if (extent(scene, zoom, density).let { it.width <= width && it.height <= height }) low = zoom else high = zoom
    }
    return extent(scene, low, density).center / low to low
}

/** All of it if most titles, and that of the most connected node, can still be read, else the part with the most connected nodes. */
internal fun startOf(scene: Scene, view: Size, density: Float): Pair<Offset, Float> {
    val all = fitOf(scene, view, density)
    if (all.second >= READABLE * 0.85f || scene.size == 0) return all
    val hasTitles = scene.titleFrom.count { it <= all.second } * 2 >= scene.size && scene.titleFrom[scene.graph.weights.indices.maxBy { scene.graph.weights[it] }] <= all.second
    if (all.second >= READABLE * 0.58f && hasTitles) return all
    val area = extent(scene, READABLE, density)
    val width = view.width / density - 2 * MARGIN
    val height = view.height / density - 2 * MARGIN
    fun inside(at: Float, low: Float, high: Float, size: Float) = if (high - low <= size) (low + high) / 2 else at.coerceIn(low + size / 2, high - size / 2)
    val xs = FloatArray(scene.size) { scene.placement.xs[it] * READABLE }
    val ys = FloatArray(scene.size) { scene.placement.ys[it] * READABLE }
    val views = (0 until scene.size).map { Offset(inside(xs[it], area.left, area.right, width), inside(ys[it] + 12, area.top, area.bottom, height)) }
    val best = views.maxBy { at ->
        var sum = 0
        for (i in xs.indices) {
            val r = scene.graph.nodes[i].radius * READABLE
            val side = max(r, scene.texts[i].width * textScale(READABLE) / density / 2)
            val isSeen = xs[i] - side >= at.x - width / 2 && xs[i] + side <= at.x + width / 2 && ys[i] - r >= at.y - height / 2 && ys[i] + r + 24 <= at.y + height / 2
            if (isSeen) sum += 1 + scene.graph.weights[i]
        }
        sum
    }
    return best / READABLE to READABLE
}

/** One finger moves the graph, two zoom it, and a second tap zooms in. Only for the full screen, where nothing else scrolls. */
@Composable
internal fun Modifier.movingFreely(camera: Camera, scope: CoroutineScope, onTap: (Offset) -> Unit, onDoubleTap: (Offset) -> Unit): Modifier {
    val tap by rememberUpdatedState(onTap)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val edges = rememberScreenEdges()
    return then(edges.place).pointerInput(camera, edges) {
        var lastTap = 0L
        var lastAt = Offset.Zero
        awaitEachGesture {
            val down = awaitFirstDown()
            camera.stop()
            val tracker = VelocityTracker()
            var moved = Offset.Zero
            var isMoving = false
            var hadTwo = false
            var up = down
            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) { up = event.changes.first(); break }
                val pan = event.calculatePan()
                moved += pan
                if (pressed.size > 1) hadTwo = true
                if (!isMoving && (pressed.size > 1 || moved.getDistance() > viewConfiguration.touchSlop)) isMoving = true
                if (!isMoving) continue
                if (!hadTwo && edges.isLeaving(down.position, moved)) return@awaitEachGesture
                if (pressed.size == 1) camera.drag(pan)
                else event.calculateCentroid(useCurrent = false).let { if (it != Offset.Unspecified) camera.zoom(event.calculateZoom(), it, pan) }
                if (pressed.size == 1) tracker.addPosition(pressed[0].uptimeMillis, pressed[0].position)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            up.consume()
            when {
                isMoving -> if (!hadTwo) tracker.calculateVelocity().let { v ->
                    val most = viewConfiguration.maximumFlingVelocity
                    if (Offset(v.x, v.y).getDistance() > 50 * camera.density) camera.fling(Velocity(v.x.coerceIn(-most, most), v.y.coerceIn(-most, most)), scope)
                }
                up.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis -> tap(down.position)
                up.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis && (up.position - lastAt).getDistance() < viewConfiguration.touchSlop * 4 -> {
                    lastTap = 0
                    doubleTap(up.position)
                }
                else -> { lastTap = up.uptimeMillis; lastAt = up.position; tap(up.position) }
            }
        }
    }
}
