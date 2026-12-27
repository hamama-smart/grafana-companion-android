package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.times
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

private const val MINUTE = 60_000L
private const val DAY = 24 * HOUR

private val GRAFANA = RuleSource(RuleSource.GRAFANA, "Grafana", "grafana")
private val MIMIR = RuleSource("mimir", "Mimir EU", "prometheus")

/** A company's alert rules on an ordinary, slightly bad day. */
object SampleAlerts {
    private fun instance(state: RuleState, vararg labels: Pair<String, String>, sinceMs: Long = 0, value: String? = null, silence: String? = null, summary: String? = null) =
        RuleInstance(mapOf(*labels), state, (NOW - sinceMs).takeIf { sinceMs > 0 }, value, summary?.let { mapOf("summary" to it) }.orEmpty(), listOfNotNull(silence))

    private fun rule(
        uid: String, name: String, folder: String, group: String, state: RuleState, vararg instances: RuleInstance, severity: String? = null, summary: String? = null,
        sinceMs: Long = 0, pendingMs: Long = 5 * MINUTE, isRecording: Boolean = false, error: String? = null, source: RuleSource = GRAFANA,
        labels: Map<String, String> = emptyMap(), annotations: Map<String, String> = emptyMap(),
    ) = Rule(
        if (source.isGrafana) RuleId(source.uid, uid) else RuleId(source.uid, null, folder, group, name), source, name, state, folder,
        folder.lowercase().replace(' ', '-').takeIf { source.isGrafana }, group, labels + listOfNotNull(severity?.let { "severity" to it }),
        annotations + listOfNotNull(summary?.let { "summary" to it }), instances.asList(), (NOW - sinceMs).takeIf { sinceMs > 0 },
        lastEvaluation = (NOW - 20_000).takeIf { state != RuleState.PAUSED }, intervalMs = MINUTE, pendingMs, isRecording, error,
        canBeSilenced = source.isGrafana && !isRecording, canBePaused = source.isGrafana && uid != "backup",
    )

    val latency = rule(
        "latency", "Checkout latency above 500 ms", "Shop", "slo", RuleState.FIRING,
        instance(RuleState.FIRING, "service" to "checkout", "region" to "eu-west-1", sinceMs = 34 * MINUTE, value = "812", summary = "Checkout takes 812 ms in eu-west-1"),
        instance(RuleState.FIRING, "service" to "checkout", "region" to "us-east-1", sinceMs = 12 * MINUTE, value = "566", silence = "s-deploy", summary = "Checkout takes 566 ms in us-east-1"),
        instance(RuleState.PENDING, "service" to "checkout", "region" to "ap-south-1", sinceMs = 2 * MINUTE, value = "507", summary = "Checkout takes 507 ms in ap-south-1"),
        instance(RuleState.NORMAL, "service" to "checkout", "region" to "sa-east-1", value = "214"),
        severity = "critical", sinceMs = 34 * MINUTE, summary = "Customers wait too long at the checkout", labels = mapOf("team" to "payments"),
        annotations = mapOf(
            "description" to "The 99th percentile of checkout requests is above the target of **500 ms**. Orders are lost when this lasts.",
            "runbook_url" to "https://runbooks.example.com/checkout-latency", "__dashboardUid__" to "shop", "__panelId__" to "4",
        ),
    )

