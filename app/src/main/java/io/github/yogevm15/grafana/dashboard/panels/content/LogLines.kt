package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.engine.isJson
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** How bad a line is. The colors are the ones Grafana's own log view uses. */
internal enum class LogLevel(val color: Color, vararg val names: String) {
    CRITICAL(Color(0xFFB877D9), "critical", "crit", "fatal", "emerg", "emergency", "alert", "panic"),
    ERROR(Color(0xFFF2495C), "error", "err", "eror", "failed", "severe"),
    WARNING(Color(0xFFFF9830), "warning", "warn", "wrn"),
    INFO(Color(0xFF73BF69), "info", "information", "informational", "notice", "inf"),
    DEBUG(Color(0xFF5794F2), "debug", "dbug", "dbg", "verbose"),
    TRACE(Color(0xFF6ED0E0), "trace", "trc"),
    UNKNOWN(Color(0xFF9E9E9E)),
}

private val LEVELS = LogLevel.entries.flatMap { level -> level.names.map { it to level } }.toMap()

/** Such as "warn", "WARNING" or, as in syslog and some libraries, a number. */
internal fun levelOf(name: String?): LogLevel? {
    val key = name?.trim()?.lowercase() ?: return null
    return LEVELS[key] ?: when (key) {
        "" -> null
        "10" -> LogLevel.TRACE
        "20" -> LogLevel.DEBUG
        "30" -> LogLevel.INFO
        "40" -> LogLevel.WARNING
        "50" -> LogLevel.ERROR
        "60" -> LogLevel.CRITICAL
        else -> LogLevel.UNKNOWN
    }
}

private val LEVEL_KEY = Regex("\\b(?:level|lvl|severity|loglevel)[\"']?\\s*[=:]\\s*[\"']?([a-zA-Z]+)", RegexOption.IGNORE_CASE)
private val LEVEL_WORD = Regex(
    "\\b(" + LogLevel.entries.flatMap { it.names.toList() }.filter { it !in setOf(
        "alert", "failed", "inf", "verbose",
    ) }.sortedByDescending { it.length }.joinToString("|") + ")\\b",
    RegexOption.IGNORE_CASE,
)

/** By the words of a line, when nothing else says. */
internal fun guessLevel(line: String): LogLevel {
    val start = if (line.length > 2000) line.take(2000) else line
    LEVEL_KEY.find(start)?.let { m -> levelOf(m.groupValues[1])?.takeIf { it != LogLevel.UNKNOWN }?.let { return it } }
    return LEVEL_WORD.find(start)?.let { levelOf(it.value) } ?: LogLevel.UNKNOWN
}

/** A table of log lines, with the columns found that play a part. */
internal class LogSource(frame: DisplayFrame) {
    private val fields = frame.fields
    private val time = fields.firstOrNull { it.type == FieldType.TIME }
    private val body = fields.firstOrNull { it.type == FieldType.STRING && it.field.name.lowercase() in BODY }
        ?: fields.firstOrNull { it.type == FieldType.STRING && it.field.name !in NOT_BODY && it.field.name.lowercase() !in LEVEL_NAMES }
        ?: fields.firstOrNull { it.type == FieldType.STRING && it.field.name !in NOT_BODY }
        ?: fields.firstOrNull { it.field.name == "_source" }
    private val nanos = fields.firstOrNull { it.field.name == "tsNs" }?.field
    private val labels = fields.filter { it.type == FieldType.OTHER && it.field.name in LABELS }.map { it.field }
    private val level = LEVEL_NAMES.firstNotNullOfOrNull { name -> fields.firstOrNull { it.field.name.lowercase() == name && it !== body } }?.field
    private val used = setOfNotNull(time, body, level?.let { l -> fields.first { it.field === l } })
    private val others = fields.filter { it !in used && it.field.name !in HIDDEN && it.field !in labels && it.config.custom.optBoolean("hidden").not() }

    val isUsable: Boolean get() = body != null
    val rows: Int get() = body?.field?.size ?: 0

    fun time(row: Int): Long? = (time?.field?.values?.getOrNull(row) as? Number)?.toLong()
    fun nanos(row: Int): Long? = (nanos?.values?.getOrNull(row) as? String)?.toLongOrNull()
    fun message(row: Int): String = body?.field?.values?.getOrNull(row)?.toString().orEmpty()

