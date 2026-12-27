package io.github.yogevm15.grafana.dashboard.field

import android.icu.text.RelativeDateTimeFormatter
import java.text.DateFormatSymbols
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.IsoFields
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToLong

private typealias Part = (ZonedDateTime, StringBuilder) -> Unit

/** Writes times by a pattern of moment.js, the language dashboards write them in: "YYYY-MM-DD HH:mm:ss". */
internal class DatePattern(pattern: String, private val locale: Locale = Locale.getDefault()) {
    private val parts: List<Part> = TOKEN.findAll(LONG.replace(pattern) { LONG_FORMS[it.value] ?: it.value }).map { part(it.value) }.toList()

    fun format(ms: Double, zone: ZoneId): String {
        // As far as JavaScript's calendar goes.
        if (ms.isNaN() || abs(ms) > 8.64e15) return "Invalid date"
        val time = Instant.ofEpochMilli(ms.toLong()).atZone(zone)
        return buildString(24) { parts.forEach { it(time, this) } }
    }

    private fun number(digits: Int, of: (ZonedDateTime) -> Int): Part = { t, out ->
        val text = of(t).toString()
        repeat(digits - text.length) { out.append('0') }
        out.append(text)
    }

    private fun text(of: (ZonedDateTime) -> String): Part = { t, out -> out.append(of(t)) }

    private fun part(token: String): Part = when (token) {
        "YYYY", "YYYYY", "yyyy" -> number(4) { it.year }
        "YY", "yy" -> number(2) { Math.floorMod(it.year, 100) }
        "Y", "y" -> number(1) { it.year }
        "Q" -> number(1) { it.get(IsoFields.QUARTER_OF_YEAR) }
        "M", "MM" -> number(token.length) { it.monthValue }
        "MMM" -> text { it.month.getDisplayName(TextStyle.SHORT, locale) }
        "MMMM" -> text { it.month.getDisplayName(TextStyle.FULL, locale) }
        "D", "DD" -> number(token.length) { it.dayOfMonth }
        "Do" -> text { "${it.dayOfMonth}${ordinal(it.dayOfMonth.toLong())}" }
        "DDD" -> number(1) { it.dayOfYear }
        "DDDD" -> number(3) { it.dayOfYear }
        "d", "e" -> number(1) { it.dayOfWeek.value % 7 }
        "E" -> number(1) { it.dayOfWeek.value }
        "dd", "ddd" -> text { it.dayOfWeek.getDisplayName(TextStyle.SHORT, locale).let { name -> if (token == "dd") name.take(2) else name } }
        "dddd" -> text { it.dayOfWeek.getDisplayName(TextStyle.FULL, locale) }
        "w", "ww" -> number(token.length) { it.get(WeekFields.SUNDAY_START.weekOfWeekBasedYear()) }
        "gggg", "gg" -> number(token.length) { it.get(WeekFields.SUNDAY_START.weekBasedYear()) % if (token.length == 2) 100 else 10000 }
        "W", "WW" -> number(token.length) { it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) }
        "GGGG", "GG" -> number(token.length) { it.get(IsoFields.WEEK_BASED_YEAR) % if (token.length == 2) 100 else 10000 }
        "H", "HH" -> number(token.length) { it.hour }
        "h", "hh" -> number(token.length) { (it.hour + 11) % 12 + 1 }
        "k", "kk" -> number(token.length) { if (it.hour == 0) 24 else it.hour }
        "m", "mm" -> number(token.length) { it.minute }
        "s", "ss" -> number(token.length) { it.second }
        "a", "A" -> DateFormatSymbols.getInstance(locale).amPmStrings.map { if (token == "a") it.lowercase(locale) else it }.let { names ->
            text { names[if (it.hour < 12) 0 else 1] }
        }
        "z", "zz" -> text {
            val isSummer = it.zone.rules.isDaylightSavings(it.toInstant())
            TimeZone.getTimeZone(it.zone).getDisplayName(isSummer, TimeZone.SHORT, locale)
        }
        "Z", "ZZ" -> text {
            val minutes = it.offset.totalSeconds / 60
            (if (minutes < 0) "-" else "+") + two(abs(minutes) / 60) + (if (token == "Z") ":" else "") + two(abs(minutes) % 60)
        }
        "x" -> text { it.toInstant().toEpochMilli().toString() }
        "X" -> text { it.toEpochSecond().toString() }
        else -> when {
            token[0] == 'S' -> text { it.nano.toString().padStart(9, '0').take(token.length) }
            token[0] == '[' && token.length > 1 -> token.substring(1, token.length - 1).let { text { _ -> it } }
            token[0] == '\\' -> token.drop(1).let { text { _ -> it } }
            else -> text { token }
        }
    }

    companion object {
        /** Grafana's default. */
        const val FULL = "YYYY-MM-DD HH:mm:ss"
        private val TOKEN = Regex(
            """\[[^\[\]]*\]|\\.|Do|D{1,4}|M{1,4}|YYYYY|YYYY|YY|Y|yyyy|yy|y|Q|d{1,4}|e|E|ww?|WW?|gggg|gg|GGGG|GG|""" +
                """HH?|hh?|kk?|mm?|ss?|S{1,9}|a|A|zz?|ZZ?|x|X|.""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val LONG = Regex("""\[[^\[\]]*\]|LTS|LT|L{1,4}""")
        private val LONG_FORMS = mapOf(
            "LTS" to "h:mm:ss A", "LT" to "h:mm A", "L" to "MM/DD/YYYY", "LL" to "MMMM D, YYYY",
            "LLL" to "MMMM D, YYYY h:mm A", "LLLL" to "dddd, MMMM D, YYYY h:mm A",
        )

        /** The user's own way to write a time, with all numbers in full. */
        fun local(withDate: Boolean, locale: Locale = Locale.getDefault()): DatePattern {
            fun pattern(date: FormatStyle?, time: FormatStyle?) = LETTERS.replace(
                DateTimeFormatterBuilder.getLocalizedDateTimePattern(date, time, IsoChronology.INSTANCE, locale).replace('\u202F', ' '),
            ) { m ->
                when (m.value[0]) {
                    'y', 'u' -> "YYYY"
                    'M', 'L' -> "MM"
                    'd' -> "DD"
                    'H', 'h', 'm', 's' -> "${m.value[0]}${m.value[0]}"
                    'a' -> "A"
                    '\'' -> if (m.value.length > 2) "[${m.value.trim('\'')}]" else "'"
                    else -> ""
                }
            }
            val time = pattern(null, FormatStyle.MEDIUM)
            return DatePattern(if (withDate) pattern(FormatStyle.SHORT, null) + ", " + time else time, locale)
        }

        private val LETTERS = Regex("""'[^']*'|([A-Za-z])\1*""")
    }
}

