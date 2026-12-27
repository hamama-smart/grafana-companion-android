package io.github.yogevm15.grafana.dashboard.chart

import kotlin.math.floor

/**
 * Which points to draw when there are more than the screen can show: in each column of pixels the first, the lowest, the highest and the
 * last one, so every peak stays. A line ends before each point marked in [starts]; both ends of a gap stay too.
 */
fun decimate(x: FloatArray, y: FloatArray, starts: BooleanArray, column: Float = 1f): IntArray {
    val n = x.size
    val kept = IntArray(n)
    var count = 0
    var i = 0
    while (i < n) {
        val cell = floor(x[i] / column)
        var low = i
        var high = i
        var end = i
        while (end + 1 < n && !starts[end + 1] && floor(x[end + 1] / column) == cell) {
            end++
            if (y[end] < y[low]) low = end
            if (y[end] > y[high]) high = end
        }
        kept[count++] = i
        val a = minOf(low, high)
        val b = maxOf(low, high)
        if (a > i) kept[count++] = a
        if (b > a) kept[count++] = b
        if (end > b) kept[count++] = end
        i = end + 1
    }
    return kept.copyOf(count)
}