    fun level(row: Int): LogLevel {
        levelOf(level?.values?.getOrNull(row)?.toString())?.takeIf { it != LogLevel.UNKNOWN }?.let { return it }
        labels(row).let { l -> LEVEL_NAMES.firstNotNullOfOrNull { levelOf(l[it]) } }?.takeIf { it != LogLevel.UNKNOWN }?.let { return it }
        return guessLevel(message(row))
    }

    fun labels(row: Int): Map<String, String> {
        val own = body?.field?.labels.orEmpty()
        if (labels.isEmpty()) return own
        return own + labels.flatMap { f -> labelsOf(f, row).entries }.associate { it.key to it.value }
    }

    private fun labelsOf(field: Field, row: Int): Map<String, String> = when (val v = field.values.getOrNull(row)) {
        is JSONObject -> flat(v)
        is String -> parseObject(v)?.let(::flat).orEmpty()
        else -> emptyMap()
    }

    /** The other columns, which some data sources fill with what they found in the line. */
    fun extras(row: Int): Map<String, String> = LinkedHashMap<String, String>().also { out ->
        for (f in others) {
            val v = f.field.values.getOrNull(row) ?: continue
            if (v is JSONObject && f.type == FieldType.OTHER) flat(v).forEach { (k, value) -> out[k] = value }
            else if (f.type == FieldType.NUMBER || f.type == FieldType.TIME) out[f.name] = f.at(row).full.ifEmpty { "$v" }
            else if (v !is List<*>) out[f.name] = "$v"
        }
    }

    fun links(row: Int): List<ResolvedLink> = fields.flatMap { it.links(row) }

    private companion object {
        val BODY = setOf("body", "line", "message", "msg", "@message", "log")
        val NOT_BODY = setOf("id", "tsNs")
        val HIDDEN = setOf("id", "tsNs", "labelTypes", "nanos")
        val LABELS = setOf("labels", "attributes")
        val LEVEL_NAMES = listOf("detected_level", "level", "severity", "lvl", "loglevel", "severity_text")
    }
}

/** The values of a JSON object as text, those inside others by their path. */
internal fun flat(
    json: JSONObject, prefix: String = "", depth: Int = 0,
): Map<String, String> = LinkedHashMap<String, String>().also { out ->
    for (key in json.keys()) {
        val v = json.opt(key)
        when {
            v is JSONObject && depth < 3 && v.length() > 0 -> out += flat(v, "$prefix$key.", depth + 1)
            v == null || v == JSONObject.NULL -> out[prefix + key] = "null"
            else -> out[prefix + key] = v.toString()
        }
    }
}

/** One line. What isn't needed for the list is read when it's asked for, as there may be thousands. */
@Immutable
internal class LogRow(
    private val source: LogSource, private val row: Int, val key: Int,
    /** How many like it follow; only the first is kept. */ val repeats: Int = 0,
) {
    val time: Long? get() = source.time(row)
    val raw: String get() = source.message(row)
    val message: String get() = stripAnsi(raw)
    val level: LogLevel by lazy(LazyThreadSafetyMode.PUBLICATION) { source.level(row) }
    val labels: Map<String, String> by lazy(LazyThreadSafetyMode.PUBLICATION) { source.labels(row) }
    val extras: Map<String, String> get() = source.extras(row)
    val links: List<ResolvedLink> get() = source.links(row)
    val order: Long get() = source.nanos(row) ?: time?.times(1_000_000) ?: 0

    fun with(repeats: Int) = LogRow(source, row, key, repeats)

    fun matches(words: List<String>): Boolean {
        if (words.isEmpty()) return true
        val text = message
        return words.all { word -> text.contains(word, ignoreCase = true) || labels.any { it.value.contains(word, ignoreCase = true) } }
    }
}

internal class LogList(val rows: List<LogRow>, all: List<LogRow> = rows) {
    /** The labels all lines share. */
    val common: Map<String, String> by lazy(LazyThreadSafetyMode.PUBLICATION) { commonLabels(all) }
}

private const val MAX_ROWS = 100_000

