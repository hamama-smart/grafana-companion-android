package io.github.yogevm15.grafana.dashboard.field

import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.ValueMapping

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
            val numbers = mapping.results.entries.mapNotNull { (key, result) -> key.toDoubleOrNull()?.takeIf { jsText(it) == key }?.let { it to result } }.toMap()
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
        is ValueMapping.Regex -> jsRegex(mapping.pattern)?.let { regex -> { value -> if (value is String) byRegex(regex, value, mapping) else null } }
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
        if (!regex.regex.containsMatchIn(value)) return null
        return mapping.result.copy(text = mapping.result.text?.let { regex.replace(value, it) })
    }
}

/** `parseFloat(text)`: the number a text starts with. */
private fun leadingNumber(text: String): Double {
    val whole = parseNumber(text)
    return if (!whole.isNaN()) whole else NUMBER.find(text)?.value?.trim()?.toDoubleOrNull() ?: Double.NaN
}

private val NUMBER = Regex("""^\s*[-+]?(\d+(\.\d*)?|\.\d+)([eE][-+]?\d+)?""")

/** A regular expression as dashboards write it, "/a.*b/i", or a plain one that has to fit all of the text. */
internal class JsRegex(val regex: Regex, private val isGlobal: Boolean) {
    fun matches(text: String): Boolean = regex.containsMatchIn(text)

    /** `text.replace(regex, with)` with its $1, $& and $<name>. */
    fun replace(text: String, with: String): String {
        if ('$' !in with) return if (isGlobal) regex.replace(text) { with } else regex.find(text)?.let { text.replaceRange(it.range, with) } ?: text
        val matches = if (isGlobal) regex.findAll(text) else listOfNotNull(regex.find(text)).asSequence()
        return buildString {
            var done = 0
            for (match in matches) {
                append(text, done, match.range.first)
                append(REFERENCE.replace(with) { filled(it.value, match) })
                done = match.range.last + 1
            }
            append(text, done, text.length)
        }
    }

    private fun filled(reference: String, match: MatchResult): String = when {
        reference == "$$" -> "$"
        reference == "$&" -> match.value
        reference[1] == '<' -> runCatching { match.groups[reference.substring(2, reference.length - 1)]?.value }.getOrNull().orEmpty()
        else -> {
            // $12 is the second digit after $1 when there are fewer than twelve groups.
            val digits = reference.drop(1)
            val n = digits.toInt()
            val first = digits.take(1).toInt()
            when {
                n in 1 until match.groups.size -> match.groups[n]?.value.orEmpty()
                digits.length == 2 && first in 1 until match.groups.size -> match.groups[first]?.value.orEmpty() + digits[1]
                else -> reference
            }
        }
    }

    private companion object {
        val REFERENCE = Regex("""\$(\$|&|<[^>]*>|\d{1,2})""")
    }
}

/** Reads what Grafana's `stringToJsRegex` reads; null when it's not a regular expression. */
internal fun jsRegex(pattern: String): JsRegex? {
    if (!pattern.startsWith("/")) return compiled("^$pattern$", "")
    val end = pattern.lastIndexOf('/')
    val flags = pattern.substring(end + 1)
    return if (end < 1 || flags.any { it !in "gimsuy" }) null else compiled(pattern.substring(1, end), flags)
}

private fun compiled(pattern: String, flags: String): JsRegex? = runCatching {
    val options = buildSet {
        if ('i' in flags) add(RegexOption.IGNORE_CASE)
        if ('m' in flags) add(RegexOption.MULTILINE)
        if ('s' in flags) add(RegexOption.DOT_MATCHES_ALL)
    }
    JsRegex(Regex(portable(pattern), options), 'g' in flags)
}.getOrNull()

/** JavaScript takes some brackets as plain characters that Java, or Android, wants escaped. */
internal fun portable(pattern: String): String {
    if (pattern.none { it == '{' || it == '}' || it == '[' || it == ']' }) return pattern
    return buildString(pattern.length + 8) {
        var i = 0
        var isInClass = false
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' && i + 1 < pattern.length -> append(c).append(pattern[++i])
                isInClass -> {
                    if (c == ']') isInClass = false
                    if (c == '[' || c == '&') append('\\')
                    append(c)
                }
                c == '[' -> {
                    append(c)
                    isInClass = true
                    if (pattern.getOrNull(i + 1) == '^') append(pattern[++i])
                }
                c == '{' -> {
                    val end = pattern.indexOf('}', i)
                    val isCount = i > 0 && end > i + 1 && pattern[i + 1].isDigit() && (i + 1 until end).all { pattern[it].isDigit() || pattern[it] == ',' }
                    if (isCount) {
                        append(pattern, i, end + 1)
                        i = end
                    } else {
                        append("\\{")
                    }
                }
                c == '}' || c == ']' -> append('\\').append(c)
                else -> append(c)
            }
            i++
        }
    }
}
