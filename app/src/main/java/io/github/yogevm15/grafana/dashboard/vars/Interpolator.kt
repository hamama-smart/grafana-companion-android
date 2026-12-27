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

/**
 * `$name`, `[[name]]`, `[[name:format]]`, or `${name.path:format}`. Written with [A-Za-z0-9_] because `\w` also takes letters of other
 * languages on Android, and "$count個" would then ask for another variable.
 */
internal val VARIABLE = Regex(
    """\$([A-Za-z0-9_]+)|\[\[([A-Za-z0-9_]+?)(?::([A-Za-z0-9_]+))?\]\]|""" +
        """\$\{([A-Za-z0-9_]+)((?:\.[^:^{}\[\]]+|\["[^"]*"\]|\['[^']*'\]|\[[^\]"']*\])*)(?::([^}]+))?\}""",
)

internal fun mayHaveVariables(text: String) = text.indexOf('$') >= 0 || text.contains("[[")

/** The names of the variables a text asks for, also Grafana's own such as `__from`. `__all_variables` stands for all. */
fun referencedVariables(text: String): Set<String> =
    if (!mayHaveVariables(text)) emptySet() else VARIABLE.findAll(text).mapTo(LinkedHashSet()) { it.variableName() }

/** The same for all texts in a JSON value. */
fun referencedVariables(json: Any?): Set<String> = LinkedHashSet<String>().also { found ->
    fun look(value: Any?) {
        when (value) {
            is String -> found += referencedVariables(value)
            is JSONObject -> value.keys().forEach { look(it); look(value.opt(it)) }
            is JSONArray -> (0 until value.length()).forEach { look(value.opt(it)) }
            is Iterable<*> -> value.forEach { look(it) }
        }
    }
    look(json)
}

internal fun MatchResult.variableName(): String = groupValues[1].ifEmpty { groupValues[2].ifEmpty { groupValues[4] } }
