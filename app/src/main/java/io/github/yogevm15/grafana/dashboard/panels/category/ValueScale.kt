package io.github.yogevm15.grafana.dashboard.panels.category

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.chart.valueAxis
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

/** The axis settings a field has in `custom`. */
internal class AxisOptions(config: FieldConfig) {
    private val custom = config.custom
    /** auto, left, right or hidden. */
    val placement: String = custom.text("axisPlacement") ?: "auto"
    val label: String? = custom.text("axisLabel")
    val hasGrid: Boolean = custom.optBoolean("axisGridShow", true)
    val hasBorder: Boolean = custom.optBoolean("axisBorderShow", false)
    val isSeriesColored: Boolean = custom.text("axisColorMode") == "series"
}

/** What people set for the range of an axis. */
internal data class ScaleOptions(
    val min: Double? = null,
    val max: Double? = null,
    val softMin: Double? = null,
    val softMax: Double? = null,
    val isCentered: Boolean = false,
    val logBase: Double? = null,
    val unit: String? = null,
) {
    companion object {
        /** Fields that share an axis also share their settings: the widest range wins. */
        fun of(configs: List<FieldConfig>): ScaleOptions {
            val customs = configs.map { it.custom }
            val log = customs.firstNotNullOfOrNull { c -> c.obj("scaleDistribution")?.takeIf { it.text("type") == "log" || it.text("type") == "symlog" } }
            return ScaleOptions(
                configs.mapNotNull { it.min }.minOrNull(), configs.mapNotNull { it.max }.maxOrNull(),
                customs.mapNotNull { it.opt("axisSoftMin").asDouble() }.minOrNull(), customs.mapNotNull { it.opt("axisSoftMax").asDouble() }.maxOrNull(),
                customs.any { it.optBoolean("axisCenteredZero") },
                log?.let { it.opt("log").asDouble()?.takeIf { b -> b > 1 } ?: 2.0 },
                configs.firstNotNullOfOrNull { it.unit },
            )
        }
    }
}

/** From values to places on an axis, 0 to 1. */
internal class ValueScale(val min: Double, val max: Double, val ticks: List<Double>, val labels: List<String>, val logBase: Double? = null) {
    private val low = bend(min)
    private val span = bend(max) - low

    private fun bend(v: Double) = if (logBase == null) v else ln(v.coerceAtLeast(Double.MIN_VALUE))

    fun at(v: Double): Float = if (span <= 0 || v.isNaN()) 0f else ((bend(v) - low) / span).coerceIn(0.0, 1.0).toFloat()

    /** The value at a place, for colors along the axis. */
    fun valueAt(fraction: Float): Double = (low + span * fraction).let { if (logBase == null) it else Math.E.pow(it) }

    /** Where bars start: at zero, or at the end that's closest to it. */
    val zero: Double get() = if (logBase != null) min else 0.0.coerceIn(min, max)
}

/**
 * An axis for bars, so it includes zero unless someone set where it starts. [low] and [high] are the ends of the data and
 * [lowest] the smallest value above zero, where a logarithmic axis starts. [whole] is for counts, that have no halves.
 * [text] writes a value with a number of decimals, or as many as it needs.
 */
internal fun valueScale(
    low: Double, high: Double, lowest: Double, options: ScaleOptions, target: Int, whole: Boolean = false, text: (Double, Int?) -> String,
): ValueScale {
    if (options.logBase != null && high > 0) return logScale(lowest, high, options, options.logBase, target, text)
    var lo = options.min ?: minOf(low.orZero(), options.softMin ?: 0.0)
    var hi = options.max ?: maxOf(high.orZero(), options.softMax ?: 0.0)
    if (options.isCentered) {
        hi = maxOf(abs(lo), abs(hi))
        lo = -hi
    }
    if (!(hi > lo)) {
        // Nothing but zeros, or limits that make no sense.
        if (options.max != null && options.min == null) lo = hi - 1 else hi = lo + 1
    }
    // In a small chart the axis still ends close to the data, only fewer of its numbers are shown.
    val nice = valueAxis(lo, hi, options.unit, target.coerceAtLeast(4))
    // Limits that were set are kept to the point; the others may grow to the next round number.
    val from = if (options.min != null || (options.softMin != null && lo == options.softMin && lo != 0.0)) lo else nice.min
    val to = if (options.max != null || (options.softMax != null && hi == options.softMax && hi != 0.0)) hi else nice.max
    val slack = (to - from) * 1e-9
    var ticks = nice.ticks.filter { it >= from - slack && it <= to + slack }
    if (whole) ticks = ticks.filter { abs(it - Math.rint(it)) < 1e-9 }
    ticks = spread(ticks, target + 1)
    return ValueScale(from, to, ticks, tickLabels(ticks, text, options.unit))
}

/** Every second, fourth… of them, zero included, so that about [most] are left. */
private fun spread(ticks: List<Double>, most: Int): List<Double> {
    if (ticks.size <= most || ticks.size < 3) return ticks
    val step = ticks[1] - ticks[0]
    val some = intArrayOf(2, 4, 5, 10, 20).map { n -> ticks.filter { Math.round(it / step) % n == 0L } }.filter { it.size > 1 }
    return some.firstOrNull { it.size <= most } ?: some.lastOrNull() ?: ticks
}

/** With as few decimals as tell them apart. */
private fun tickLabels(ticks: List<Double>, text: (Double, Int?) -> String, unit: String?): List<String> =
    (sequenceOf(null) + (0..8)).map { decimals -> ticks.map { text(it, decimals) } }.firstOrNull { it.distinct().size == it.size }
        // Mappings can give several the same text.
        ?: ticks.map { formatNumber(it, unit).full }

private fun logScale(lowest: Double, high: Double, options: ScaleOptions, base: Double, target: Int, text: (Double, Int?) -> String): ValueScale {
    fun power(v: Double) = ln(v) / ln(base)
    val from = options.min?.takeIf { it > 0 } ?: options.softMin?.takeIf { it > 0 && it <= lowest }
        // One step below the smallest, or its bar would have no height.
        ?: base.pow(ceil(power(lowest.takeIf { it > 0 && it.isFinite() } ?: high) - 1e-9) - 1)
    val to = maxOf(options.max?.takeIf { it > from } ?: base.pow(ceil(power(maxOf(high, options.softMax ?: high)) - 1e-9)), from * base)
    val first = ceil(power(from) - 1e-9).toInt()
    val last = floor(power(to) + 1e-9).toInt()
    val step = ceil((last - first + 1) / target.coerceAtLeast(2).toDouble()).toInt().coerceAtLeast(1)
    val ticks = (first..last step step).map { base.pow(it) }
    return ValueScale(from, to, ticks, ticks.map { text(it, null) }, base)
}

private fun Double.orZero() = if (isFinite()) this else 0.0
