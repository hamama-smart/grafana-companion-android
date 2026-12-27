package io.github.yogevm15.grafana.dashboard.transform

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoField
import java.time.temporal.IsoFields
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * A date format as moment.js knows it, such as "YYYY-MM-DD HH:mm:ss", which is how dashboards
 * write them. Names are in English and weeks start on Sunday, as in Grafana's default.
 */
internal class MomentFormat(pattern: String, private val zone: ZoneId) {
    private val tokens: List<String> = run {
        val iso = if (zone.normalized() == ZoneOffset.UTC) "YYYY-MM-DDTHH:mm:ss[Z]" else "YYYY-MM-DDTHH:mm:ssZ"
        val full = LONG.replace(pattern.ifEmpty { iso }) { LONG_FORMATS[it.value] ?: it.value }
        TOKEN.findAll(full).map { it.value }.toList()
    }
    private val matchers: List<Matcher> by lazy { tokens.map { patternOf(it).matcher("") } }

    fun format(ms: Long): String {
        val time = Instant.ofEpochMilli(ms).atZone(zone)
        return tokens.joinToString("") { write(it, time) }
    }

    /** The time in ms, or null when the text is no time. Forgiving as moment.js: what isn't expected is skipped. */
    fun parse(text: String): Long? {
        val parts = Parts()
        var at = 0
        for (i in tokens.indices) {
            val matcher = matchers[i].reset(text)
            if (!matcher.find(at)) continue
            at = matcher.end()
            read(tokens[i], matcher.group(), parts)
        }
        return parts.toMs(zone)
    }

