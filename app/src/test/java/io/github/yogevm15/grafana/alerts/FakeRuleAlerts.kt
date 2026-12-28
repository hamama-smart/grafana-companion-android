package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.PanelState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.sin

const val MIN = 60_000L

/** One rule with everything there is to say about it, and silences that work. */
class FakeRuleAlerts(
    rule: Rule? = Samples.latency, details: RuleDetails? = Samples.details, silences: List<Silence> = emptyList(), problem: AlertsProblem? = null,
    isLoading: Boolean = false, canSilence: Boolean = true, canPause: Boolean = true, others: List<Rule> = emptyList(), isListed: Boolean = true,
) : AlertsController {
    override val state = MutableStateFlow(
        AlertsState(
            if (isListed) listOfNotNull(rule) + others else null, silences, problem = problem, canSilence = canSilence, canPause = canPause, loadedAt = NOW - 5 * MIN,
        ),
    )
    val own = MutableStateFlow(RuleDetailsState(rule.takeIf { details != null }, details, isLoading, problem))
    override fun rule(id: RuleId): StateFlow<RuleDetailsState> = own

    val calls = ArrayList<String>()
    /** What the next change runs into. */
    var failure: AlertsProblem? = null
    /** Changes wait for this one. */
    var gate: CompletableDeferred<Unit>? = null
    private var next = 1

    override fun refresh() { calls += "refresh" }

    override suspend fun silence(matchers: List<LabelMatcher>, durationMs: Long, comment: String, rule: RuleId?, replaces: String?, startsAt: Long?): AlertsProblem? {
        calls += "silence $matchers ${durationMs / MIN} min \"$comment\"" + (replaces?.let { " replaces $it" } ?: "")
        gate?.await()
        failure?.let { return it }
        val made = Silence("new${next++}", matchers, NOW, NOW + durationMs, "Dana", comment, isActive = true, ruleUid = rule?.uid)
        state.update { it.copy(silences = it.silences.filter { s -> s.id != replaces } + made) }
        return null
    }

    override suspend fun endSilence(id: String): AlertsProblem? {
        calls += "end $id"
        gate?.await()
        failure?.let { return it }
        state.update { it.copy(silences = it.silences.filter { s -> s.id != id }) }
        return null
    }

    override suspend fun setPaused(rule: RuleId, isPaused: Boolean): AlertsProblem? {
        calls += if (isPaused) "pause" else "resume"
        gate?.await()
        failure?.let { return it }
        val change = { r: Rule -> r.copy(state = if (isPaused) RuleState.PAUSED else RuleState.NORMAL, instances = emptyList(), since = null) }
        state.update { s -> s.copy(rules = s.rules?.map { if (it.id == rule) change(it) else it }) }
        own.update { it.copy(rule = it.rule?.let(change)) }
        return null
    }
}

object Samples {
    val grafana = RuleSource(RuleSource.GRAFANA, "Grafana", "grafana")

    fun instance(name: String, state: RuleState, since: Long, value: String, route: String = "/checkout", silencedBy: List<String> = emptyList()) = RuleInstance(
        mapOf("alertname" to "High latency at checkout", "grafana_folder" to "Shop", "instance" to name, "route" to route, "severity" to "critical", "team" to "payments"),
        state, NOW - since, value,
        mapOf(
            "summary" to "95% of requests to $name take longer than half a second",
            "description" to "Customers wait at **$route**. Usually it's the database: look at the [slow queries](https://example.com/slow) first, then at deployments.",
        ), silencedBy,
    )

    val latency = Rule(
        RuleId(RuleSource.GRAFANA, "lat"), grafana, "High latency at checkout", RuleState.FIRING, "Shop", "f1", "latency",
        mapOf("severity" to "critical", "team" to "payments"),
        mapOf(
            "summary" to "95% of requests to {{ \$labels.instance }} take longer than half a second",
            "description" to "Customers wait at **{{ \$labels.route }}**.", "runbook_url" to "https://example.com/runbook",
        ),
        listOf(
            instance("web-2.example.com", RuleState.NORMAL, 9 * HOUR, "0.212"), instance("web-1.example.com", RuleState.FIRING, 12 * MIN, "0.8731"),
            instance("web-3.example.com", RuleState.PENDING, 2 * MIN, "0.561"), instance("web-1.example.com", RuleState.NORMAL, 9 * HOUR, "0.18", "/cart"),
        ),
        since = NOW - 12 * MIN, lastEvaluation = NOW - 20_000, intervalMs = MIN, pendingMs = 5 * MIN,
    )

    private fun line(name: String, base: Double, rise: Double) = Frame(
        null, "A", listOf(
            Field("Time", FieldType.TIME, List(181) { NOW - 3 * HOUR + it * MIN }),
            Field(name, FieldType.NUMBER, List(181) { i -> base + 0.04 * sin(i / 5.0) + 0.02 * sin(i * 1.7) + if (i > 160) rise * minOf(1.0, (i - 160) / 8.0) else if (i in 60..72) rise * 0.9 else 0.0 }, mapOf("instance" to name), FieldConfig(displayNameFromDS = name)),
        ),
    )

