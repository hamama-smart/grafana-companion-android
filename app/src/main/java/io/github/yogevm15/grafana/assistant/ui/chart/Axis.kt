package io.github.yogevm15.grafana.assistant.ui.chart

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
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

private val TIME_STEPS = longArrayOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400, 172800, 604800, 1209600, 2592000, 7776000, 31536000)

/** Round times between [from] and [to], at most [max] of them. */
fun timeTicks(from: Long, to: Long, max: Int, zone: ZoneId): List<Long> {
    val span = to - from
    if (span <= 0) return listOf(from)
    val step = (TIME_STEPS.firstOrNull { span / (it * 1000) < max } ?: TIME_STEPS.last()) * 1000
    // Counted from local midnight, so hours and days fall on round local times.
    val midnight = Instant.ofEpochMilli(from).atZone(zone).truncatedTo(ChronoUnit.DAYS).toInstant().toEpochMilli()
    val first = midnight + ceil((from - midnight) / step.toDouble()).toLong() * step
    return generateSequence(first) { it + step }.takeWhile { it <= to }.toList()
}

fun timeLabel(t: Long, span: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String {
    val pattern = when {
        span < 5 * 60_000L -> "HH:mm:ss"
        span <= 36 * 3600_000L -> "HH:mm"
        span < 8 * 86400_000L -> "EEE d"
        span < 300 * 86400_000L -> "d MMM"
        else -> "MMM yyyy"
    }
    return DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochMilli(t).atZone(zone))
}

/** A time range; the end's date is left out when it's the same day. */
fun timeRange(from: Long, to: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String {
    val start = Instant.ofEpochMilli(from).atZone(zone)
    val end = Instant.ofEpochMilli(to).atZone(zone)
    val full = DateTimeFormatter.ofPattern("d MMM, HH:mm", locale)
    val short = if (start.toLocalDate() == end.toLocalDate()) DateTimeFormatter.ofPattern("HH:mm", locale) else full
    return "${full.format(start)} – ${short.format(end)}"
}

fun fullTime(t: Long, span: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String =
    DateTimeFormatter.ofPattern(if (span < 3600_000L) "d MMM, HH:mm:ss" else "d MMM, HH:mm", locale).format(Instant.ofEpochMilli(t).atZone(zone))
