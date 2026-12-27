package io.github.yogevm15.grafana.alerts.ui.list

import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleState
import java.text.Normalizer

/** What a rule counts as in the list: its state, except that a silenced one is already taken care of. Worst first. */
enum class RuleStatus {
    FIRING, ERROR, PENDING, NO_DATA, RECOVERING, SILENCED, NORMAL, PAUSED;

    /** Whether someone should have a look. */
    val isProblem: Boolean get() = this < SILENCED
}

val Rule.status: RuleStatus
    get() = when (state) {
        RuleState.FIRING -> if (isSilenced) RuleStatus.SILENCED else RuleStatus.FIRING
        RuleState.ERROR -> if (isSilenced) RuleStatus.SILENCED else RuleStatus.ERROR
        RuleState.PENDING -> RuleStatus.PENDING
        RuleState.NO_DATA -> if (isSilenced) RuleStatus.SILENCED else RuleStatus.NO_DATA
        RuleState.RECOVERING -> RuleStatus.RECOVERING
        RuleState.NORMAL -> if (error == null) RuleStatus.NORMAL else RuleStatus.ERROR
        RuleState.PAUSED -> RuleStatus.PAUSED
    }

/** What was typed: plain words, and Grafana's search words such as `state:firing` or `label:team=ops`. */
class RuleSearch(text: String) {
    private val terms = termsOf(text)
    private val words = terms.filter { it.key == null }.map { folded(it.value) }
    // Several values of one kind widen the search, different kinds narrow it down.
    private val byKey = terms.filter { it.key != null && it.key != "label" }.groupBy({ it.key!! }, { it.value })
    private val labels = terms.filter { it.key == "label" }.mapNotNull { LabelTerm.of(it.value) }
        .groupBy { if (it.isPlain) it.name else null }

    val isEmpty: Boolean get() = terms.isEmpty()

    fun matches(rule: Rule): Boolean =
        byKey.all { (key, values) -> values.any { matches(rule, key, it) } } &&
            labels.all { (name, terms) -> if (name == null) terms.all { it.matches(rule) } else terms.any { it.matches(rule) } } &&
            words.all { word -> rule.texts().any { word in folded(it) } }

    private fun Rule.texts(): Sequence<String> = sequence {
        yield(name)
        yield(folder)
        yield(group)
        val all = sequenceOf(labels) + instances.asSequence().map { it.labels }
        all.forEach { set -> set.forEach { (name, value) -> if (!name.startsWith("__")) yield("$name=$value") } }
    }

    private fun matches(rule: Rule, key: String, value: String): Boolean = when (key) {
        "state" -> statesOf(value).any { it == rule.status || rule.state.isLoud && it.name == rule.state.name }
        "health" -> when {
            "error".startsWith(value, true) -> rule.state == RuleState.ERROR || rule.error != null
            "nodata".startsWith(value, true) || value.equals("no_data", true) -> rule.state == RuleState.NO_DATA
            "ok".startsWith(value, true) -> rule.error == null && rule.state != RuleState.ERROR && rule.state != RuleState.NO_DATA
            else -> false
        }
        "type" -> if (rule.isRecording) "recording".startsWith(value, true) else "alerting".startsWith(value, true)
        "folder", "namespace" -> rule.folder.contains(value, true)
        "group" -> rule.group.contains(value, true)
        "rule" -> rule.name.contains(value, true)
        "datasource" -> rule.source.name.contains(value, true) || rule.source.uid.equals(value, true)
        "severity" -> rule.severity.equals(value, true)
        "dashboard" -> rule.annotations["__dashboardUid__"] == value
        else -> false
    }

    /** [key] is null for a plain word. [raw] is how it was typed. */
    internal class Term(val key: String?, val value: String, val raw: String)

    /** `team=ops`, `team!=ops`, `team=~"a|b"`, or just `team` when it only has to be there. */
    private class LabelTerm(val name: String, private val operator: String, private val value: String) {
        private val regex = if (operator.endsWith("~")) runCatching { Regex(value) }.getOrNull() else null
        val isPlain get() = operator == "="

        fun matches(rule: Rule): Boolean =
            if (rule.instances.isEmpty()) matches(rule.labels) else rule.instances.any { matches(rule.labels + it.labels) }

        private fun matches(labels: Map<String, String>): Boolean {
            val label = labels[name]
            return when (operator) {
                "" -> label != null
                "=" -> label.orEmpty() == value
                "!=" -> label.orEmpty() != value
                // A pattern that is still being typed may not be valid yet.
                "=~" -> regex == null || regex.matches(label.orEmpty())
                else -> regex == null || !regex.matches(label.orEmpty())
            }
        }

        companion object {
            private val PATTERN = Regex("([^=!~]+)(?:(=~|!~|!=|=)(.*))?", RegexOption.DOT_MATCHES_ALL)

            fun of(text: String): LabelTerm? = PATTERN.matchEntire(text)?.destructured?.let { (name, operator, value) ->
                LabelTerm(name.trim(), operator, value.trim())
            }
        }
    }

    companion object {
        private val MARKS = Regex("\\p{Mn}+")

        /** In lower case and without accents or vowel points, as in the search for dashboards. */
        private fun folded(text: String): String =
            if (text.all { it.code < 128 }) text.lowercase() else Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase()

        private val KEYS = setOf(
            "state", "health", "type", "label", "folder", "namespace", "group", "rule", "datasource", "severity", "dashboard",
        )

        /** Also half a word, as it is being typed. */
        internal fun statesOf(value: String): Set<RuleStatus> = when (val text = value.lowercase().replace("_", "")) {
            "alerting" -> setOf(RuleStatus.FIRING)
            "inactive", "ok" -> setOf(RuleStatus.NORMAL)
            else -> RuleStatus.entries.filter { it.name.lowercase().replace("_", "").startsWith(text) }.toSet()
        }

        /** Splits at spaces that aren't in quotes. */
        internal fun termsOf(text: String): List<Term> {
            val terms = mutableListOf<Term>()
            val value = StringBuilder()
            var key: String? = null
            var start = 0
            var isQuoted = false
            var hadQuotes = false
            fun finish(end: Int) {
                if (value.isNotEmpty()) terms += Term(key, value.toString(), text.substring(start, end))
                value.clear()
                key = null
                hadQuotes = false
            }
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '\\' && isQuoted && i + 1 < text.length -> value.append(text[++i])
                    c == '"' -> {
                        isQuoted = !isQuoted
                        hadQuotes = true
                    }
                    c.isWhitespace() && !isQuoted -> {
                        finish(i)
                        start = i + 1
                    }
                    c == ':' && key == null && !hadQuotes && value.toString().lowercase() in KEYS -> {
                        key = value.toString().lowercase()
                        value.clear()
                    }
                    else -> value.append(c)
                }
                i++
            }
            finish(text.length)
            return terms
        }
    }
}
