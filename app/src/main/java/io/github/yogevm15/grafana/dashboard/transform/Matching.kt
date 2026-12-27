package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import org.json.JSONArray
import org.json.JSONObject

internal typealias FieldMatch = (Field, Frame, List<Frame>) -> Boolean

/** Whether the value of a field in a row is one of those looked for. */
internal typealias ValueMatch = (Field, Int) -> Boolean

// Fields

internal fun TransformRun.fieldMatch(json: JSONObject): FieldMatch =
    fieldMatch(json.text("id").orEmpty(), json.opt("options").takeIf { it != JSONObject.NULL })

internal fun TransformRun.fieldMatch(id: String, options: Any?): FieldMatch = when (id) {
    "byName" -> byNames(setOf(options?.toString().orEmpty()))
    "byNames" -> {
        val names = byNames((options as? JSONObject)?.arr("names")?.strings().orEmpty().toSet())
        if ((options as? JSONObject)?.str("mode") == "exclude") { field, frame, all -> !names(field, frame, all) } else names
    }
    "byRegexp" -> byPattern(options?.toString())
    "byRegexpOrNames" -> {
        val names = byNames((options as? JSONObject)?.arr("names")?.strings().orEmpty().toSet())
        val pattern = byPattern((options as? JSONObject)?.text("pattern"));
        { field, frame, all -> names(field, frame, all) || pattern(field, frame, all) }
    }
    "byType" -> typeNamed(options?.toString()).let { type -> { field, _, _ -> field.type == type } }
    "byTypes" -> (options as? JSONArray)?.strings().orEmpty().map(::typeNamed).let { types -> { field, _, _ -> field.type in types } }
    "numeric" -> { field, _, _ -> field.type == FieldType.NUMBER }
    "time" -> { field, _, _ -> field.type == FieldType.TIME }
    "first" -> { field, frame, _ -> field === frame.fields.firstOrNull() }
    "firstTimeField" -> { field, frame, _ -> field === frame.time }
    "byFrameRefID" -> { _, frame, _ -> frame.refId == options?.toString() }
    "byValue" -> byReducedValue(options as? JSONObject)
    else -> throw IllegalArgumentException("Unknown matcher of fields: $id")
}

internal fun TransformRun.byNames(names: Set<String>): FieldMatch {
    val times = names.filter { it == "Time" || it == "time" }
    return { field, frame, all ->
        when {
            field.name in names || name(field, frame, all) in names -> true
            // Prometheus once gave the metric as the field's name, where it's "Value" now.
            "Value" in names -> field.labels["__name__"] == field.name
            times.isEmpty() || field.type != FieldType.TIME -> false
            // So was the time called "time" by some sources and "Time" by others.
            frame.fields.any { it.name in times || name(it, frame, all) in times } -> false
            else -> {
                val either = setOf("Time", "time")
                fun isTime(other: Field) = other.name in either || name(other, frame, all) in either
                isTime(field) || frame.fields.none(::isTime)
            }
        }
    }
}

private fun TransformRun.byPattern(text: String?): FieldMatch {
    val pattern = text?.takeIf { it.isNotEmpty() }?.let(::jsPattern) ?: return { _, _, _ -> false }
    return { field, frame, all -> pattern.matcher(name(field, frame, all)).find() }
}

private fun byReducedValue(options: JSONObject?): FieldMatch {
    val reducer = options?.text("reducer") ?: return { _, _, _ -> false }
    val op = options.text("op") ?: "="
    val right = options.opt("value").takeIf { it != JSONObject.NULL }
    return { field, _, _ ->
        val left = reduce(field, reducer)
        when {
            reducer == "allIsNull" || reducer == "allIsZero" -> left == true
            left == null || right == null -> (jsText(left) == jsText(right)) == (op != "!=" && op != "<" && op != ">")
            op == "=" || op == "==" -> jsText(left) == jsText(right)
            op == "!=" -> jsText(left) != jsText(right)
            else -> compareValues(left, right)?.let { isOnSide(op, it) } == true
        }
    }
}

// Frames

internal fun frameMatch(id: String, options: Any?): (Frame) -> Boolean = when (id) {
    "byName" -> (jsPattern(options?.toString().orEmpty()) ?: throw IllegalArgumentException("Not a pattern: $options")).let { pattern ->
        { frame -> pattern.matcher(frame.name.orEmpty()).find() }
    }
    "byRefId" -> {
        val text = options?.toString().orEmpty()
        val pattern = if (text.startsWith("/")) jsPattern(text) else null
        val ids = text.split('|');
        { frame -> pattern?.matcher(frame.refId.orEmpty())?.find() ?: (frame.refId == text || frame.refId in ids) }
    }
    else -> throw IllegalArgumentException("Unknown matcher of frames: $id")
}

