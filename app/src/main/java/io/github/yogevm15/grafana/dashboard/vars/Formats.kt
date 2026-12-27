package io.github.yogevm15.grafana.dashboard.vars

import io.github.yogevm15.grafana.dashboard.model.asDouble
import java.math.BigDecimal
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoField
import java.time.temporal.IsoFields
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONObject

/** What the formats need to know of the variable besides its value. */
internal class Formatted(
    val name: String,
    val isMulti: Boolean = false,
    val includeAll: Boolean = false,
    val zone: ZoneId = ZoneOffset.UTC,
    /** As the user sees it. */
    val text: () -> String,
    /** As in the address of the dashboard; null when it's never there. */
    val parameters: (() -> String)? = null,
)

/**
 * Writes a value as Grafana does. [value] is a simple value, or a List when several can be picked, even if it's only one.
 * [format] may have arguments: "date:seconds". "prometheus", "sql" and "influxql" are the ways those languages want it.
 */
internal fun formatValue(value: Any?, format: String?, of: Formatted): String {
    if (value == null) return ""
    val id = format?.substringBefore(':')
    val args = format?.substringAfter(':', "").orEmpty()
    val list = (value as? List<*>)?.map(::plainText)
    val single = if (list == null) plainText(value) else ""
    fun each(separator: String, write: (String) -> String) = list?.joinToString(separator, transform = write) ?: write(single)
    fun joined(separator: String) = each(separator) { it }
    return when (id) {
        "raw", "csv" -> joined(",")
        "pipe" -> joined("|")
        "join" -> joined(args.substringBefore(':').ifEmpty { "," })
        "distributed" -> list?.withIndex()?.joinToString(",") { (i, v) -> if (i == 0) v else "${of.name}=$v" } ?: single
        "html" -> escapeHtml(joined(", "))
        "json" -> when {
            list != null -> value.joinToString(",", "[", "]") { json(it) }
            value is Map<*, *> || value is JSONObject -> json(value)
            else -> single
        }
        "lucene" -> when {
            list == null -> escapeLucene(single)
            list.isEmpty() -> "__empty__"
            else -> list.joinToString(" OR ", "(", ")") { "\"${escapeLucene(it)}\"" }
        }
        "regex" -> alternatives(list, single, ::escapeRegex)
        "percentencode" -> percentEncode(list?.joinToString(",", "{", "}") ?: single)
        "uriencode" -> percentEncode(list?.joinToString(",", "{", "}") ?: single, ";/?:@&=+$,#")
        "singlequote" -> each(",") { "'${it.replace("'", "\\'")}'" }
        "doublequote" -> each(",") { "\"${it.replace("\"", "\\\"")}\"" }
        "sqlstring" -> each(",") { "'${it.replace("'", "''").replace("\"", "\\\"")}'" }
        "date" -> formatDate(value, args, of.zone)
        "text" -> of.text()
        "queryparam" -> of.parameters?.invoke() ?: each("&") { "var-${of.name}=${percentEncode(it)}" }
        "customqueryparam" -> {
            val name = percentEncode(args.substringBefore(':').ifEmpty { of.name })
            val prefix = percentEncode(args.substringAfter(':', ""))
            each("&") { "$name=$prefix${percentEncode(it)}" }
        }
        "prometheus" -> when {
            value is Number -> single
            of.isMulti || of.includeAll -> alternatives(list, single, ::escapePrometheusRegex)
            else -> joined(",").replace("\\", "\\\\").replace("'", "\\\\'")
        }
        "sql" -> when {
            value is Number -> single
            list != null || of.isMulti || of.includeAll -> each(",") { "'${it.replace("'", "''")}'" }
            else -> single.replace("'", "''")
        }
        "influxql" -> when {
            !of.isMulti || value is Number || STARTS_WITH_NUMBER.containsMatchIn(single) -> joined(",")
            list != null -> list.joinToString("|", "(", ")", transform = ::escapeRegex)
            else -> escapeRegex(single)
        }
        else -> if (list != null && list.size > 1) list.joinToString(",", "{", "}") else joined(",")
    }
}

private fun alternatives(list: List<String>?, single: String, escape: (String) -> String): String = when {
    list == null -> escape(single)
    list.size == 1 -> escape(list[0])
    else -> list.joinToString("|", "(", ")", transform = escape)
}

