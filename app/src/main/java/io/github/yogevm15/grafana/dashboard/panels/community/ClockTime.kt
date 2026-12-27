package io.github.yogevm15.grafana.dashboard.panels.community

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DatePattern
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.parseTime
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.transform.zoneNamed
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong
import org.json.JSONObject

/** A length of time in the units people count in, as moment.js divides it: a month is a twelfth of 365.2425 days. */
internal class Parts(val years: Long, val months: Long, val days: Long, val hours: Long, val minutes: Long, val seconds: Long) {
    /** The units from the largest one that isn't zero to the seconds. */
    val shown: List<Pair<TimeUnit, Long>> get() =
        listOf(TimeUnit.YEARS to years, TimeUnit.MONTHS to months, TimeUnit.DAYS to days, TimeUnit.HOURS to hours, TimeUnit.MINUTES to minutes, TimeUnit.SECONDS to seconds)
            .let { all -> all.dropWhile { it.second == 0L }.ifEmpty { all.takeLast(1) } }
}

internal enum class TimeUnit { YEARS, MONTHS, DAYS, HOURS, MINUTES, SECONDS }

private const val DAY = 86_400_000L
private const val DAYS_IN_MONTH = 146_097.0 / 4800

internal fun partsOf(ms: Long): Parts {
    val whole = ms.coerceAtLeast(0)
    val days = whole / DAY
    val months = floor(days / DAYS_IN_MONTH).toLong()
    val rest = whole % DAY / 1000
    return Parts(months / 12, months % 12, days - ceil(months * DAYS_IN_MONTH).toLong(), rest / 3600, rest / 60 % 60, rest % 60)
}

private val TOKEN = Regex("""\[(.+?)]|\*?(?:[Yy]+|M+|[Ww]+|[Dd]+|[Hh]+|m+|s+|S+)|.""", RegexOption.DOT_MATCHES_ALL)
private val UNITS = listOf('y' to DAYS_IN_MONTH * 12 * DAY, 'M' to DAYS_IN_MONTH * DAY, 'w' to 7.0 * DAY, 'd' to 1.0 * DAY, 'h' to 3_600_000.0, 'm' to 60_000.0, 's' to 1000.0, 'S' to 1.0)

private fun unitOf(token: String): Char = token.last().let { if (it == 'M' || it == 'S') it else it.lowercaseChar() }

/**
 * Writes a length of time by a pattern such as "d [days] hh:mm:ss". The largest unit in it takes all there is, and units in front that
 * are zero are left out with the text behind them, up to one marked with a star.
 */
internal fun formatDuration(ms: Long, pattern: String): String {
    class Piece(val unit: Char?, val length: Int, val keeps: Boolean, var after: String)

    val pieces = mutableListOf(Piece(null, 0, true, ""))
    for (m in TOKEN.findAll(pattern)) {
        val token = m.value
        val escaped = m.groupValues[1]
        val last = token.last()
        if (escaped.isEmpty() && last in "yYMwWdDhHmsS") pieces += Piece(unitOf(token), token.trimStart('*').length, token.startsWith("*"), "")
        else pieces.last().after += escaped.ifEmpty { token }
    }
    val units = UNITS.filter { (unit, _) -> pieces.any { it.unit == unit } }
    if (units.isEmpty()) return pieces.joinToString("") { it.after }
    val smallest = units.last().second
    var rest = (ms / smallest).roundToLong() * smallest
    val values = units.associate { (unit, size) ->
        val whole = floor((rest + 0.5) / size).toLong()
        rest -= whole * size
        unit to whole
    }
    val timed = pieces.drop(1)
    val first = timed.indexOfFirst { it.keeps || values.getValue(it.unit!!) > 0 }.let { if (it < 0) timed.lastIndex else it }
    val isPadded = timed.first { it.unit == units.first().first }.length > 1
    return pieces[0].after + timed.drop(first).withIndex().joinToString("") { (i, piece) ->
        val number = values.getValue(piece.unit!!).toString()
        (if (i > 0 || isPadded) number.padStart(piece.length, '0') else number) + piece.after
    }
}

