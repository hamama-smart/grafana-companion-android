package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import java.math.BigDecimal
import kotlin.math.abs
import org.json.JSONObject

// Grafana works on JavaScript values: "5" may be compared with 5, and names are made of numbers.

/** The text JavaScript makes of a value: 5.0 is "5". */
internal fun jsText(value: Any?): String = when (value) {
    is String -> value
    is Double -> numberText(value)
    is Float -> numberText(value.toDouble())
    else -> value.toString()
}

private fun numberText(value: Double): String {
    val size = abs(value)
    return when {
        value.isNaN() -> "NaN"
        value.isInfinite() -> if (value > 0) "Infinity" else "-Infinity"
        value == 0.0 -> "0"
        size < 1e15 && value == value.toLong().toDouble() -> value.toLong().toString()
        size >= 1e21 -> value.toString().replace(".0E", "E").replace("E", "e+")
        size < 1e-6 -> value.toString().replace(".0E", "E").replace('E', 'e')
        else -> BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
    }
}

/** The number in a text, or null. Without Java's own additions such as "5f". */
internal fun String.toNumber(): Double? {
    val text = trim()
    val last = text.lastOrNull() ?: return null
    return if (last in '0'..'9' || last == '.') text.toDoubleOrNull() else null
}

/** Turns a value into what a field of a [type] holds. null when that's not possible. */
internal fun Any?.fit(type: FieldType): Any? = when {
    this == null || this == JSONObject.NULL -> null
    type == FieldType.NUMBER -> when (this) {
        is Double -> this
        is Number -> toDouble()
        is Boolean -> if (this) 1.0 else 0.0
        is String -> toNumber()
        else -> null
    }
    type == FieldType.TIME -> when (this) {
        is Long -> this
        is Double -> if (isFinite()) toLong() else null
        is Number -> toLong()
        else -> null
    }
    type == FieldType.STRING -> jsText(this)
    type == FieldType.BOOLEAN -> this as? Boolean
    else -> this
}

/** A fixed list of [size] values. Lighter than a list that grows. */
internal inline fun columnOf(size: Int, value: (Int) -> Any?): List<Any?> {
    val values = arrayOfNulls<Any?>(size)
    for (i in 0 until size) values[i] = value(i)
    return values.asList()
}

/** The values of these rows. -1 stands for a row that doesn't exist. */
internal fun List<Any?>.pick(rows: IntArray): List<Any?> = columnOf(rows.size) { getOrNull(rows[it]) }

/** A new field for calculated values, whose type shows only now. */
internal fun fieldOf(name: String, values: List<Any?>): Field {
    val known = values.filter { it != null && it != JSONObject.NULL }
    val type = when {
        known.all { it is Number } -> FieldType.NUMBER
        known.all { it is Boolean } -> FieldType.BOOLEAN
        known.all { it is String } -> if (known.all { (it as String).toNumber() != null }) FieldType.NUMBER else FieldType.STRING
        else -> FieldType.OTHER
    }
    return Field(name, type, columnOf(values.size) { values[it].fit(type) })
}

internal fun textField(name: String, values: List<Any?>) = Field(name, FieldType.STRING, values)

internal fun typeNamed(name: String?): FieldType? = when (name) {
    "time" -> FieldType.TIME
    "number" -> FieldType.NUMBER
    // Lists of states are kept as their texts.
    "string", "enum" -> FieldType.STRING
    "boolean" -> FieldType.BOOLEAN
    "frame", "nestedFrames" -> FieldType.FRAMES
    "other" -> FieldType.OTHER
    else -> null
}

/** What fills the empty places of a table that was turned around. */
internal fun specialValue(name: String?): Any? = when (name) {
    "true" -> true
    "false" -> false
    "null" -> null
    "zero" -> 0.0
    else -> ""
}

/** A cell that nothing was found for, unlike null, which was in the data. */
internal val ABSENT = Any()

internal fun Any?.orNull(): Any? = takeIf { it !== ABSENT }

/** A copy with one property more. */
internal fun JSONObject.with(key: String, value: Any): JSONObject =
    JSONObject().also { copy -> keys().forEach { copy.put(it, get(it)) } }.put(key, value)

/** Row numbers that grow without boxing. */
internal class Rows(capacity: Int = 8) {
    private var rows = IntArray(capacity)
    var size = 0
        private set

    fun add(row: Int) {
        if (size == rows.size) rows = rows.copyOf(size * 2)
        rows[size++] = row
    }

    operator fun get(i: Int) = rows[i]
    fun toArray(): IntArray = rows.copyOf(size)
}
