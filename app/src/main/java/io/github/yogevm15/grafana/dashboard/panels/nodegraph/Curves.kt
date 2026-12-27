package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * The line of an edge: [points] has its start and then three points for each curve, as x, y. Its arrow goes from the last point
 * to [tip].
 */
internal class Curve(val points: FloatArray, val tip: Offset) {
    private val count: Int get() = (points.size - 2) / 6

    private fun at(curve: Int, t: Float): Offset {
        val i = curve * 6
        val u = 1 - t
        val a = u * u * u
        val b = 3 * u * u * t
        val c = 3 * u * t * t
        val d = t * t * t
        return Offset(
            a * points[i] + b * points[i + 2] + c * points[i + 4] + d * points[i + 6],
            a * points[i + 1] + b * points[i + 3] + c * points[i + 5] + d * points[i + 7],
        )
    }

    val middle: Offset get() = at(count / 2, if (count % 2 == 1) 0.5f else 0f)

    fun distanceTo(p: Offset): Float {
        var best = Float.MAX_VALUE
        for (c in 0 until count) {
            var last = at(c, 0f)
            for (step in 1..16) {
                val next = at(c, step / 16f)
                best = min(best, distance(p, last, next))
                last = next
            }
        }
        return best
    }

    private fun distance(p: Offset, a: Offset, b: Offset): Float {
        val along = b - a
        val length2 = along.getDistanceSquared()
        val t = if (length2 == 0f) 0f else (((p.x - a.x) * along.x + (p.y - a.y) * along.y) / length2).coerceIn(0f, 1f)
        return (p - (a + along * t)).getDistance()
    }

    fun addTo(path: Path) {
        path.moveTo(points[0], points[1])
        for (i in 2 until points.size step 6) path.cubicTo(points[i], points[i + 1], points[i + 2], points[i + 3], points[i + 4], points[i + 5])
    }

    fun addArrowTo(path: Path) {
        val n = points.size
        val x = points[n - 2]
        val y = points[n - 1]
        val dx = (tip.x - x) * 0.42f
        val dy = (tip.y - y) * 0.42f
        path.moveTo(tip.x, tip.y)
        path.lineTo(x - dy, y + dx)
        path.lineTo(x + dy, y - dx)
        path.close()
    }
}

/** How long an arrow is for a line this thick. */
internal fun arrowOf(thickness: Float): Float = 10f + thickness * 1.6f

/** Edges between the same two nodes, in either direction, get a lane each, around 0. */
internal fun lanesOf(edges: List<GraphEdge>): FloatArray {
    fun key(e: GraphEdge) = minOf(e.from, e.to).toLong() shl 32 or maxOf(e.from, e.to).toLong()
    val counts = HashMap<Long, Int>()
    val numbers = IntArray(edges.size) { counts.merge(key(edges[it]), 1, Int::plus)!! - 1 }
    // Dozens of them would fill the whole place.
    return FloatArray(edges.size) { i -> min(numbers[i], 8) - (min(counts.getValue(key(edges[i])), 9) - 1) / 2f }
}

/** From the edge of one circle to the edge of the other. [bends] is as in [Placement]. */
internal fun curveOf(edge: GraphEdge, from: Offset, to: Offset, fromRadius: Float, toRadius: Float, bends: FloatArray?, flow: Flow, lane: Float): Curve {
    val arrow = arrowOf(edge.thickness)
    val shift = lane * 26f
    if (edge.from == edge.to) return loop(from, fromRadius, arrow, abs(lane))
    val count = (bends?.size ?: 0) / 2 + 2
    fun point(i: Int) = if (i == 0) from else if (i == count - 1) to else Offset(bends!![i * 2 - 2], bends[i * 2 - 1])
    if (flow == Flow.NONE) {
        val along = to - from
        val length = along.getDistance().coerceAtLeast(1f)
        val side = Offset(-along.y, along.x) / length
        val bow = min(length * 0.08f, 24f) + shift
        val c1 = from + along * 0.33f + side * bow
        val c2 = from + along * 0.67f + side * bow
        val start = from + (c1 - from).unit() * (fromRadius + 3)
        val back = (c2 - to).unit()
        return Curve(floatArrayOf(start.x, start.y, c1.x, c1.y, c2.x, c2.y) + ends(to, back, toRadius, arrow), to + back * (toRadius + 4))
    }
    val isRight = flow == Flow.RIGHT
    fun Offset.along() = if (isRight) x else y
    val forward = (if (to.along() >= from.along()) 1f else -1f).let { if (isRight) Offset(it, 0f) else Offset(0f, it) }
    val side = if (isRight) Offset(0f, shift) else Offset(shift, 0f)
    // Leaving a little towards where it goes, so that arrows at one node don't all end in one point.
    val aside = side / 60f
    val out = (forward + (point(1) - from).unit() * 0.7f + aside).unit()
    val into = (forward + (to - point(count - 2)).unit() * 0.7f - aside).unit()
    val points = FloatArray(2 + (count - 1) * 6)
    val start = from + out * (fromRadius + 3)
    val end = to - into * (toRadius + 4 + arrow)
    points[0] = start.x
    points[1] = start.y
    var last = start
    var leaving = out
    for (i in 1 until count) {
        val isLast = i == count - 1
        val next = if (isLast) end else point(i) + side
        val arriving = if (isLast) into else (point(i + 1) - point(i - 1)).unit()
        val reach = abs(next.along() - last.along()) * 0.4f
        // Never back, however steep it is.
        val a = last + leaving * (reach / abs(leaving.along()).coerceAtLeast(0.6f)) + if (count == 2) side * 0.8f else Offset.Zero
        val b = next - arriving * (reach / abs(arriving.along()).coerceAtLeast(0.6f)) + if (count == 2) side * 0.8f else Offset.Zero
        floatArrayOf(a.x, a.y, b.x, b.y, next.x, next.y).copyInto(points, 2 + (i - 1) * 6)
        last = next
        leaving = arriving
    }
    return Curve(points, end + into * arrow)
}

private fun ends(to: Offset, back: Offset, radius: Float, arrow: Float): FloatArray = (to + back * (radius + 4 + arrow)).let { floatArrayOf(it.x, it.y) }

private fun Offset.unit(): Offset = hypot(x, y).let { if (it < 0.001f) Offset(1f, 0f) else this / it }

/** Leaves at the top and comes back on the right. */
private fun loop(at: Offset, radius: Float, arrow: Float, lane: Float): Curve {
    fun away(degrees: Double, by: Float) = Offset(at.x + cos(Math.toRadians(degrees)).toFloat() * by, at.y + sin(Math.toRadians(degrees)).toFloat() * by)
    val far = radius * 2f + 24f + lane * 16f
    val start = away(-78.0, radius + 3)
    val c1 = away(-84.0, far)
    val c2 = away(-6.0, far)
    val back = (c2 - away(-12.0, radius)).unit()
    val tip = away(-12.0, radius + 4)
    val end = tip + back * arrow
    return Curve(floatArrayOf(start.x, start.y, c1.x, c1.y, c2.x, c2.y, end.x, end.y), tip)
}
