package io.github.yogevm15.grafana.dashboard.chart

import io.github.yogevm15.grafana.assistant.ui.chart.TimeTick
import io.github.yogevm15.grafana.assistant.ui.chart.timeLabel
import io.github.yogevm15.grafana.assistant.ui.chart.timeTicks
import java.time.Instant
import java.time.Year
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Below this, seconds alone don't tell the ticks apart. */
private const val FINE_SPAN = 4000L

/** Round times to label, at most about [max] of them, down to single milliseconds. */
fun chartTimeTicks(from: Long, to: Long, max: Int, zone: ZoneId, locale: Locale = Locale.getDefault()): List<TimeTick> {
    val span = to - from
    if (span !in 1..FINE_SPAN) return timeTicks(from, to, max, zone, locale)
    val step = longArrayOf(1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000).first { span / it < max.coerceAtLeast(2) || it == 2000L }
    val format = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", locale)
    val first = Math.floorDiv(from + step - 1, step) * step
    return (0..(to - first) / step).map { first + it * step }.map { TimeTick(it, format.format(Instant.ofEpochMilli(it).atZone(zone))) }
}

/** The widest label [chartTimeTicks] makes. */
fun widestTimeLabel(from: Long, to: Long, zone: ZoneId): String = if (to - from in 1..FINE_SPAN) "00:00:00.000" else timeLabel(from, to - from, zone)

/** A moment in full, as precise as the points of a chart are apart. */
fun preciseTime(t: Long, stepMs: Long, zone: ZoneId, locale: Locale = Locale.getDefault(), thisYear: Int = Year.now(zone).value): String {
    val time = Instant.ofEpochMilli(t).atZone(zone)
    val clock = when {
        stepMs < 1000 || t % 1000 != 0L && stepMs < 10_000 -> "HH:mm:ss.SSS"
        stepMs < 60_000 -> "HH:mm:ss"
        else -> "HH:mm"
    }
    return DateTimeFormatter.ofPattern(if (time.year == thisYear) "EEE d MMM, $clock" else "d MMM yyyy, $clock", locale).format(time)
}