private val STARTS_WITH_NUMBER = Regex("^\\s*[+-]?(\\d|\\.\\d)")
private val NUMBER = Regex("\\s*([+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?)?\\s*")
private val LUCENE = Regex("""[!*+\-=<>\s&|()\[\]{}^~?:\\/"]""")
private val REGEX = Regex("""[\\^$*+?.()|\[\]{}/]""")
private val PROMETHEUS_REGEX = Regex("""[$^*{}\[\]+?.()|]""")

internal fun escapeRegex(text: String) = REGEX.replace(text) { "\\" + it.value }
private fun escapeLucene(text: String) = if (NUMBER.matches(text)) text else LUCENE.replace(text) { "\\" + it.value }

/** With everything doubled: PromQL reads the string first, and what is left is the regular expression. */
private fun escapePrometheusRegex(text: String) = PROMETHEUS_REGEX.replace(text.replace("\\", "\\\\\\\\")) { "\\\\" + it.value }

private fun escapeHtml(text: String) =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;")

/** Encodes for an address, all but letters, digits, `-_.~` and what is in [keep]. */
internal fun percentEncode(text: String, keep: String = ""): String = buildString(text.length + 8) {
    for (byte in text.encodeToByteArray()) {
        val c = (byte.toInt() and 0xff).toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-_.~" || c in keep) append(c)
        else append('%').append("0123456789ABCDEF"[c.code shr 4]).append("0123456789ABCDEF"[c.code and 15])
    }
}

/** For the parameters of a dashboard's address, which stay readable. */
internal fun encodeParameters(parameters: List<Pair<String, String>>) =
    parameters.joinToString("&") { (name, value) -> "${percentEncode(name, "@:$,;")}=${percentEncode(value, "@:$,;")}" }

/** Like String() in the web: numbers without needless zeros, labels as `a="b"`. */
internal fun plainText(value: Any?): String = when (value) {
    null, JSONObject.NULL -> ""
    is Double -> when {
        value.isNaN() || value.isInfinite() -> value.toString()
        value == 0.0 -> "0"
        abs(value) in 1e-6..1e21 -> BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
        else -> value.toString().removeSuffix(".0").replace(".0E", "E").replace("E", if (abs(value) > 1) "e+" else "e")
    }
    is Float -> plainText(value.toString().toDouble())
    is Map<*, *> -> value.entries.joinToString(", ") { (k, v) -> "$k=\"${plainText(v)}\"" }
    is JSONObject -> plainText(value.toMap())
    is JSONArray -> plainText(value.toList())
    is List<*> -> value.joinToString(",") { plainText(it) }
    else -> value.toString()
}

internal fun json(value: Any?): String = when (value) {
    null, JSONObject.NULL -> "null"
    is Boolean -> value.toString()
    is Number -> if (value.toDouble().isFinite()) plainText(value) else "null"
    is JSONObject -> json(value.toMap())
    is JSONArray -> json(value.toList())
    is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (k, v) -> "${quoteJson(k.toString())}:${json(v)}" }
    is Iterable<*> -> value.joinToString(",", "[", "]") { json(it) }
    else -> quoteJson(value.toString())
}

