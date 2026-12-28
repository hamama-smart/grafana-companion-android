package io.github.yogevm15.grafana.dashboard.state

import io.github.yogevm15.grafana.assistant.net.GrafanaInfo
import io.github.yogevm15.grafana.dashboard.geo.Gazetteer
import io.github.yogevm15.grafana.dashboard.geo.loadGazetteer
import io.github.yogevm15.grafana.dashboard.load.DashboardLoader
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.arrange as arrangePlaced
import io.github.yogevm15.grafana.dashboard.load.weekStart
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.Dialect
import io.github.yogevm15.grafana.dashboard.query.LiveClient
import io.github.yogevm15.grafana.dashboard.query.PanelQueryRunner
import io.github.yogevm15.grafana.dashboard.query.QueryContext
import io.github.yogevm15.grafana.dashboard.query.QueryEnv
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.query.SourceQuery
import io.github.yogevm15.grafana.dashboard.query.alertStates as askAlertStates
import io.github.yogevm15.grafana.dashboard.query.with
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.dashboard.vars.Variables
import io.github.yogevm15.grafana.dashboard.vars.replaceAll
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Where dashboards and their data come from: a Grafana server, or a test. */
interface DashboardSource {
    /** The server, for messages about it. */
    val host: String

    /** What the user or their organization chose, for dashboards that don't say anything else. Known once a dashboard was loaded. */
    val timezone: String? get() = null

    /** The dashboard as it was a while ago, to show something at once. */
    fun remembered(uid: String): Dashboard? = null
    suspend fun load(uid: String): Dashboard
    fun variables(dashboard: Dashboard, initial: Map<String, List<String>>): VariableValues
    fun arrange(dashboard: Dashboard, variables: List<VariableState>, rangeMs: Long): Placed = arrangePlaced(dashboard, variables, rangeMs)
    suspend fun query(panel: Panel, context: QueryContext): QueryResult
    suspend fun annotations(context: QueryContext, enabled: Map<String, Boolean>): List<Annotation>

    /** The state of the alert rules that watch a panel, by [Panel.id]. */
    suspend fun alertStates(uid: String): Map<Int, String>
    suspend fun dataSources(): DataSources

    /** A list of places on the server, for transformations that look something up in it. */
    suspend fun gazetteer(path: String): Gazetteer? = null

    /** Messages of the server as they happen; null when there's no such connection. */
    val live: LiveClient? get() = null

    /** Ends all connections, when the user signs out. */
    fun close() = Unit

    /** One of the [queries] of a panel as [target] understands it, with its variables filled in, for Explore. Its interval stays open. */
    fun filledIn(query: PanelQuery, queries: List<PanelQuery>, target: DataSourceInfo?, interpolator: Interpolator, filters: List<AdHocFilter>): JSONObject {
        if (target == null) return interpolator.replaceAll(query.model, OPEN) as JSONObject
        val all = queries.mapIndexed { i, q -> SourceQuery(q.refId, i, q.isHidden, q.model) }
        val env = QueryEnv(target, interpolator, OPEN, filters)
        return Dialect.of(target, query.model).prepare(all[queries.indexOf(query)], all, env) ?: query.model.with()
    }

    private companion object {
        val OPEN = listOf("__interval", "__interval_ms", "__rate_interval", "__rate_interval_ms", "__range", "__range_s", "__range_ms", "__from", "__to", "__auto")
            .associateWith { ScopedVar("\${$it}") }
    }
}

/** What a dashboard needs of [Variables]. */
interface VariableValues {
    val state: StateFlow<List<VariableState>>
    suspend fun load(range: TimeRange, now: Instant, zone: ZoneId, onlyTimeDependent: Boolean)
    suspend fun pick(name: String, choice: Choice, range: TimeRange, now: Instant, zone: ZoneId)
    suspend fun setFilters(name: String, filters: List<AdHocFilter>, range: TimeRange, now: Instant, zone: ZoneId)
    suspend fun filterKeys(name: String): List<Option>
    suspend fun filterValues(name: String, key: String): List<Option>
    fun interpolator(range: TimeRange, now: Instant, zone: ZoneId): Interpolator
    fun adHocFilters(): Map<String, List<AdHocFilter>>
    fun toParameters(): List<Pair<String, String>>

