package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import kotlin.math.max
import kotlin.math.min

/** Something with a size, in groups inside of groups: a tile of a treemap or a bubble. */
internal class TreeNode(val name: String, private val parent: TreeNode? = null) {
    val children: List<TreeNode> get() = list
    private val list = mutableListOf<TreeNode>()
    private val byName = HashMap<String, TreeNode>()
    /** Of a leaf. */
    var value: Double = 0.0
    var text: String = ""
    var color: Color = Color.Unspecified
    /** More about it, by the names of the fields. */
    var details: List<Pair<String, String>> = emptyList()
    var links: () -> List<ResolvedLink> = { emptyList() }

    val isLeaf: Boolean get() = children.isEmpty()

    /** Of all that is in it. */
    val size: Double by lazy { if (isLeaf) value.takeIf { it.isFinite() && it > 0 } ?: 0.0 else children.sumOf { it.size } }

    fun child(name: String): TreeNode = byName.getOrPut(name) { TreeNode(name, this).also { list += it } }

    /** The leaf at the end of [path], with the groups on the way made where they're missing. */
    fun leaf(path: List<String>): TreeNode = path.fold(this) { node, name -> node.child(name) }

    /** Whether it stands for the same as one from other data. */
    fun isLike(other: TreeNode): Boolean = name == other.name && (parent === other.parent || parent != null && other.parent != null && parent.isLike(other.parent))

    fun leaves(): Sequence<TreeNode> = if (isLeaf) sequenceOf(this) else children.asSequence().flatMap { it.leaves() }
}

/** A node at its place. [path] names the groups around it. */
internal class Tile(val node: TreeNode, val at: Rect, /** Where the name of a group stands; null when there's no room for it. */ val title: Rect?, val path: List<String>)

private const val MAX_DEPTH = 6

/** Divides [room] among the children of [node], each as large as its share. Groups come before what's in them. */
internal fun treemap(node: TreeNode, room: Rect, tiling: String?, gap: Float, titleHeight: Float, minTitleWidth: Float): List<Tile> = buildList {
    fun divide(of: TreeNode, inside: Rect, path: List<String>) {
        if (path.size > MAX_DEPTH || inside.width < 1 || inside.height < 1) return
        val children = of.children.filter { it.size > 0 }.sortedByDescending { it.size }
        val places = when (tiling) {
            "treemapDice" -> strip(children, inside, isAcross = true)
            "treemapSlice" -> strip(children, inside, isAcross = false)
            "treemapSliceDice" -> strip(children, inside, isAcross = path.size % 2 == 1)
            else -> squarify(children, inside)
        }
        children.forEachIndexed { i, child ->
            val place = places[i].deflate(min(gap / 2, min(places[i].width, places[i].height) / 4))
            if (child.isLeaf) add(Tile(child, place, null, path)) else {
                val hasTitle = place.height > titleHeight * 2 && place.width > minTitleWidth
                val pad = if (hasTitle) gap else 0f
                add(Tile(child, place, if (hasTitle) Rect(place.left, place.top, place.right, place.top + titleHeight) else null, path))
                divide(child, Rect(place.left + pad, place.top + if (hasTitle) titleHeight else 0f, place.right - pad, place.bottom - pad), path + child.name)
            }
        }
    }
    divide(node, room, emptyList())
}

private fun strip(nodes: List<TreeNode>, room: Rect, isAcross: Boolean): List<Rect> {
    val all = nodes.sumOf { it.size }
    var done = 0.0
    return nodes.map { node ->
        val from = (done / all).toFloat()
        done += node.size
        val to = (done / all).toFloat()
        if (isAcross) Rect(room.left + room.width * from, room.top, room.left + room.width * to, room.bottom)
        else Rect(room.left, room.top + room.height * from, room.right, room.top + room.height * to)
    }
}

/** Fills the shorter side row by row, each with as many as make its tiles nearest to squares (Bruls, Huizing and van Wijk). */
private fun squarify(nodes: List<TreeNode>, room: Rect): List<Rect> {
    val all = nodes.sumOf { it.size }
    if (all <= 0) return nodes.map { Rect.Zero }
    val scale = room.width.toDouble() * room.height / all
    val areas = nodes.map { it.size * scale }
    val places = ArrayList<Rect>(nodes.size)
    var rest = room
    var at = 0
    while (at < areas.size) {
        val side = min(rest.width, rest.height).toDouble()
        var end = at + 1
        var sum = areas[at]
        fun worst(sum: Double, smallest: Double) = (sum * sum / (side * side)).let { depth -> max(side * side * areas[at] / (sum * sum), depth / smallest) }
        while (end < areas.size && worst(sum + areas[end], areas[end]) <= worst(sum, areas[end - 1])) sum += areas[end++]
        val depth = if (side > 0) (sum / side).toFloat() else 0f
        var along = 0f
        for (i in at until end) {
            val length = if (sum > 0) (areas[i] / sum * side).toFloat() else 0f
            places += if (rest.width >= rest.height) Rect(rest.left, rest.top + along, rest.left + depth, rest.top + along + length)
            else Rect(rest.left + along, rest.top, rest.left + along + length, rest.top + depth)
            along += length
        }
        rest = if (rest.width >= rest.height) Rect(min(rest.left + depth, rest.right), rest.top, rest.right, rest.bottom) else Rect(rest.left, min(rest.top + depth, rest.bottom), rest.right, rest.bottom)
        at = end
    }
    return places
}

