package io.github.yogevm15.grafana.dashboard.field

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Matcher
import io.github.yogevm15.grafana.dashboard.model.parseMatcher
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.vars.JsRegex
import org.json.JSONArray
import org.json.JSONObject

typealias FieldMatcher = (field: Field, frame: Frame, all: List<Frame>) -> Boolean

/** Which fields a matcher picks, as in overrides and transformations. One that isn't known picks none. */
fun fieldMatcher(matcher: Matcher): FieldMatcher {
    var names: FieldNames? = null
    return fieldMatcher(matcher) { field, frame, all ->
        // The same frames come again and again, and names depend on all of them.
        (names?.takeIf { it.frames === all } ?: FieldNames(all).also { names = it }).of(field, frame)
    }
}

/** [nameOf] says what fields are called. */
internal fun fieldMatcher(matcher: Matcher, nameOf: (Field, Frame, List<Frame>) -> String): FieldMatcher {
    val options = matcher.options
    val text = options as? String ?: (options as? Number)?.let { textOf(it.toDouble()) }
    return when (matcher.id) {
        "numeric" -> byType("number")
        "time" -> byType("time")
        "byType" -> byType(text ?: "number")
        "byTypes" -> byType(*texts(options).toTypedArray())
        "first" -> { field, frame, _ -> field === frame.fields.firstOrNull() }
        "firstTimeField" -> { field, frame, _ -> field.type == FieldType.TIME && field === frame.time }
        "byName" -> byNames(setOf(text.orEmpty()), nameOf)
        "byNames" -> {
            val o = options as? JSONObject
            val names = byNames(texts(o?.arr("names")).toSet(), nameOf)
            if (o?.text("mode") == "exclude") ({ field, frame, all -> !names(field, frame, all) }) else names
        }
        "byRegexp" -> byPattern(text, nameOf)
        "byRegexpOrNames" -> {
            val o = options as? JSONObject
            val names = byNames(texts(o?.arr("names")).toSet(), nameOf)
            val pattern = byPattern(o?.text("pattern"), nameOf);
            { field, frame, all -> names(field, frame, all) || pattern(field, frame, all) }
        }
        "byFrameRefID" -> { _, frame, _ -> frame.refId.orEmpty() == text.orEmpty() }
        "byFrameName" -> frameMatcher(Matcher("byName", options)).let { byFrame -> { _, frame, _ -> byFrame(frame) } }
        "byValue" -> byValue(options as? JSONObject)
        "anyMatch" -> all(options, nameOf).let { inner -> { field, frame, all -> inner.any { it(field, frame, all) } } }
        "allMatch" -> all(options, nameOf).let { inner -> { field, frame, all -> inner.all { it(field, frame, all) } } }
        "invertMatch" -> {
            val inner = parseMatcher(options as? JSONObject)?.let { fieldMatcher(it, nameOf) };
            { field, frame, all -> inner == null || !inner(field, frame, all) }
        }
        "alwaysMatch" -> { _, _, _ -> true }
        else -> { _, _, _ -> false }
    }
}

private fun all(options: Any?, nameOf: (Field, Frame, List<Frame>) -> String) =
    (options as? JSONArray)?.objects().orEmpty().mapNotNull(::parseMatcher).map { fieldMatcher(it, nameOf) }

/** The texts of a JSON list; also of a single text. */
private fun texts(options: Any?): List<String> = when (options) {
    is JSONArray -> (0 until options.length()).map { textOf(options.opt(it)) }
    is Collection<*> -> options.map(::textOf)
    is String -> listOf(options)
    else -> emptyList()
}

private fun byType(vararg types: String): FieldMatcher {
    val picked = types.mapNotNull {
        when (it) {
            "time" -> FieldType.TIME
            "number" -> FieldType.NUMBER
            "string", "enum" -> FieldType.STRING
            "boolean" -> FieldType.BOOLEAN
            "frame", "nestedFrames" -> FieldType.FRAMES
            "other", "trace", "geo" -> FieldType.OTHER
            else -> null
        }
    }.toSet()
    return { field, _, _ -> field.type in picked }
}

private fun byNames(names: Set<String>, nameOf: (Field, Frame, List<Frame>) -> String): FieldMatcher {
    // Dashboards from before data sources agreed on names: "Value" can be named after its metric, and any time is "Time".
    val isForValue = "Value" in names
    val timeNames = listOf("Time", "time").filter { it in names }
    return { field, frame, all ->
        fun isCalled(f: Field, any: Collection<String>) = f.name in any || nameOf(f, frame, all) in any
        when {
            isCalled(field, names) -> true
            isForValue -> field.labels["__name__"].let { it != null && it == field.name }
            timeNames.isEmpty() || field.type != FieldType.TIME || frame.fields.any { isCalled(it, timeNames) } -> false
            else -> frame.fields.none { isCalled(it, listOf("Time", "time")) } || isCalled(field, listOf("Time", "time"))
        }
    }
}

private fun byPattern(pattern: String?, nameOf: (Field, Frame, List<Frame>) -> String): FieldMatcher {
    val regex = pattern?.takeIf { it.isNotEmpty() }?.let(JsRegex::parseOrNull) ?: return { _, _, _ -> false }
    return { field, frame, all -> regex.matches(nameOf(field, frame, all)) }
}

