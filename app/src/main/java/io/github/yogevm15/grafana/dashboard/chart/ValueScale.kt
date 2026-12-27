package io.github.yogevm15.grafana.dashboard.chart

import io.github.yogevm15.grafana.assistant.ui.chart.axisLabels
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sinh

enum class ScaleKind { LINEAR, LOG, /** Logarithmic on both sides of zero, and linear close to it. */ SYMLOG }

/** Turns values into heights, 0 at the bottom of the chart and 1 at its top. */
class ValueScale(
    val min: Double,
    val max: Double,
    /** Round values to label, ascending. Those of a [ScaleKind.SYMLOG] get close to each other near zero. */
    val ticks: List<Double>,
    val kind: ScaleKind = ScaleKind.LINEAR,
    /** Where [ScaleKind.SYMLOG] stops being linear. */
    private val linearUpTo: Double = 1.0,
) {
    /** The bottom, and the distance to the top, in units that are evenly spaced on the screen. */
    internal val start = even(min)
    internal val length = even(max) - start

    private fun even(v: Double) = when (kind) {
        ScaleKind.LINEAR -> v
        ScaleKind.LOG -> ln(v)
        ScaleKind.SYMLOG -> asinh(v / linearUpTo)
    }

    /** Far outside for values that don't fit, but never so far that it's trouble to draw. */
    fun position(v: Double): Float = when {
        kind == ScaleKind.LOG && v <= 0 -> 0f
        !(length > 0) || !length.isFinite() -> 0.5f
        else -> ((even(v) - start) / length).coerceIn(-20.0, 20.0).toFloat()
    }

    fun valueAt(position: Float): Double = (start + length * position).let {
        when (kind) {
            ScaleKind.LINEAR -> it
            ScaleKind.LOG -> kotlin.math.exp(it)
            ScaleKind.SYMLOG -> sinh(it) * linearUpTo
        }
    }
}

/** What a dashboard says about an axis. */
data class ScaleOptions(
    val kind: ScaleKind = ScaleKind.LINEAR,
    /** Of the logarithm. */
    val base: Double = 10.0,
    val linearUpTo: Double = 1.0,
    /** Together with a soft one, how far the axis may go at most; else where it ends. */
    val min: Double? = null,
    val max: Double? = null,
    /** Shown at least, and more when the data needs it. */
    val softMin: Double? = null,
    val softMax: Double? = null,
    /** Zero sits in the middle. */
    val isCentered: Boolean = false,
    /** Bars grow from zero, so it has to be there. */
    val hasZero: Boolean = false,
    val unit: String? = null,
    val decimals: Int? = null,
)

/**
 * A scale for data from [low] to [high] (NaN when there's none) with about [target] round values.
 * [lowestPositive] is only needed for logarithms.
 */
fun valueScale(low: Double, high: Double, options: ScaleOptions = ScaleOptions(), target: Int = 4, lowestPositive: Double = Double.NaN): ValueScale =
    when (options.kind) {
        ScaleKind.LINEAR -> linearScale(low, high, options, target)
        ScaleKind.LOG -> logScale(if (lowestPositive > 0) lowestPositive else low, high, options, target)
        ScaleKind.SYMLOG -> symlogScale(low, high, options)
    }

