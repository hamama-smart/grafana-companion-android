package io.github.yogevm15.grafana.assistant.ui.chart

import io.github.yogevm15.grafana.assistant.engine.Series
import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Year
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log
import kotlin.math.pow

/** The values of a chart's vertical axis: round numbers around the data. */
class ValueAxis(val min: Double, val max: Double, val ticks: List<Double>)

private val BINARY_UNITS = setOf("bytes", "bits", "kbytes", "mbytes", "gbytes", "binBps", "binbps")

fun valueAxis(low: Double, high: Double, unit: String?, target: Int = 4): ValueAxis {
    var lo = low
    var hi = high
    if (!lo.isFinite() || !hi.isFinite()) { lo = 0.0; hi = 1.0 }
    if (hi - lo < 1e-12 * maxOf(1.0, kotlin.math.abs(hi))) {
        // A flat line sits in the middle.
        val pad = if (hi == 0.0) 1.0 else kotlin.math.abs(hi) * 0.1
        lo -= pad
        hi += pad
        if (low >= 0 && lo < 0) lo = 0.0
    } else if (lo > 0 && lo < (hi - lo) * 0.6) {
        // Starting at zero is honest and costs little here.
        lo = 0.0
    }
    val step = niceStep((hi - lo) / target, unit in BINARY_UNITS)
    val from = floor(lo / step + 1e-9)
    val to = ceil(hi / step - 1e-9)
    val ticks = (0..(to - from).toInt()).map { (from + it) * step }
    return ValueAxis(ticks.first(), ticks.last(), ticks)
}

private fun niceStep(raw: Double, binary: Boolean): Double {
    if (binary && raw >= 1) {
        val unit = 1024.0.pow(floor(log(raw, 1024.0)))
        val f = raw / unit
        return unit * listOf(1.0, 2.0, 4.0, 5.0, 8.0, 10.0, 16.0, 20.0, 32.0, 50.0, 64.0, 100.0, 128.0, 200.0, 256.0, 512.0, 1024.0).first { it >= f - 1e-9 }
    }
    val magnitude = 10.0.pow(floor(log(raw, 10.0)))
    val f = raw / magnitude
    return magnitude * when {
        f <= 1.0 + 1e-9 -> 1.0
        f <= 2.0 + 1e-9 -> 2.0
        f <= 2.5 + 1e-9 -> 2.5
        f <= 5.0 + 1e-9 -> 5.0
        else -> 10.0
    }
}

/**
 * The labels of an axis: with as few decimals as tell its values apart. Three
 * digits are enough for a single value, but not for 99.5, 99.55 and 99.6.
 */
fun axisLabels(ticks: List<Double>, unit: String?, decimals: Int?): List<String> {
    fun labels(d: Int?) = ValueFormat(unit, d).let { f -> ticks.map(f::format) }
    if (decimals != null) return labels(decimals)
    return if (evenLabels(ticks, unit, null)) labels(null) else labels((0..10).firstOrNull { evenLabels(ticks, unit, it) })
}

/** Whether neighbours read differently, and as far apart as they are. */
private fun evenLabels(ticks: List<Double>, unit: String?, decimals: Int?): Boolean {
    val format = ValueFormat(unit, decimals)
    val steps = ticks.zipWithNext { a, b ->
        val (low, lowUnit) = format.parts(a)
        val (high, highUnit) = format.parts(b)
        if (low == high && lowUnit == highUnit) return false
        // Zero has its own unit when the others are scaled.
        if (lowUnit != highUnit) null else (high.replace(",", "").toDoubleOrNull() ?: return true) - (low.replace(",", "").toDoubleOrNull() ?: return true) to highUnit
    }.filterNotNull()
    return steps.groupBy({ it.second }, { it.first }).values.all { same -> same.max() - same.min() <= same.average() * 0.05 }
}

/** All of these fit a day evenly. */
private val TIME_STEPS = longArrayOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200)
private val DAY_STEPS = longArrayOf(1, 2, 7, 14)
private val MONTH_STEPS = longArrayOf(1, 2, 3, 6, 12, 24, 60, 120, 240, 600, 1200)
private const val DAY = 86400L
private const val MONTH = 2629746L

class TimeTick(val at: Long, val label: String)