// Values

internal fun TransformRun.valueMatch(json: JSONObject?): ValueMatch {
    val options = json?.obj("options") ?: JSONObject()
    val expected = options.opt("value").takeIf { it != JSONObject.NULL }
    fun compared(op: String): ValueMatch = { field, row ->
        val order = if (isGap(field, row)) null else compareValues(field.values.getOrNull(row), expected)
        order != null && isOnSide(op, order)
    }
    return when (val id = json?.text("id")) {
        "greater" -> compared(">")
        "greaterOrEqual" -> compared(">=")
        "lower" -> compared("<")
        "lowerOrEqual" -> compared("<=")
        "equal" -> { field, row -> isLooselyEqual(field.values.getOrNull(row), expected) }
        "notEqual" -> { field, row -> !isLooselyEqual(field.values.getOrNull(row), expected) }
        "isNull" -> { field, row -> field.values.getOrNull(row) == null }
        "isNotNull" -> { field, row -> field.values.getOrNull(row) != null }
        "between" -> between(options)
        "regex" -> {
            val pattern = pattern(expected?.toString() ?: ".*") ?: throw IllegalArgumentException("Not a pattern: $expected");
            { field, row -> field.values.getOrNull(row)?.let { pattern.matcher(jsText(it)).find() } == true }
        }
        "substring" -> { field, row ->
            val part = expected?.toString().orEmpty()
            part.isEmpty() || (field.values.getOrNull(row) as? String)?.contains(part, ignoreCase = true) == true
        }
        "notSubstring" -> { field, row ->
            val part = expected?.toString().orEmpty()
            val value = field.values.getOrNull(row) as? String
            part.isNotEmpty() && !value.isNullOrEmpty() && !value.contains(part, ignoreCase = true)
        }
        "inSet" -> inSet(options)
        else -> throw IllegalArgumentException("Unknown matcher of values: $id")
    }
}

private fun TransformRun.between(options: JSONObject): ValueMatch {
    val isInclusive = options.optBoolean("inclusive")
    val missing = options.opt("includeMissing") as? Boolean
    val isOpen = options.optBoolean("allowOpenBounds")
    fun has(key: String) = options.opt(key).let { it != null && it != JSONObject.NULL }
    val from = options.opt("from").asDouble() ?: if (isOpen && !has("from")) Double.NEGATIVE_INFINITY else Double.NaN
    val to = options.opt("to").asDouble() ?: if (isOpen && !has("to")) Double.POSITIVE_INFINITY else Double.NaN
    val isOnlyMissing = isOpen && missing == true && !has("from") && !has("to")
    return { field, row ->
        val value = field.values.getOrNull(row)
        val number = if (isGap(field, row)) null else asNumber(value)
        when {
            missing != null && (value as? Number)?.toDouble()?.isFinite() != true -> missing
            isOnlyMissing || number == null -> false
            isInclusive -> number in from..to
            else -> number > from && number < to
        }
    }
}

private fun inSet(options: JSONObject): ValueMatch {
    val isAsShown = options.str("mode") == "display"
    val missing = options.opt("includeMissing") as? Boolean
    val byElement = options.optBoolean("matchElements")
    val wanted = options.arr("values")?.let { a -> List(a.length()) { i -> a.opt(i).takeIf { it != JSONObject.NULL } } }.orEmpty()
    val set = wanted.mapTo(HashSet()) { if (isAsShown) jsText(it) else (it as? Number)?.toDouble() ?: it }
    fun isIn(value: Any?) = (if (isAsShown) jsText(value) else (value as? Number)?.toDouble() ?: value) in set
    return { field, row ->
        val value = field.values.getOrNull(row)
        when {
            value == null && missing != null -> missing
            byElement && value is JSONArray && value.length() > 0 -> (0 until value.length()).any { isIn(value.opt(it)) }
            else -> isIn(value)
        }
    }
}

/** The number JavaScript would calculate with: 0 for nothing and for an empty text. */
internal fun asNumber(value: Any?): Double? = when (value) {
    null -> 0.0
    is Number -> value.toDouble().takeIf { !it.isNaN() }
    is Boolean -> if (value) 1.0 else 0.0
    is String -> if (value.isBlank()) 0.0 else value.toNumber()
    else -> null
}

/** null when they can't be compared. */
private fun compareValues(a: Any?, b: Any?): Int? =
    if (a is String && b is String) {
        if (a.isNotBlank() && a.toNumber() == null) null else a.compareTo(b)
    } else {
        asNumber(a)?.let { x -> asNumber(b)?.let { y -> x.compareTo(y) } }
    }

