package io.github.yogevm15.grafana.alerts.data

import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.RuleInstance
import io.github.yogevm15.grafana.alerts.RuleSource
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import java.math.BigDecimal
import java.math.MathContext
import java.time.OffsetDateTime
import kotlin.math.abs
import org.json.JSONObject

/** A rule as it was loaded, before silences and what the user just did, with what only its own page needs. */
internal data class LoadedRule(
    val rule: Rule, /** What a data source's rule asks for. */ val query: String? = null, val keepFiringMs: Long = 0, val provenance: String? = null,
    /** Older servers don't say it here. */
    val saysPaused: Boolean = true,
)

/** The answer of `api/prometheus/…/api/v1/rules`, which is the same for Grafana's own rules and those of data sources. */
internal fun parseRuleGroups(json: JSONObject, source: RuleSource): List<LoadedRule> {
    val seen = HashSet<RuleId>()
    return json.obj("data")?.arr("groups")?.objects().orEmpty().flatMap { group ->
        group.arr("rules")?.objects().orEmpty().map { rule -> parseRule(rule, group, source, seen) }
    }
}

private fun parseRule(rule: JSONObject, group: JSONObject, source: RuleSource, seen: MutableSet<RuleId>): LoadedRule {
    val name = rule.text("name").orEmpty()
    val folder = group.text("file").orEmpty()
    val groupName = group.text("name").orEmpty()
    val query = rule.text("query")
    val labels = rule.obj("labels").texts()
    val annotations = rule.obj("annotations").texts()
    val isRecording = rule.text("type") == "recording"
    val instances = rule.arr("alerts")?.objects().orEmpty().map { parseInstance(it, name, folder, labels, source) }
        .sortedWith(compareBy({ it.state }, { it.since ?: Long.MAX_VALUE }))
    val evaluated = epoch(rule.text("lastEvaluation"))
    val state = when {
        rule.optBoolean("isPaused") -> RuleState.PAUSED
        isRecording -> if (rule.text("health") in FAILED) RuleState.ERROR else RuleState.NORMAL
        else -> ruleState(rule.text("state")).let { said ->
            // The state of a rule knows no errors or missing data; those only show elsewhere.
            if (said != RuleState.NORMAL) said
            else if (rule.text("health") in FAILED) RuleState.ERROR
            else instances.firstOrNull()?.state ?: if (rule.text("health") == "nodata") RuleState.NO_DATA else said
        }
    }
    return LoadedRule(
        Rule(
            id = idOf(rule.text("uid"), source, folder, groupName, name, query, labels, seen),
            source = source, name = name, state = state, folder = folder, folderUid = group.text("folderUid") ?: rule.text("folderUid"), group = groupName,
            labels = labels, annotations = annotations, instances = if (state == RuleState.PAUSED) emptyList() else instances,
            since = if (state == RuleState.NORMAL || state == RuleState.PAUSED) null
            else instances.filter { it.state == state }.mapNotNull { it.since }.minOrNull() ?: epoch(rule.text("activeAt")),
            lastEvaluation = evaluated, intervalMs = group.opt("interval").asDouble()?.takeIf { it > 0 }?.let { (it * 1000).toLong() },
            pendingMs = ((rule.opt("duration").asDouble() ?: 0.0) * 1000).toLong(), isRecording = isRecording,
            error = rule.text("lastError"),
        ),
        query = query, keepFiringMs = ((rule.opt("keepFiringFor").asDouble() ?: 0.0) * 1000).toLong(), provenance = rule.text("provenance"),
        saysPaused = !source.isGrafana || rule.has("isPaused"),
    )
}

private fun idOf(
    uid: String?, source: RuleSource, folder: String, group: String, name: String, query: String?, labels: Map<String, String>, seen: MutableSet<RuleId>,
): RuleId {
    if (source.isGrafana && uid != null) return RuleId(source.uid, uid)
    var id = RuleId(source.uid, null, folder, group, name)
    if (!seen.add(id)) {
        // Rules for several speeds of the same thing often share a name.
        id = id.copy(variant = Integer.toHexString((query.orEmpty() + labels.toSortedMap()).hashCode()))
        while (!seen.add(id)) id = id.copy(variant = id.variant + "+")
    }
    return id
}

