package io.github.yogevm15.grafana.dashboard.vars

import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * A regular expression as people write it in Grafana: for JavaScript, and either
 * "/…/flags" or a text that is put between ^ and $.
 */
internal class JsRegex private constructor(private val pattern: Pattern, private val isGlobal: Boolean, private val names: Set<String>) {
    class Match(val text: String, /** Without the whole match. */ val groups: List<String?>, val named: Map<String, String?>)

    fun matches(text: String): Boolean = pattern.matcher(text).find()

    /** The first match, or all of them with the flag "g". */
    fun find(text: String): List<Match> {
        val matcher = pattern.matcher(text)
        val found = mutableListOf<Match>()
        while (matcher.find()) {
            found += matcher.toMatch()
            if (!isGlobal || matcher.group().isEmpty()) break
        }
        return found
    }

    private fun Matcher.toMatch() = Match(group(), (1..groupCount()).map { group(it) }, names.associateWith { group(it) })

    companion object {
        private val DELIMITED = Regex("^/(.*?)/(g?i?m?y?s?)$")

        /** @throws PatternSyntaxException when it's not a regular expression */
        fun parse(text: String): JsRegex {
            if (!text.startsWith("/")) return compile("^$text$", "")
            val (body, flags) = DELIMITED.find(text)?.destructured ?: throw PatternSyntaxException("Not a valid regular expression", text, -1)
            return compile(body, flags)
        }

        private fun compile(body: String, flags: String): JsRegex {
            val names = mutableSetOf<String>()
            var options = 0
            if ('i' in flags) options = options or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
            if ('m' in flags) options = options or Pattern.MULTILINE
            if ('s' in flags) options = options or Pattern.DOTALL
            return JsRegex(Pattern.compile(translate(body, names), options), 'g' in flags, names)
        }

        private val QUANTIFIER = Regex("\\{\\d+(,\\d*)?\\}")
        private val NAMED = Regex("\\(\\?<([A-Za-z_$][A-Za-z0-9_$]*)>")
        private val PLAIN_NAME = Regex("[A-Za-z][A-Za-z0-9]*")

        /** JavaScript takes a lone `{`, `}`, `]` or a `[` inside brackets as they are. Java and Android don't. */
        private fun translate(js: String, names: MutableSet<String>): String = buildString(js.length + 8) {
            var i = 0
            var inBrackets = false
            while (i < js.length) {
                val c = js[i]
                when {
                    c == '\\' && i + 1 < js.length -> append(c).append(js[++i])
                    inBrackets -> when (c) {
                        ']' -> { inBrackets = false; append(c) }
                        '[', '&' -> append('\\').append(c)
                        else -> append(c)
                    }
                    js.startsWith("[^]", i) -> { append("[\\s\\S]"); i += 2 }
                    js.startsWith("[]", i) -> { append("(?!)"); i++ }
                    c == '[' -> { inBrackets = true; append(c); if (js.getOrNull(i + 1) == '^') append(js[++i]) }
                    c == '{' -> QUANTIFIER.matchAt(js, i)?.takeIf { i > 0 }?.let { append(it.value); i = it.range.last } ?: append("\\{")
                    c == '}' || c == ']' -> append('\\').append(c)
                    c == '(' -> NAMED.matchAt(js, i)?.let {
                        val name = it.groupValues[1]
                        // Only names that Java allows can be asked for; the others are kept as plain groups.
                        if (PLAIN_NAME.matches(name) && names.add(name)) append(it.value) else append('(')
                        i = it.range.last
                    } ?: append(c)
                    else -> append(c)
                }
                i++
            }
        }
    }
}
