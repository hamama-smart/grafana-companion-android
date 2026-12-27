package io.github.yogevm15.grafana.alerts.data

import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.StateChange
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONArray
import org.json.JSONObject

/** One of the queries and expressions of a rule. */
internal class RuleNode(val refId: String, val dataSource: String, /** How far back it looks. */ val rangeMs: Long, val model: JSONObject) {
    val isExpression: Boolean get() = dataSource == EXPRESSION || dataSource == OLD_EXPRESSION

    private companion object {
        const val EXPRESSION = "__expr__"
        const val OLD_EXPRESSION = "-100"
    }
}

/** A rule of Grafana as it was written. */
internal class Definition(
    val uid: String, val title: String, val nodes: List<RuleNode>, val condition: String?, val isPaused: Boolean,
    val folderUid: String?, val folder: String?, val group: String?,
    val noDataState: String?, val errorState: String?, val keepFiringMs: Long, val pendingMs: Long,
    val updatedAt: Long?, val updatedBy: String?, val contactPoint: String?,
    val provenance: String?, /** By which annotations of older servers know the rule. */ val number: Long?,
) {
    companion object {
        /** As the ruler API writes it: Grafana's part is apart from what Prometheus knows too. */
        fun ofRuler(json: JSONObject, folder: String? = null, group: String? = null): Definition? {
            val own = json.obj("grafana_alert") ?: return null
            return Definition(
                uid = own.text("uid") ?: return null, title = own.text("title").orEmpty(), nodes = nodes(own.arr("data")),
                condition = own.obj("record")?.text("from") ?: own.text("condition"),
                isPaused = own.optBoolean("is_paused"), folderUid = own.text("namespace_uid"), folder = folder, group = group ?: own.text("rule_group"),
                noDataState = own.text("no_data_state"), errorState = own.text("exec_err_state"), keepFiringMs = durationMs(json.text("keep_firing_for")),
                pendingMs = durationMs(json.text("for")), updatedAt = epoch(own.text("updated")), updatedBy = own.obj("updated_by")?.text("name"),
                contactPoint = own.obj("notification_settings")?.text("receiver"), provenance = own.text("provenance"), number = own.opt("id").asDouble()?.toLong(),
            )
        }

        fun ofProvisioning(json: JSONObject): Definition? = Definition(
            uid = json.text("uid") ?: return null, title = json.text("title").orEmpty(), nodes = nodes(json.arr("data")),
            condition = json.obj("record")?.text("from") ?: json.text("condition"),
            isPaused = json.optBoolean("isPaused"), folderUid = json.text("folderUID"), folder = null, group = json.text("ruleGroup"),
            noDataState = json.text("noDataState"), errorState = json.text("execErrState"), keepFiringMs = durationMs(json.text("keep_firing_for")),
            pendingMs = durationMs(json.text("for")), updatedAt = epoch(json.text("updated")), updatedBy = null,
            contactPoint = json.obj("notification_settings")?.text("receiver"), provenance = json.text("provenance"), number = json.opt("id").asDouble()?.toLong(),
        )

        /** All rules of the ruler's listing, `{"folder": [{"name": "group", "rules": […]}]}`. */
        fun ofListing(json: JSONObject): List<Definition> = json.keys().asSequence().toList().flatMap { folder ->
            json.arr(folder)?.objects().orEmpty().flatMap { group ->
                group.arr("rules")?.objects().orEmpty().mapNotNull { ofRuler(it, folder, group.text("name")) }
            }
        }

        private fun nodes(data: JSONArray?) = data?.objects().orEmpty().mapNotNull { q ->
            val model = q.obj("model") ?: JSONObject()
            val range = q.obj("relativeTimeRange")
            val span = ((range?.opt("from").asDouble() ?: 0.0) - (range?.opt("to").asDouble() ?: 0.0)).coerceAtLeast(0.0)
            RuleNode(q.text("refId") ?: model.text("refId") ?: return@mapNotNull null, q.text("datasourceUid").orEmpty(), (span * 1000).toLong(), model)
        }
    }
}

