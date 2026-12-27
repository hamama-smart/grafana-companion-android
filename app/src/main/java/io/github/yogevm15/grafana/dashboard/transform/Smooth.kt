package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.asDouble
import kotlin.math.sqrt
import org.json.JSONObject

// "Smoothing": a moving average, just long enough to take the noise out of a series but leave what stands out in it. How long is
// found as in ASAP (Rong and Bailis, 2017): as smooth as possible while the kurtosis doesn't fall, which is when outliers would go under.

/** Adds a smoother copy of each time series. */
internal fun smoothing(data: List<Frame>, options: JSONObject): List<Frame> {
    val resolution = (options.opt("resolution").asDouble() ?: 100.0).coerceIn(1.0, 1000.0).toInt()
    return data + data.mapNotNull { frame ->
        val time = frame.time ?: return@mapNotNull null
        val fields = frame.fields.mapNotNull { field ->
            when {
                field === time -> field
                field.type == FieldType.TIME -> null
                field.type != FieldType.NUMBER -> field
                else -> smoothed(time.times, field.numbers, resolution)?.let { field.copy(values = it) }
            }
        }
        if (fields.none { it.type == FieldType.NUMBER }) null else frame.copy(name = "Smoothed", fields = fields)
    }
}

/** A value for each of the [times], or null when there's nothing to smooth. */
internal fun smoothed(times: LongArray, values: DoubleArray, resolution: Int): List<Double>? {
    val known = values.indices.filter { !values[it].isNaN() && it < times.size }.sortedBy { times[it] }
    if (known.isEmpty()) return null
    // First to about as many points as were asked for, which is also what makes the search quick.
    val each = maxOf(1, known.size / resolution)
    val parts = known.chunked(each).let { all -> if (all.size > 1 && all.last().size < each) all.dropLast(1) else all }
    val x = DoubleArray(parts.size) { p -> parts[p].sumOf { times[it].toDouble() } / parts[p].size }
    val y = DoubleArray(parts.size) { p -> parts[p].sumOf { values[it] } / parts[p].size }
    val window = bestWindow(y)
    val smoothX = average(x, window)
    val smoothY = average(y, window)
    // Back to the times of the series, along straight lines, and level beyond the ends.
    var at = 0
    val order = times.indices.sortedBy { times[it] }
    val result = DoubleArray(times.size)
    for (i in order) {
        val t = times[i].toDouble()
        while (at < smoothX.size - 1 && smoothX[at + 1] < t) at++
        result[i] = when {
            t <= smoothX[0] -> smoothY[0]
            at == smoothX.size - 1 -> smoothY.last()
            else -> smoothY[at] + (smoothY[at + 1] - smoothY[at]) * (t - smoothX[at]) / (smoothX[at + 1] - smoothX[at])
        }
    }
    return result.asList()
}

/** How many neighbours to average. 1 leaves the values as they are. */
internal fun bestWindow(values: DoubleArray): Int {
    val longest = values.size / 10
    if (longest < 2) return 1
    val spread = kurtosis(values)
    var best = 1
    var roughness = roughness(values)
    fun attempt(window: Int): Boolean {
        val smooth = average(values, window)
        if (kurtosis(smooth) < spread) return false
        val r = roughness(smooth)
        if (r < roughness) { best = window; roughness = r }
        return true
    }
    // An average over whole periods takes out what repeats, so windows as long as those come first.
    val correlation = autocorrelation(values, longest)
    val periods = (2 until longest).filter { correlation[it] > 0.2 && correlation[it] > correlation[it - 1] && correlation[it] > correlation[it + 1] }
    for (window in periods.reversed()) {
        // By what the correlation tells, this one can't be smoother than the best so far.
        if (best > 1 && sqrt(1 - correlation[window]) / window > sqrt(1 - correlation[best]) / best) continue
        attempt(window)
    }
    // Without periods, longer is smoother until the outliers suffer.
    var low = maxOf(2, best + 1)
    var high = longest
    while (low <= high) {
        val middle = (low + high) / 2
        if (attempt(middle)) low = middle + 1 else high = middle - 1
    }
    return best
}

private fun average(values: DoubleArray, window: Int): DoubleArray {
    if (window <= 1) return values
    val result = DoubleArray(values.size - window + 1)
    var sum = 0.0
    for (i in values.indices) {
        sum += values[i]
        if (i >= window) sum -= values[i - window]
        if (i >= window - 1) result[i - window + 1] = sum / window
    }
    return result
}

/** How much the steps between values differ. */
private fun roughness(values: DoubleArray): Double {
    if (values.size < 2) return 0.0
    val steps = DoubleArray(values.size - 1) { values[it + 1] - values[it] }
    val mean = steps.average()
    return sqrt(steps.sumOf { (it - mean) * (it - mean) } / steps.size)
}

/** How much of the spread comes from few values far out. */
private fun kurtosis(values: DoubleArray): Double {
    val mean = values.average()
    var second = 0.0
    var fourth = 0.0
    for (v in values) {
        val square = (v - mean) * (v - mean)
        second += square
        fourth += square * square
    }
    return if (second == 0.0) 0.0 else fourth * values.size / (second * second)
}

/** How alike the values are to themselves, moved by 0 to [longest] places. */
private fun autocorrelation(values: DoubleArray, longest: Int): DoubleArray {
    val mean = values.average()
    val total = values.sumOf { (it - mean) * (it - mean) }
    return DoubleArray(longest + 1) { lag ->
        if (total == 0.0) return@DoubleArray 0.0
        var sum = 0.0
        for (i in 0 until values.size - lag) sum += (values[i] - mean) * (values[i + lag] - mean)
        sum / total
    }
}
