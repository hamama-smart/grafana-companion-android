package io.github.yogevm15.grafana.dashboard.panels.matrix

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.chart.axisLabels
import io.github.yogevm15.grafana.assistant.ui.chart.valueAxis
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sinh

/** Where numbers are on an axis: [min] is at 0 and [max] at 1. */
internal class NumberScale(
    val min: Double, val max: Double,
    /** The base of a logarithmic scale, or 0 for a linear one. */
    val log: Int = 0,
    /** Up to where a logarithmic scale is linear, so it can hold zero and negative numbers. 0 when it can't. */
    private val linearUpTo: Double = 0.0,
) {
    private val low = bend(min)
    private val span = (bend(max) - low).takeIf { it > 0 && it.isFinite() } ?: 1.0

    private fun bend(v: Double): Double = when {
        log == 0 -> v
        linearUpTo > 0 -> asinh(v / linearUpTo)
        else -> ln(v.coerceAtLeast(Double.MIN_VALUE))
    }

    fun at(v: Double): Float = ((bend(v) - low) / span).coerceIn(-10.0, 11.0).toFloat()

    fun valueAt(part: Float): Double {
        val v = low + part * span
        return if (log == 0) v else if (linearUpTo > 0) sinh(v) * linearUpTo else Math.E.pow(v)
    }

    /** As many round numbers inside the axis as there can be, but not more than [count] unless that is very little. */
    fun ticks(count: Int, unit: String?): List<Double> {
        if (log == 0) {
            fun inside(target: Int) = valueAxis(min, max, unit, target).ticks.filter { it >= min - span * 1e-9 && it <= max + span * 1e-9 }
            return (count * 2 downTo 1).firstNotNullOfOrNull { target -> inside(target).takeIf { it.size <= count } } ?: inside(1)
        }
        val top = maxOf(abs(min), abs(max))
        if (top <= 0) return emptyList()
        val lowest = if (linearUpTo > 0) linearUpTo else min
        val from = ceil(ln(lowest) / ln(log.toDouble()) - 1e-9).toInt()
        val to = floor(ln(top) / ln(log.toDouble()) + 1e-9).toInt()
        val powers = (from..to).map { log.toDouble().pow(it) }
        val all = if (linearUpTo > 0) powers.map { -it } + 0.0 + powers else powers
        val inside = all.filter { it >= min * (1 - 1e-9) - 1e-300 && it <= max * (1 + 1e-9) || it == 0.0 && min <= 0 && max >= 0 }.sorted()
        if (inside.size < 3 && log == 10 && linearUpTo == 0.0) {
            // Hardly more than one power of ten: numbers in between help.
            val fine = (from - 1..to).flatMap { p -> listOf(1.0, 2.0, 5.0).map { it * 10.0.pow(p) } }.filter { it >= min && it <= max }
            if (fine.size <= count + 1) return fine
        }
        val every = ceil(inside.size / count.coerceAtLeast(1).toDouble()).toInt().coerceAtLeast(1)
        return inside.filterIndexed { i, _ -> i % every == 0 }
    }

    companion object {
        /** The scale for values from [low] to [high] with some room around them, as the settings of the field say. */
        fun of(low: Double, high: Double, config: FieldConfig, /** How much stays free on each side. */ margin: Double = 0.06): NumberScale {
            val custom = config.custom
            val distribution = custom.obj("scaleDistribution")
            val type = distribution?.text("type")
            val log = if (type == "log" || type == "symlog") (if (distribution.opt("log").asDouble() == 10.0) 10 else 2) else 0
            var lo = if (low.isFinite()) low else 0.0
            var hi = if (high.isFinite()) high else 1.0
            custom.opt("axisSoftMin").asDouble()?.let { lo = minOf(lo, it) }
            custom.opt("axisSoftMax").asDouble()?.let { hi = maxOf(hi, it) }
            if (log > 0 && type == "log") {
                fun power(v: Double, round: (Double) -> Double) = log.toDouble().pow(round(ln(v) / ln(log.toDouble())))
                val top = (config.max ?: hi).takeIf { it > 0 } ?: 1.0
                val bottom = (config.min ?: lo).takeIf { it > 0 } ?: (top / 1000)
                val from = power(bottom) { floor(it + 1e-9) }
                val to = power(top) { ceil(it - 1e-9) }
                return NumberScale(from, if (to > from) to else from * log, log)
            }
            if (custom.optBoolean("axisCenteredZero")) { hi = maxOf(abs(lo), abs(hi)); lo = -hi }
            val room = if (hi > lo) (hi - lo) * margin else if (hi == 0.0) 1.0 else abs(hi) * 0.1
            // Room below zero would look like there could be negative values.
            // Next to soft limits, the hard ones only say how far it may go.
            val least = config.min.takeIf { custom.opt("axisSoftMin").asDouble() == null }
            val most = config.max.takeIf { custom.opt("axisSoftMax").asDouble() == null }
            val from = least ?: (if (lo >= 0 && margin <= 0.06) (lo - room).coerceAtLeast(0.0) else lo - room).coerceAtLeast(config.min ?: -Double.MAX_VALUE)
            val to = most ?: (if (hi <= 0 && margin <= 0.06) (hi + room).coerceAtMost(0.0) else hi + room).coerceAtMost(config.max ?: Double.MAX_VALUE)
            val linear = if (type == "symlog") distribution.opt("linearThreshold").asDouble()?.takeIf { it > 0 } ?: 1.0 else 0.0
            return if (to > from) NumberScale(from, to, log, linear) else NumberScale(from, from + 1, log, linear)
        }
    }
}

internal class Tick(val value: Double, val label: String)

internal fun NumberScale.labels(count: Int, unit: String?, decimals: Int?): List<Tick> =
    ticks(count, unit).let { at -> at.zip(axisLabels(at, unit, decimals)) { v, label -> Tick(v, label) } }
