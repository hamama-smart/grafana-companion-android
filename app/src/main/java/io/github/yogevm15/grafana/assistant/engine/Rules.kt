package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A short instruction the assistant always follows; it can be turned off without deleting it. */
data class Rule(val id: String, val text: String, val enabled: Boolean = true)

fun newRule(text: String = ""): Rule = Rule("r" + UUID.randomUUID().toString().take(12), text)

/** Reads stored rules: a JSON array, or the old format with one rule per line. */
fun parseRules(raw: Any?): List<Rule> = when (raw) {
    is JSONArray -> raw.objects().mapIndexed { i, o ->
        Rule(o.str("id")?.takeIf { it.isNotEmpty() } ?: "rule-$i", o.str("text").orEmpty(), o.opt("enabled") != false)
    }.let { rules ->
        // Lists find a rule by its ID, so one that was copied with it needs another.
        val ids = HashSet<String>()
        rules.map { r -> r.copy(id = generateSequence(r.id) { "$it-copy" }.first(ids::add)) }
    }
    is String -> {
        val text = raw.trim()
        val json = if (text.startsWith("[")) parseArray(text) else null
        if (json != null) parseRules(json)
        else text.lines().map { it.trim() }.filter { it.isNotEmpty() }.mapIndexed { i, t -> Rule("legacy-$i", t) }
    }
    else -> emptyList()
}

fun cleanRules(rules: List<Rule>): List<Rule> = rules.map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() }

fun rulesToJson(rules: List<Rule>): String =
    rules.toJsonArray { JSONObject().put("id", it.id).put("text", it.text).put("enabled", it.enabled) }.toString()

/**
 * Puts the changes from [base] to [mine] into [theirs], which may have been
 * changed in other places meanwhile. A rule deleted here but reworded
 * elsewhere stays.
 */
fun mergeRules(base: List<Rule>, mine: List<Rule>, theirs: List<Rule>): List<Rule> {
    val before = base.associateBy { it.id }
    val after = mine.associateBy { it.id }
    val kept = theirs.mapNotNull { rule ->
        val old = before[rule.id]
        val new = after[rule.id]
        when {
            new != null && new != old -> new
            new == null && old != null && old.text == rule.text -> null
            else -> rule
        }
    }
    val ids = theirs.mapTo(HashSet()) { it.id }
    return kept + mine.filter { it.id !in ids && it != before[it.id] }
}

/** The enabled rules as a Markdown list for the prompt. */
fun rulesForPrompt(rules: List<Rule>): String =
    rules.filter { it.enabled && it.text.isNotBlank() }.joinToString("\n") { "- " + it.text.trim().replace(Regex("\n+"), " ") }