/** What a clock shows, apart from the time that is now. */
internal class Clock(
    private val options: JSONObject, frames: List<DisplayFrame>, interpolator: Interpolator, dashboardZone: ZoneId, val browserZone: ZoneId = ZoneId.systemDefault(),
) {
    val zone: ZoneId = when (val name = options.text("timezone")) {
        null -> browserZone
        "dashboard" -> dashboardZone
        else -> zoneNamed(interpolator.replace(name), browserZone)
    }
    private val mode = options.text("mode") ?: "time"
    private val counting = if (mode == "time") null else options.obj(if (mode == "countup") "countupSettings" else "countdownSettings") ?: JSONObject()
    private val isUp = mode == "countup"
    private val isFromQuery = counting?.text("source") == "query"
    private val described = options.obj("descriptionSettings")
    private val isDescribedByQuery = described?.text("source") == "query"

    /** The moments of the query with what is said about each, in its order. */
    private val moments: List<Pair<Long?, String?>>? = if (!isFromQuery) null else {
        val wanted = counting?.text("queryField")
        val field = frames.firstNotNullOfOrNull { f -> f.fields.firstOrNull { it.field.name == wanted } }
        val words = described?.text("queryField")?.let { name -> frames.firstNotNullOfOrNull { f -> f.fields.firstOrNull { it.field.name == name } } }
        field?.field?.values?.mapIndexed { i, v -> momentOf(v) to words?.field?.values?.getOrNull(i)?.let(::textOf) }
    }

    /** As written in the settings: a time of day there, wherever the clock is. */
    private val set: Long? = counting?.text(if (isUp) "beginCountupTime" else "endCountdownTime")?.let(interpolator::replace)?.let { text ->
        val from = if (text.toDoubleOrNull() != null || OFFSET.containsMatchIn(text)) browserZone else ZoneOffset.UTC
        momentOf(text)?.let { Instant.ofEpochMilli(it).atZone(from).toLocalDateTime().atZone(zone).toInstant().toEpochMilli() }
    }

    private fun target(now: Long): Pair<Long?, String?>? {
        if (!isFromQuery) return set to null
        val all = moments?.ifEmpty { null } ?: return null
        val known = all.filter { it.first != null }
        return when (counting?.text("queryCalculation")) {
            "lastNotNull" -> known.lastOrNull()
            "last" -> all.last()
            "firstNotNull" -> known.firstOrNull()
            "first" -> all.first()
            "min" -> known.minByOrNull { it.first!! }
            "minFuture" -> known.filter { it.first!! > now }.minByOrNull { it.first!! }
            "max" -> known.maxByOrNull { it.first!! }
            "maxPast" -> known.filter { it.first!! < now }.maxByOrNull { it.first!! }
            else -> null
        }
    }

    private val datePattern = options.obj("dateSettings")?.takeIf { it.optBoolean("showDate") }
        ?.let { DatePattern(it.text("dateFormat") ?: "YYYY-MM-DD", it.text("locale")?.let(Locale::forLanguageTag) ?: Locale.getDefault()) }
    private val timePattern = DatePattern(
        when (options.text("clockType")) {
            "12 hour" -> "h:mm:ss A"
            "custom" -> options.obj("timeSettings")?.text("customFormat") ?: "HH:mm:ss"
            else -> "HH:mm:ss"
        },
    )
    private val zoneFormat = options.obj("timezoneSettings")?.takeIf { it.optBoolean("showTimezone") }?.let { it.text("zoneFormat") ?: "name" }

    fun at(now: Long): Face {
        val target = if (counting == null) null else target(now)
        val time: String?
        var parts: Parts? = null
        if (counting == null) time = timePattern.format(now.toDouble(), zone)
        else if (target?.first == null) time = null
        else {
            val left = if (isUp) now - target.first!! else target.first!! - now
            val format = counting.text("customFormat")
            when {
                left <= 0 -> time = counting.text(if (isUp) "beginText" else "endText") ?: "00:00:00"
                format == null || format == "auto" && left >= DAY -> { parts = partsOf(left); time = null }
                else -> time = formatDuration(left, if (format != "auto") format else if (left >= 3_600_000) "h:mm:ss" else "*mm:ss")
            }
        }
        val description = when (described?.text("source")) {
            "input" -> described.text("descriptionText")
            "query" -> target?.second ?: described.text("noValueText")
            else -> null
        }
        return Face(
            time, parts, isMissing = counting != null && target?.first == null, missingText = counting?.text(if (isInvalid(target)) "invalidValueText" else "noValueText"),
            date = datePattern?.format(now.toDouble(), zone), zone = zoneFormat?.let { zoneText(it, now) }, description = description,
        )
    }

    private fun isInvalid(target: Pair<Long?, String?>?) = target != null && (isFromQuery || counting?.text(if (isUp) "beginCountupTime" else "endCountdownTime") != null)

    private fun zoneText(format: String, now: Long): String = when (format) {
        "offset", "abbv", "offsetAbbv", "nameOffset" -> {
            val pattern = if (format == "offset") "Z" else if (format == "abbv") "z" else "Z z"
            val text = DatePattern(pattern, Locale.ENGLISH).format(now.toDouble(), zone)
            if (format == "nameOffset") "${zone.id}\n($text)" else text
        }
        else -> zone.id
    }

    /** What stands on it at one moment. Either [time] or [parts] is there, or it's missing. */
    class Face(
        val time: String?, val parts: Parts?, val isMissing: Boolean, val missingText: String?, val date: String?, val zone: String?, val description: String?,
    )

    private companion object {
        val OFFSET = Regex("""(Z|[+-]\d\d:?\d\d)$""", RegexOption.IGNORE_CASE)
    }
}

private fun momentOf(value: Any?): Long? = when (value) {
    is Number -> value.toDouble().takeIf { it.isFinite() }?.toLong()
    is String -> (value.toDoubleOrNull() ?: parseTime(value)).takeIf { it.isFinite() }?.toLong()
    else -> null
}