/** Round local times between [from] and [to], at most [max] of them unless [max] is too small, each with a label of its own. */
fun timeTicks(from: Long, to: Long, max: Int, zone: ZoneId, locale: Locale = Locale.getDefault()): List<TimeTick> {
    val span = to - from
    if (span <= 0) return listOf(TimeTick(from, timeLabel(from, span, zone, locale)))
    val seconds = span / 1000.0
    val start = Instant.ofEpochMilli(from).atZone(zone).toLocalDateTime()
    val day = start.toLocalDate().atStartOfDay()

    // Counted in local time, so ticks stay round when the clocks change.
    fun ticks(first: LocalDateTime, next: (LocalDateTime) -> LocalDateTime, isFine: Boolean = false, pattern: (LocalDateTime) -> String): List<TimeTick> =
        generateSequence(first, next).map { t ->
            // Times that were left out were all over at once.
            t to (zone.rules.getTransition(t)?.takeIf { it.isGap }?.instant ?: t.atZone(zone).toInstant()).toEpochMilli()
        }.takeWhile { it.second <= to }
            .flatMap { (t, at) ->
                val offsets = zone.rules.getValidOffsets(t)
                when {
                    // An hour that comes twice has its ticks twice, and one that was left out has none.
                    isFine && offsets.size > 1 -> offsets.map { t to t.toInstant(it).toEpochMilli() }
                    offsets.isEmpty() && t.toLocalTime() != LocalTime.MIDNIGHT -> emptyList()
                    else -> listOf(t to at)
                }
            }.filter { it.second in from..to }.distinctBy { it.second }.sortedBy { it.second }
            .map { (t, at) -> TimeTick(at, DateTimeFormatter.ofPattern(pattern(t), locale).format(t)) }.toList()

    TIME_STEPS.firstOrNull { seconds / it < max }?.let { step ->
        val passed = start.toLocalTime().toSecondOfDay() / step * step
        val isFine = step <= 3600
        // An hour more, as the clock may have been put back since.
        return ticks(day.plusSeconds(passed).minusHours(if (isFine) 1 else 0), { it.plusSeconds(step) }, isFine) { t ->
            if (step < 60) "HH:mm:ss" else if (span > SHORT_SPAN && t.toLocalTime() == LocalTime.MIDNIGHT) "EEE d" else "HH:mm"
        }
    }
    DAY_STEPS.firstOrNull { seconds / (it * DAY) < max }?.let { step ->
        return ticks(if (start == day) day else day.plusDays(1), { it.plusDays(step) }) { if (span < 8 * DAY * 1000) "EEE d" else "d MMM" }
    }
    val fitting = MONTH_STEPS.indexOfFirst { seconds / (it * MONTH) < max }.let { if (it < 0) MONTH_STEPS.lastIndex else it }
    // Every second or tenth year may miss the chart; then smaller steps do.
    return (fitting downTo 0).firstNotNullOfOrNull { i ->
        val step = MONTH_STEPS[i]
        val passed = (day.year * 12L + day.monthValue - 1) % step
        ticks(day.withDayOfMonth(1).minusMonths(passed), { it.plusMonths(step) }) {
            if (step >= 12) "yyyy" else if (span < LONG_SPAN) "d MMM" else "MMM yyyy"
        }.ifEmpty { null }
    }.orEmpty()
}

private const val SHORT_SPAN = 36 * 3600_000L
private const val LONG_SPAN = 300 * DAY * 1000

/** The widest kind of label for a chart of this length, to see how many fit. */
fun timeLabel(t: Long, span: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String {
    val pattern = when {
        span < 5 * 60_000L -> "HH:mm:ss"
        span <= SHORT_SPAN -> "HH:mm"
        span < 8 * DAY * 1000 -> "EEE d"
        span < LONG_SPAN -> "d MMM"
        else -> "MMM yyyy"
    }
    return DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochMilli(t).atZone(zone))
}

/** A time range; the end's date is left out when it's the same day, and the year when it's this one. */
fun timeRange(from: Long, to: Long, zone: ZoneId, locale: Locale = Locale.getDefault(), thisYear: Int = Year.now(zone).value): String {
    val start = Instant.ofEpochMilli(from).atZone(zone)
    val end = Instant.ofEpochMilli(to).atZone(zone)
    val full = DateTimeFormatter.ofPattern(if (start.year == thisYear && end.year == thisYear) "d MMM, HH:mm" else "d MMM yyyy, HH:mm", locale)
    val short = if (start.toLocalDate() == end.toLocalDate()) DateTimeFormatter.ofPattern("HH:mm", locale) else full
    return "${full.format(start)} – ${short.format(end)}"
}

fun fullTime(t: Long, span: Long, zone: ZoneId, locale: Locale = Locale.getDefault(), thisYear: Int = Year.now(zone).value): String {
    val time = Instant.ofEpochMilli(t).atZone(zone)
    val date = if (time.year == thisYear) "d MMM" else "d MMM yyyy"
    return DateTimeFormatter.ofPattern(if (span < 3600_000L) "$date, HH:mm:ss" else "$date, HH:mm", locale).format(time)
}

/** The part of a series between [from] and [to], with [margin] points more on each side. */
fun Series.within(from: Long, to: Long, margin: Int = 0): Series {
    val first = times.indexOfFirst { it >= from }.let { if (it < 0) times.size else it }
    val end = times.indexOfLast { it <= to } + 1
    val a = (first - margin).coerceAtLeast(0)
    val b = (end + margin).coerceAtMost(times.size)
    if (a == 0 && b == times.size) return this
    // Nothing inside: neighbours alone only matter when a line crosses the range.
    if (first >= end && (margin == 0 || first == 0 || end == times.size)) return Series(name, LongArray(0), DoubleArray(0), unit)
    return Series(name, times.copyOfRange(a, b), values.copyOfRange(a, b), unit)
}
