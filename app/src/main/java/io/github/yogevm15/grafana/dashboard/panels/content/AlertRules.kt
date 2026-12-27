package io.github.yogevm15.grafana.dashboard.panels.content

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import java.time.OffsetDateTime
import org.json.JSONObject

/** Worst first. */
internal enum class AlertState { FIRING, ERROR, PENDING, NO_DATA, RECOVERING, NORMAL }

internal fun alertState(text: String?): AlertState = when (text?.substringBefore(" (")?.trim()?.lowercase()) {
    "alerting", "firing" -> AlertState.FIRING
    "error" -> AlertState.ERROR
    "pending" -> AlertState.PENDING
    "nodata" -> AlertState.NO_DATA
    "recovering" -> AlertState.RECOVERING
    else -> AlertState.NORMAL
}

internal class AlertInstance(val state: AlertState, val labels: Map<String, String>, val since: Long?) {
    /** Without those that all instances of a rule share anyway. */
    val ownLabels: Map<String, String> get() = labels.filterKeys { it !in SHARED && !it.startsWith("__") }

    private companion object { val SHARED = setOf("alertname", "grafana_folder", "rulename") }
}

internal class AlertRule(
    val uid: String?, val name: String, val state: AlertState, val folder: String?, val folderUid: String?, val labels: Map<String,
    String>, val annotations: Map<String, String>,
    val instances: List<AlertInstance>,
) {
    val since: Long? get() = instances.filter { it.state != AlertState.NORMAL }.mapNotNull { it.since }.minOrNull()
    val severity: String? get() = labels["severity"] ?: instances.firstNotNullOfOrNull { it.labels["severity"] }

    fun with(instances: List<AlertInstance>) = AlertRule(uid, name, state, folder, folderUid, labels, annotations, instances)
}

/** Reads the answer of `api/prometheus/…/api/v1/rules`. Recording rules are left out. */
internal fun parseRules(json: JSONObject): List<AlertRule> = json.obj("data")?.arr("groups")?.objects().orEmpty().flatMap { group ->
    group.arr("rules")?.objects().orEmpty().filter { it.text("type") != "recording" }.map { rule ->
        AlertRule(
            rule.text("uid"), rule.text("name").orEmpty(), alertState(rule.text("state")), group.text("file"), group.text("folderUid"),
            rule.obj("labels").texts(), rule.obj("annotations").texts(),
            rule.arr("alerts")?.objects().orEmpty().map { AlertInstance(
                alertState(it.text("state")), it.obj("labels").texts(), epoch(it.text("activeAt")),
            ) },
        )
    }
}

private fun JSONObject?.texts(): Map<String, String> = this?.keys()?.asSequence()?.associateWith { opt(it)?.toString().orEmpty() }.orEmpty()

/** Null also for the year 1, which stands for never. */
internal fun epoch(text: String?): Long? = text?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }?.takeIf { it > 0 }

internal class AlertListOptions(json: JSONObject, fill: (String) -> String) {
    val isStat = json.text("viewMode") == "stat"
    val groupBy = if (json.text("groupMode") == "custom") json.arr("groupBy")?.strings().orEmpty() else emptyList()
    val maxItems = (json.opt("maxItems").asDouble()?.toInt() ?: 20).coerceIn(1, 1000)
    /** 1 name, 2 name backwards, 3 importance, 4 oldest first, 5 newest first. */
    val sortOrder = json.opt("sortOrder").asDouble()?.toInt() ?: 1
    val onlyThisDashboard = json.optBoolean("dashboardAlerts")
    val name = json.text("alertName")?.let(fill).orEmpty()
    val folderUid = json.obj("folder")?.text("uid")
    val labelFilter = parseMatchers(json.text("alertInstanceLabelFilter")?.let(fill).orEmpty())
    /** The name of a data source with rules of its own. */
    val dataSource = json.text("datasource")?.takeIf { it != "-- Grafana --" && it != "grafana" }
    val showInstances = json.optBoolean("showInstances")
    val showInactive = json.optBoolean("showInactiveAlerts")
    val states: Set<AlertState> = json.obj("stateFilter").let { f ->
        fun isOn(key: String, default: Boolean) = f?.optBoolean(key, default) ?: default
        buildSet {
            if (isOn("firing", true)) add(AlertState.FIRING)
            if (isOn("pending", true)) add(AlertState.PENDING)
            if (isOn("recovering", true)) add(AlertState.RECOVERING)
            if (isOn("noData", false)) add(AlertState.NO_DATA)
            if (isOn("normal", false) || isOn("inactive", false)) add(AlertState.NORMAL)
            if (isOn("error", true)) add(AlertState.ERROR)
        }
    }
}

