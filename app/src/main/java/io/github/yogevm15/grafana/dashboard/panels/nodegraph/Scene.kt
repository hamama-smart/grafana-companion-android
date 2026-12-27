package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** The least zoom with everything readable, in dp per unit. Below it the texts would be larger than what they belong to. */
internal const val READABLE = 0.52f
internal const val MAX_ZOOM = 3f

/** Texts get smaller and larger with the circles, but only as far as they're good to read. */
internal fun textScale(zoom: Float): Float = (zoom / 0.7f).coerceIn(0.86f, 1.6f)

internal class TextStyles(val title: TextStyle, val subtitle: TextStyle, val main: TextStyle, val secondary: TextStyle)

/** What's written in and below a circle, at a [textScale] of 1. */
internal class NodeText(
    val title: TextLayoutResult, val subtitle: TextLayoutResult?,
    /** The longest way first, for small circles shorter ones. */
    val main: List<TextLayoutResult>, val secondary: List<TextLayoutResult>,
) {
    val width: Float get() = max(title.size.width, subtitle?.size?.width ?: 0).toFloat()
    val high: Float get() = title.size.height.toFloat()
    /** With the subtitle, which is the first to go when there's no room. */
    val higher: Float get() = high + (subtitle?.size?.height ?: 0)
}

/** Everything that's drawn, worked out before. */
internal class Scene(
    val graph: Graph,
    val placement: Placement,
    val texts: List<NodeText>,
    /** The zoom from which there's room for the title below each node, */
    val titleFrom: FloatArray,
    /** and for the subtitle too. */
    val subtitleFrom: FloatArray,
    /** How many nodes next to each one aren't here. */
    val hidden: IntArray,
    /** Of the whole graph. */
    val total: Int,
    val kind: LayoutKind,
    /** Pixels per dp in [texts]. */
    val density: Float,
    before: Scene?,
) {
    val size: Int get() = graph.nodes.size

    /** Where each node was before and what its ring looked like, to move on from there. Null for a new one. */
    val past: List<Past?>? = before?.let { b ->
        val hasSameArcs = b.graph.arcs.map { it.name } == graph.arcs.map { it.name }
        graph.nodes.map { n -> b.places[n.id]?.let { i -> Past(b.at(i), b.graph.nodes[i].arcs.takeIf { hasSameArcs }) } }
    }?.takeIf { all ->
        // Too many edges to bend them for every frame.
        graph.edges.size < 1500 && all.indices.any { i -> all[i].let { it == null || it.at != at(i) || it.arcs?.contentEquals(graph.nodes[i].arcs) != true } }
    }
    val lanes: FloatArray = lanesOf(graph.edges)
    val places: Map<String, Int> = HashMap<String, Int>(size * 2).also { all -> graph.nodes.forEachIndexed { i, n -> all[n.id] = i } }

    fun at(i: Int) = Offset(placement.xs[i], placement.ys[i])

    /** The circles with some room for the texts, which don't grow like them. */
    val bounds: Rect = run {
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (i in 0 until size) {
            val r = graph.nodes[i].radius
            left = min(left, placement.xs[i] - r); right = max(right, placement.xs[i] + r)
            top = min(top, placement.ys[i] - r); bottom = max(bottom, placement.ys[i] + r)
        }
        for (b in placement.bends.values) for (i in b.indices step 2) {
            left = min(left, b[i]); right = max(right, b[i])
            top = min(top, b[i + 1]); bottom = max(bottom, b[i + 1])
        }
        for (e in graph.edges) if (e.from == e.to) {
            val beside = graph.nodes[e.from].radius * 0.9f + 30
            top = min(top, placement.ys[e.from] - graph.nodes[e.from].radius - beside * 0.5f)
            right = max(right, placement.xs[e.from] + graph.nodes[e.from].radius + beside * 0.5f)
        }
        if (size == 0) Rect.Zero else Rect(left, top, right, bottom)
    }

    /** The order in which nodes appear: along the flow, or from left to right. */
    val turns: FloatArray = FloatArray(size) { i ->
        val isDown = placement.flow == Flow.DOWN
        val length = if (isDown) bounds.height else bounds.width
        if (length <= 0) 0f else ((if (isDown) placement.ys[i] - bounds.top else placement.xs[i] - bounds.left) / length).coerceIn(0f, 1f)
    }

    fun curve(edge: Int, from: Offset, to: Offset, bends: FloatArray? = placement.bends[edge]): Curve {
        val e = graph.edges[edge]
        return curveOf(e, from, to, graph.nodes[e.from].radius, graph.nodes[e.to].radius, bends, placement.flow, lanes[edge])
    }

    val curves: List<Curve> by lazy(LazyThreadSafetyMode.PUBLICATION) { graph.edges.mapIndexed { i, e -> curve(i, at(e.from), at(e.to)) } }

    /** Whether the edges say something here: in a grid they'd be a mess, so only those of a selected node are shown. */
    val showsEdges: Boolean get() = kind != LayoutKind.GRID || graph.hasFixedPlaces
}