    private fun write(token: String, t: ZonedDateTime): String = when (token) {
        "YYYY", "y", "yyyy", "Y" -> t.year.toString().padStart(4, '0')
        "YY", "yy" -> (t.year % 100).pad(2)
        "Q" -> t.get(IsoFields.QUARTER_OF_YEAR).toString()
        "M" -> t.monthValue.toString()
        "Mo" -> ordinal(t.monthValue)
        "MM" -> t.monthValue.pad(2)
        "MMM" -> t.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).take(3)
        "MMMM" -> t.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        "D" -> t.dayOfMonth.toString()
        "Do" -> ordinal(t.dayOfMonth)
        "DD" -> t.dayOfMonth.pad(2)
        "DDD" -> t.dayOfYear.toString()
        "DDDD" -> t.dayOfYear.pad(3)
        "d", "e" -> (t.dayOfWeek.value % 7).toString()
        "do" -> ordinal(t.dayOfWeek.value % 7)
        "dd" -> t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).take(2)
        "ddd" -> t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).take(3)
        "dddd" -> t.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        "E" -> t.dayOfWeek.value.toString()
        "w" -> t.get(SUNDAY_WEEKS.weekOfWeekBasedYear()).toString()
        "wo" -> ordinal(t.get(SUNDAY_WEEKS.weekOfWeekBasedYear()))
        "ww" -> t.get(SUNDAY_WEEKS.weekOfWeekBasedYear()).pad(2)
        "gg" -> (t.get(SUNDAY_WEEKS.weekBasedYear()) % 100).pad(2)
        "gggg" -> t.get(SUNDAY_WEEKS.weekBasedYear()).pad(4)
        "W" -> t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR).toString()
        "Wo" -> ordinal(t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
        "WW" -> t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR).pad(2)
        "GG" -> (t.get(IsoFields.WEEK_BASED_YEAR) % 100).pad(2)
        "GGGG" -> t.get(IsoFields.WEEK_BASED_YEAR).pad(4)
        "H" -> t.hour.toString()
        "HH" -> t.hour.pad(2)
        "h" -> t.get(ChronoField.CLOCK_HOUR_OF_AMPM).toString()
        "hh" -> t.get(ChronoField.CLOCK_HOUR_OF_AMPM).pad(2)
        "k" -> t.get(ChronoField.CLOCK_HOUR_OF_DAY).toString()
        "kk" -> t.get(ChronoField.CLOCK_HOUR_OF_DAY).pad(2)
        "m" -> t.minute.toString()
        "mm" -> t.minute.pad(2)
        "s" -> t.second.toString()
        "ss" -> t.second.pad(2)
        "a" -> if (t.hour < 12) "am" else "pm"
        "A" -> if (t.hour < 12) "AM" else "PM"
        "x" -> t.toInstant().toEpochMilli().toString()
        "X" -> t.toEpochSecond().toString()
        "Z" -> offset(t, ":")
        "ZZ" -> offset(t, "")
        "z", "zz" -> if (t.offset.totalSeconds == 0) "UTC" else t.zone.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        else -> when {
            token.all { it == 'S' } -> t.nano.pad(9).take(token.length).padEnd(token.length, '0')
            token.startsWith("[") && token.endsWith("]") -> token.substring(1, token.length - 1)
            token.length > 1 && token.startsWith("\\") -> token.drop(1)
            else -> token
        }
    }

    private class Parts {
        var year: Int? = null
        var month: Int? = null
        var day: Int? = null
        var dayOfYear: Int? = null
        var hour: Int? = null
        var minute: Int? = null
        var second: Int? = null
        var nano = 0
        var isAfternoon: Boolean? = null
        var offset: ZoneOffset? = null
        var ms: Long? = null

        fun toMs(zone: ZoneId): Long? {
            ms?.let { return it }
            if (listOf(year, month, day, dayOfYear, hour, minute, second).all { it == null }) return null
            // What's before the first known part is as today, what's after it starts at the beginning.
            val today = LocalDate.now(zone)
            val hasDate = year != null || month != null || day != null
            val y = year ?: today.year
            val m = month ?: if (year == null) today.monthValue else 1
            val d = day ?: if (hasDate) 1 else today.dayOfMonth
            val h = when {
                isAfternoon == true && (hour ?: 0) < 12 -> (hour ?: 0) + 12
                isAfternoon == false && hour == 12 -> 0
                else -> hour ?: 0
            }
            return try {
                val date = dayOfYear?.let { LocalDate.ofYearDay(y, it) } ?: YearMonth.of(y, m).atDay(d)
                val isMidnight = h == 24 && (minute ?: 0) == 0 && (second ?: 0) == 0
                val time = date.plusDays(if (isMidnight) 1 else 0).atTime(if (isMidnight) 0 else h, minute ?: 0, second ?: 0, nano)
                (offset?.let { time.toInstant(it) } ?: time.atZone(zone).toInstant()).toEpochMilli()
            } catch (_: DateTimeException) {
                null
            }
        }
    }

    private fun read(token: String, text: String, parts: Parts) {
        when (token) {
            "YYYY", "YYYYY", "YYYYYY", "Y" -> parts.year = if (text.length == 2) shortYear(text.toInt()) else text.toInt()
            "YY" -> parts.year = shortYear(text.toInt())
            "M", "MM" -> parts.month = text.toInt()
            "MMM", "MMMM" -> parts.month = MONTHS.indexOf(text.take(3).lowercase()).takeIf { it >= 0 }?.plus(1) ?: 0
            "D", "DD", "Do" -> parts.day = text.takeWhile { it.isDigit() }.toInt()
            "DDD", "DDDD" -> parts.dayOfYear = text.toInt()
            "H", "HH", "h", "hh" -> parts.hour = text.toInt()
            "k", "kk" -> parts.hour = text.toInt() % 24
            "m", "mm" -> parts.minute = text.toInt()
            "s", "ss" -> parts.second = text.toInt()
            "a", "A" -> parts.isAfternoon = text.startsWith("p", ignoreCase = true)
            "x" -> parts.ms = text.toLongOrNull()
            "X" -> parts.ms = text.toBigDecimal().movePointRight(3).toLong()
            "Z", "ZZ" -> parts.offset = if (text.equals("Z", ignoreCase = true)) ZoneOffset.UTC else try {
                ZoneOffset.of(text)
            } catch (_: DateTimeException) {
                null
            }
            else -> if (token.all { it == 'S' }) parts.nano = text.take(9).padEnd(9, '0').toInt()
        }
    }

    companion object {
        /** Grafana's own format. */
        const val DEFAULT = "YYYY-MM-DD HH:mm:ss"

        private val SUNDAY_WEEKS = WeekFields.of(DayOfWeek.SUNDAY, 1)
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private val LONG = Regex("\\[[^\\[]*\\]|\\\\.|LTS|LT|LL?L?L?|l{1,4}")
        private val LONG_FORMATS = mapOf(
            "LT" to "h:mm A", "LTS" to "h:mm:ss A", "L" to "MM/DD/YYYY", "LL" to "MMMM D, YYYY",
            "LLL" to "MMMM D, YYYY h:mm A", "LLLL" to "dddd, MMMM D, YYYY h:mm A",
            "l" to "M/D/YYYY", "ll" to "MMM D, YYYY", "lll" to "MMM D, YYYY h:mm A", "llll" to "ddd, MMM D, YYYY h:mm A",
        )
        private val TOKEN = Regex(
            "\\[[^\\[]*\\]|\\\\.|Mo|MM?M?M?|Do|DD?D?D?|ddd?d?|do?|w[ow]?|W[oW]?|Q|YYYYYY|YYYYY|YYYY|YY|Y|yyyy|yy|y|gggg|gg|GGGG|GG|" +
                "e|E|a|A|hh?|HH?|kk?|mm?|ss?|S{1,9}|x|X|zz?|ZZ?|.",
            RegexOption.DOT_MATCHES_ALL,
        )

        private fun patternOf(token: String): Pattern = Pattern.compile(
            when (token) {
                "YYYY" -> "\\d{1,4}"
                "YYYYY", "YYYYYY", "Y" -> "[+-]?\\d{1,6}"
                "YY", "M", "MM", "D", "DD", "H", "HH", "h", "hh", "k", "kk", "m", "mm", "s", "ss" -> "\\d\\d?"
                "Do" -> "\\d\\d?(?:st|nd|rd|th)?"
                "DDD", "DDDD" -> "\\d{1,3}"
                "MMM", "MMMM", "dd", "ddd", "dddd" -> "\\p{L}+"
                "a", "A" -> "[aApP]\\.?[mM]?\\.?"
                "x" -> "[+-]?\\d+"
                "X" -> "[+-]?\\d+(?:\\.\\d{1,3})?"
                "Z", "ZZ" -> "[zZ]|[+-]\\d\\d:?\\d\\d"
                "S", "SS", "SSS" -> "\\d{1,${token.length}}"
                else -> when {
                    token.all { it == 'S' } -> "\\d+"
                    token.startsWith("[") && token.endsWith("]") -> Pattern.quote(token.substring(1, token.length - 1))
                    token.length > 1 && token.startsWith("\\") -> Pattern.quote(token.drop(1))
                    else -> Pattern.quote(token)
                }
            },
        )

        private fun shortYear(year: Int) = year + if (year > 68) 1900 else 2000

        private fun Int.pad(size: Int) = toString().padStart(size, '0')

        private fun ordinal(n: Int) = "$n" + when {
            n % 100 in 11..13 -> "th"
            n % 10 == 1 -> "st"
            n % 10 == 2 -> "nd"
            n % 10 == 3 -> "rd"
            else -> "th"
        }

        private fun offset(t: ZonedDateTime, separator: String): String {
            val minutes = t.offset.totalSeconds / 60
            return (if (minutes < 0) "-" else "+") + (Math.abs(minutes) / 60).pad(2) + separator + (Math.abs(minutes) % 60).pad(2)
        }
    }
}

/** A time zone as written in options: "browser", "utc" or a name. */
internal fun zoneNamed(name: String?, otherwise: ZoneId): ZoneId = when (name?.lowercase()) {
    null, "", "default" -> otherwise
    "browser" -> ZoneId.systemDefault()
    "utc" -> ZoneOffset.UTC
    else -> try {
        ZoneId.of(name)
    } catch (_: DateTimeException) {
        otherwise
    }
}
