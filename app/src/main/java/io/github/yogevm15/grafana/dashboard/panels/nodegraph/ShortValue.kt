package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import java.util.Locale
import kotlin.math.abs

private val TIMES = mapOf(
    "ns" to "ns", "µs" to "µs", "ms" to "ms", "s" to "s", "min" to "m", "mins" to "m", "hour" to "h", "hours" to "h", "day" to "d", "days" to "d", "week" to "w",
    "weeks" to "w", "year" to "y", "years" to "y",
)
private val COUNTS = mapOf("Mil" to "M", "Bil" to "B", "Tri" to "T")

/** A letter for the size, which may be in front of a short unit: K, MB, GiB, kW. */
private val SCALED = Regex("[kKMBGTPE](i?[BbWgVAJH]|Hz)?")
private val SHORT = Regex("[%°BbVAWJgmL][A-Z]?")

/** Units that aren't scaled and can be left out, as in "req/s". */
private val THINGS = setOf("r", "req", "ops", "rd", "wr", "io", "evt", "evts", "msg", "msgs", "rec", "rows", "c", "p")

/** What's left of a unit in a small circle; null when leaving something out could change the value's size. */
private fun shortUnit(suffix: String): String? {
    val first = suffix.trim().substringBefore(' ')
    if (first.isEmpty()) return ""
    val unit = first.substringBefore('/')
    TIMES[unit]?.let { return it }
    COUNTS[unit]?.let { return it }
    return when {
        SCALED.matches(unit) && (unit != "B" || '/' !in first) -> unit
        '/' !in first && SHORT.matches(unit) -> unit
        unit in THINGS || unit == "B" -> ""
        else -> null
    }
}

/** Ways to write a value, the longest first. */
internal fun waysToWrite(value: DisplayValue): List<String> {
    val unit = shortUnit(value.suffix) ?: return listOf(value.full)
    val number = value.text.toDoubleOrNull()?.takeIf { 'e' !in value.text }
    val rounded = when {
        number == null || !number.isFinite() || abs(number) < 1 -> value.text
        abs(number) >= 9.95 -> Math.round(number).toString()
        else -> String.format(Locale.ROOT, "%.1f", number).removeSuffix(".0")
    }
    return listOf(value.full, value.prefix + value.text + unit, value.prefix + rounded + unit).distinct()
}