/** JSONObject.quote also escapes slashes, which isn't wrong but also not what Grafana writes. */
private fun quoteJson(text: String): String = buildString(text.length + 2) {
    append('"')
    for (c in text) when {
        c == '"' || c == '\\' -> append('\\').append(c)
        c == '\n' -> append("\\n")
        c == '\r' -> append("\\r")
        c == '\t' -> append("\\t")
        c < ' ' -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
    append('"')
}

internal fun JSONObject.toMap(): Map<String, Any?> = keys().asSequence().associateWith { opt(it).unwrapped() }
internal fun JSONArray.toList(): List<Any?> = (0 until length()).map { opt(it).unwrapped() }
private fun Any?.unwrapped(): Any? = when (this) {
    JSONObject.NULL -> null
    is JSONObject -> toMap()
    is JSONArray -> toList()
    else -> this
}

private val LEADING_INT = Regex("^\\s*[+-]?\\d+")

private fun formatDate(value: Any?, pattern: String, zone: ZoneId): String {
    val ms = when (value) {
        is Number -> value.asDouble()?.toLong()
        is String -> LEADING_INT.find(value)?.value?.trim()?.toLongOrNull()
        else -> null
    } ?: return "NaN"
    return when (pattern) {
        "ms" -> plainText(value)
        "seconds" -> (ms / 1000.0).roundToLong().toString()
        else -> try {
            val time = Instant.ofEpochMilli(ms)
            if (pattern.isEmpty() || pattern == "iso") ISO.format(time.atZone(ZoneOffset.UTC)) else formatMoment(time.atZone(zone), pattern)
        } catch (_: DateTimeException) {
            "NaN"
        }
    }
}

private val ISO = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
private val MOMENT = Regex(
    """\[([^\[\]]*)\]|Mo|M{1,4}|DDDo|Do|D{1,4}|do|d{1,4}|Qo?|YYYY|YY|GGGG|GG|gggg|gg|Wo|WW?|wo|ww?|e|E|a|A|HH?|hh?|kk?|mm?|ss?|S{1,9}|x|X|ZZ?|LTS|LT|L{1,4}""",
)
private val LONG_FORMS = mapOf(
    "LTS" to "h:mm:ss A", "LT" to "h:mm A", "L" to "MM/DD/YYYY", "LL" to "MMMM D, YYYY", "LLL" to "MMMM D, YYYY h:mm A",
    "LLLL" to "dddd, MMMM D, YYYY h:mm A",
)

/** Writes a time in the pattern language of moment.js, such as "YYYY-MM-DD HH:mm", with English names. */
internal fun formatMoment(t: ZonedDateTime, pattern: String): String = MOMENT.replace(pattern) { m ->
    val token = m.value
    fun n(value: Int) = value.toString().padStart(token.length, '0')
    fun ordinal(value: Int) = value.toString() + when {
        value % 100 in 11..13 -> "th"
        value % 10 == 1 -> "st"
        value % 10 == 2 -> "nd"
        value % 10 == 3 -> "rd"
        else -> "th"
    }
    val us = WeekFields.of(java.time.DayOfWeek.SUNDAY, 1)
    when (token) {
        "M", "MM" -> n(t.monthValue)
        "MMM" -> t.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        "MMMM" -> t.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        "Mo" -> ordinal(t.monthValue)
        "D", "DD" -> n(t.dayOfMonth)
        "Do" -> ordinal(t.dayOfMonth)
        "DDD" -> t.dayOfYear.toString()
        "DDDD" -> t.dayOfYear.toString().padStart(3, '0')
        "DDDo" -> ordinal(t.dayOfYear)
        "d", "e" -> (t.dayOfWeek.value % 7).toString()
        "do" -> ordinal(t.dayOfWeek.value % 7)
        "dd" -> t.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH).take(2)
        "ddd" -> t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        "dddd" -> t.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        "E" -> t.dayOfWeek.value.toString()
        "Q" -> t.get(IsoFields.QUARTER_OF_YEAR).toString()
        "Qo" -> ordinal(t.get(IsoFields.QUARTER_OF_YEAR))
        "YYYY" -> n(t.year)
        "YY" -> n(Math.floorMod(t.year, 100))
        "GGGG" -> n(t.get(IsoFields.WEEK_BASED_YEAR))
        "GG" -> n(t.get(IsoFields.WEEK_BASED_YEAR) % 100)
        "gggg" -> n(t.get(us.weekBasedYear()))
        "gg" -> n(t.get(us.weekBasedYear()) % 100)
        "W", "WW" -> n(t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
        "Wo" -> ordinal(t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
        "w", "ww" -> n(t.get(us.weekOfWeekBasedYear()))
        "wo" -> ordinal(t.get(us.weekOfWeekBasedYear()))
        "A" -> if (t.hour < 12) "AM" else "PM"
        "a" -> if (t.hour < 12) "am" else "pm"
        "H", "HH" -> n(t.hour)
        "h", "hh" -> n(t.get(ChronoField.CLOCK_HOUR_OF_AMPM))
        "k", "kk" -> n(t.get(ChronoField.CLOCK_HOUR_OF_DAY))
        "m", "mm" -> n(t.minute)
        "s", "ss" -> n(t.second)
        "x" -> t.toInstant().toEpochMilli().toString()
        "X" -> t.toEpochSecond().toString()
        "Z", "ZZ" -> t.offset.totalSeconds.let { s ->
            val minutes = abs(s) / 60
            "%s%02d%s%02d".format(Locale.ROOT, if (s < 0) "-" else "+", minutes / 60, if (token == "Z") ":" else "", minutes % 60)
        }
        in LONG_FORMS -> formatMoment(t, LONG_FORMS.getValue(token))
        else -> if (token[0] == 'S') t.nano.toString().padStart(9, '0').take(token.length) else m.groupValues[1]
    }
}
