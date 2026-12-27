package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** How to place the nodes. [id] is what the panel's options call it. */
internal enum class LayoutKind(val id: String) {
    LAYERED("layered"), FORCE("force"), GRID("grid");

    companion object {
        fun of(id: String?): LayoutKind = entries.firstOrNull { it.id == id } ?: LAYERED
    }
}

/** Which way the layers of a graph follow each other. */
internal enum class Flow { NONE, RIGHT, DOWN }

/** What has to find a place: circles with a text below. */
internal class Boxes(val radius: FloatArray, val textWidth: FloatArray, val textHeight: FloatArray) {
    val size: Int get() = radius.size
    fun side(i: Int): Float = max(radius[i], textWidth[i] / 2)
    fun below(i: Int): Float = radius[i] + textHeight[i]
    fun only(kept: IntArray): Boxes = Boxes(radius.at(kept), textWidth.at(kept), textHeight.at(kept))
}

private fun FloatArray.at(places: IntArray) = FloatArray(places.size) { this[places[it]] }

/** Where the nodes are, by their middle. [bends] are points a long edge goes through between its ends: x, y, x, y… */
internal class Placement(val xs: FloatArray, val ys: FloatArray, val bends: Map<Int, FloatArray> = emptyMap(), val flow: Flow = Flow.NONE) {
    fun only(kept: IntArray): Placement = Placement(xs.at(kept), ys.at(kept), flow = flow)
}

/** Nodes that are connected, by their numbers in the whole graph, with the edges between them in numbers of their own. */
internal class Part(val nodes: IntArray, val boxes: Boxes, val from: IntArray, val to: IntArray, /** Their numbers in the whole graph. */ val edges: IntArray)

internal const val GAP = 18f
private const val PARTS_GAP = 48f

/**
 * Places nodes so that they fill a view of the shape [aspect] (width by height) well. The same graph always gets the same places.
 * [from] and [to] are the ends of the edges. [before] says where the nodes were, NaN for new ones, so that a slightly different graph
 * looks much the same.
 */
internal fun place(boxes: Boxes, from: IntArray, to: IntArray, kind: LayoutKind, aspect: Float, before: Placement? = null): Placement {
    if (boxes.size == 0) return Placement(FloatArray(0), FloatArray(0))
    if (kind == LayoutKind.GRID) return grid(boxes, aspect)
    val (single, parts) = partsOf(boxes, from, to).partition { it.nodes.size == 1 }
    val isForce = kind == LayoutKind.FORCE || parts.isNotEmpty() && isStar(parts[0])
    val choices = parts.map { part ->
        val own = before?.only(part.nodes)
        if (isForce) listOf(force(part, own, aspect)) else layered(part, own)
    }
    val alone = single.map { it.nodes[0] }.toIntArray()
    val none = IntArray(0)
    val rest = if (alone.isEmpty()) emptyList() else listOf(Part(alone, boxes.only(alone), none, none, none) to grid(boxes.only(alone), aspect))
    if (parts.isEmpty()) return rest[0].second
    // All parts flow the same way, whichever uses the view better.
    val packed = choices[0].indices.map { choice -> pack(boxes.size, parts.mapIndexed { i, part -> part to choices[i][choice] } + rest, aspect) }
    // As before, unless another way is clearly better. To the right is how Grafana does it.
    val last = before?.flow?.takeIf { it != Flow.NONE }
    return packed.maxBy { (placement, fit) -> fit * if (placement.flow != (last ?: Flow.RIGHT)) 1f else if (last != null) 1.3f else 1.1f }.first.stretched(aspect)
}

