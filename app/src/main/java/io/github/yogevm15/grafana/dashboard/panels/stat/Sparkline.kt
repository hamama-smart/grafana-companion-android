package io.github.yogevm15.grafana.dashboard.panels.stat

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/** Points next to each other without a gap, x and y from 0 to 1, y going up. */
internal class Run(val x: FloatArray, val y: FloatArray)

/**
 * The shape of a sparkline with about [limit] points at most. Peaks stay when points are left out.
 * It spans the time from [from] to [to], or its own when that's nearly the same, so it reaches both edges.
 */
internal fun sparkline(values: DoubleArray, times: LongArray?, from: Long, to: Long, limit: Int): List<Run> {
    val count = if (times == null) values.size else min(values.size, times.size)
    val seen = (0 until count).filter { values[it].isFinite() }
    if (seen.size < 2) return emptyList()
    val low = seen.minOf { values[it] }
    val high = seen.maxOf { values[it] }
    val isFlat = high - low <= 1e-9 * max(abs(low), abs(high))
    fun at(i: Int): Double = times?.get(i)?.toDouble() ?: i.toDouble()
    val first = at(seen.first())
    val last = at(seen.last())
    if (last <= first) return emptyList()
    val slack = if (times == null || to <= from) Double.MAX_VALUE else (to - from) * 0.06
    val start = if (first - from in 0.0..slack || times == null || first < from) first else from.toDouble()
    val end = if (to - last in 0.0..slack || times == null || last > to) last else to.toDouble()

    // Missing values leave a gap, unless they are most of the series (queries on different steps).
    val hasGaps = (seen.last() - seen.first() + 1 - seen.size) * 3 < seen.size
    val runs = mutableListOf<MutableList<Int>>()
    seen.forEachIndexed { n, i -> if (n == 0 || (hasGaps && i != seen[n - 1] + 1)) runs += mutableListOf(i) else runs.last() += i }
    return runs.map { run ->
        val kept = thin(run, (limit.toLong() * run.size / seen.size).toInt().coerceAtLeast(3), ::at) { values[it] }
        Run(
            FloatArray(kept.size) { ((at(kept[it]) - start) / (end - start)).toFloat() },
            FloatArray(kept.size) { if (isFlat) 0.5f else ((values[kept[it]] - low) / (high - low)).toFloat() },
        )
    }
}

/** Keeps [limit] points by the largest triangle they span with their neighbors, which keeps the look of the line. */
private inline fun thin(points: List<Int>, limit: Int, x: (Int) -> Double, y: (Int) -> Double): List<Int> {
    if (points.size <= limit) return points
    val kept = ArrayList<Int>(limit)
    kept += points.first()
    val every = (points.size - 2).toDouble() / (limit - 2)
    for (bucket in 0 until limit - 2) {
        val start = floor(bucket * every).toInt() + 1
        val end = min(floor((bucket + 1) * every).toInt() + 1, points.size - 1)
        val nextEnd = min(floor((bucket + 2) * every).toInt() + 1, points.size)
        var nx = 0.0
        var ny = 0.0
        for (i in end until nextEnd) { nx += x(points[i]); ny += y(points[i]) }
        nx /= nextEnd - end
        ny /= nextEnd - end
        val ax = x(kept.last())
        val ay = y(kept.last())
        var best = points[start]
        var bestArea = -1.0
        for (i in start until end) {
            val area = abs((ax - nx) * (y(points[i]) - ay) - (ax - x(points[i])) * (ny - ay))
            if (area > bestArea) { bestArea = area; best = points[i] }
        }
        kept += best
    }
    kept += points.last()
    return kept
}

/** With about [limit] points at most, for a small place. */
internal fun List<Run>.thinned(limit: Int): List<Run> {
    val count = sumOf { it.x.size }
    if (count <= limit) return this
    return map { run ->
        val kept = thin(run.x.indices.toList(), (limit * run.x.size / count).coerceAtLeast(3), { run.x[it].toDouble() }, { run.y[it].toDouble() })
        Run(FloatArray(kept.size) { run.x[kept[it]] }, FloatArray(kept.size) { run.y[kept[it]] })
    }
}

/** A sparkline ready to draw. */
internal class SparkShape(val line: Path, val area: Path, val top: Float, val floor: Float)

/** The line stays inside [box], the area below it goes down to [floor]. */
internal fun sparkShape(runs: List<Run>, box: Rect, floor: Float = box.bottom): SparkShape {
    val line = Path()
    val area = Path()
    for (run in runs) {
        val x = FloatArray(run.x.size) { box.left + run.x[it] * box.width }
        val y = FloatArray(run.y.size) { box.bottom - run.y[it] * box.height }
        line.moveTo(x[0], y[0])
        // A point on its own shows as a dot: the line's round ends.
        if (x.size == 1) { line.lineTo(x[0], y[0]); continue }
        area.moveTo(x[0], floor)
        area.lineTo(x[0], y[0])
        val slope = slopes(x, y)
        for (i in 1 until x.size) {
            val third = (x[i] - x[i - 1]) / 3
            val y1 = y[i - 1] + slope[i - 1] * third
            val y2 = y[i] - slope[i] * third
            line.cubicTo(x[i - 1] + third, y1, x[i] - third, y2, x[i], y[i])
            area.cubicTo(x[i - 1] + third, y1, x[i] - third, y2, x[i], y[i])
        }
        area.lineTo(x.last(), floor)
        area.close()
    }
    return SparkShape(line, area, box.top, floor)
}

/** Slopes for a soft curve through all points that never swings beyond them. */
private fun slopes(x: FloatArray, y: FloatArray): FloatArray {
    val n = x.size
    val d = FloatArray(n - 1) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]).coerceAtLeast(1e-3f) }
    return FloatArray(n) { i ->
        when {
            i == 0 -> d[0]
            i == n - 1 -> d[n - 2]
            d[i - 1].sign != d[i].sign || d[i - 1] == 0f -> 0f
            else -> 2 * d[i - 1] * d[i] / (d[i - 1] + d[i])
        }
    }
}

internal fun DrawScope.drawSpark(spark: SparkShape, color: Color, width: Float, fill: Float = 0.32f) {
    if (fill > 0f) {
        val fade = listOf(color.copy(alpha = fill * color.alpha), color.copy(alpha = 0.04f * color.alpha))
        drawPath(spark.area, Brush.verticalGradient(fade, spark.top, spark.floor))
    }
    if (width > 0f) drawPath(spark.line, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
