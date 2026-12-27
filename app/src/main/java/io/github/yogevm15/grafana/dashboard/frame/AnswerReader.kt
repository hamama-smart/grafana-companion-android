package io.github.yogevm15.grafana.dashboard.frame

import io.github.yogevm15.grafana.data.MOST_MEMORY
import io.github.yogevm15.grafana.data.TooMuchDataException
import java.io.InputStream
import java.util.BitSet
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The columns of a frame, as put into the JSON tree by [AnswerReader]. */
internal class Columns(val list: List<List<Any?>>)

/**
 * Reads JSON into the same objects as org.json, but the columns of data frames (`data.values`) into [Columns].
 * org.json makes several objects for each number, which takes seconds and tens of MB for a big answer. It's read as it
 * comes in, since the whole text would need more room than what is made from it.
 */
internal class AnswerReader(private val input: InputStream, private val limit: Long = MOST_MEMORY) {
    constructor(text: String) : this(text.byteInputStream())

    private var bytes = ByteArray(16 * 1024)
    private var at = 0
    private var end = 0

    /** The start of what is being read, which has to stay in [bytes]; -1 for nothing. */
    private var start = -1

    /** About how many bytes the result takes up so far. */
    private var used = 0L

    fun read(): Any = value(null).also {
        skipSpace()
        if (hasMore()) fail()
    }

    /** Whether there's something at [at], after reading on if need be. */
    private fun hasMore(): Boolean {
        if (at < end) return true
        val from = if (start < 0) end else start
        if (from == 0 && end == bytes.size) {
            use(bytes.size)
            bytes = bytes.copyOf(end * 2)
        } else if (from > 0) {
            bytes.copyInto(bytes, 0, from, end)
            at -= from
            end -= from
            if (start > 0) start = 0
        }
        val count = input.read(bytes, end, bytes.size - end)
        if (count <= 0) return false
        end += count
        return true
    }

    private fun use(bytes: Int) {
        used += bytes
        if (used > limit) throw TooMuchDataException()
    }

    private fun textFrom(from: Int) = String(bytes, from, at - from, Charsets.UTF_8)

    /** [key] is the name this value has in the object around it. */
    private fun value(key: String?): Any {
        skipSpace()
        return when (peek()) {
            '{' -> objectNamed(key).also { use(OBJECT) }
            '[' -> array().also { use(OBJECT) }
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", JSONObject.NULL)
            else -> number().let { d ->
                use(BOXED)
                when {
                    !isWhole -> if (d.isInfinite()) JSONObject.NULL else d
                    d >= Int.MIN_VALUE && d <= Int.MAX_VALUE -> d.toInt()
                    d >= -MAX_EXACT && d <= MAX_EXACT -> d.toLong()
                    else -> long ?: d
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
                list != null -> list += if (c == '-' || c in '0'..'9') number().also { use(BOXED) } else value(null).takeIf { it != JSONObject.NULL }
                c == 'n' || c == '-' || c in '0'..'9' -> {
                    if (size == numbers.size) {
                        use(size * Double.SIZE_BYTES)
                        numbers = numbers.copyOf(size * 2)
                    }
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
        start = ++at
        skipPlain()
        var text = textFrom(start)
        if (peek() == '\\') {
            val out = StringBuilder(text)
            while (next() == '\\') {
                when (val e = next()) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'u' -> {
                        var code = 0
                        repeat(4) { code = code * 16 + Character.digit(next(), 16).also { if (it < 0) fail() } }
                        out.append(code.toChar())
                    }
                    // It may take more than one byte, which come with the text after it.
                    else -> if (e < '\u0080') out.append(e) else at--
                }
                start = at
                skipPlain()
                out.append(textFrom(start))
            }
            at--
            text = out.toString()
        }
        at++
        start = -1
        use(STRING + text.length)
        return text
    }

    /** To the next quote or backslash. */
    private fun skipPlain() {
        while (true) {
            while (at < end) {
                val b = bytes[at].toInt()
                if (b == '"'.code || b == '\\'.code) return
                at++
            }
            if (!hasMore()) fail()
        }
    }

    /** Whether the last number had no fraction or exponent. */
    private var isWhole = false

    /** The last number, when it's a whole one that a double doesn't hold exactly. */
    private var long: Long? = null

    private fun number(): Double {
        start = at
        val isNegative = peek() == '-'
        if (isNegative) at++
        val first = at - start
        var digits = 0L
        var count = 0
        var scale = 0
        var hasPoint = false
        var exponent = 0
        while (hasMore()) {
            val c = bytes[at].toInt().toChar()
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
        if (at - start == first) fail()
        isWhole = !hasPoint
        if (hasMore() && (peek() == 'e' || peek() == 'E')) {
            isWhole = false
            at++
            val before = at - start
            while (hasMore() && peek().let { it in '0'..'9' || it == '-' || it == '+' }) at++
            exponent = textFrom(start + before).removePrefix("+").toIntOrNull() ?: fail()
        }
        val power = scale + exponent
        // Up to here a double holds both numbers exactly, so that one operation rounds as it should.
        val value = if (count <= 18 && digits <= MAX_EXACT && power in -22..22) {
            val value = if (power < 0) digits / POWERS[-power] else digits * POWERS[power]
            if (isNegative) -value else value
        } else {
            val text = textFrom(start)
            long = if (isWhole) text.toLongOrNull() else null
            text.toDoubleOrNull() ?: fail()
        }
        start = -1
        return value
    }

    private fun <T> word(word: String, value: T): T {
        for (c in word) if (next() != c) fail()
        return value
    }

    private fun skipSpace() {
        while (hasMore() && bytes[at] in 0..32) at++
    }

    /** The next byte, which is only a character of its own in ASCII. */
    private fun peek(): Char = if (hasMore()) (bytes[at].toInt() and 0xFF).toChar() else fail()
    private fun next(): Char = peek().also { at++ }
    private fun fail(): Nothing = throw JSONException("Unexpected JSON")

    private companion object {
        const val MAX_EXACT = 1L shl 53

        // About how many bytes these take up, with what points to them.
        const val BOXED = 20
        const val STRING = 48
        const val OBJECT = 80

        val POWERS = DoubleArray(23).also { p ->
            p[0] = 1.0
            for (i in 1 until p.size) p[i] = p[i - 1] * 10
        }
    }
}