private fun two(n: Int) = if (n < 10) "0$n" else n.toString()

/** "st", "nd", "rd" or "th". */
internal fun ordinal(n: Long): String {
    val a = abs(n)
    return if (a % 100 in 11..13) "th" else when (a % 10) { 1L -> "st"; 2L -> "nd"; 3L -> "rd"; else -> "th" }
}

/** A time a data source sent as text, in ms; NaN when it isn't one. */
internal fun parseTime(text: String): Double {
    val t = text.trim().replace(' ', 'T')
    if (t.length < 10) return Double.NaN
    val ms = runCatching { OffsetDateTime.parse(t).toInstant().toEpochMilli() }
        .recoverCatching { LocalDateTime.parse(t).toInstant(ZoneOffset.UTC).toEpochMilli() }
        .recoverCatching { LocalDate.parse(t).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }
    return ms.getOrNull()?.toDouble() ?: Double.NaN
}

/** "5 minutes ago" or "in 2 days", rounded as moment.js does. */
internal fun fromNow(ms: Double, now: Long = System.currentTimeMillis(), locale: Locale = Locale.getDefault()): String {
    val difference = ms - now
    val a = abs(difference)
    val seconds = (a / 1000).roundToLong()
    val minutes = (a / 60_000).roundToLong()
    val hours = (a / 3600_000).roundToLong()
    val days = (a / 86400_000).roundToLong()
    val months = (a / 86400_000 * 4800 / 146097).roundToLong()
    val years = (a / 86400_000 * 4800 / 146097 / 12).roundToLong()
    val (count, unit) = when {
        seconds < 45 -> 0L to "second"
        minutes < 45 -> maxOf(1, minutes) to "minute"
        hours < 22 -> maxOf(1, hours) to "hour"
        days < 26 -> maxOf(1, days) to "day"
        months < 11 -> maxOf(1, months) to "month"
        else -> maxOf(1, years) to "year"
    }
    if (locale.language != "en") return localFromNow(count, unit, difference > 0, locale)
    val text = when {
        unit == "second" -> "a few seconds"
        count == 1L -> if (unit == "hour") "an hour" else "a $unit"
        else -> "$count ${unit}s"
    }
    return if (difference > 0) "in $text" else "$text ago"
}

private fun localFromNow(count: Long, unit: String, isFuture: Boolean, locale: Locale): String {
    val formatter = RelativeDateTimeFormatter.getInstance(locale)
    if (unit == "second") return formatter.format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
    val units = when (unit) {
        "minute" -> RelativeDateTimeFormatter.RelativeUnit.MINUTES
        "hour" -> RelativeDateTimeFormatter.RelativeUnit.HOURS
        "day" -> RelativeDateTimeFormatter.RelativeUnit.DAYS
        "month" -> RelativeDateTimeFormatter.RelativeUnit.MONTHS
        else -> RelativeDateTimeFormatter.RelativeUnit.YEARS
    }
    return formatter.format(count.toDouble(), if (isFuture) RelativeDateTimeFormatter.Direction.NEXT else RelativeDateTimeFormatter.Direction.LAST, units)
}