/**
 * The answer of `api/v1/rules/history`, newest first. It's written in one of two ways, by where the server keeps it.
 * Null when its times can't be right, as in Grafana 9.
 */
internal fun parseHistory(json: JSONObject, now: Long): List<StateChange>? {
    val fields = json.obj("schema")?.arr("fields")?.objects().orEmpty().map { it.text("name") }
    val columns = json.obj("data")?.arr("values") ?: return emptyList()
    fun column(name: String) = fields.indexOf(name).takeIf { it >= 0 }?.let { columns.optJSONArray(it) }
    val times = column("time") ?: return emptyList()
    val lines = column("line")
    val texts = column("text")
    val before = column("prev")
    val after = column("next")
    val data = column("data")
    val changes = (0 until times.length()).mapNotNull { i ->
        val time = plausibleTime(times.opt(i).asDouble() ?: return@mapNotNull null, now) ?: return null
        if (lines == null) change(time, before?.optString(i), after?.optString(i), labelsIn(texts?.optString(i).orEmpty()), data?.opt(i).asObject()?.obj("values"))
        else lines.opt(i).asObject()?.let { change(time, it.text("previous"), it.text("current"), it.obj("labels").texts(), it.obj("values")) }
    }
    return changes.sortedByDescending { it.time }
}

/** The answer of `api/annotations`, for one rule: older servers send those of others along. */
internal fun parseAlertAnnotations(json: JSONArray, uid: String?, number: Long?): List<StateChange> = json.objects().filter { a ->
    a.text("newState") != null && (if (a.text("alertUID") != null) a.text("alertUID") == uid else number == null || a.opt("alertId").asDouble()?.toLong() == number)
}.mapNotNull { a ->
    change(a.opt("time").asDouble()?.toLong() ?: return@mapNotNull null, a.text("prevState"), a.text("newState"),
        labelsIn(a.text("text").orEmpty()), a.obj("data")?.obj("values"))
}.sortedByDescending { it.time }

private fun change(time: Long, from: String?, to: String?, labels: Map<String, String>, values: JSONObject?): StateChange {
    val numbers = values?.keys()?.asSequence()?.mapNotNull { key -> values.opt(key).asDouble()?.let { key to it } }?.toMap().orEmpty()
    // "Alerting (NoData)" is an alert, but because of what's missing.
    val state = when {
        to.orEmpty().contains("(NoData)") -> RuleState.NO_DATA
        to.orEmpty().contains("(Error)") -> RuleState.ERROR
        else -> ruleState(to)
    }
    return StateChange(time, from.orEmpty(), to.orEmpty(), state, labels.filterKeys { it != ALERT_NAME && it != FOLDER && !it.startsWith("__") }, numbers)
}

private fun Any?.asObject(): JSONObject? = this as? JSONObject ?: (this as? String)?.let(::parseObject)

private const val YEAR = 365L * 86400_000

/** In ms, µs or ns: which one it is shows in how far away it would be. */
internal fun plausibleTime(value: Double, now: Long): Long? =
    listOf(1.0, 1e3, 1e6).map { (value / it).toLong() }.firstOrNull { it in now - 20 * YEAR..now + YEAR }

private val LABEL_LIST = Regex("""\{([^{}]*)\}(?= - |$)""")
private val NEXT_LABEL = Regex(""", (?=[A-Za-z_][A-Za-z0-9_.:-]*=)""")

/** From "Title {instance=a, job=b} - B=1.0". */
internal fun labelsIn(text: String): Map<String, String> {
    val list = LABEL_LIST.find(text)?.groupValues?.get(1)?.ifBlank { null } ?: return emptyMap()
    return list.split(NEXT_LABEL).filter { '=' in it }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
}
