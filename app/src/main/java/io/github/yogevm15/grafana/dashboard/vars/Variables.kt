package io.github.yogevm15.grafana.dashboard.vars

import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A variable with what it stands for now. */
data class VariableState(
    val variable: Variable,
    /** What can be picked, with "All" first when the variable has it. */
    val options: List<Option> = emptyList(),
    val choice: Choice = Choice(),
    val isLoading: Boolean = false,
    /** Why [options] could not be loaded, in the data source's words. */
    val problem: String? = null,
    /** For ad hoc filters. */
    val filters: List<AdHocFilter> = emptyList(),
) {
    val name: String get() = variable.name
}

/** Loads the dashboard's variables, in the order they depend on each other, and keeps what is picked. */
class Variables(
    private val dashboard: Dashboard,
    private val rest: GrafanaRest,
    private val dataSources: suspend () -> DataSources,
    /** Values from the address, by name without "var-". They win over what was saved. */
    initial: Map<String, List<String>> = emptyMap(),
) {
    private val _state = MutableStateFlow(dashboard.variables.map { VariableState(it, choice = it.current) })

    /** In the dashboard's order, also those that are hidden. */
    val state: StateFlow<List<VariableState>> = _state.asStateFlow()

    /** Loads the options, all of them or only those that depend on the time ([onlyTimeDependent]). A failure is kept in the variable's state. */
    suspend fun load(range: TimeRange, now: Instant, zone: ZoneId, onlyTimeDependent: Boolean = false) {
        // TODO(vars)
    }

    /** Picks a value and loads the variables that depend on it. */
    suspend fun pick(name: String, choice: Choice, range: TimeRange, now: Instant, zone: ZoneId) {
        // TODO(vars)
    }

    suspend fun setFilters(name: String, filters: List<AdHocFilter>, range: TimeRange, now: Instant, zone: ZoneId) {
        // TODO(vars)
    }

    /** Names and values to offer for a filter of an ad hoc variable. */
    suspend fun filterKeys(name: String): List<Option> = emptyList()
    suspend fun filterValues(name: String, key: String): List<Option> = emptyList()

    /** Knows the variables as they are now, and Grafana's own such as `__from`, `__range` and `__dashboard`. */
    fun interpolator(range: TimeRange, now: Instant, zone: ZoneId): Interpolator = Interpolator.None

    /** The filters of ad hoc variables, by the UID of their data source. */
    fun adHocFilters(): Map<String, List<AdHocFilter>> = emptyMap()

    /** What is picked, as in the address: "var-name" to its values. */
    fun toParameters(): List<Pair<String, String>> = emptyList()
}
