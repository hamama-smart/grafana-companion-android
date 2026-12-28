package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.state.PanelState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Who evaluates rules: Grafana itself, or a data source such as Prometheus, Mimir or Loki. */
data class RuleSource(
    /** "grafana", or the data source's UID. */
    val uid: String, val name: String, val type: String,
    /** The only name Grafana 8 knows it by when it's asked for its rules. */
    val number: Long? = null,
) {
    val isGrafana: Boolean get() = uid == GRAFANA

    companion object { const val GRAFANA = "grafana" }
}

/** Names a rule for good. Those of data sources have no UID, so they go by their place and name. */
data class RuleId(
    /** The UID of the [RuleSource]; in links also its name. */
    val source: String, val uid: String?, val namespace: String = "", val group: String = "", val name: String = "",
    /** Tells rules apart that have the same name in the same group. Empty for the first of them. */
    val variant: String = "",
)

/** Worst first. */
enum class RuleState {
    FIRING, ERROR, PENDING, NO_DATA, RECOVERING, NORMAL, PAUSED;

    /** Sends alerts, unless they are silenced. Missing data and errors do as well. */
    val isLoud: Boolean get() = this == FIRING || this == ERROR || this == NO_DATA
}

/** One of the things a rule watches, such as one server. */
data class RuleInstance(
    /** Its own ones, without those that all instances of the rule share. */
    val labels: Map<String, String>, val state: RuleState, val since: Long?, val value: String?,
    val annotations: Map<String, String> = emptyMap(), /** The ids of the silences that keep it quiet. */ val silencedBy: List<String> = emptyList(),
    /** The Alertmanager keeps it quiet because something worse fires. */ val isInhibited: Boolean = false,
) {
    val isSilenced: Boolean get() = silencedBy.isNotEmpty() || isInhibited
}

data class Rule(
    val id: RuleId, val source: RuleSource, val name: String, val state: RuleState,
    /** The folder in Grafana, or the namespace or file of a data source. */
    val folder: String, val folderUid: String?, val group: String,
    val labels: Map<String, String>, val annotations: Map<String, String>, val instances: List<RuleInstance>,
    /** When it left its normal state. */
    val since: Long?, val lastEvaluation: Long?, val intervalMs: Long?,
    /** How long the condition must hold before it fires. */
    val pendingMs: Long = 0,
    /** Writes a metric instead of alerting. */
    val isRecording: Boolean = false,
    /** Why the last evaluation failed. */
    val error: String? = null,
    /** Whether this user may silence it, and there's something that would keep it quiet. */
    val canBeSilenced: Boolean = true,
    /** Whether this user may pause this one: never those of data sources, and those that a file or an API made. */
    val canBePaused: Boolean = true,
) {
    val severity: String? get() = labels["severity"] ?: instances.firstNotNullOfOrNull { it.labels["severity"] }
    /** All of what sends alerts is silenced, and nothing worse is about to. */
    val isSilenced: Boolean get() = state != RuleState.PENDING && instances.any { it.state.isLoud } && instances.none { it.state.isLoud && !it.isSilenced }
}

data class LabelMatcher(val name: String, val value: String, val isRegex: Boolean = false, val isEqual: Boolean = true) {
    override fun toString() = name + (if (isEqual) if (isRegex) "=~" else "=" else if (isRegex) "!~" else "!=") + "\"" + value + "\""
}

data class Silence(
    val id: String, val matchers: List<LabelMatcher>, val startsAt: Long, val endsAt: Long, val createdBy: String, val comment: String,
    val isActive: Boolean, /** Starts later. */ val isPending: Boolean = false, /** The Grafana rule it was made for, if any. */ val ruleUid: String? = null,
)

/** A rule or one of its instances went from one state to another. */
data class StateChange(val time: Long, val from: String, val to: String, val state: RuleState, val labels: Map<String, String>, val values: Map<String, Double> = emptyMap())

/** What only one rule's own page shows. Parts that could not be loaded are null. */
data class RuleDetails(
    /** What it looks at, as a panel of the kind time series with the limit as a threshold, and its data. Null when it can't be drawn. */
    val chart: Panel? = null, val chartState: PanelState? = null,
    /** The queries and expressions in words, by refId. */
    val queries: List<RuleQuery> = emptyList(), val condition: String? = null,
    /** What it does without data and when it fails, such as "Alerting", "OK" or "KeepLast". */
    val noDataState: String? = null, val errorState: String? = null, val keepFiringMs: Long = 0,
    val updatedAt: Long? = null, val updatedBy: String? = null, val contactPoint: String? = null,
    /** Made by a file or an API, so it can't be changed by hand. */
    val isProvisioned: Boolean = false,
    /** Newest first. */
    val history: List<StateChange>? = null,
    val dashboard: Link? = null, val runbookUrl: String? = null,
) {
    data class Link(val uid: String, val panelId: Int?, val title: String?)
}

data class RuleQuery(val refId: String, /** Null for an expression. */ val dataSource: String?, /** Such as PromQL, or "A is above 5". */ val text: String, val isCondition: Boolean = false)

sealed interface AlertsProblem {
    data object NotAllowed : AlertsProblem
    data object Offline : AlertsProblem
    data class Failed(val message: String) : AlertsProblem
}

data class AlertsState(
    /** Null until loaded once. Worst first within a folder's order. */
    val rules: List<Rule>? = null, val silences: List<Silence> = emptyList(),
    val isLoading: Boolean = false, /** The user asked for it and is waiting. */ val isRefreshing: Boolean = false,
    val problem: AlertsProblem? = null,
    /** Data sources whose rules could not be loaded, with the reason. */
    val brokenSources: List<Pair<RuleSource, String>> = emptyList(),
    val canSilence: Boolean = false, val canPause: Boolean = false, val loadedAt: Long = 0,
)

/** [rule] is null while it's looked for, and with a [problem] when there's none. */
data class RuleDetailsState(val rule: Rule? = null, val details: RuleDetails? = null, val isLoading: Boolean = false, val problem: AlertsProblem? = null)

/** What fires outside of Grafana, for places that show no rules but have to know. Grafana's own alerts have a faster way there. */
data class OutsideAlerts(
    /** Rules of data sources that someone should look at: nothing keeps all of it quiet. */ val firing: List<Rule> = emptyList(),
    /** Every source has answered or failed by now. */ val isComplete: Boolean = false, /** Some could not be read. */ val isMissing: Boolean = false,
)

private val NOTHING_OUTSIDE = MutableStateFlow(OutsideAlerts(isComplete = true))

/** Alert rules of the signed-in session. Called on the main thread. Loads and refreshes only while someone collects. */
interface AlertsController {
    val state: StateFlow<AlertsState>
    fun rule(id: RuleId): StateFlow<RuleDetailsState>
    fun refresh()
    /** Collecting it loads the rules of data sources only. What the list has just loaded isn't asked for again. */
    val outside: StateFlow<OutsideAlerts> get() = NOTHING_OUTSIDE
    fun refreshOutside() = Unit
    /** Keeps alerts quiet, until [durationMs] from now also when it begins later. Returns null when it worked, else what went wrong. Lists show the change at once. */
    suspend fun silence(matchers: List<LabelMatcher>, durationMs: Long, comment: String, rule: RuleId? = null, /** Replaces this one. */ replaces: String? = null, /** When it begins, if not now. */ startsAt: Long? = null): AlertsProblem?
    suspend fun endSilence(id: String): AlertsProblem?
    /** Stops evaluating a rule of Grafana, or goes on. */
    suspend fun setPaused(rule: RuleId, isPaused: Boolean): AlertsProblem?
}
