package io.github.yogevm15.grafana.dashboard.vars

import org.json.JSONArray
import org.json.JSONObject

/** A value that only exists in one place: a repeated panel's variable, or `__interval`. */
data class ScopedVar(val value: Any?, val text: String = value?.toString().orEmpty())

/** Fills in `$name`, `${name}`, `${name:format}` and `[[name]]`. What it doesn't know stays as written. */
interface Interpolator {
    /** [format] is how to write several values when the text doesn't say: "regex", "csv", "glob", "pipe"… */
    fun replace(text: String, scoped: Map<String, ScopedVar> = emptyMap(), format: String? = null): String

    object None : Interpolator {
        override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?) = text
    }
}

/** The same with some variables always set, as in a repeated panel. */
fun Interpolator.with(always: Map<String, ScopedVar>): Interpolator = if (always.isEmpty()) this else object : Interpolator {
    override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?) = this@with.replace(text, always + scoped, format)
}

/** A copy of a JSON value with every text in it filled in. */
fun Interpolator.replaceAll(json: Any?, scoped: Map<String, ScopedVar> = emptyMap(), format: String? = null): Any? = when (json) {
    is String -> replace(json, scoped, format)
    is JSONObject -> JSONObject().also { copy -> json.keys().forEach { copy.put(it, replaceAll(json.get(it), scoped, format)) } }
    is JSONArray -> JSONArray().also { copy -> (0 until json.length()).forEach { copy.put(replaceAll(json.get(it), scoped, format)) } }
    else -> json
}