internal fun readLogs(frames: List<DisplayFrame>, newestFirst: Boolean, dedup: String): LogList {
    val all = ArrayList<LogRow>()
    for (frame in frames) {
        val source = LogSource(frame)
        if (!source.isUsable) continue
        val count = source.rows.coerceAtMost(MAX_ROWS - all.size)
        val isNewestFirst = (source.time(0) ?: 0) >= (source.time(source.rows - 1) ?: 0)
        val rows = List(count) { LogRow(source, it, all.size + it) }
        // Lines of the same moment keep their order, which only the data source knows.
        all += if (isNewestFirst == newestFirst) rows else rows.asReversed()
    }
    val sorted = if (newestFirst) all.sortedByDescending { it.order } else all.sortedBy { it.order }
    return LogList(dedup(sorted, dedup), sorted)
}

private val ISO_TIME = Regex("\\d{4}-[01]\\d-[0-3]\\dT[0-2]\\d:[0-5]\\d:[0-6]\\d[,.]\\d+([+-][0-2]\\d:[0-5]\\d|Z)")
private val DIGITS = Regex("\\d")
private val WORDS = Regex("\\w")

/** Leaves out lines that repeat the one before: "exact", apart from "numbers", or with the same punctuation only ("signature"). */
internal fun dedup(rows: List<LogRow>, strategy: String): List<LogRow> {
    val blur: (String) -> String = when (strategy) {
        "exact" -> { s -> ISO_TIME.replace(s, "") }
        "numbers" -> { s -> DIGITS.replace(s, "") }
        "signature" -> { s -> WORDS.replace(s, "") }
        else -> return rows
    }
    val out = ArrayList<LogRow>()
    var last: String? = null
    var repeats = 0
    fun count() {
        if (repeats > 0) out[out.lastIndex] = out.last().with(repeats)
        repeats = 0
    }
    for (row in rows) {
        val now = blur(row.message)
        if (now == last) repeats++ else {
            count()
            out += row
            last = now
        }
    }
    count()
    return out
}

internal fun commonLabels(rows: List<LogRow>): Map<String, String> {
    val common = LinkedHashMap(rows.firstOrNull()?.labels ?: return emptyMap())
    for (row in rows) {
        if (common.isEmpty()) break
        common.entries.removeAll { (name, value) -> row.labels[name] != value }
    }
    return common
}

// --- what is in a line -----------------------------------------------------------------------------

private val LOGFMT = Regex("(?:^|\\s)([a-zA-Z_@][\\w.@/-]*)=(?:\"((?:[^\"\\\\]|\\\\.)*+)\"|([^\\s\"]*))")

/** The names and values in a line of JSON or logfmt; empty for any other text. */
internal fun parseFields(message: String): Map<String, String> {
    val text = message.trim()
    if (text.startsWith("{")) jsonOf(text)?.let { if (it is JSONObject) return flat(it) }
    val found = LOGFMT.findAll(text.take(20_000)).associate { m ->
        val (name, quoted, plain) = m.destructured
        name to quoted.ifEmpty { plain }.replace("\\\"", "\"").replace("\\n", "\n")
    }
    return if (found.size >= 2) found else emptyMap()
}

private fun jsonOf(text: String): Any? {
    val start = text.firstOrNull()
    if (start != '{' && start != '[' || !isJson(text)) return null
    return try {
        if (start == '{') JSONObject(text) else JSONArray(text)
    } catch (_: JSONException) {
        null
    }
}

/**
 * The line as JSON over several lines, or null when it isn't JSON. Written out by hand: a JSON
 * parser would lose the order of the names, which is how people know their own logs.
 */
internal fun prettyJson(message: String): String? {
    val text = message.trim()
    if (text.length > 100_000 || text.firstOrNull().let { it != '{' && it != '[' } || !isJson(text)) return null
    val out = StringBuilder(text.length * 2)
    var depth = 0
    var i = 0
    fun newLine() {
        out.append('\n')
        repeat(depth) { out.append("  ") }
    }
    while (i < text.length) {
        val c = text[i]
        when {
            c == '"' -> {
                val from = i++
                while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
                out.append(text, from, (i + 1).coerceAtMost(text.length))
            }
            c.isWhitespace() -> Unit
            c == '{' || c == '[' -> {
                val next = (i + 1 until text.length).firstOrNull { !text[it].isWhitespace() }
                if (next != null && text[next] == (if (c == '{') '}' else ']')) {
                    out.append(c).append(text[next])
                    i = next
                } else {
                    out.append(c)
                    depth++
                    newLine()
                }
            }
            c == '}' || c == ']' -> {
                depth--
                newLine()
                out.append(c)
            }
            c == ',' -> {
                out.append(c)
                newLine()
            }
            c == ':' -> out.append(": ")
            else -> out.append(c)
        }
        i++
    }
    return out.toString()
}

