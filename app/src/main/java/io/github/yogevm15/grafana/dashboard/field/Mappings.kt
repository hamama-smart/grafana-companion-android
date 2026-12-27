package io.github.yogevm15.grafana.dashboard.field

import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.vars.JsRegex

/** Looks up what the value mappings of a field say about a value. The first one that fits wins. */
internal class Mappings(mappings: List<ValueMapping>) {
    private val rules: List<(Any?) -> MappingResult?> = mappings.mapNotNull(::rule)

    fun find(value: Any?): MappingResult? {
        for (rule in rules) rule(value)?.let { return it }
        return null
    }

    private fun rule(mapping: ValueMapping): ((Any?) -> MappingResult?)? = when (mapping) {
        is ValueMapping.Values -> {
            // Most values are numbers, and shouldn't be written out just to be looked up.
            val numbers = HashMap<Double, MappingResult>()
            for ((key, result) in mapping.results) key.toDoubleOrNull()?.takeIf { jsText(it) == key }?.let { numbers[it] = result }
            ({ value ->
                when (value) {
                    null -> null
                    is Double -> numbers[value + 0.0] // -0 is 0
                    is Number -> numbers[value.toDouble()]
                    else -> mapping.results[value.toString()]
                }
            })
        }
        is ValueMapping.Range -> { value ->
            val n = when (value) {
                is Number -> value.toDouble()
                is String -> leadingNumber(value)
                else -> Double.NaN
            }
            if (n.isNaN() || mapping.from != null && n < mapping.from || mapping.to != null && n > mapping.to) null else mapping.result
        }
        is ValueMapping.Regex -> JsRegex.parseOrNull(mapping.pattern)?.let { regex ->
            { value -> if (value is String) byRegex(regex, value, mapping) else null }
        }
        is ValueMapping.Special -> { value ->
            val isNaN = value is Double && value.isNaN()
            val fits = when (mapping.match) {
                "null" -> value == null
                "nan" -> isNaN
                "null+nan" -> value == null || isNaN
                "true" -> value == true || value == "true"
                "false" -> value == false || value == "false"
                "empty" -> value == ""
                else -> false
            }
            if (fits) mapping.result else null
        }
    }

    private fun byRegex(regex: JsRegex, value: String, mapping: ValueMapping.Regex): MappingResult? {
        if (!regex.matches(value)) return null
        return mapping.result.copy(text = mapping.result.text?.let { regex.replace(value, it) })
    }
}

/** `parseFloat(text)`: the number a text starts with. */
private fun leadingNumber(text: String): Double {
    val whole = parseNumber(text)
    return if (!whole.isNaN()) whole else NUMBER.find(text)?.value?.trim()?.toDoubleOrNull() ?: Double.NaN
}

private val NUMBER = Regex("""^\s*[-+]?(\d+(\.\d*)?|\.\d+)([eE][-+]?\d+)?""")
