package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/** A short instruction the assistant always follows; it can be turned off without deleting it. */
data class Rule(val id: String, val text: String, val enabled: Boolean = true)

fun newRule(text: String = ""): Rule = Rule("r" + UUID.randomUUID().toString().take(12), text)

/** Reads stored rules: a JSON array, or the old format with one rule per line. */
fun parseRules(raw: Any?): List<Rule> = when (raw) {
    is JSONArray -> raw.objects().mapIndexed { i, o ->
        Rule(o.str("id")?.takeIf { it.isNotEmpty() } ?: "rule-$i", o.str("text").orEmpty(), o.opt("enabled") != false)
    }
    is String -> {
        val text = raw.trim()
        val json = if (text.startsWith("[")) try { JSONArray(text) } catch (_: JSONException) { null } else null
        if (json != null) parseRules(json)
        else text.lines().map { it.trim() }.filter { it.isNotEmpty() }.mapIndexed { i, t -> Rule("legacy-$i", t) }
    }
    else -> emptyList()
}

fun cleanRules(rules: List<Rule>): List<Rule> = rules.map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() }

fun rulesToJson(rules: List<Rule>): String =
    rules.toJsonArray { JSONObject().put("id", it.id).put("text", it.text).put("enabled", it.enabled) }.toString()

/** The enabled rules as a Markdown list for the prompt. */
fun rulesForPrompt(rules: List<Rule>): String =
    rules.filter { it.enabled && it.text.isNotBlank() }.joinToString("\n") { "- " + it.text.trim().replace(Regex("\n+"), " ") }
