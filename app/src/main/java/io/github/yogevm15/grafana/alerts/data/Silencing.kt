package io.github.yogevm15.grafana.alerts.data

import io.github.yogevm15.grafana.alerts.LabelMatcher
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleInstance
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.Silence
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.toJsonArray
import io.github.yogevm15.grafana.dashboard.model.text
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/** The label by which Grafana's silences name a rule. */
internal const val RULE_UID = "__alert_rule_uid__"
private const val NAMESPACE = "__alert_rule_namespace_uid__"

/** A matcher that is used many times. */
internal class LabelTest(val matcher: LabelMatcher) {
    private val regex = if (matcher.isRegex) runCatching { Regex(matcher.value) }.getOrNull() else null

    /** As Alertmanager does it: a label that isn't there is empty, and an expression has to match all of it. */
    fun matches(labels: Map<String, String>): Boolean {
        val label = labels[matcher.name].orEmpty()
        return (if (matcher.isRegex) regex?.matches(label) == true else label == matcher.value) == matcher.isEqual
    }
}

/** The answer of `api/alertmanager/…/api/v2/silences`, without those that are over. */
internal fun parseSilences(json: JSONArray): List<Silence> = json.objects().mapNotNull { s ->
    val state = s.obj("status")?.text("state")
    if (state == "expired") return@mapNotNull null
    val matchers = s.arr("matchers")?.objects().orEmpty().map {
        LabelMatcher(it.text("name").orEmpty(), it.text("value").orEmpty(), it.optBoolean("isRegex"), it.optBoolean("isEqual", true))
    }
    Silence(
        s.text("id") ?: return@mapNotNull null, matchers, epoch(s.text("startsAt")) ?: 0, epoch(s.text("endsAt")) ?: return@mapNotNull null,
        s.text("createdBy").orEmpty(), s.text("comment").orEmpty(), isActive = state == "active", isPending = state == "pending", ruleUid = ruleOf(matchers),
    )
}

internal fun ruleOf(matchers: List<LabelMatcher>) = matchers.firstOrNull { it.name == RULE_UID && it.isEqual && !it.isRegex }?.value

internal fun silenceJson(
    matchers: List<LabelMatcher>, startsAt: Long, endsAt: Long, createdBy: String, comment: String, id: String?,
): JSONObject = JSONObject()
    .put("matchers", matchers.toJsonArray { JSONObject().put("name", it.name).put("value", it.value).put("isRegex", it.isRegex).put("isEqual", it.isEqual) })
    .put("startsAt", Instant.ofEpochMilli(startsAt).toString()).put("endsAt", Instant.ofEpochMilli(endsAt).toString())
    .put("createdBy", createdBy).put("comment", comment).also { if (id != null) it.put("id", id) }

/** Which silences keep which instances quiet. */
internal class Silencing(silences: List<Silence>, /** By their labels. */ inhibited: List<Map<String, String>> = emptyList()) {
    private val inhibited = inhibited.groupBy { it[ALERT_NAME] }
    private class Tested(val id: String, val tests: List<LabelTest>)

    private val active = silences.filter { it.isActive && it.matchers.isNotEmpty() }.map { s -> Tested(s.id, s.matchers.map(::LabelTest)) }

    fun applyTo(rule: Rule): Rule {
        if (active.isEmpty() && inhibited.isEmpty() || rule.instances.isEmpty()) return rule
        return rule.copy(instances = rule.instances.map { instance ->
            val labels = allLabels(rule, instance)
            val by = active.filter { s -> s.tests.all { it.matches(labels) } }.map { it.id }
            // The Alertmanager may know more labels, which the data source adds when it sends the alert.
            val isInhibited = inhibited[labels[ALERT_NAME]].orEmpty().any { alert -> labels.all { (name, value) -> name == NAMESPACE || alert[name].orEmpty() == value } }
            if (by.isEmpty() && !isInhibited) instance else instance.copy(silencedBy = by, isInhibited = isInhibited)
        })
    }
}

/** What the alert carries when it's sent. */
internal fun allLabels(rule: Rule, instance: RuleInstance): Map<String, String> = HashMap(rule.labels).apply {
    put(ALERT_NAME, rule.name)
    putAll(instance.labels)
    if (!rule.source.isGrafana) return@apply
    if (FOLDER !in this) put(FOLDER, rule.folder)
    rule.id.uid?.let { put(RULE_UID, it) }
    rule.folderUid?.let { put(NAMESPACE, it) }
    // Grafana sends these under another name, and says which rule it was.
    val name = when (instance.state) { RuleState.NO_DATA -> "DatasourceNoData"; RuleState.ERROR -> "DatasourceError"; else -> return@apply }
    put("rulename", rule.name)
    put(ALERT_NAME, name)
}