private fun byValue(options: JSONObject?): FieldMatcher {
    val calc = options?.text("reducer") ?: return { _, _, _ -> false }
    val op = options.text("op") ?: "eq"
    val right = options.opt("value").takeIf { it != JSONObject.NULL }
    return { field, _, _ ->
        val left = reduce(field, calc)
        if (calc == "allIsZero" || calc == "allIsNull") left == true else compare(left, op, right)
    }
}

/** Compares as JavaScript does: as numbers when either is one, else as texts. */
private fun compare(left: Any?, op: String, right: Any?): Boolean {
    val l = if (left == null) "null" else textOf(left)
    val r = if (right == null) "null" else textOf(right)
    return when {
        op == "eq" || (left == null || right == null) && (op == "gte" || op == "lte") -> l == r
        op == "neq" -> l != r
        left is String && right is String -> ordered(left.compareTo(right), op)
        else -> {
            val a = if (left == null) Double.NaN else looseNumber(left)
            val b = if (right == null) Double.NaN else looseNumber(right)
            !a.isNaN() && !b.isNaN() && ordered(a.compareTo(b), op)
        }
    }
}

private fun ordered(sign: Int, op: String) = when (op) {
    "gt" -> sign > 0
    "gte" -> sign >= 0
    "lt" -> sign < 0
    "lte" -> sign <= 0
    else -> false
}

/** Which frames a matcher picks: "byName" by a pattern, "byRefId" also by several ("A|B"). */
fun frameMatcher(matcher: Matcher): (Frame) -> Boolean {
    val pattern = matcher.options?.let(::textOf).orEmpty()
    return when (matcher.id) {
        "byName" -> JsRegex.parseOrNull(pattern).let { regex -> { frame -> regex != null && regex.matches(frame.name.orEmpty()) } }
        "byRefId" -> {
            val regex = if (pattern.startsWith("/")) JsRegex.parseOrNull(pattern) else null
            val names = if (pattern.startsWith("/")) setOf(pattern) else pattern.split('|').toSet();
            { frame -> regex?.matches(frame.refId.orEmpty()) ?: (frame.refId.orEmpty() in names) }
        }
        else -> { _ -> false }
    }
}

/** Which values a matcher picks, as in "filter data by values". One that isn't known picks none. */
fun valueMatcher(id: String, options: Any?): (Any?) -> Boolean {
    val o = options as? JSONObject
    val wanted = o?.opt("value").takeIf { it != JSONObject.NULL }
    fun byNumber(test: (Double, Double) -> Boolean): (Any?) -> Boolean {
        val limit = looseNumber(wanted)
        return { v -> looseNumber(v).let { !it.isNaN() && !limit.isNaN() && test(it, limit) } }
    }
    return when (id) {
        "isNull" -> { v -> v == null }
        "isNotNull" -> { v -> v != null }
        "greater" -> byNumber { v, limit -> v > limit }
        "greaterOrEqual" -> byNumber { v, limit -> v >= limit }
        "lower" -> byNumber { v, limit -> v < limit }
        "lowerOrEqual" -> byNumber { v, limit -> v <= limit }
        "equal" -> { v -> looselyEqual(v, wanted) }
        "notEqual" -> { v -> !looselyEqual(v, wanted) }
        "substring" -> textOf(wanted).let { part -> { v -> part.isEmpty() || v is String && v.contains(part, ignoreCase = true) } }
        "notSubstring" -> textOf(wanted).let { part -> { v -> part.isNotEmpty() && v is String && v.isNotEmpty() && !v.contains(part, ignoreCase = true) } }
        "regex" -> JsRegex.parseOrNull("/${textOf(wanted)}/").let { regex -> { v -> v != null && regex != null && regex.matches(textOf(v)) } }
        "between" -> between(o)
        "inSet" -> texts(o?.arr("values")).toSet().let { set -> { v -> if (v == null) o?.opt("includeMissing") == true else textOf(v) in set } }
        else -> { _ -> false }
    }
}

private fun between(options: JSONObject?): (Any?) -> Boolean {
    val from = numberOf(options?.opt("from"))
    val to = numberOf(options?.opt("to"))
    val isOpen = options?.optBoolean("allowOpenBounds") == true
    val isInclusive = options?.optBoolean("inclusive") == true
    val missing = options?.opt("includeMissing") as? Boolean
    return { v ->
        val n = looseNumber(v)
        when {
            missing != null && (v !is Number || n.isNaN() || n.isInfinite()) -> missing
            n.isNaN() || isOpen && from.isNaN() && to.isNaN() && missing == true -> false
            else -> (if (from.isNaN()) isOpen else if (isInclusive) n >= from else n > from) &&
                (if (to.isNaN()) isOpen else if (isInclusive) n <= to else n < to)
        }
    }
}

/** As JavaScript counts in comparisons, where nothing is 0. */
private fun looseNumber(value: Any?): Double = if (value == null || value is String && value.isBlank()) 0.0 else numberOf(value)

private fun looselyEqual(a: Any?, b: Any?): Boolean = when {
    a == null || b == null -> a == null && b == null
    a is String && b is String -> a == b
    a is Number || b is Number || a is Boolean || b is Boolean -> looseNumber(a) == looseNumber(b)
    else -> textOf(a) == textOf(b)
}