    val rules: List<Rule> = listOf(
        latency,
        rule(
            "errors", "Error budget burns too fast", "Shop", "slo", RuleState.PENDING,
            instance(RuleState.PENDING, "service" to "search", sinceMs = 3 * MINUTE, value = "14.4"), severity = "warning", sinceMs = 3 * MINUTE, pendingMs = 15 * MINUTE,
            summary = "2 % of the monthly budget went in an hour", labels = mapOf("team" to "search"),
        ),
        rule("orders", "No orders for 10 minutes", "Shop", "business", RuleState.NORMAL, instance(RuleState.NORMAL, "country" to "DE", value = "41"), instance(RuleState.NORMAL, "country" to "FR", value = "28"), severity = "critical"),
        rule("conversion", "shop:conversion:rate1h", "Shop", "business", RuleState.NORMAL, isRecording = true, pendingMs = 0),
        rule(
            "disk", "Disk almost full", "Infrastructure", "nodes", RuleState.FIRING,
            *List(23) { i ->
                instance(
                    if (i < 5) RuleState.FIRING else RuleState.NORMAL, "instance" to "node-${i + 1}.example.com:9100", "mountpoint" to if (i % 3 == 0) "/var/lib/postgresql/data" else "/",
                    sinceMs = if (i < 5) (i + 1) * 3 * HOUR else 0, value = "%.1f".format(java.util.Locale.ROOT, 97.4 - i * 2.3), silence = "s-disk".takeIf { i < 5 },
                )
            }.toTypedArray(),
            severity = "warning", sinceMs = 15 * HOUR, summary = "Less than 10 % left", labels = mapOf("team" to "platform"),
        ),
        rule(
            "memory", "Memory pressure", "Infrastructure", "nodes", RuleState.RECOVERING,
            instance(RuleState.RECOVERING, "instance" to "node-7.example.com:9100", sinceMs = 6 * MINUTE, value = "88"), severity = "warning", sinceMs = 50 * MINUTE,
        ),
        rule(
            "certificates", "Certificate expires in less than two weeks", "Infrastructure", "hourly", RuleState.ERROR, instance(RuleState.ERROR, sinceMs = 2 * HOUR), sinceMs = 2 * HOUR, severity = "warning",
            error = "failed to execute query A: Post \"https://prometheus.example.com/api/v1/query_range\": dial tcp 10.0.3.17:443: connect: connection refused",
        ),
        rule("backup", "Nightly backup is missing", "Infrastructure", "hourly", RuleState.NO_DATA, instance(RuleState.NO_DATA, "datasource_uid" to "prom", "ref_id" to "A", sinceMs = 9 * HOUR), sinceMs = 9 * HOUR, severity = "critical", summary = "No backup in the last 26 hours"),
        rule("cpu", "CPU usage is high", "Infrastructure", "nodes", RuleState.NORMAL, *Array(6) { instance(RuleState.NORMAL, "instance" to "node-${it + 1}.example.com:9100", value = "${20 + it * 7}") }),
        rule("staging", "Staging is down", "Development", "staging", RuleState.PAUSED, severity = "info"),
        rule("builds", "Builds wait for more than 30 minutes", "Development", "ci", RuleState.NORMAL, instance(RuleState.NORMAL, "queue" to "linux", value = "3"), pendingMs = 0),
        rule("flaky", "אחוז הכישלונות בבדיקות גבוה", "פיתוח", "ci", RuleState.PENDING, instance(RuleState.PENDING, "suite" to "android", sinceMs = 8 * MINUTE, value = "0.31"), sinceMs = 8 * MINUTE, pendingMs = 10 * MINUTE, summary = "יותר מ-30% מהבדיקות נכשלות"),
        rule(
            "", "KubePodCrashLooping", "kubernetes", "kubernetes-apps", RuleState.FIRING,
            instance(RuleState.FIRING, "namespace" to "shop", "pod" to "recommendations-7d9c5b6f4-x2x8p", "container" to "app", sinceMs = 71 * MINUTE, value = "1"), severity = "warning", sinceMs = 71 * MINUTE,
            pendingMs = 15 * MINUTE, source = MIMIR, summary = "Pod is crash looping.", annotations = mapOf("runbook_url" to "https://runbooks.prometheus-operator.dev/runbooks/kubernetes/kubepodcrashlooping"),
        ),
        rule("", "KubeNodeNotReady", "kubernetes", "kubernetes-system", RuleState.NORMAL, severity = "critical", pendingMs = 15 * MINUTE, source = MIMIR),
        rule("", "node:cpu_utilisation:avg1m", "kubernetes", "node.rules", RuleState.NORMAL, isRecording = true, pendingMs = 0, source = MIMIR),
    )

