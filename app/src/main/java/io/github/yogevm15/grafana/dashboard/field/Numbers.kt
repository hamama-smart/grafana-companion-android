package io.github.yogevm15.grafana.dashboard.field

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow

// Grafana's texts come from JavaScript's numbers, so these write and round them the same way. They run for
// every cell of a table, so the usual cases do without String.format and BigDecimal.

private const val LN10 = 2.302585092994046
private val POWERS = LongArray(19).also { p -> p[0] = 1; for (i in 1..18) p[i] = p[i - 1] * 10 }

/** `String(v)` */
internal fun jsText(v: Double): String {
    if (v.isNaN()) return "NaN"
    if (v.isInfinite()) return if (v > 0) "Infinity" else "-Infinity"
    val a = abs(v)
    if (a < 1e15 && v == v.toLong().toDouble()) return v.toLong().toString()
    if (a >= 1e-3 && a < 1e7) return v.toString()
    val (digits, exponent) = shortest(a)
    val sign = if (v < 0) "-" else ""
    return sign + when {
        exponent in -6..-1 -> "0." + "0".repeat(-exponent - 1) + digits
        exponent in 0..20 ->
            if (digits.length <= exponent + 1) digits + "0".repeat(exponent + 1 - digits.length) else digits.take(exponent + 1) + "." + digits.drop(exponent + 1)
        else -> scientific(digits, exponent)
    }
}

private fun scientific(digits: String, exponent: Int) =
    digits.take(1) + (if (digits.length > 1) "." + digits.drop(1) else "") + "e" + (if (exponent < 0) "-" else "+") + abs(exponent)

/** The fewest digits that say exactly this number, and the power of ten of the first one. */
private fun shortest(a: Double): Pair<String, Int> {
    if (a == 0.0) return "0" to 0
    val exact = BigDecimal(a.toString()).stripTrailingZeros()
    val digits = exact.unscaledValue().toString()
    return digits to digits.length - 1 - exact.scale()
}

/** `Math.round(v)`, also for numbers a Long can't hold. */
internal fun jsRound(v: Double): Double = if (abs(v) < 4e18) Math.round(v).toDouble() else v

/** With exactly [decimals], or as many as Grafana finds right for the size of the number. */
internal fun toFixed(v: Double, decimals: Int? = null): String {
    if (v.isInfinite()) return if (v > 0) "∞" else "-∞"
    if (v.isNaN()) return "NaN"
    val d = decimals?.coerceIn(0, 100) ?: autoDecimals(v)
    if (v == 0.0) return if (d == 0) "0" else "0." + "0".repeat(d)
    if (d <= 15) {
        val scaled = v * POWERS[d]
        if (abs(scaled) < 1e15) {
            val r = Math.round(scaled)
            // JavaScript changes to 1e-7 below a millionth.
            if (d <= 6 || r == 0L || abs(r) >= POWERS[d - 6]) return fixed(r, d)
        }
    }
    val factor = 10.0.pow(d)
    val text = jsText(jsRound(v * factor) / factor)
    if ('e' in text) return text
    val point = text.indexOf('.')
    val have = if (point < 0) 0 else text.length - point - 1
    return if (have >= d) text else (if (have == 0) "$text." else text) + "0".repeat(d - have)
}

/** [r] with a point before the last [d] digits. */
private fun fixed(r: Long, d: Int): String {
    if (d == 0) return r.toString()
    val a = abs(r)
    return buildString(24) {
        if (r < 0) append('-')
        append(a / POWERS[d]).append('.')
        val rest = a % POWERS[d]
        var i = d - 1
        while (i > 0 && rest < POWERS[i]) {
            append('0')
            i--
        }
        append(rest)
    }
}

/** About three digits that count, and none for whole numbers. */
internal fun autoDecimals(v: Double): Int {
    if (v % 1.0 == 0.0 || v.isNaN() || v.isInfinite()) return 0
    val a = abs(v)
    val d = 1 - floor(ln(a) / LN10).toInt()
    return (if (a / 10.0.pow(-d) > 2.25) d + 1 else d).coerceAtLeast(0)
}

/** `v.toExponential(decimals)` */
internal fun toExponential(v: Double, decimals: Int? = null): String {
    if (v.isNaN() || v.isInfinite()) return toFixed(v)
    val sign = if (v < 0) "-" else ""
    if (decimals == null || v == 0.0) {
        val (digits, exponent) = shortest(abs(v))
        return sign + scientific(if (decimals == null) digits else digits.padEnd(decimals.coerceIn(0, 100) + 1, '0'), exponent)
    }
    val wanted = decimals.coerceIn(0, 100) + 1
    val exact = BigDecimal(abs(v))
    val exponent = exact.precision() - exact.scale() - 1
    val rounded = exact.setScale(wanted - 1 - exponent, RoundingMode.HALF_UP)
    val digits = rounded.unscaledValue().toString()
    // 9.99 can become 10.0
    return sign + scientific(digits.take(wanted), exponent + digits.length - wanted)
}