// --- colors of terminals ---------------------------------------------------------------------------

private val ESCAPE = Regex("\u001B(?:\\[([0-9;:]*)([@-~])|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|[@-Z\\\\^_])")

internal fun stripAnsi(text: String): String = if ('\u001B' in text) ESCAPE.replace(text, "") else text

internal data class AnsiStyle(
    val color: Color? = null, val ground: Color? = null, val bold: Boolean = false, val dim: Boolean = false, val italic: Boolean = false,
    val underline: Boolean = false,
)

internal class AnsiSpan(val start: Int, val end: Int, val style: AnsiStyle)

/** Where in the text without escapes which style holds. */
internal fun ansiSpans(raw: String): List<AnsiSpan> {
    if ('\u001B' !in raw) return emptyList()
    val out = mutableListOf<AnsiSpan>()
    var style = AnsiStyle()
    var from = 0
    var removed = 0
    fun end(at: Int) {
        if (style != AnsiStyle() && at > from) out += AnsiSpan(from, at, style)
        from = at
    }
    for (m in ESCAPE.findAll(raw)) {
        end(m.range.first - removed)
        removed += m.value.length
        if (m.groupValues[2] == "m") style = styleAfter(style, m.groupValues[1].split(';', ':').map { it.toIntOrNull() ?: 0 })
    }
    end(raw.length - removed)
    return out
}

private fun styleAfter(before: AnsiStyle, codes: List<Int>): AnsiStyle {
    var s = before
    var i = 0
    while (i < codes.size) {
        when (val code = codes[i]) {
            0 -> s = AnsiStyle()
            1 -> s = s.copy(bold = true)
            2 -> s = s.copy(dim = true)
            3 -> s = s.copy(italic = true)
            4 -> s = s.copy(underline = true)
            22 -> s = s.copy(bold = false, dim = false)
            23 -> s = s.copy(italic = false)
            24 -> s = s.copy(underline = false)
            in 30..37 -> s = s.copy(color = ANSI[code - 30])
            in 90..97 -> s = s.copy(color = ANSI[code - 90 + 8])
            in 40..47 -> s = s.copy(ground = ANSI[code - 40])
            in 100..107 -> s = s.copy(ground = ANSI[code - 100 + 8])
            39 -> s = s.copy(color = null)
            49 -> s = s.copy(ground = null)
            38, 48 -> {
                val (color, used) = when (codes.getOrNull(i + 1)) {
                    5 -> codes.getOrNull(i + 2)?.let(::ansi256) to 2
                    2 -> (if (i + 4 < codes.size) Color(
                        codes[i + 2].coerceIn(0, 255), codes[i + 3].coerceIn(0, 255), codes[i + 4].coerceIn(0, 255),
                    ) else null) to 4
                    else -> null to 0
                }
                s = if (code == 38) s.copy(color = color) else s.copy(ground = color)
                i += used
            }
        }
        i++
    }
    return s
}

private val ANSI = listOf(
    0xFF4D4D4D, 0xFFE5484D, 0xFF46A758, 0xFFD9A514, 0xFF4C8DF6, 0xFFB967D8, 0xFF1FA3B5, 0xFFB8B8B8,
    0xFF7A7A7A, 0xFFFF6B70, 0xFF6BCB77, 0xFFFFCB47, 0xFF7DB0FF, 0xFFD48BF0, 0xFF56C7D6, 0xFFE6E6E6,
).map(::Color)

private val CUBE = intArrayOf(0, 95, 135, 175, 215, 255)

private fun ansi256(n: Int): Color? = when (n) {
    in 0..15 -> ANSI[n]
    in 16..231 -> (n - 16).let { Color(CUBE[it / 36], CUBE[it / 6 % 6], CUBE[it % 6]) }
    in 232..255 -> (8 + (n - 232) * 10).let { Color(it, it, it) }
    else -> null
}