    val silences: List<Silence> = listOf(
        Silence("s-deploy", listOf(LabelMatcher("__alert_rule_uid__", "latency"), LabelMatcher("region", "us-east-1")), NOW - 10 * MINUTE, NOW + 50 * MINUTE, "dana", "Deploying the new checkout", isActive = true, ruleUid = "latency"),
        Silence("s-disk", listOf(LabelMatcher("alertname", "Disk almost full"), LabelMatcher("instance", "node-.*", isRegex = true)), NOW - DAY, NOW + 2 * DAY, "yossi", "New disks arrive on Tuesday", isActive = true),
        Silence("s-weekend", listOf(LabelMatcher("team", "platform"), LabelMatcher("severity", "critical", isEqual = false)), NOW + 6 * HOUR, NOW + 18 * HOUR, "admin", "Maintenance of the storage", isActive = false, isPending = true),
    )

    /** The latency of three regions, of which one stays fine, with the limit at 500 ms. */
    private val chart = Panel(
        "chart", 1, "timeseries", "", options = JSONObject("""{"legend":{"showLegend":true,"displayMode":"list","placement":"bottom"},"tooltip":{"mode":"multi","sort":"desc"}}"""),
        fieldConfig = parseFieldConfigSource(JSONObject(
            """{"defaults":{"color":{"mode":"palette-classic"},"thresholds":{"mode":"absolute","steps":[{"color":"transparent","value":null},{"color":"red","value":500}]},
            "custom":{"lineWidth":2,"fillOpacity":0,"showPoints":"never","thresholdsStyle":{"mode":"line+area"}}}}""",
        )),
    )

    private val chartState: PanelState = run {
        val lines = listOf("eu-west-1" to 380.0, "us-east-1" to 330.0, "ap-south-1" to 290.0, "sa-east-1" to 200.0).mapIndexed { n, (region, base) ->
            val values = List(181) { i -> base + 30 * sin(i / 9.0 + n) + 12 * sin(i / 2.3 + n * 2) + if (n < 3) maxOf(0, i - 120 - n * 14) * (8.0 - n) else 0.0 }
            Frame(region, "A", listOf(times(values.size, NOW - 3 * HOUR), Field(region, FieldType.NUMBER, values, mapOf("region" to region))))
        }
        PanelState(lines, TimeWindow(NOW - 3 * HOUR, NOW), loadedAt = NOW)
    }

    val latencyDetails = RuleDetails(
        chart, chartState,
        listOf(
            RuleQuery("A", "Prometheus", "histogram_quantile(0.99, sum by (le, region) (rate(http_request_duration_seconds_bucket{service=\"checkout\"}[5m]))) * 1000"),
            RuleQuery("B", null, "Last value of A"), RuleQuery("C", null, "B is above 500", isCondition = true),
        ),
        condition = "C", noDataState = "NoData", errorState = "Error", keepFiringMs = 10 * MINUTE, updatedAt = NOW - 12 * DAY, updatedBy = "dana", contactPoint = "payments-oncall",
        history = listOf(
            change(2 * MINUTE, "Normal", "Pending", RuleState.PENDING, "ap-south-1", 507.0), change(12 * MINUTE, "Pending", "Alerting", RuleState.FIRING, "us-east-1", 566.0),
            change(17 * MINUTE, "Normal", "Pending", RuleState.PENDING, "us-east-1", 512.0), change(34 * MINUTE, "Pending", "Alerting", RuleState.FIRING, "eu-west-1", 643.0),
            change(39 * MINUTE, "Normal", "Pending", RuleState.PENDING, "eu-west-1", 509.0), change(26 * HOUR, "Alerting", "Normal", RuleState.NORMAL, "eu-west-1", 402.0),
            change(27 * HOUR, "Pending", "Alerting", RuleState.FIRING, "eu-west-1", 711.0), change(3 * DAY, "Alerting (NoData)", "Normal", RuleState.NORMAL, "sa-east-1", 198.0),
            change(3 * DAY + 20 * MINUTE, "Normal", "Alerting (NoData)", RuleState.NO_DATA, "sa-east-1"),
        ),
        dashboard = RuleDetails.Link("shop", 4, "Shop overview"), runbookUrl = "https://runbooks.example.com/checkout-latency",
    )

