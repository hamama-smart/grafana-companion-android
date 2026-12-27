package io.github.yogevm15.grafana.alerts.data

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

/** What a condition compares with. [WITHIN] and [OUTSIDE] have two values, lower first. */
internal enum class Comparison { ABOVE, AT_LEAST, BELOW, AT_MOST, EQUAL, NOT_EQUAL, WITHIN, OUTSIDE }

internal class Limit(val comparison: Comparison, val from: Double, val to: Double = from)

/** "gt" and such with their parameters. Null for what isn't about a value, such as "no_value". */
internal fun limitOf(evaluator: JSONObject?): Limit? {
    val params = evaluator?.arr("params")
    val a = params?.opt(0).asDouble() ?: return null
    val b = params?.opt(1).asDouble()
    fun range(comparison: Comparison) = b?.let { Limit(comparison, minOf(a, it), maxOf(a, it)) }
    return when (evaluator?.text("type")) {
        "gt" -> Limit(Comparison.ABOVE, a)
        "gte" -> Limit(Comparison.AT_LEAST, a)
        "lt" -> Limit(Comparison.BELOW, a)
        "lte" -> Limit(Comparison.AT_MOST, a)
        "eq" -> Limit(Comparison.EQUAL, a)
        "ne", "neq" -> Limit(Comparison.NOT_EQUAL, a)
        "within_range", "within_range_included" -> range(Comparison.WITHIN)
        "outside_range", "outside_range_included" -> range(Comparison.OUTSIDE)
        else -> null
    }
}

internal fun evaluatorOf(threshold: JSONObject): JSONObject? = threshold.arr("conditions")?.objects()?.firstOrNull()?.obj("evaluator")

/** A comparison in an expression: `left > right`. The right side may be another expression, without a [limit] then. */
internal class Compared(val left: String, val right: String, val limit: Limit?)

private val OPERATORS = listOf("==", "!=", ">=", "<=", ">", "<")

/**
 * The comparison that decides over an expression of PromQL or LogQL, or of Grafana's math. When several have to be true, or one of them,
 * it's the first, but two limits of the same thing make a range.
 */
internal fun comparisonIn(expression: String): Compared? {
    val text = unwrapped(withoutComments(expression))
    val parts = splitAtTop(text, isWord = true, listOf("and", "or", "unless", "&&", "||"))
    if (parts.size > 1) {
        val all = parts.map { comparisonIn(it.first) }
        val (first, second) = all
        val a = first?.limit
        val b = second?.limit
        if (parts.size == 2 && a != null && b != null && first.left == second.left && b.from != a.from) {
            val isUpper = a.comparison.isUpper
            if (isUpper != null && b.comparison.isUpper == !isUpper) {
                val isEither = parts[1].second in setOf("or", "||")
                val limit = Limit(if (isEither) Comparison.OUTSIDE else Comparison.WITHIN, minOf(a.from, b.from), maxOf(a.from, b.from))
                // Only as a range when that's what it says: above the lower one and below the upper one, or the other way around.
                val isAboveLower = (if (isUpper) a.from else b.from) == limit.from
                if (isAboveLower != isEither) return Compared(first.left, first.right, limit)
            }
        }
        return first
    }
    val operator = splitAtTop(text, isWord = false, OPERATORS).takeIf { it.size == 2 }?.get(1) ?: return null
    val at = operator.third
    val left = text.substring(0, at).trim()
    val right = text.substring(at + operator.second.length).trim().removePrefix("bool ").trim()
    if (left.isEmpty() || right.isEmpty()) return null
    fun limit(value: Double, operator: String) = Limit(
        when (operator) {
            ">" -> Comparison.ABOVE
            ">=" -> Comparison.AT_LEAST
            "<" -> Comparison.BELOW
            "<=" -> Comparison.AT_MOST
            "==" -> Comparison.EQUAL
            else -> Comparison.NOT_EQUAL
        },
        value,
    )
    constant(right)?.let { return Compared(unwrapped(left), right, limit(it, operator.second)) }
    constant(left)?.let { return Compared(unwrapped(right), left, limit(it, operator.second.replace('<', '#').replace('>', '<').replace('#', '>'))) }
    return Compared(unwrapped(left), unwrapped(right), null)
}