/** A circle around everything in a [node]. */
internal class Bubble(val node: TreeNode, val x: Double, val y: Double, val r: Double, val depth: Int, val path: List<String>)

private class Circle(var x: Double, var y: Double, var r: Double)

private const val MOST_BUBBLES = 300

/** Packs the children of [root] into circles inside of circles, whose areas go by their size. The outermost has the radius 1. */
internal fun pack(root: TreeNode): List<Bubble> {
    class Packed(val node: TreeNode, val inside: List<Pair<Packed, Circle>>, val r: Double)

    fun packed(node: TreeNode, depth: Int): Packed {
        if (node.isLeaf || depth > MAX_DEPTH) return Packed(node, emptyList(), Math.sqrt(max(node.size, 1e-9)))
        val inside = node.children.filter { it.size > 0 }.sortedByDescending { it.size }.take(MOST_BUBBLES).map { packed(it, depth + 1) }.sortedByDescending { it.r }
        val circles = inside.map { Circle(0.0, 0.0, it.r * 1.03) }
        val around = arrange(circles)
        return Packed(node, inside.zip(circles), around * 1.04)
    }

    val whole = packed(root, 0)
    return buildList {
        fun put(p: Packed, x: Double, y: Double, depth: Int, path: List<String>) {
            if (depth > 0) add(Bubble(p.node, x, y, p.r / whole.r, depth, path.dropLast(1)))
            for ((child, c) in p.inside) put(child, x + c.x / whole.r, y + c.y / whole.r, depth + 1, path + child.node.name)
        }
        put(whole, 0.0, 0.0, 0, emptyList())
    }
}

/** Puts [circles], the largest first, as near to the middle as they go without overlapping. Returns the radius around them all, with (0, 0) as its center. */
private fun arrange(circles: List<Circle>): Double {
    val gaps = mutableListOf<Pair<Circle, Circle>>()
    circles.forEachIndexed { i, c ->
        if (i == 1) c.x = circles[0].r + c.r
        if (i > 1) {
            var best = Double.MAX_VALUE
            // Around where most of it is, for a round whole.
            val weight = (0 until i).sumOf { circles[it].r * circles[it].r }
            val mx = (0 until i).sumOf { circles[it].x * circles[it].r * circles[it].r } / weight
            val my = (0 until i).sumOf { circles[it].y * circles[it].r * circles[it].r } / weight
            for ((a, b) in gaps) for (side in SIDES) {
                // Where it touches both.
                val dx = b.x - a.x
                val dy = b.y - a.y
                val d = Math.hypot(dx, dy)
                val ra = a.r + c.r
                val rb = b.r + c.r
                if (d == 0.0 || d > ra + rb) continue
                val along = (d * d + ra * ra - rb * rb) / (2 * d)
                val off = Math.sqrt(max(0.0, ra * ra - along * along)) * side
                val x = a.x + (dx * along - dy * off) / d
                val y = a.y + (dy * along + dx * off) / d
                val away = Math.hypot(x - mx, y - my)
                if (away >= best) continue
                if ((0 until i).all { j -> circles[j].let { o -> o === a || o === b || Math.hypot(o.x - x, o.y - y) >= o.r + c.r - 1e-6 * c.r } }) {
                    best = away
                    c.x = x
                    c.y = y
                }
            }
            if (best == Double.MAX_VALUE) c.x = (0 until i).maxOf { circles[it].x + circles[it].r } + c.r
        }
        // All that come are at most as large, so only these gaps can hold one of them.
        for (j in 0 until i) circles[j].let { o -> if (Math.hypot(o.x - c.x, o.y - c.y) - o.r - c.r < 2 * c.r) gaps += o to c }
    }
    var x = circles.sumOf { it.x * it.r * it.r } / circles.sumOf { it.r * it.r }.coerceAtLeast(1e-12)
    var y = circles.sumOf { it.y * it.r * it.r } / circles.sumOf { it.r * it.r }.coerceAtLeast(1e-12)
    fun reach(c: Circle) = Math.hypot(c.x - x, c.y - y) + c.r
    // Towards the one that sticks out most, in smaller and smaller steps.
    repeat(if (circles.size > 1) 200 else 0) { step ->
        val far = circles.maxBy(::reach)
        x += (far.x - x) / (step + 2)
        y += (far.y - y) / (step + 2)
    }
    if (circles.size == 1) { x = circles[0].x; y = circles[0].y }
    val around = circles.maxOfOrNull(::reach) ?: 0.0
    for (c in circles) { c.x -= x; c.y -= y }
    return around
}

private val SIDES = doubleArrayOf(1.0, -1.0)