internal class LabelMatcher(val name: String, val operator: String, val value: String) {
    private val regex = if (operator.endsWith("~") || operator == "=~") runCatching { Regex(value) }.getOrNull() else null

    fun matches(labels: Map<String, String>): Boolean {
        val label = labels[name].orEmpty()
        return when (operator) {
            "=" -> label == value
            "!=" -> label != value
            "=~" -> regex?.matches(label) == true
            else -> regex?.matches(label) != true
        }
    }
}

private val MATCHER = Regex("([a-zA-Z_][\\w.]*)\\s*(=~|!~|!=|=)\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^,}\\s]+))")

/** Such as `{severity="critical", team=~"a|b"}`, also without the braces. */
internal fun parseMatchers(text: String): List<LabelMatcher> = MATCHER.findAll(text).map { m ->
    LabelMatcher(
        m.groupValues[1], m.groupValues[2], m.groupValues[3].replace("\\\"", "\"").replace("\\\\", "\\").ifEmpty { m.groupValues[4] },
    )
}.toList()

private val HIDDEN_STATES = setOf(AlertState.ERROR, AlertState.NO_DATA)

/** The rules the panel is about, with only the instances it is about, in its order. */
internal fun filterRules(rules: List<AlertRule>, options: AlertListOptions, dashboardUid: String?): List<AlertRule> {
    val kept = rules.mapNotNull { rule ->
        // The state of a rule knows no errors or missing data; those only show in its instances.
        val isShown = rule.state in options.states ||
            rule.state == AlertState.NORMAL && rule.instances.any { it.state in options.states && it.state in HIDDEN_STATES }
        if (!isShown) return@mapNotNull null
        if (options.onlyThisDashboard && (dashboardUid == null || rule.annotations["__dashboardUid__"] != dashboardUid)) return@mapNotNull null
        if (options.name.isNotEmpty() && !rule.name.contains(options.name, ignoreCase = true)) return@mapNotNull null
        if (options.folderUid != null && rule.folderUid != options.folderUid) return@mapNotNull null
        val instances = rule.instances.filter { i -> i.state in options.states && options.labelFilter.all { it.matches(i.labels) } }
        rule.with(instances).takeIf { instances.isNotEmpty() || rule.state == AlertState.NORMAL && options.showInactive && options.labelFilter.isEmpty() }
    }
    val byName = kept.sortedBy { it.name.lowercase() }
    return when (options.sortOrder) {
        2 -> byName.reversed()
        3 -> byName.sortedBy { it.shownState }
        4 -> byName.sortedBy { it.since ?: Long.MAX_VALUE }
        5 -> byName.sortedByDescending { it.since ?: Long.MAX_VALUE }
        else -> byName
    }
}

/** The rule's own state, or that of its worst instance when the rule itself is fine. */
internal val AlertRule.shownState: AlertState get() = if (state == AlertState.NORMAL) instances.minOfOrNull { it.state } ?: state else state

/** Instances with the same values of [groupBy]; those without all of them come last, under no name. */
internal fun groupInstances(
    rules: List<AlertRule>, groupBy: List<String>,
): List<Pair<Map<String, String>, List<Pair<AlertRule, AlertInstance>>>> =
    rules.flatMap { rule -> rule.instances.map { rule to it } }
        .groupBy { (_, i) -> if (groupBy.all { !i.labels[it].isNullOrEmpty() }) groupBy.associateWith { i.labels.getValue(it) } else emptyMap() }
        .toList().sortedBy { it.first.isEmpty() }