/** Uses the room that's left above and below, or on the sides, for more distance. Texts need it. */
private fun Placement.stretched(aspect: Float): Placement {
    val width = xs.max() - xs.min() + 4 * RADIUS
    val height = ys.max() - ys.min() + 4 * RADIUS
    val byX = (height * aspect / width).coerceIn(1f, 1.5f)
    val byY = (width / aspect / height).coerceIn(1f, 1.5f)
    return Placement(
        FloatArray(xs.size) { xs[it] * byX }, FloatArray(ys.size) { ys[it] * byY },
        bends.mapValues { (_, b) -> FloatArray(b.size) { b[it] * if (it % 2 == 0) byX else byY } }, flow,
    )
}

/** One node with most others around it. In layers, that's a very long line. */
private fun isStar(part: Part): Boolean = neighboursOf(part.nodes.size, part.from, part.to).maxOf { it.size }.let { it >= 16 && it * 10 >= part.nodes.size * 6 }

/** The parts that aren't connected to each other, largest first. */
internal fun partsOf(boxes: Boxes, from: IntArray, to: IntArray): List<Part> {
    val parent = IntArray(boxes.size) { it }
    fun root(of: Int): Int {
        var i = of
        while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i] }
        return i
    }
    for (e in from.indices) {
        val a = root(from[e])
        val b = root(to[e])
        if (a != b) parent[max(a, b)] = min(a, b)
    }
    val groups = parent.indices.groupBy(::root).values.map { it.toIntArray() }.sortedByDescending { it.size }
    val place = IntArray(boxes.size)
    val group = IntArray(boxes.size)
    groups.forEachIndexed { g, nodes -> nodes.forEachIndexed { i, node -> place[node] = i; group[node] = g } }
    val edges = from.indices.groupBy { group[from[it]] }
    return groups.mapIndexed { g, nodes ->
        val own = edges[g].orEmpty().toIntArray()
        Part(nodes, boxes.only(nodes), IntArray(own.size) { place[from[own[it]]] }, IntArray(own.size) { place[to[own[it]]] }, own)
    }
}

/** How large something can be drawn in a view of this shape. */
private fun fit(width: Float, height: Float, aspect: Float): Float = min(aspect / width, 1 / height)

private fun grid(boxes: Boxes, aspect: Float): Placement {
    val n = boxes.size
    var side = 0f
    var above = 0f
    var below = 0f
    for (i in 0 until n) { side = max(side, boxes.side(i)); above = max(above, boxes.radius[i]); below = max(below, boxes.below(i)) }
    val width = side * 2 + GAP
    val height = above + below + GAP
    val columns = (1..n).maxBy { fit(it * width, ((n + it - 1) / it) * height, aspect) }
    return Placement(FloatArray(n) { it % columns * width }, FloatArray(n) { it / columns * height })
}