    val chart = panel(
        "timeseries", """{"tooltip":{"mode":"multi"}}""",
        """{"defaults":{"unit":"s","thresholds":{"mode":"absolute","steps":[{"color":"transparent","value":null},{"color":"red","value":0.5}]},"color":{"mode":"palette-classic"}}}""",
    )

    fun change(ago: Long, from: String, to: String, state: RuleState, name: String = "web-1.example.com", value: Double = 0.87) = StateChange(
        NOW - ago, from, to, state, mapOf("alertname" to "High latency at checkout", "grafana_folder" to "Shop", "instance" to name, "route" to "/checkout", "team" to "payments", "severity" to "critical"),
        mapOf("A" to value, "C" to if (value > 0.5) 1.0 else 0.0),
    )

    val history = listOf(
        change(2 * MIN, "Normal", "Pending", RuleState.PENDING, "web-3.example.com", 0.561), change(7 * MIN, "Pending", "Alerting", RuleState.FIRING),
        change(12 * MIN, "Normal", "Pending", RuleState.PENDING, value = 0.71), change(100 * MIN, "Alerting", "Normal", RuleState.NORMAL, value = 0.21),
        change(118 * MIN, "Pending", "Alerting", RuleState.FIRING, value = 0.78), change(123 * MIN, "Normal", "Pending", RuleState.PENDING, value = 0.66),
        change(15 * HOUR, "Normal (NoData)", "Normal", RuleState.NORMAL, value = 0.2), change(15 * HOUR + 9 * MIN, "Normal", "Normal (NoData)", RuleState.NORMAL),
        change(27 * HOUR, "Alerting", "Normal (MissingSeries)", RuleState.NORMAL, "web-7.example.com"), change(27 * HOUR, "Alerting", "Normal (MissingSeries)", RuleState.NORMAL, "web-8.example.com"),
        change(28 * HOUR, "Pending", "Alerting", RuleState.FIRING, "web-7.example.com"), change(28 * HOUR, "Pending", "Alerting", RuleState.FIRING, "web-8.example.com"),
    )

    val details = RuleDetails(
        chart, PanelState(listOf(line("web-1.example.com", 0.2, 0.67), line("web-2.example.com", 0.21, 0.0), line("web-3.example.com", 0.26, 0.29)), TimeWindow(NOW - 3 * HOUR, NOW)),
        listOf(
            RuleQuery("A", "Prometheus", "histogram_quantile(0.95, sum by (le, instance, route) (rate(http_request_duration_seconds_bucket{job=\"shop\"}[5m])))"),
            RuleQuery("B", null, "Last value of A"), RuleQuery("C", null, "B is above 0.5", isCondition = true),
        ),
        "C", "NoData", "Error", keepFiringMs = 10 * MIN, updatedAt = NOW - 26 * HOUR, updatedBy = "Noa Levi", contactPoint = "On-call phone", history = history,
        dashboard = RuleDetails.Link("shop", 4, "Shop"), runbookUrl = "https://example.com/runbook",
    )

    /** For all of the rule. */
    val silence = Silence("s1", listOf(LabelMatcher("__alert_rule_uid__", "lat")), NOW - 10 * MIN, NOW + 150 * MIN, "Dana", "Deploying a fix, back in a moment", isActive = true, ruleUid = "lat")
    val silenced = latency.copy(instances = latency.instances.map { it.copy(silencedBy = listOf("s1")) })

    val many = latency.copy(instances = List(1200) { i ->
        instance("web-${i + 1}.example.com", when { i % 40 == 3 -> RuleState.FIRING; i % 55 == 7 -> RuleState.PENDING; i % 130 == 9 -> RuleState.NO_DATA; else -> RuleState.NORMAL }, (i % 90 + 6) * MIN, "${0.2 + i % 60 / 100.0}")
    })

    val broken = latency.copy(
        state = RuleState.ERROR, since = NOW - 2 * HOUR - 5 * MIN, instances = emptyList(),
        error = "failed to execute query A: Post \"http://prometheus:9090/api/v1/query_range\": dial tcp 10.4.0.12:9090: connect: connection refused",
    )
    val failed = details.copy(chartState = PanelState(window = TimeWindow(NOW - 3 * HOUR, NOW), problem = QueryProblem.Failed("connection refused")), isProvisioned = true)

    /** Of a Prometheus, which tells nothing but what the list has. */
    val fromPrometheus = latency.copy(
        id = RuleId("prom", null, "rules.yml", "node", "InstanceDown"), source = RuleSource("prom", "Prometheus", "prometheus"), name = "InstanceDown", folder = "rules.yml", group = "node",
        instances = listOf(latency.instances[1].copy(labels = mapOf("alertname" to "InstanceDown", "instance" to "db-1:9100", "job" to "node", "severity" to "critical"), value = "0", annotations = mapOf("summary" to "db-1:9100 is down"))),
        labels = mapOf("severity" to "critical"), annotations = mapOf("summary" to "{{ \$labels.instance }} is down"), folderUid = null,
    )
}
