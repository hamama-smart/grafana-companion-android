package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.parseTime
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.Moment
import io.github.yogevm15.grafana.dashboard.vars.intervalMs
import io.github.yogevm15.grafana.util.TimeRange
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

private val SPAN = Regex("""now([-+])\d+\w.*""")
private val SO_FAR = Regex("""now/(f?[Qy]|[dwM])""")

/** The time range of a panel with its own settings. The dashboard's is kept for what can't be read, as Grafana does. */
internal fun panelWindow(
    options: QueryOptions, range: TimeRange, now: Instant, zone: ZoneId, interpolator: Interpolator, weekStart: DayOfWeek = DayOfWeek.SUNDAY,
): TimeWindow {
    val base = Moment(range, now, zone, weekStart).window
    var window = base
    val from = options.timeFrom?.let { interpolator.replace(it).trim() }.orEmpty()
    // A fixed time range was picked on purpose, and stays.
    if (from.isNotEmpty() && range.isRelative) {
        val start = if ("now" in from) from else if (from.startsWith("+")) "now$from" else "now-$from"
        if (SPAN.matches(start) || SO_FAR.matches(start)) {
            // Without a setting for it, the fiscal year is the calendar year.
            val at = parseTime(start.replace("/f", "/"), now, zone, roundUp = false, weekStart) ?: return base
            window = if (start.startsWith("now+")) TimeWindow(now.toEpochMilli(), at) else TimeWindow(at, now.toEpochMilli())
        }
    }
    val shift = options.timeShift?.let { interpolator.replace(it).trim() }.orEmpty()
    if (shift.isEmpty() || !shift[0].isDigit()) return window
    val start = parseTime("now-$shift", Instant.ofEpochMilli(window.from), zone, roundUp = false, weekStart) ?: return window
    val end = parseTime("now-$shift", Instant.ofEpochMilli(window.to), zone, roundUp = true, weekStart) ?: return window
    return TimeWindow(start, end)
}

/** The [QueryOptions.timeCompare] that means as long as the panel's window is. */
internal const val PREVIOUS_PERIOD = "__previousPeriod"

/** How much earlier the data to compare with is, in ms; 0 for none. */
internal fun earlierBy(options: QueryOptions, window: TimeWindow, interpolator: Interpolator): Long {
    val text = options.timeCompare?.let { interpolator.replace(it).trim() } ?: return 0
    return if (text == PREVIOUS_PERIOD) window.span else intervalMs(text)?.coerceAtLeast(0) ?: 0
}
