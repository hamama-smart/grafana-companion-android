package io.github.yogevm15.grafana.dashboard.frame

import java.util.BitSet
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The columns of a frame, as put into the JSON tree by [AnswerReader]. */
internal class Columns(val list: List<List<Any?>>)

/**
 * Reads JSON into the same objects as org.json, but the columns of data frames (`data.values`) into [Columns].
 * org.json makes several objects for each number, which takes seconds and tens of MB for a big answer.
 */
internal class AnswerReader(private val text: String) {
    private var at = 0

    fun read(): Any = value(null).also {
        skipSpace()
        if (at != text.length) fail()
    }

    /** [key] is the name this value has in the object around it. */
    private fun value(key: String?): Any {
        skipSpace()
        return when (peek()) {
            '{' -> objectNamed(key)
            '[' -> array()
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", JSONObject.NULL)
            else -> number().let { d ->
                when {
                    !isWhole -> if (d.isInfinite()) JSONObject.NULL else d
                    d >= Int.MIN_VALUE && d <= Int.MAX_VALUE -> d.toInt()
                    d >= -MAX_EXACT && d <= MAX_EXACT -> d.toLong()
                    else -> text.substring(start, at).toLongOrNull() ?: d
                }
            }
        }
    }

    private fun objectNamed(name: String?): JSONObject {
        val result = JSONObject()
        at++
        skipSpace()
        if (peek() == '}') return result.also { at++ }
        while (true) {
            skipSpace()
            if (peek() != '"') fail()
            val key = string()
            skipSpace()
            if (peek() != ':') fail()
            at++
            if (name == "data" && key == "values") {
                skipSpace()
                result.put(key, if (peek() == '[') columns() else value(key))
            } else {
                result.put(key, value(key))
            }
            skipSpace()
            when (peek()) {
                ',' -> at++
                '}' -> return result.also { at++ }
                else -> fail()
            }
        }
    }

    private fun array() = JSONArray().also { list -> elements { list.put(value(null)) } }

    private fun columns(): Columns {
        val list = ArrayList<List<Any?>>()
        elements {
            skipSpace()
            if (peek() == '[') list += column() else value(null).also { list += emptyList<Any?>() }
        }
        return Columns(list)
    }

    /** Numbers as long as there's nothing else in it. */
    private fun column(): List<Any?> {
        var numbers = DoubleArray(64)
        var size = 0
        val gaps = BitSet()
        var others: ArrayList<Any?>? = null
        elements {
            skipSpace()
            val c = peek()
            val list = others
            when {
                list != null -> list += if (c == '-' || c in '0'..'9') number() else value(null).takeIf { it != JSONObject.NULL }
                c == 'n' || c == '-' || c in '0'..'9' -> {
                    if (size == numbers.size) numbers = numbers.copyOf(size * 2)
                    if (c == 'n') gaps.set(size).also { word("null", JSONObject.NULL) } else numbers[size] = number()
                    size++
                }
                else -> others = ArrayList<Any?>(maxOf(size * 2, 64)).also { all ->
                    for (i in 0 until size) all += if (gaps.get(i)) null else numbers[i]
                    all += value(null)
                }
            }
        }
        return others ?: NumberColumn(numbers.copyOf(size), gaps.takeUnless { it.isEmpty })
    }

    private inline fun elements(read: () -> Unit) {
        at++
        skipSpace()
        if (peek() == ']') {
            at++
            return
        }
        while (true) {
            read()
            skipSpace()
            when (peek()) {
                ',' -> at++
                ']' -> {
                    at++
                    return
                }
                else -> fail()
            }
        }
    }

    private fun string(): String {
        val from = ++at
        var end = from
        while (end < text.length && text[end] != '"' && text[end] != '\\') end++
        if (end == text.length) fail()
        if (text[end] == '"') return text.substring(from, end).also { at = end + 1 }
        val out = StringBuilder(end - from + 32)
        while (true) {
            when (val c = next()) {
                '"' -> return out.toString()
                '\\' -> when (val e = next()) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'u' -> {
                        if (at + 4 > text.length) fail()
                        out.append((text.substring(at, at + 4).toIntOrNull(16) ?: fail()).toChar())
                        at += 4
                    }
                    else -> out.append(e)
                }
                else -> out.append(c)
            }
        }
    }

    /** Where the last number started, and whether it had no fraction or exponent. */
    private var start = 0
    private var isWhole = false

    private fun number(): Double {
        start = at
        val isNegative = peek() == '-'
        if (isNegative) at++
        var digits = 0L
        var count = 0
        var scale = 0
        var hasPoint = false
        var exponent = 0
        while (at < text.length) {
            val c = text[at]
            if (c in '0'..'9') {
                if (count < 18) digits = digits * 10 + (c - '0')
                if (digits != 0L) count++
                if (hasPoint) scale--
            } else if (c == '.' && !hasPoint) {
                hasPoint = true
            } else {
                break
            }
            at++
        }
        if (at == start || (isNegative && at == start + 1)) fail()
        isWhole = !hasPoint
        if (at < text.length && (text[at] == 'e' || text[at] == 'E')) {
            isWhole = false
            at++
            val from = at
            while (at < text.length && (text[at] in '0'..'9' || text[at] == '-' || text[at] == '+')) at++
            exponent = text.substring(if (peekAt(from) == '+') from + 1 else from, at).toIntOrNull() ?: fail()
        }
        val power = scale + exponent
        // Up to here a double holds both numbers exactly, so that one operation rounds as it should.
        if (count <= 18 && digits <= MAX_EXACT && power in -22..22) {
            val value = if (power < 0) digits / POWERS[-power] else digits * POWERS[power]
            return if (isNegative) -value else value
        }
        return text.substring(start, at).toDoubleOrNull() ?: fail()
    }

    private fun <T> word(word: String, value: T): T {
        if (!text.startsWith(word, at)) fail()
        at += word.length
        return value
    }

    private fun skipSpace() {
        while (at < text.length && text[at] <= ' ') at++
    }

    private fun peek(): Char = peekAt(at)
    private fun peekAt(i: Int): Char = if (i < text.length) text[i] else fail()
    private fun next(): Char = peek().also { at++ }
    private fun fail(): Nothing = throw JSONException("Unexpected JSON at $at")

    private companion object {
        const val MAX_EXACT = 1L shl 53
        val POWERS = DoubleArray(23).also { p ->
            p[0] = 1.0
            for (i in 1 until p.size) p[i] = p[i - 1] * 10
        }
    }
}