/** Puts parts next to and below each other so that all can be large. Returns also how large. */
private fun pack(size: Int, parts: List<Pair<Part, Placement>>, aspect: Float): Pair<Placement, Float> {
    class Block(val part: Part, val placement: Placement) {
        val left = minOf(part.nodes.indices.minOf { placement.xs[it] - part.boxes.side(it) }, bends(0).minOrNull() ?: Float.MAX_VALUE)
        val top = minOf(part.nodes.indices.minOf { placement.ys[it] - part.boxes.radius[it] }, bends(1).minOrNull() ?: Float.MAX_VALUE)
        val width = maxOf(part.nodes.indices.maxOf { placement.xs[it] + part.boxes.side(it) }, bends(0).maxOrNull() ?: -Float.MAX_VALUE) - left
        val height = maxOf(part.nodes.indices.maxOf { placement.ys[it] + part.boxes.below(it) }, bends(1).maxOrNull() ?: -Float.MAX_VALUE) - top
        var x = 0f
        var y = 0f

        /** All x, or all y. */
        private fun bends(first: Int) = placement.bends.values.asSequence().flatMap { b -> (first until b.size step 2).asSequence().map { b[it] } }
    }

    val blocks = parts.map { (part, placement) -> Block(part, placement) }
    /** Rows of at most this width. Returns the size of it all. */
    fun arrange(most: Float): Pair<Float, Float> {
        var y = 0f
        var widest = 0f
        val row = ArrayList<Block>()
        fun close() {
            val height = row.maxOf { it.height }
            row.forEach { it.y = y + (height - it.height) / 2 }
            y += height + PARTS_GAP
            row.clear()
        }
        var x = 0f
        for (b in blocks) {
            if (row.isNotEmpty() && x + b.width > most) { close(); x = 0f }
            b.x = x
            row += b
            x += b.width + PARTS_GAP
            widest = max(widest, x - PARTS_GAP)
        }
        close()
        return widest to y - PARTS_GAP
    }
    val narrowest = blocks.maxOf { it.width }
    val all = blocks.sumOf { it.width.toDouble() + PARTS_GAP }.toFloat()
    fun widthOf(i: Int) = narrowest + (all - narrowest) * i / 24
    val best = if (blocks.size == 1) 24 else (0..24).maxBy { i -> arrange(widthOf(i)).let { (w, h) -> fit(w, h, aspect) } }
    val (width, height) = arrange(widthOf(best) + 1)
    val xs = FloatArray(size)
    val ys = FloatArray(size)
    val bends = HashMap<Int, FloatArray>()
    for (b in blocks) {
        val dx = b.x - b.left
        val dy = b.y - b.top
        b.part.nodes.forEachIndexed { i, node -> xs[node] = b.placement.xs[i] + dx; ys[node] = b.placement.ys[i] + dy }
        b.placement.bends.forEach { (e, points) -> bends[b.part.edges[e]] = FloatArray(points.size) { points[it] + if (it % 2 == 0) dx else dy } }
    }
    return Placement(xs, ys, bends, parts[0].second.flow) to fit(width, height, aspect)
}

/** Connected nodes pull each other, all others push. */
private fun force(part: Part, before: Placement?, aspect: Float): Placement {
    val n = part.nodes.size
    val boxes = part.boxes
    val xs = FloatArray(n)
    val ys = FloatArray(n)
    val wide = FloatArray(n) { boxes.side(it) }
    val ideal = 50f + wide.average().toFloat() + 0.4f * boxes.textHeight.average().toFloat()
    // From the middle outwards, neighbours close to each other, all of them on a spiral.
    val next = neighboursOf(n, part.from, part.to)
    val order = ArrayList<Int>(n)
    val seen = BooleanArray(n)
    order += (0 until n).maxBy { next[it].size }
    seen[order[0]] = true
    var at = 0
    while (at < order.size) for (o in next[order[at++]]) if (!seen[o]) { seen[o] = true; order += o }
    order.forEachIndexed { i, node ->
        val angle = i * PI * (3 - sqrt(5.0))
        val away = ideal * 0.8f * sqrt(i.toFloat())
        xs[node] = away * cos(angle).toFloat()
        ys[node] = away * sin(angle).toFloat()
    }
    val known = if (before == null) 0 else (0 until n).count { !before.xs[it].isNaN() }
    val isKnown = known * 2 > n
    if (isKnown) {
        for (i in 0 until n) if (!before!!.xs[i].isNaN()) { xs[i] = before.xs[i]; ys[i] = before.ys[i] }
        // A new node starts next to one it's connected to.
        for (i in 0 until n) if (before!!.xs[i].isNaN()) next[i].firstOrNull { !before.xs[it].isNaN() }?.let { o ->
            xs[i] = before.xs[o] + (i % 7 - 3) * 20f
            ys[i] = before.ys[o] + ideal * 0.6f
        }
    }
    val steps = if (isKnown) 80 else (40_000 / n).coerceIn(120, 400)
    val hottest = if (isKnown) ideal * 0.15f else ideal * 1.2f
    val dx = FloatArray(n)
    val dy = FloatArray(n)
    val push = ideal * ideal
    for (step in 0 until steps) {
        dx.fill(0f)
        dy.fill(0f)
        for (i in 0 until n) for (j in i + 1 until n) {
            var x = xs[i] - xs[j]
            var y = ys[i] - ys[j]
            var d2 = x * x + y * y
            if (d2 < 1f) { x = (i - j) * 0.7f; y = 1f; d2 = x * x + y * y }
            val f = push / d2
            dx[i] += x * f; dy[i] += y * f
            dx[j] -= x * f; dy[j] -= y * f
        }
        for (e in part.from.indices) {
            val a = part.from[e]
            val b = part.to[e]
            if (a == b) continue
            val x = xs[a] - xs[b]
            val y = ys[a] - ys[b]
            // A node with many edges would be pulled apart.
            val f = sqrt(x * x + y * y) / ideal / sqrt(min(next[a].size, next[b].size).coerceAtLeast(1).toFloat())
            dx[a] -= x * f; dy[a] -= y * f
            dx[b] += x * f; dy[b] += y * f
        }
        val heat = hottest * (1 - step.toFloat() / steps).let { it * it } + 0.5f
        for (i in 0 until n) {
            // To the middle, so that arms don't get too long.
            val fx = dx[i] - xs[i] * 0.12f
            val fy = dy[i] - ys[i] * 0.12f
            val length = sqrt(fx * fx + fy * fy)
            if (length > 0f) { val move = min(length, heat) / length; xs[i] += fx * move; ys[i] += fy * move }
        }
    }
    if (!isKnown) turn(xs, ys, isWide = aspect >= 1)
    separate(boxes, xs, ys)
    return Placement(xs, ys)
}