/** `v.toString(16)` in upper case. */
internal fun toHex(v: Double): String {
    if (v.isNaN() || v.isInfinite()) return toFixed(v)
    val a = abs(v)
    val whole = floor(a)
    var rest = a - whole
    val digits = StringBuilder()
    // As many digits as it takes to tell the number from its neighbors.
    var precision = maxOf(0.5 * (Math.nextUp(a) - a), java.lang.Double.MIN_VALUE)
    var carry = 0L
    if (rest >= precision) {
        do {
            rest *= 16
            precision *= 16
            val digit = rest.toInt()
            digits.append("0123456789ABCDEF"[digit])
            rest -= digit
            if ((rest > 0.5 || (rest == 0.5 && digit and 1 == 1)) && rest + precision > 1) {
                while (digits.isNotEmpty() && digits.last() == 'F') digits.setLength(digits.length - 1)
                if (digits.isEmpty()) carry = 1 else digits.setCharAt(digits.lastIndex, "123456789ABCDEF"["0123456789ABCDE".indexOf(digits.last())])
                break
            }
        } while (rest >= precision)
    }
    val head = if (whole < 9e18) (whole.toLong() + carry).toString(16) else BigDecimal(whole).toBigInteger().toString(16)
    return (if (v < 0) "-" else "") + head.uppercase(Locale.ROOT) + if (digits.isEmpty()) "" else ".$digits"
}

/** With separators between thousands as in the user's language, and between [min] and [max] decimals. */
internal class Grouping(private val min: Int, private val max: Int, locale: Locale = Locale.getDefault()) {
    private val symbols = DecimalFormatSymbols.getInstance(locale)

    fun format(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return toFixed(v)
        val plain = BigDecimal(abs(v).toString()).setScale(max.coerceIn(0, 100), RoundingMode.HALF_UP).toPlainString()
        val point = plain.indexOf('.').let { if (it < 0) plain.length else it }
        var end = plain.length
        while (end > point + 1 + min && plain[end - 1] == '0') end--
        if (end == point + 1) end = point
        return buildString {
            if (v < 0 && (0 until end).any { plain[it] in '1'..'9' }) append('-')
            for (i in 0 until point) {
                if (i > 0 && (point - i) % 3 == 0) append(symbols.groupingSeparator)
                append(plain[i])
            }
            if (end > point) append(symbols.decimalSeparator).append(plain, point + 1, end)
        }
    }
}

/** `Number(text)`, but NaN for an empty text. */
internal fun parseNumber(text: String): Double {
    val t = text.trim()
    if (t.isEmpty()) return Double.NaN
    val first = t[0]
    if (first !in '0'..'9' && first != '-' && first != '+' && first != '.') return if (t == "Infinity") Double.POSITIVE_INFINITY else Double.NaN
    if (t.length > 2 && first == '0') {
        val radix = when (t[1]) { 'x', 'X' -> 16; 'b', 'B' -> 2; 'o', 'O' -> 8; else -> 10 }
        if (radix != 10) return t.substring(2).takeIf { it[0].isLetterOrDigit() }?.toLongOrNull(radix)?.toDouble() ?: Double.NaN
    }
    if (t.any { it !in '0'..'9' && it != '.' && it != '-' && it != '+' && it != 'e' && it != 'E' }) {
        return if (t.endsWith("Infinity") && t.length == 9) (if (first == '-') Double.NEGATIVE_INFINITY else if (first == '+') Double.POSITIVE_INFINITY else Double.NaN) else Double.NaN
    }
    return t.toDoubleOrNull() ?: Double.NaN
}

/** Any value of a field as a number, NaN when it isn't one. */
internal fun numberOf(value: Any?): Double = when (value) {
    is Double -> value
    is Number -> value.toDouble()
    is Boolean -> if (value) 1.0 else 0.0
    is String -> parseNumber(value)
    else -> Double.NaN
}

/** Any value of a field as a plain text, "" for none. */
internal fun textOf(value: Any?): String = when (value) {
    null -> ""
    is String -> value
    is Double -> jsText(value)
    is org.json.JSONArray -> (0 until value.length()).joinToString(", ") { textOf(value.opt(it)) }
    is Collection<*> -> if (value.firstOrNull() is io.github.yogevm15.grafana.dashboard.frame.Frame) "" else value.joinToString(", ") { textOf(it) }
    org.json.JSONObject.NULL -> ""
    is Float -> jsText(value.toDouble())
    else -> value.toString()
}