internal class Past(val at: Offset, val arcs: FloatArray?)

/** Which nodes to show: the most connected ones, and all around those in [open]. */
internal data class Selection(val limit: Int, val open: Set<String> = emptySet())

/** [density] is that of [measurer]. [aspect] is of the place to fill. */
internal fun sceneOf(
    whole: Graph, selection: Selection, kind: LayoutKind, aspect: Float, measurer: TextMeasurer, styles: TextStyles, density: Float, before: Scene?,
): Scene {
    val kept = whole.most(selection.limit, selection.open)
    val graph = if (kept.size == whole.nodes.size) whole else whole.only(kept)
    val isIn = BooleanArray(whole.nodes.size)
    kept.forEach { isIn[it] = true }
    val hidden = IntArray(kept.size) { i -> if (graph === whole) 0 else whole.neighbours(kept[i]).count { !isIn[it] } }

    fun text(text: String, style: TextStyle, width: Float, lines: Int = 1) = measurer.measure(
        text, style, TextOverflow.Ellipsis, maxLines = lines, constraints = Constraints(maxWidth = (width * density).toInt()), skipCache = true,
    )
    fun stat(value: DisplayValue?, style: TextStyle): List<TextLayoutResult> =
        if (value == null) emptyList() else waysToWrite(value).map { measurer.measure(it, style, maxLines = 1, softWrap = false, skipCache = true) }
    val texts = graph.nodes.map { n ->
        NodeText(
            text(n.title.breakable(), styles.title, 104f, 2), n.subtitle.takeIf { it.isNotEmpty() && it != n.title }?.let { text(it, styles.subtitle, 112f) },
            stat(n.main, styles.main), stat(n.secondary, styles.secondary),
        )
    }
    val same = before?.takeIf { it.kind == kind && isClose(it, aspect) }?.placesFor(graph)
    val placement = when {
        graph.hasFixedPlaces -> Placement(FloatArray(kept.size) { graph.nodes[it].fixed!!.x }, FloatArray(kept.size) { graph.nodes[it].fixed!!.y })
        same != null -> same
        else -> {
            // As large as they'll be at a zoom where everything can be read.
            val unit = textScale(READABLE) / READABLE / density
            val boxes = Boxes(
                FloatArray(kept.size) { graph.nodes[it].radius }, FloatArray(kept.size) { texts[it].width * unit },
                FloatArray(kept.size) { (texts[it].high + TEXT_GAP * density) * unit },
            )
            val last = before?.takeIf { it.kind == kind }?.let { b ->
                fun old(i: Int, of: FloatArray) = b.places[graph.nodes[i].id]?.let { of[it] } ?: Float.NaN
                Placement(FloatArray(kept.size) { old(it, b.placement.xs) }, FloatArray(kept.size) { old(it, b.placement.ys) }, flow = b.placement.flow)
            }?.takeIf { p -> p.xs.count { !it.isNaN() } * 2 > kept.size }
            place(boxes, IntArray(graph.edges.size) { graph.edges[it].from }, IntArray(graph.edges.size) { graph.edges[it].to }, kind, aspect, last)
        }
    }
    val titles = textRoom(graph, placement, texts, density) { it.high }
    val both = textRoom(graph, placement, texts, density) { it.higher }
    val subtitles = FloatArray(kept.size) { max(max(titles[it], both[it]), READABLE * 0.9f) }
    val scene = Scene(graph, placement, texts, titles, subtitles, hidden, whole.nodes.size, kind, density, before)
    // Now, and not when it's first drawn.
    scene.curves
    return scene
}