/** Turns the longer side of a cloud of points the way the view is longer. */
private fun turn(xs: FloatArray, ys: FloatArray, isWide: Boolean) {
    val mx = xs.average()
    val my = ys.average()
    var xx = 0.0
    var yy = 0.0
    var xy = 0.0
    for (i in xs.indices) { val x = xs[i] - mx; val y = ys[i] - my; xx += x * x; yy += y * y; xy += x * y }
    val angle = -0.5 * atan2(2 * xy, xx - yy) + if (isWide) 0.0 else PI / 2
    val c = cos(angle)
    val s = sin(angle)
    for (i in xs.indices) { val x = xs[i] - mx; val y = ys[i] - my; xs[i] = (x * c - y * s).toFloat(); ys[i] = (x * s + y * c).toFloat() }
}

/** Moves nodes apart until no circle or text covers another. */
private fun separate(boxes: Boxes, xs: FloatArray, ys: FloatArray) {
    repeat(400) { round ->
        // Where too much is in one place, everything makes room.
        if (round % 40 == 39) for (i in xs.indices) { xs[i] *= 1.1f; ys[i] *= 1.1f }
        var isDone = true
        for (i in xs.indices) for (j in i + 1 until xs.size) {
            val x = xs[j] - xs[i]
            val y = ys[j] - ys[i]
            val overX = boxes.side(i) + boxes.side(j) + GAP / 2 - abs(x)
            if (overX <= 0) continue
            val overY = GAP / 2 - abs(y) + if (y >= 0) boxes.below(i) + boxes.radius[j] else boxes.below(j) + boxes.radius[i]
            if (overY <= 0) continue
            isDone = false
            if (overX < overY) (if (x >= 0) overX else -overX).let { xs[i] -= it / 2; xs[j] += it / 2 }
            else (if (y >= 0) overY else -overY).let { ys[i] -= it / 2; ys[j] += it / 2 }
        }
        if (isDone) return
    }
}

/** The nodes next to each one, each once and never itself. */
internal fun neighboursOf(size: Int, from: IntArray, to: IntArray): Array<IntArray> {
    val all = Array(size) { LinkedHashSet<Int>() }
    for (e in from.indices) if (from[e] != to[e]) { all[from[e]] += to[e]; all[to[e]] += from[e] }
    return Array(size) { all[it].toIntArray() }
}