private fun parseInstance(json: JSONObject, name: String, folder: String, shared: Map<String, String>, source: RuleSource): RuleInstance {
    val state = ruleState(json.text("state"))
    return RuleInstance(
        labels = json.obj("labels").texts().filter { (label, value) ->
            label != "__name__" && shared[label] != value && !(label == ALERT_NAME && value == name) && !(source.isGrafana && label == FOLDER && value == folder)
        },
        state = state, since = epoch(json.text("activeAt")).takeIf { state != RuleState.NORMAL },
        value = valueText(json.text("value"), source.isGrafana), annotations = json.obj("annotations").texts(),
    )
}

internal const val ALERT_NAME = "alertname"
internal const val FOLDER = "grafana_folder"

private val FAILED = setOf("error", "err")

/** Of rules, their instances and their history, such as "firing", "Alerting" or "Alerting (NoData)". */
internal fun ruleState(text: String?): RuleState = when (text?.substringBefore(" (")?.trim()?.lowercase()) {
    "alerting", "firing" -> RuleState.FIRING
    "error" -> RuleState.ERROR
    "pending" -> RuleState.PENDING
    "nodata" -> RuleState.NO_DATA
    "recovering" -> RuleState.RECOVERING
    "paused" -> RuleState.PAUSED
    else -> RuleState.NORMAL
}

private val NAMED_VALUE = Regex("""\w+: (\S+?)(?:,|$)""")

/**
 * "8.12e+02" or "B0: 1e+00, B1: 2e+00" for people. Null for the 0 or 1 of a Grafana rule, which is not what was measured but
 * whether the condition is met.
 */
internal fun valueText(text: String?, isCondition: Boolean): String? {
    val single = text?.toDoubleOrNull()
    if (single != null) return numberText(single).takeIf { !isCondition || single != 0.0 && single != 1.0 }
    if (text == null) return null
    val named = NAMED_VALUE.findAll(text).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
    return named.ifEmpty { null }?.distinct()?.take(3)?.joinToString(", ", transform = ::numberText)
}

/** With as many digits as are worth reading. */
internal fun numberText(value: Double): String {
    if (value.isNaN() || value.isInfinite()) return if (value.isNaN()) "NaN" else if (value > 0) "∞" else "-∞"
    if (value == 0.0) return "0"
    if (abs(value) !in 1e-6..1e15) return "%.3g".format(java.util.Locale.ROOT, value)
    val exact = BigDecimal(value)
    val digits = maxOf(4, exact.precision() - exact.scale())
    return exact.round(MathContext(digits)).stripTrailingZeros().toPlainString()
}

internal fun JSONObject?.texts(): Map<String, String> =
    this?.keys()?.asSequence()?.associateWith { opt(it)?.takeIf { v -> v != JSONObject.NULL }?.toString().orEmpty() }.orEmpty()

/** Null also for the year 1, which stands for never. */
internal fun epoch(text: String?): Long? = text?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }?.takeIf { it > 0 }

private val DURATION = Regex("""([0-9]+(?:\.[0-9]+)?)(ns|us|µs|ms|y|w|d|h|m|s)""")
private val DURATION_MS = mapOf(
    "ns" to 1e-6, "us" to 1e-3, "µs" to 1e-3, "ms" to 1.0, "s" to 1e3, "m" to 60e3, "h" to 3600e3, "d" to 86400e3, "w" to 604800e3, "y" to 31536000e3,
)

/** "1h30m" in ms, or seconds without a unit. */
internal fun durationMs(value: Any?): Long {
    val text = value?.toString().orEmpty()
    // Java also takes the d of "1d" for a part of the number.
    if (text.lastOrNull()?.isDigit() == true) text.toDoubleOrNull()?.let { return (it * 1000).toLong() }
    return DURATION.findAll(text).sumOf { it.groupValues[1].toDouble() * DURATION_MS.getValue(it.groupValues[2]) }.toLong()
}