/** Between a circle and the text below it, in dp. */
internal const val TEXT_GAP = 5f

/** Allows a break where names of services have none. */
private fun String.breakable(): String = replace(BREAKS, "$0\u200B")

private val BREAKS = Regex("[-_./:@](?=\\w)")

/** The same places, when the same nodes are connected in the same way, whatever their order and values are now. */
private fun Scene.placesFor(other: Graph): Placement? {
    if (size != other.nodes.size || graph.edges.size != other.edges.size) return null
    val old = IntArray(size) { i -> places[other.nodes[i].id]?.takeIf { graph.nodes[it].radius == other.nodes[i].radius } ?: return null }
    val edges = HashMap<Long, Int>()
    fun key(from: Int, to: Int) = from.toLong() shl 32 or to.toLong()
    graph.edges.forEachIndexed { i, e -> edges[key(e.from, e.to)] = i }
    val bends = HashMap<Int, FloatArray>()
    other.edges.forEachIndexed { i, e -> placement.bends[edges[key(old[e.from], old[e.to])] ?: return null]?.let { bends[i] = it } }
    return placement.only(old).let { Placement(it.xs, it.ys, bends, it.flow) }
}

/** Whether a place made for something else still fits: a graph doesn't turn around because a legend got a second line. */
private fun isClose(before: Scene, aspect: Float): Boolean {
    val was = before.bounds.width / before.bounds.height.coerceAtLeast(1f)
    val isWide = aspect > 1.25f
    val isHigh = aspect < 0.8f
    return !(isWide && before.placement.flow == Flow.DOWN && was < 1) && !(isHigh && before.placement.flow == Flow.RIGHT && was > 1)
}

/**
 * The zoom from which the text of each node covers no other circle, and no text of a node that matters more. At a lower one it's left out.
 * This only depends on the zoom, so that nothing flickers while the graph is moved.
 */
private fun textRoom(graph: Graph, placement: Placement, texts: List<NodeText>, density: Float, height: (NodeText) -> Float): FloatArray {
    val n = texts.size
    val result = FloatArray(n)
    val order = (0 until n).sortedWith(compareByDescending<Int> { graph.weights[it] }.thenBy { it })
    val wide = FloatArray(n) { texts[it].width / density + 4 }
    val high = FloatArray(n) { height(texts[it]) / density + TEXT_GAP }
    fun radius(i: Int) = graph.nodes[i].radius
    order.forEachIndexed { turn, i ->
        var least = 0f
        for (j in 0 until n) if (j != i) {
            val dx = abs(placement.xs[i] - placement.xs[j])
            val dy = placement.ys[j] - placement.ys[i]
            // The circle of j, which may only be reached by the text of i when it's further down.
            val below = dy - radius(j) - radius(i)
            if (dy + radius(j) > radius(i)) least = max(least, min(wide[i] / 2 / (dx - radius(j)).orNever(), high[i] / below.orNever()))
        }
        for (k in 0 until turn) {
            val j = order[k]
            val apart = min((wide[i] + wide[j]) / 2 / abs(placement.xs[i] - placement.xs[j]).orNever(), run {
                // Texts start below their circles, which can have different sizes.
                val dy = placement.ys[j] + radius(j) - placement.ys[i] - radius(i)
                (if (dy >= 0) high[i] else high[j]) / abs(dy).orNever()
            })
            // One that isn't there yet at that zoom is in nobody's way.
            val zoom = zoomFor(apart)
            if (result[j] < zoom) result[i] = max(result[i], zoom)
        }
        result[i] = max(result[i], zoomFor(least))
    }
    return result
}

private fun Float.orNever() = if (this > 0.01f) this else 0.01f

/** Texts of this size next to each other have room when the zoom, divided by the [textScale] it gives, is [ratio]. */
private fun zoomFor(ratio: Float): Float = if (ratio >= 0.7f) ratio * 1.6f else ratio * 0.86f

/** The room in a circle at a distance from its middle. */
internal fun roomIn(radius: Float, away: Float): Float = 2 * sqrt((radius * radius - away * away).coerceAtLeast(0f))