    /** A variable and all that load again when it changes. */
    fun dependentOn(name: String): Set<String>
}

/** The dashboards of the signed-in user. */
class GrafanaDashboards(private val rest: GrafanaRest) : DashboardSource {
    private val loader = DashboardLoader(rest)
    override val live = LiveClient.of(rest) { dataSources().liveNamespace ?: rest.orgId.toString() }
    private val runner = PanelQueryRunner(rest, live, ::dataSources)
    private val lock = Mutex()
    private var sources: DataSources? = null
    private val last = object : LinkedHashMap<String, Dashboard>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Dashboard>?) = size > MAX_REMEMBERED
    }

    override val host: String = rest.session.baseUrl.host
    override var timezone: String? = null
        private set
    private var firstDay: DayOfWeek? = null
    private var knowsPreferences = false

    override fun remembered(uid: String): Dashboard? = last[uid]

    override suspend fun load(uid: String): Dashboard {
        // Someone who loads a dashboard again may just have added its data source.
        if (uid in last) lock.withLock { sources = null }
        return coroutineScope {
            val preferences = async { if (!knowsPreferences) askPreferences() }
            loader.load(uid).also { loaded ->
                last[uid] = loaded
                preferences.await()
                firstDay?.let(loaded::preferWeekStart)
            }
        }
    }

    /** The next dashboard asks again when there was no answer in time. Dashboards don't wait for it for long. */
    private suspend fun askPreferences() {
        withTimeoutOrNull(3_000) {
            try {
                read(GrafanaInfo.ownPreferences(rest.session))
                if (timezone == null || firstDay == null) read(GrafanaInfo.preferences(rest.session))
                if (timezone == null) timezone = "browser"
                knowsPreferences = true
            } catch (_: IOException) {
                // What came in so far counts.
            } catch (_: UnauthorizedException) {
                // Whether the session has ended is for the dashboard to find out.
            }
        }
    }

    /** What isn't known yet of these preferences. */
    private fun read(preferences: JSONObject?) {
        timezone = timezone ?: preferences?.text("timezone")
        firstDay = firstDay ?: weekStart(preferences?.text("weekStart"))
    }

    override suspend fun dataSources(): DataSources = lock.withLock {
        sources ?: DataSources.parse(rest.getObject("api/frontend/settings")).also { sources = it }
    }

    override fun close() = runner.close()

    override suspend fun query(panel: Panel, context: QueryContext) = runner.run(panel, context)
    override suspend fun annotations(context: QueryContext, enabled: Map<String, Boolean>) = runner.annotations(context, enabled)
    override suspend fun alertStates(uid: String) = askAlertStates(rest, uid)
    override suspend fun gazetteer(path: String) = loadGazetteer(path, rest)

    override fun variables(dashboard: Dashboard, initial: Map<String, List<String>>): VariableValues {
        val variables = Variables(dashboard, rest, ::dataSources, initial)
        return object : VariableValues {
            override val state = variables.state
            override suspend fun load(range: TimeRange, now: Instant, zone: ZoneId, onlyTimeDependent: Boolean) =
                variables.load(range, now, zone, onlyTimeDependent)
            override suspend fun pick(name: String, choice: Choice, range: TimeRange, now: Instant, zone: ZoneId) =
                variables.pick(name, choice, range, now, zone)
            override suspend fun setFilters(name: String, filters: List<AdHocFilter>, range: TimeRange, now: Instant, zone: ZoneId) =
                variables.setFilters(name, filters, range, now, zone)
            override suspend fun filterKeys(name: String) = variables.filterKeys(name)
            override suspend fun filterValues(name: String, key: String) = variables.filterValues(name, key)
            override fun interpolator(range: TimeRange, now: Instant, zone: ZoneId) = variables.interpolator(range, now, zone)
            override fun adHocFilters() = variables.adHocFilters()
            override fun toParameters() = variables.toParameters()
            override fun dependentOn(name: String) = variables.dependentOn(name)
        }
    }

    private companion object {
        const val MAX_REMEMBERED = 12
    }
}
