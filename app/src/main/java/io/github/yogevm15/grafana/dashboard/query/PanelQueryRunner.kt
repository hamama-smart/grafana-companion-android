package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.QueryNotice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneId

/** A start and an end in epoch ms. */
data class TimeWindow(val from: Long, val to: Long) {
    val span: Long get() = to - from
}

/** What a query depends on, besides the panel. */
class QueryContext(
    val dashboard: Dashboard,
    /** As picked, such as "now-6h" to "now". */
    val range: TimeRange,
    val now: Instant,
    val zone: ZoneId,
    /** Knows the dashboard's variables, and those of a repeated panel. */
    val interpolator: Interpolator,
    /** Filters to add to queries, by the UID of their data source. */
    val adHocFilters: Map<String, List<io.github.yogevm15.grafana.dashboard.model.AdHocFilter>> = emptyMap(),
    /** How wide the panel is, for the number of points to ask for. */
    val widthPx: Int = 800,
    /** The data of another panel, for those that reuse it. */
    val otherPanel: suspend (panelId: Int, transformed: Boolean) -> List<Frame>? = { _, _ -> null },
)

/** What the queries of a panel gave, before transformations. */
class QueryResult(
    val frames: List<Frame>,
    /** After the panel's own time settings. */
    val window: TimeWindow,
    /** Why some or all of it is missing. */
    val error: QueryProblem? = null,
    val notices: List<QueryNotice> = emptyList(),
    val intervalMs: Long = 0,
)

sealed interface QueryProblem {
    /** The data source's own words. */
    data class Failed(val message: String, val refId: String? = null) : QueryProblem
    data class DataSourceMissing(val name: String) : QueryProblem

    /** It only runs inside Grafana's web page. */
    data class NeedsBrowser(val dataSource: String) : QueryProblem
    data class NotAllowed(val message: String) : QueryProblem
    data object Offline : QueryProblem
}

/** Something that happened at a time, shown on charts. */
class Annotation(
    val time: Long, /** Different from [time] for a period. */ val timeEnd: Long, val title: String?, val text: String, val tags: List<String>,
    /** As in the settings, for [io.github.yogevm15.grafana.dashboard.field.namedColor]. */
    val color: String?, val source: String, /** Alert states: "Alerting", "Normal"… */ val newState: String? = null, val panelId: Int? = null,
)

/** Asks Grafana for the data of panels. Safe to use from many coroutines at once. */
class PanelQueryRunner(private val rest: GrafanaRest, private val dataSources: suspend () -> DataSources) {
    /** Never throws for a failed query, but does when the session has ended ([io.github.yogevm15.grafana.data.UnauthorizedException]). */
    suspend fun run(panel: Panel, context: QueryContext): QueryResult =
        // TODO(query)
        QueryResult(emptyList(), TimeWindow(0, 0))

    /** Of all the dashboard's annotation queries that are on. [enabled] overrides what was saved, by name. */
    suspend fun annotations(context: QueryContext, enabled: Map<String, Boolean> = emptyMap()): List<Annotation> =
        // TODO(query)
        emptyList()
}