private fun linearScale(low: Double, high: Double, o: ScaleOptions, target: Int): ValueScale {
    val hardMin = o.min
    val hardMax = o.max?.takeIf { hardMin == null || it > hardMin }
    var lo = low
    var hi = high
    if (!lo.isFinite() || !hi.isFinite()) {
        lo = o.softMin ?: hardMin ?: minOf(0.0, (hardMax ?: 1.0) - 1)
        hi = maxOf(o.softMax ?: hardMax ?: (lo + 1), lo)
    }
    if (o.hasZero) {
        lo = minOf(lo, 0.0)
        hi = maxOf(hi, 0.0)
    }
    val isFlat = hi - lo <= 1e-12 * maxOf(abs(hi), abs(lo))
    if (isFlat) {
        // It sits in the middle.
        if (hi == 0.0) hi = 1.0 else if (hi > 0) { lo = 0.0; hi *= 2 } else { hi = 0.0; lo *= 2 }
    }
    // Starting at zero is honest and costs little here.
    if (lo > 0 && lo <= hi * 0.35) lo = 0.0
    if (hi < 0 && hi >= lo * 0.35) hi = 0.0
    var keepsLow = lo == 0.0 || isFlat
    var keepsHigh = hi == 0.0 || isFlat
    if (o.softMin != null && o.softMin <= lo) { lo = o.softMin; keepsLow = true }
    if (o.softMax != null && o.softMax >= hi) { hi = o.softMax; keepsHigh = true }
    if (o.isCentered) {
        val most = maxOf(abs(lo), abs(hi), abs(hardMin ?: 0.0), abs(hardMax ?: 0.0))
        lo = -most
        hi = most
        keepsLow = false
        keepsHigh = false
    }
    if (hardMin != null && (o.softMin == null || lo <= hardMin || o.isCentered)) { lo = hardMin; keepsLow = true }
    if (hardMax != null && (o.softMax == null || hi >= hardMax || o.isCentered)) { hi = hardMax; keepsHigh = true }
    // Everything, a soft limit too, is on one side of what the axis may show.
    if (hi <= lo && hardMin != null && hardMax != null && hardMin < hardMax) { lo = hardMin; hi = hardMax; keepsLow = true; keepsHigh = true }
    if (hi <= lo) if (hardMin == null && hardMax != null) lo = hi - maxOf(abs(hi), 1.0) else hi = lo + maxOf(abs(lo), 1.0)
    val range = hi - lo
    if (!range.isFinite()) return ValueScale(-Double.MAX_VALUE / 4, Double.MAX_VALUE / 4, listOf(0.0))

    var step = niceStep(range / target.coerceAtLeast(1), o.unit)
    if (o.decimals != null && (o.unit == null || o.unit in PLAIN_UNITS)) step = maxOf(step, 10.0.pow(-o.decimals))
    // Ends on a round value when that's near, else just leaves some air.
    if (!keepsLow) lo = (floor(lo / step + 1e-9) * step).takeIf { lo - it <= range * 0.12 } ?: (lo - range * 0.05)
    if (!keepsHigh) hi = (ceil(hi / step - 1e-9) * step).takeIf { it - hi <= range * 0.12 } ?: (hi + range * 0.05)
    if (o.isCentered) maxOf(-lo, hi).let { lo = -it; hi = it } else {
        if (hardMin != null) lo = maxOf(lo, hardMin)
        if (hardMax != null) hi = minOf(hi, hardMax)
    }
    var ticks = roundValues(lo, hi, step)
    if (ticks.size < 2) ticks = roundValues(lo, hi, niceStep(range / target.coerceAtLeast(1) / 2, o.unit))
    return ValueScale(lo, hi, ticks)
}

private fun roundValues(lo: Double, hi: Double, step: Double): List<Double> {
    if (!(step > 0)) return listOf(lo)
    val first = ceil(lo / step - 1e-6)
    val count = (floor(hi / step + 1e-6) - first).coerceIn(-1.0, 40.0).toInt()
    return (0..count).map { (first + it) * step + 0.0 }.distinct()
}

private val PLAIN_UNITS = setOf("", "none", "short", "percent", "celsius", "fahrenheit", "locale")
private val BINARY_UNITS = setOf("bytes", "bits", "kbytes", "mbytes", "gbytes", "binBps", "binbps")
private val SECONDS = mapOf(
    "ns" to 1e-9, "µs" to 1e-6, "us" to 1e-6, "ms" to 1e-3, "s" to 1.0, "dtdurations" to 1.0, "dtdurationms" to 1e-3, "m" to 60.0, "h" to 3600.0,
    "d" to 86400.0,
)
private val DURATIONS = doubleArrayOf(
    1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0, 600.0, 900.0, 1800.0, 3600.0, 7200.0, 10800.0, 21600.0, 43200.0, 86400.0,
)

/** The next round number that isn't smaller than [raw]: 1, 2, 2.5 or 5, powers of two for bytes, and minutes and hours for durations. */
internal fun niceStep(raw: Double, unit: String?): Double {
    if (!(raw > 0) || !raw.isFinite()) return 1.0
    if (unit in BINARY_UNITS && raw >= 1) {
        val size = 1024.0.pow(floor(ln(raw) / ln(1024.0) + 1e-9))
        val f = raw / size
        return size * (generateSequence(1.0) { it * 2 }.takeWhile { it <= 1024 }.firstOrNull { it >= f - 1e-9 } ?: 1024.0)
    }
    SECONDS[unit]?.let { factor ->
        val seconds = raw * factor
        if (seconds > 1 && seconds <= DURATIONS.last()) return DURATIONS.first { it >= seconds - 1e-9 } / factor
        if (seconds > DURATIONS.last()) return niceStep(seconds / 86400, null) * 86400 / factor
    }
    val magnitude = 10.0.pow(floor(kotlin.math.log10(raw) + 1e-9))
    if (magnitude == 0.0) return raw
    val f = raw / magnitude
    return magnitude * when {
        f <= 1 + 1e-9 -> 1.0
        f <= 2 + 1e-9 -> 2.0
        f <= 2.5 + 1e-9 -> 2.5
        f <= 5 + 1e-9 -> 5.0
        else -> 10.0
    }
}