private fun withoutComments(text: String): String {
    if ('#' !in text) return text
    val comments = ArrayList<IntRange>()
    walk(text) { i, c -> if (c != '#') 1 else (text.indexOf('\n', i).takeIf { it >= 0 } ?: text.length).let { end -> comments += i until end; end - i } }
    return comments.asReversed().fold(text) { t, comment -> t.removeRange(comment) }
}

private val Comparison.isUpper: Boolean? get() = when (this) {
    Comparison.ABOVE, Comparison.AT_LEAST -> true
    Comparison.BELOW, Comparison.AT_MOST -> false
    else -> null
}

/** Without brackets around all of it. */
private fun unwrapped(text: String): String {
    var t = text.trim()
    while (t.startsWith("(") && closing(t) == t.lastIndex) t = t.substring(1, t.lastIndex).trim()
    return t
}

private fun closing(text: String): Int {
    var depth = 0
    walk(text) { i, c ->
        if (c in "([{") depth++
        if (c in ")]}" && --depth == 0) return i
        1
    }
    return -1
}

/** Goes over what isn't in quotes. [each] says how far to go on. */
private inline fun walk(text: String, each: (Int, Char) -> Int) {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when (c) {
            '"', '\'', '`' -> {
                i++
                while (i < text.length && text[i] != c) i += if (text[i] == '\\' && c != '`') 2 else 1
                i++
            }
            else -> i += each(i, c)
        }
    }
}

/** The parts between [separators] that aren't in brackets, each with the separator before it and where that is. */
private fun splitAtTop(text: String, isWord: Boolean, separators: List<String>): List<Triple<String, String, Int>> {
    val parts = ArrayList<Triple<String, String, Int>>()
    var depth = 0
    var start = 0
    var last = "" to 0
    walk(text) { i, c ->
        if (c in "([{") depth++
        if (c in ")]}") depth--
        val found = if (depth != 0) null else separators.firstOrNull { s ->
            text.startsWith(s, i, ignoreCase = isWord) && (!s[0].isLetter() || text.getOrNull(i - 1).endsWord() && text.getOrNull(i + s.length).endsWord())
        }
        if (found != null) {
            parts += Triple(text.substring(start, i), last.first, last.second)
            last = found.lowercase() to i
            start = i + found.length
        }
        found?.length ?: 1
    }
    parts += Triple(text.substring(start), last.first, last.second)
    return parts
}

private fun Char?.endsWord() = this == null || !(isLetterOrDigit() || this == '_' || this == ':' || this == '$')

/** The value of a calculation with nothing but numbers in it, such as "14.4 * (1 - 0.999)". */
internal fun constant(text: String): Double? = runCatching { Arithmetic(text).result() }.getOrNull()?.takeIf { it.isFinite() }

private class Arithmetic(private val text: String) {
    private var at = 0

    fun result(): Double = sum().also { space(); check(at == text.length) }

    private fun space() { while (at < text.length && text[at].isWhitespace()) at++ }
    private fun take(options: String): Char? { space(); return text.getOrNull(at)?.takeIf { it in options }?.also { at++ } }

    private fun sum(): Double {
        var value = product()
        while (true) value = when (take("+-")) { '+' -> value + product(); '-' -> value - product(); else -> return value }
    }

    private fun product(): Double {
        var value = power()
        while (true) value = when (take("*/%")) { '*' -> value * power(); '/' -> value / power(); '%' -> value % power(); else -> return value }
    }

    private fun power(): Double {
        val base = factor()
        return if (take("^") != null) Math.pow(base, power()) else base
    }

    private fun factor(): Double {
        if (take("-") != null) return -factor()
        if (take("+") != null) return factor()
        if (take("(") != null) return sum().also { checkNotNull(take(")")) }
        val found = checkNotNull(NUMBER.matchAt(text, at))
        at = found.range.last + 1
        return found.value.toDouble()
    }

    private companion object { val NUMBER = Regex("""(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?""") }
}
