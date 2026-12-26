package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

fun parseObject(raw: String): JSONObject? = try {
    JSONObject(raw)
} catch (_: JSONException) {
    null
}

/** Reads an array, but only from real JSON: Android's parser also makes one of "[prod] is the live server". */
fun parseArray(raw: String): JSONArray? = try {
    if (isJson(raw)) JSONArray(raw) else null
} catch (_: JSONException) {
    null
}

/**
 * Whether [raw] is one complete JSON value and nothing else. Android's parser
 * is more forgiving (line breaks in strings, single quotes, text after the
 * end), which is wrong for anything that is sent on to a stricter reader.
 */
fun isJson(raw: String): Boolean = JsonCheck(raw).passes()

private class JsonCheck(private val s: String) {
    private var i = 0

    fun passes(): Boolean = value(0) && space().let { i == s.length }

    private fun space() {
        while (i < s.length && s[i] in " \t\r\n") i++
    }

    private fun take(c: Char): Boolean {
        space()
        return (i < s.length && s[i] == c).also { if (it) i++ }
    }

    private fun value(depth: Int): Boolean {
        space()
        if (i >= s.length || depth > MAX_DEPTH) return false
        return when (s[i]) {
            '{' -> list('}') { string() && take(':') && value(depth + 1) }
            '[' -> list(']') { value(depth + 1) }
            '"' -> string()
            else -> WORD.matchAt(s, i)?.also { i = it.range.last + 1 } != null
        }
    }

    private inline fun list(end: Char, item: () -> Boolean): Boolean {
        i++
        if (take(end)) return true
        do if (!item()) return false while (take(','))
        return take(end)
    }

    private fun string(): Boolean {
        if (!take('"')) return false
        while (i < s.length) {
            val c = s[i++]
            when {
                c == '"' -> return true
                c < ' ' -> return false
                c == '\\' -> i = ESCAPE.matchAt(s, i)?.range?.last?.plus(1) ?: return false
            }
        }
        return false
    }

    private companion object {
        const val MAX_DEPTH = 200
        val WORD = Regex("true|false|null|-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
        val ESCAPE = Regex("[\"\\\\/bfnrt]|u[0-9a-fA-F]{4}")
    }
}

/**
 * Puts what changed from [base] to [mine] into [theirs], a copy that may have
 * changed in other places meanwhile. Objects are compared value by value.
 */
fun mergeChanges(base: JSONObject, mine: JSONObject, theirs: JSONObject): JSONObject {
    val merged = JSONObject(theirs.toString())
    for (key in mine.keys()) {
        val value = mine.get(key)
        if (value.toString() == base.opt(key)?.toString()) continue
        merged.put(
            key,
            if (value is JSONObject) mergeChanges(base.obj(key) ?: JSONObject(), value, theirs.obj(key) ?: JSONObject()) else value,
        )
    }
    return merged
}