private fun logScale(low: Double, high: Double, o: ScaleOptions, target: Int): ValueScale {
    val base = o.base.takeIf { it > 1 } ?: 10.0
    val softMax = o.softMax?.takeIf { it > 0 }
    val softMin = o.softMin?.takeIf { it > 0 }
    var hi = maxOf(if (high > 0 && high.isFinite()) high else softMax ?: 1.0, softMax ?: 0.0)
    var lo = minOf(if (low > 0 && low.isFinite()) low else hi / base.pow(3), softMin ?: Double.MAX_VALUE)
    val hardMin = o.min?.takeIf { it > 0 }
    val hardMax = o.max?.takeIf { it > 0 }
    lo = if (hardMin != null && softMin == null) hardMin else maxOf(roundLog(lo, base, up = false), hardMin ?: 0.0)
    hi = if (hardMax != null && softMax == null) hardMax else minOf(roundLog(hi, base, up = true), hardMax ?: Double.MAX_VALUE)
    if (hi <= lo) hi = lo * base
    val first = ceil(ln(lo) / ln(base) - 1e-9).toInt()
    val last = floor(ln(hi) / ln(base) + 1e-9).toInt()
    val every = ceil((last - first + 1) / target.coerceAtLeast(2).toDouble()).toInt().coerceAtLeast(1)
    var ticks = (first..last).filter { it % every == 0 }.map { base.pow(it) }
    if (ticks.size < 3 && base == 10.0) {
        val finer = (first - 1..last).flatMap { p ->
            listOf(1.0, 2.0, 5.0).map { it * 10.0.pow(p) }
        }.filter { it >= lo * (1 - 1e-9) && it <= hi * (1 + 1e-9) }
        if (finer.size <= target + 2) ticks = finer
    }
    return ValueScale(lo, hi, ticks.ifEmpty { listOf(lo, hi) }, ScaleKind.LOG)
}

/** To a power of [base]. For 10 there's also 2 and 5 between them, as whole decades would waste much of the chart. */
private fun roundLog(v: Double, base: Double, up: Boolean): Double {
    val power = floor(ln(v) / ln(base) + 1e-9)
    val f = v / base.pow(power)
    val steps = if (base == 10.0) listOf(1.0, 2.0, 5.0, 10.0) else listOf(1.0, base)
    return base.pow(power) * if (up) steps.first { it >= f - 1e-9 } else steps.last { it <= f + 1e-9 }
}

private fun symlogScale(low: Double, high: Double, o: ScaleOptions): ValueScale {
    val base = o.base.takeIf { it > 1 } ?: 10.0
    val linear = o.linearUpTo.takeIf { it > 0 } ?: 1.0
    var lo = minOf(if (low.isFinite()) low else 0.0, o.softMin ?: Double.MAX_VALUE)
    var hi = maxOf(if (high.isFinite()) high else linear, o.softMax ?: -Double.MAX_VALUE)
    if (o.isCentered) maxOf(abs(lo), abs(hi)).let { lo = -it; hi = it }
    fun outward(v: Double) = if (abs(v) <= linear) linear else linear * roundLog(abs(v) / linear, base, up = true)
    lo = if (o.min != null && o.softMin == null) o.min else (if (lo >= 0) 0.0 else -outward(lo)).coerceAtLeast(o.min ?: -Double.MAX_VALUE)
    hi = if (o.max != null && o.softMax == null) o.max else (if (hi <= 0) 0.0 else outward(hi)).coerceAtMost(o.max ?: Double.MAX_VALUE)
    if (hi <= lo) hi = lo + maxOf(abs(lo), linear)
    val powers = generateSequence(linear) { it * base }.takeWhile { it <= maxOf(abs(lo), abs(hi)) * (1 + 1e-9) }.take(200).toList()
    val ticks = (powers.map { -it } + 0.0 + powers).filter { it >= lo * (1 + 1e-9) - 1e-12 && it <= hi * (1 + 1e-9) + 1e-12 }.sorted()
    return ValueScale(lo, hi, ticks, ScaleKind.SYMLOG, linear)
}

/** Labels that tell the values of [scale] apart, with as few digits as that takes. */
fun scaleLabels(scale: ValueScale, unit: String?, decimals: Int?): List<String> {
    // Values that aren't evenly spaced don't need the same number of digits.
    if (scale.kind != ScaleKind.LINEAR) return scale.ticks.flatMap { axisLabels(listOf(it), unit, decimals?.takeIf { d -> abs(it) >= 10.0.pow(-d) }) }
    val labels = axisLabels(scale.ticks, unit, decimals)
    return if (decimals != null && labels.zipWithNext().any { (a, b) -> a == b }) axisLabels(scale.ticks, unit, null) else labels
}