    private fun change(ago: Long, from: String, to: String, state: RuleState, region: String, value: Double? = null) =
        StateChange(NOW - ago, from, to, state, mapOf("region" to region), value?.let { mapOf("B" to it) }.orEmpty())

    val state = AlertsState(
        rules, silences, canSilence = true, canPause = true, loadedAt = NOW,
        brokenSources = listOf(RuleSource("loki", "Loki", "loki") to "ruler is not enabled"),
    )
}

/** Alert rules without a server. What the user does shows, but only in here. */
class FakeAlerts(initial: AlertsState = SampleAlerts.state, private val details: Map<RuleId, RuleDetails> = mapOf(SampleAlerts.latency.id to SampleAlerts.latencyDetails)) : AlertsController {
    override val state = MutableStateFlow(initial)
    override val outside = MutableStateFlow(OutsideAlerts(isComplete = true))
    override fun refreshOutside() { calls += "refresh outside" }
    /** What the next calls that change something answer. */
    var problem: AlertsProblem? = null
    /** What was asked for, such as "refresh" or "pause disk". */
    val calls = mutableListOf<String>()
    private val open = mutableMapOf<RuleId, MutableStateFlow<RuleDetailsState>>()

    override fun rule(id: RuleId): MutableStateFlow<RuleDetailsState> = open.getOrPut(id) {
        val rule = find(id)
        MutableStateFlow(if (rule == null) RuleDetailsState(isLoading = true) else RuleDetailsState(rule, details[id] ?: RuleDetails()))
    }

    override fun refresh() { calls += "refresh" }

    override suspend fun silence(matchers: List<LabelMatcher>, durationMs: Long, comment: String, rule: RuleId?, replaces: String?, startsAt: Long?): AlertsProblem? {
        calls += "silence ${matchers.joinToString()} for ${durationMs / MINUTE} min: $comment"
        problem?.let { return it }
        val made = Silence("new-${calls.size}", matchers, NOW, NOW + durationMs, "demo", comment, isActive = true, ruleUid = rule?.uid)
        show { s ->
            s.copy(
                silences = listOf(made) + s.silences.filter { it.id != replaces },
                rules = s.rules?.map { r ->
                    r.copy(instances = r.instances.map { i ->
                        val labels = r.labels + i.labels + mapOf("alertname" to r.name, "grafana_folder" to r.folder, "__alert_rule_uid__" to r.id.uid.orEmpty())
                        val isMeant = matchers.all { m -> (if (m.isRegex) Regex(m.value).matches(labels[m.name].orEmpty()) else labels[m.name].orEmpty() == m.value) == m.isEqual }
                        i.copy(silencedBy = i.silencedBy - listOfNotNull(replaces).toSet() + if (isMeant) listOf(made.id) else emptyList())
                    })
                },
            )
        }
        return null
    }

    override suspend fun endSilence(id: String): AlertsProblem? {
        calls += "end $id"
        problem?.let { return it }
        show { s -> s.copy(silences = s.silences.filter { it.id != id }, rules = s.rules?.map { r -> r.copy(instances = r.instances.map { it.copy(silencedBy = it.silencedBy - id) }) }) }
        return null
    }

    override suspend fun setPaused(rule: RuleId, isPaused: Boolean): AlertsProblem? {
        calls += (if (isPaused) "pause " else "resume ") + rule.uid
        problem?.let { return it }
        show { s -> s.copy(rules = s.rules?.map { if (it.id == rule) it.copy(state = if (isPaused) RuleState.PAUSED else RuleState.NORMAL, instances = emptyList(), since = null) else it }) }
        return null
    }

    private fun show(change: (AlertsState) -> AlertsState) {
        state.update(change)
        open.forEach { (id, one) -> one.update { it.copy(rule = find(id)) } }
    }

    private fun find(id: RuleId) = state.value.rules?.firstOrNull { it.id == id }
}
