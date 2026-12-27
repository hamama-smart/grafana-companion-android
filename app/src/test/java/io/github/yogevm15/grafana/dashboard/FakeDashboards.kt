package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.QueryContext
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.DashboardSource
import io.github.yogevm15.grafana.dashboard.state.VariableValues
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** Dashboards without a server. It writes down what is asked for, and answers after [delayMs]. */
class FakeDashboards(var dashboard: (uid: String) -> Dashboard) : DashboardSource {
    class Asked(val panel: Int, val context: QueryContext) {
        val query get() = context.interpolator.replace("\$host")
    }

    val asked = mutableListOf<Asked>()

    /** The panels in the order they were asked for since the last call. */
    fun take(): List<Int> = asked.map { it.panel }.also { asked.clear() }

    var delayMs = 100L
    var variableDelayMs = 100L
    var loads = 0
    var finished = 0
    var variableLoads = mutableListOf<String>()
    var failWith: Exception? = null
    var failLoadWith: Exception? = null
    var remembered: Dashboard? = null
    var alerts = emptyMap<Int, String>()
    var arranging: (Dashboard, List<VariableState>, Long) -> Placed = { dashboard, variables, _ -> fakeArrange(dashboard, variables) }
    var answer: suspend (Panel, QueryContext) -> QueryResult = { panel, context ->
        QueryResult(series("panel ${panel.id}" to listOf(1.0, 2.0)), TimeWindow(context.now.toEpochMilli() - HOUR, context.now.toEpochMilli()))
    }

    override val host = "grafana.example.com"
    override fun remembered(uid: String) = remembered

    override var timezone: String? = null

    override suspend fun load(uid: String): Dashboard {
        loads++
        delay(delayMs)
        failLoadWith?.let { throw it }
        return dashboard(uid)
    }

    override fun variables(dashboard: Dashboard, initial: Map<String, List<String>>): VariableValues = Values(dashboard, initial)

    override fun arrange(dashboard: Dashboard, variables: List<VariableState>, rangeMs: Long) = arranging(dashboard, variables, rangeMs)

    override suspend fun query(panel: Panel, context: QueryContext): QueryResult {
        asked += Asked(panel.id, context)
        delay(delayMs)
        failWith?.let { throw it }
        return answer(panel, context).also { finished++ }
    }

    override suspend fun annotations(context: QueryContext, enabled: Map<String, Boolean>): List<Annotation> =
        enabled.filterValues { it }.map { (name, _) -> Annotation(context.now.toEpochMilli(), context.now.toEpochMilli(), name, name, emptyList(), null, name) }

    override suspend fun alertStates(uid: String) = alerts
    override suspend fun dataSources() = DataSources(listOf(DataSourceInfo("prom", "Prometheus", "prometheus", true, true, JSONObject())))

    /** Picks what it's told, and "loads" the variables made from it. */
    private inner class Values(private val dashboard: Dashboard, initial: Map<String, List<String>>) : VariableValues {
        override val state = MutableStateFlow(
            dashboard.variables.map { v ->
                VariableState(v, (v as? Variable.Listed)?.options.orEmpty(), initial[v.name]?.let { list -> Choice(list.map { Option(it, it) }) } ?: v.current)
            },
        )

        override suspend fun load(range: TimeRange, now: Instant, zone: ZoneId, onlyTimeDependent: Boolean) {
            variableLoads += if (onlyTimeDependent) "timed" else "all"
            delay(variableDelayMs)
        }

        override suspend fun pick(name: String, choice: Choice, range: TimeRange, now: Instant, zone: ZoneId) {
            state.update { list -> list.map { if (it.name == name) it.copy(choice = choice) else it } }
            variableLoads += "$name=${choice.values.joinToString("+")}"
            val dependents = dependentOn(name) - name
            if (dependents.isEmpty()) return
            delay(variableDelayMs)
            state.update { list -> list.map { if (it.name in dependents) it.copy(choice = Choice.of("${it.name} of ${choice.values.first()}")) else it } }
        }

        override suspend fun setFilters(name: String, filters: List<AdHocFilter>, range: TimeRange, now: Instant, zone: ZoneId) =
            state.update { list -> list.map { if (it.name == name) it.copy(filters = filters) else it } }

        override suspend fun filterKeys(name: String) = throw java.io.IOException("offline")
        override suspend fun filterValues(name: String, key: String) = listOf(Option(key, key))

        override fun interpolator(range: TimeRange, now: Instant, zone: ZoneId): Interpolator {
            val values = state.value.associate { it.name to it.choice.values.joinToString("|") }
            return object : Interpolator {
                override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?) =
                    Regex("\\$(\\w+)").replace(text) { m -> scoped[m.groupValues[1]]?.text ?: values[m.groupValues[1]] ?: m.value }
            }
        }

        override fun adHocFilters() = emptyMap<String, List<AdHocFilter>>()
        override fun dependentOn(name: String): Set<String> =
            setOf(name) + dashboard.variables.filterIsInstance<Variable.Query>().filter { "\$$name" in it.query.toString() }.map { it.name }

        override fun toParameters() = state.value.flatMap { v -> v.choice.values.map { "var-${v.name}" to it } }
    }
}

fun queryPanel(
    id: Int, query: String = "up", title: String = "Panel $id", options: QueryOptions = QueryOptions(), dataSource: String = "prom",
    model: JSONObject = JSONObject().put("expr", query), type: String = "timeseries",
) = Panel(
    "panel-$id", id, type, title, dataSource = DataSourceRef("prometheus", dataSource), queryOptions = options,
    queries = listOf(PanelQuery("A", false, null, model)),
)

fun queryVariable(name: String, value: String, query: String = "label_values($name)", refresh: Variable.Refresh = Variable.Refresh.ON_LOAD, options: List<String> = listOf(value)) =
    Variable.Query(
        name, null, null, Variable.Hide.NO, Choice.of(value), isMulti = true, includeAll = false, allValue = null, allowCustom = true,
        options = options.map { Option(it, it) }, dataSource = null, query = JSONObject().put("query", query), regex = null, refresh = refresh,
    )

/** All panels below each other; a panel titled "… $x" is repeated for each picked value of x. */
fun fakeArrange(dashboard: Dashboard, variables: List<VariableState>): Placed = Placed.Grid(
    dashboard.panels.values.flatMap { panel ->
        val repeat = variables.firstOrNull { "by \$${it.name}" in panel.title } ?: return@flatMap listOf(PlacedPanel(panel.key, panel, y = panel.id))
        repeat.choice.values.map { PlacedPanel("${panel.key}/$it", panel, mapOf(repeat.name to ScopedVar(it)), y = panel.id, path = "$it\$${panel.key}") }
    },
)