// Lengths of time.

private val STEPS = doubleArrayOf(31536000e3, 2592000e3, 604800e3, 86400e3, 3600e3, 60e3, 1e3, 1.0)
private val STEP_NAMES = arrayOf("year", "month", "week", "day", "hour", "minute", "second", "millisecond")
private val STEP_LETTERS = arrayOf("y", "mo", "w", "d", "h", "m", "s", "ms")

/** "1 hour, 5 minutes": the largest unit and [decimals] more. [unitMs] is how long one of [v] is. */
internal fun duration(v: Double, decimals: Int?, unitMs: Double): NumberText {
    if (v == 0.0) return NumberText("0", suffix = if (unitMs == 1.0) " milliseconds" else " seconds")
    if (v < 0) return duration(-v, decimals, unitMs).ago()
    var rest = v * unitMs
    val parts = mutableListOf<String>()
    var left = decimals ?: 0
    for (i in STEPS.indices) {
        if (left < 0) break
        val n = rest / STEPS[i]
        if (n < 1 && parts.isEmpty()) continue
        val whole = kotlin.math.floor(n)
        parts += "${jsText(whole)} ${STEP_NAMES[i]}${if (whole == 1.0) "" else "s"}"
        rest %= STEPS[i]
        left--
    }
    if (parts.isEmpty()) parts += belowMillisecond(rest, decimals).let { it + if (it.toDoubleOrNull() == 1.0) " millisecond" else " milliseconds" }
    return NumberText(parts.joinToString(", "))
}

/** "1h 5m" */
internal fun compactDuration(v: Double, decimals: Int?, unitMs: Double): NumberText {
    if (v == 0.0) return NumberText(if (unitMs == 1.0) "0ms" else "0s")
    if (v < 0) return compactDuration(-v, decimals, unitMs).ago()
    var rest = jsRound(v * unitMs * 1e6) / 1e6
    val parts = mutableListOf<String>()
    var left = decimals ?: 0
    var isStarted = false
    for (i in STEPS.indices) {
        if (left < 0) break
        val n = rest / STEPS[i]
        if (n < 1 && !isStarted) continue
        isStarted = true
        if (n >= 1) parts += jsText(kotlin.math.floor(n)) + STEP_LETTERS[i]
        rest %= STEPS[i]
        left--
    }
    if (parts.isEmpty()) parts += belowMillisecond(rest, decimals) + "ms"
    return NumberText(parts.joinToString(" "))
}

private fun belowMillisecond(ms: Double, decimals: Int?): String = toFixed(ms, decimals).let { if (it.toDoubleOrNull() == 0.0) toFixed(ms) else it }

/** "01h:05m:09s:120ms", cut after [decimals]. */
internal fun clock(ms: Double, decimals: Int?): NumberText {
    if (ms < 0) return clock(-ms, decimals).ago()
    val t = ms.toLong()
    val millis = (t % 1000).toString().padStart(3, '0') + "ms"
    val seconds = two((t / 1000 % 60).toInt()) + "s"
    val minutes = two((t / 60_000 % 60).toInt()) + "m"
    return NumberText(
        when {
            t < 1000 -> millis
            t < 60_000 -> if (decimals == 0) seconds else "$seconds:$millis"
            t < 3600_000 -> when (decimals) { 0 -> minutes; 1 -> "$minutes:$seconds"; else -> "$minutes:$seconds:$millis" }
            else -> "${t / 3600_000}h" + when (decimals) { 0 -> ""; 1 -> ":$minutes"; 2 -> ":$minutes:$seconds"; else -> ":$minutes:$seconds:$millis" }
        },
    )
}

/** "26:03:10", or "1 d 02:03:10" with [withDays]. */
internal fun hoursMinutesSeconds(sec: Double, withDays: Boolean): NumberText {
    if (sec < 0) return hoursMinutesSeconds(-sec, withDays).ago()
    val s = sec.toLong()
    val days = if (withDays) s / 86400 else 0
    val rest = s - days * 86400
    val hours = rest / 3600
    val time = (if (hours < 10) "0$hours" else "$hours") + ":" + two((rest / 60 % 60).toInt()) + ":" + two((rest % 60).toInt())
    return NumberText(if (days > 0) "$days d $time" else time)
}

private fun NumberText.ago() = NumberText(text, prefix, "$suffix ago")