private fun isOnSide(op: String, order: Int) = when (op) {
    ">" -> order > 0
    ">=" -> order >= 0
    "<" -> order < 0
    "<=" -> order <= 0
    else -> false
}

private fun isLooselyEqual(a: Any?, b: Any?): Boolean = when {
    a == null || b == null -> a == null && b == null
    a is String && b is String -> a == b
    a is JSONObject || a is JSONArray || b is JSONObject || b is JSONArray -> jsText(a) == jsText(b)
    else -> asNumber(a).let { it != null && it == asNumber(b) }
}

// Patterns

private val DELIMITED = Regex("^/(.*?)/(g?i?m?y?s?)$", RegexOption.DOT_MATCHES_ALL)

/** Whether a pattern as written in dashboards, "/a.*b/gi", asks for all matches. */
internal fun isGlobalPattern(text: String) = DELIMITED.matchEntire(text)?.groupValues?.get(2)?.contains('g') == true

/** A pattern as written in dashboards: "/part/i", or the whole text when there are no slashes. null when it's not valid. */
internal fun jsPattern(text: String): Pattern? {
    if (!text.startsWith("/")) return pattern("^$text$")
    val (_, source, flags) = (DELIMITED.matchEntire(text) ?: return null).groupValues
    var javaFlags = 0
    if ('i' in flags) javaFlags = javaFlags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    if ('m' in flags) javaFlags = javaFlags or Pattern.MULTILINE
    if ('s' in flags) javaFlags = javaFlags or Pattern.DOTALL
    return pattern(source, javaFlags)
}

internal fun pattern(source: String, flags: Int = 0): Pattern? = try {
    Pattern.compile(toJavaPattern(source), flags)
} catch (_: PatternSyntaxException) {
    null
}

private val REPEAT = Regex("\\{\\d+(,\\d*)?\\}")

/** JavaScript takes brackets and braces literally in places where Java and Android don't. */
private fun toJavaPattern(source: String): String {
    if (source.none { it == '[' || it == '{' || it == '}' }) return source
    val out = StringBuilder()
    var isInClass = false
    var i = 0
    while (i < source.length) {
        val c = source[i]
        when {
            c == '\\' && i + 1 < source.length -> {
                // The braces of \p{L}, \u{1F600} and \k<name> belong to the escape.
                val end = if (source[i + 1] in "pPu" && source.getOrNull(i + 2) == '{') source.indexOf('}', i) else -1
                val next = if (end > 0) end + 1 else i + 2
                out.append(source, i, next)
                i = next
                continue
            }
            isInClass -> when (c) {
                ']' -> { isInClass = false; out.append(c) }
                '[' -> out.append("\\[")
                '&' -> out.append("\\&")
                else -> out.append(c)
            }
            c == '[' -> { isInClass = true; out.append(c) }
            c == '{' -> {
                val repeat = REPEAT.matchAt(source, i)
                if (repeat != null && i > 0) {
                    out.append(repeat.value)
                    i += repeat.value.length
                    continue
                }
                out.append("\\{")
            }
            c == '}' -> out.append("\\}")
            else -> out.append(c)
        }
        i++
    }
    return out.toString()
}

private val REFERENCE = Regex("\\$(\\$|&|\\d{1,2}|<([^>]+)>)")

/** As JavaScript's `replace`, where [by] may refer to groups as "$1". */
internal fun jsReplace(text: String, pattern: Pattern, by: String, isGlobal: Boolean): String {
    val matcher = pattern.matcher(text)
    if (!matcher.find()) return text
    val out = StringBuilder()
    var end = 0
    do {
        out.append(text, end, matcher.start()).append(REFERENCE.replace(by) { group(matcher, it) })
        end = matcher.end()
    } while (isGlobal && matcher.find())
    return out.append(text, end, text.length).toString()
}

private fun group(matcher: Matcher, reference: MatchResult): String {
    val what = reference.groupValues[1]
    return when {
        what == "$" -> "$"
        what == "&" -> matcher.group()
        what.startsWith("<") -> runCatching { matcher.group(reference.groupValues[2]) }.getOrNull().orEmpty()
        what.toInt() in 1..matcher.groupCount() -> matcher.group(what.toInt()).orEmpty()
        // "$12" is the first group and a 2 when there aren't that many.
        what.length == 2 && what.take(1).toInt() in 1..matcher.groupCount() -> matcher.group(what.take(1).toInt()).orEmpty() + what[1]
        else -> reference.value
    }
}
