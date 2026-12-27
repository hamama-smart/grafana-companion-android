package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.vars.intervalMs
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

private const val DAY = 24 * 60
private const val MAX_REGIONS = 1000

/** Periods that come back, such as every workday from 9 to 17. */
internal fun timeRegions(config: JSONObject, window: TimeWindow, zone: ZoneId): List<TimeWindow> {
    val cron: Cron
    val minutes: Long
    if (config.text("mode") == "cron") {
        cron = Cron.parse(config.text("cronExpr") ?: return emptyList()) ?: return emptyList()
        minutes = DURATION.findAll(config.text("duration") ?: return emptyList()).sumOf { intervalMs(it.value) ?: 0 } / 60_000
    } else {
        val fromDay = config.opt("fromDayOfWeek").asDouble()?.toInt()
        val from = config.text("from")
        if (fromDay == null && from == null) return emptyList()
        val toDay = config.opt("toDayOfWeek").asDouble()?.toInt() ?: fromDay
        val start = minuteOfDay(from ?: "00:00") ?: return emptyList()
        val to = config.text("to")
        var days = if (fromDay == null) 0 else Math.floorMod((toDay ?: fromDay) - fromDay, 7)
        // With days only, the last one counts to its end.
        var end = if (from == null && to == null) 0.also { days++ } else minuteOfDay(to ?: from ?: "00:00") ?: return emptyList()
        if (days == 0 && end < start) end += if (fromDay == null) DAY else 7 * DAY
        cron = Cron(setOf(start % 60), setOf(start / 60), (1..31).toSet(), (1..12).toSet(), if (fromDay == null) (0..6).toSet() else setOf(fromDay % 7))
        minutes = (days * DAY + end - start).toLong()
    }
    val length = minutes * 60_000
    return cron.between(window.from - length, window.to, zone).map { TimeWindow(it, it + length) }
}

internal fun regionFrame(name: String, config: JSONObject?, window: TimeWindow): Frame? {
    val regions = timeRegions(config ?: return null, window, regionZone(config))
    if (regions.isEmpty()) return null
    return Frame(
        fields = listOf(
            Field("time", FieldType.TIME, regions.map { it.from }),
            Field("timeEnd", FieldType.TIME, regions.map { it.to }),
            Field("text", FieldType.STRING, regions.map { name }),
        ),
    )
}

internal fun regionZone(config: JSONObject): ZoneId = when (val zone = config.text("timezone")) {
    null, "browser" -> ZoneId.systemDefault()
    "utc" -> ZoneId.of("UTC")
    else -> runCatching { ZoneId.of(zone) }.getOrDefault(ZoneId.systemDefault())
}

private val DURATION = Regex("""\d+(ms|[Mwdhmsy])""")

private fun minuteOfDay(text: String): Int? {
    val (h, m) = Regex("""(\d{1,2})(?::(\d{1,2}))?.*""").matchEntire(text)?.destructured ?: return null
    return h.toInt() * 60 + (m.toIntOrNull() ?: 0)
}

/** Moments such as "0 9 * * 1-5". Sunday is 0. */
internal class Cron(val minutes: Set<Int>, val hours: Set<Int>, val days: Set<Int>, val months: Set<Int>, val weekdays: Set<Int>) {
    fun between(from: Long, to: Long, zone: ZoneId): List<Long> {
        val found = ArrayList<Long>()
        var day: LocalDate = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val last = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
        while (day <= last && found.size < MAX_REGIONS) {
            if (matches(day)) {
                for (h in hours.sorted()) for (m in minutes.sorted()) {
                    val at = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
                    if (at in from..to && found.size < MAX_REGIONS) found += at
                }
            }
            day = day.plusDays(1)
        }
        return found
    }

    private fun matches(day: LocalDate): Boolean {
        if (day.monthValue !in months) return false
        val byDay = day.dayOfMonth in days
        val byWeekday = day.dayOfWeek.value % 7 in weekdays
        // When both say something, either is enough.
        return if (days.size < 31 && weekdays.size < 7) byDay || byWeekday else byDay && byWeekday
    }

    companion object {
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private val DAYS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")

        fun parse(text: String): Cron? {
            val parts = text.trim().lowercase().split(Regex("\\s+")).let { if (it.size == 6) it.drop(1) else it }
            if (parts.size != 5) return null
            return Cron(
                parse(parts[0], 0..59) ?: return null, parse(parts[1], 0..23) ?: return null, parse(parts[2], 1..31) ?: return null,
                parse(MONTHS.foldIndexed(parts[3]) { i, s, name -> s.replace(name, "${i + 1}") }, 1..12) ?: return null,
                parse(DAYS.foldIndexed(parts[4]) { i, s, name -> s.replace(name, "$i") }, 0..7)?.mapTo(HashSet()) { it % 7 } ?: return null,
            )
        }

        private fun parse(part: String, all: IntRange): Set<Int>? {
            val result = HashSet<Int>()
            for (item in part.split(',')) {
                val step = if ('/' in item) item.substringAfter('/').toIntOrNull()?.takeIf { it > 0 } ?: return null else 1
                val range = item.substringBefore('/')
                val numbers = when {
                    range == "*" || range == "?" -> all
                    '-' in range -> (range.substringBefore('-').toIntOrNull() ?: return null)..(range.substringAfter('-').toIntOrNull() ?: return null)
                    else -> (range.toIntOrNull() ?: return null).let { if ('/' in item) it..all.last else it..it }
                }
                if (numbers.first !in all || numbers.last !in all) return null
                result += numbers step step
            }
            return result
        }
    }
}
