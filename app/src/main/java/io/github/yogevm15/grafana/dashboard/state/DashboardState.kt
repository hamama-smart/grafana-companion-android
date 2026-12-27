package io.github.yogevm15.grafana.dashboard.state

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.QueryNotice
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.LiveClient
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.util.TimeRange
import java.time.ZoneId
import kotlinx.coroutines.flow.StateFlow

/** What the dashboard screen shows, apart from the panels' data. */
data class DashboardState(
    /** Null until it was loaded. */
    val dashboard: Dashboard? = null,
    val problem: DashboardProblem? = null,
    val layout: Placed? = null,
    val variables: List<VariableState> = emptyList(),
    val range: TimeRange = TimeRange("now-6h", "now"),
    /** [range] in ms, as of the last refresh. */
    val window: TimeWindow = TimeWindow(0, 0),
    val zone: ZoneId = ZoneId.systemDefault(),
    /** Such as "30s"; null when it doesn't reload on its own. */
    val refresh: String? = null,
    /** Whether any panel on the screen is loading. */
    val isLoading: Boolean = false,
    /** The time range before the last zoom, to go back to. */
    val canZoomBack: Boolean = false,
    val interpolator: Interpolator = Interpolator.None,
    val annotations: List<Annotation> = emptyList(),
    /** Which annotation queries are on, by name. */
    val annotationSwitches: Map<String, Boolean> = emptyMap(),
    /** Rows the user opened or closed, by id. */
    val collapsed: Map<String, Boolean> = emptyMap(),
    /** The selected tab of each group of tabs, by the id of its first tab. */
    val selectedTabs: Map<String, String> = emptyMap(),
    /** The panel that fills the screen, by [io.github.yogevm15.grafana.dashboard.load.PlacedPanel.id]. */
    val openPanel: String? = null,
)

sealed interface DashboardProblem {
    data object NotFound : DashboardProblem
    data object NoPermission : DashboardProblem
    data class Offline(val cause: ConnectProblem) : DashboardProblem
    /** Can't be shown here, but Grafana's own page can. */
    data class Unreadable(val message: String) : DashboardProblem
}

/** The data of one panel on the screen. What was loaded stays while it's loaded again. */
data class PanelState(
    /** After transformations; null until loaded once. */
    val frames: List<Frame>? = null,
    val window: TimeWindow = TimeWindow(0, 0),
    val isLoading: Boolean = false,
    val problem: QueryProblem? = null,
    /** Transformations this app doesn't have; the data is shown without them. */
    val missingTransformations: List<String> = emptyList(),
    val notices: List<QueryNotice> = emptyList(),
    /** "pending", "alerting" or "ok" when alert rules watch the panel. */
    val alertState: String? = null,
    val loadedAt: Long = 0,
    /** Newer data comes in by itself all the time. */
    val isStreaming: Boolean = false,
    /** Those that came with the panel's own data, for this panel only. */
    val annotations: List<Annotation> = emptyList(),
)

/** What a dashboard screen can do. Everything is called on the main thread and returns at once. */
interface DashboardController {
    val state: StateFlow<DashboardState>

    /** For panels that listen to the server themselves; null without a connection. */
    val live: LiveClient? get() = null

    /** The data of a panel, by [io.github.yogevm15.grafana.dashboard.load.PlacedPanel.id]. It's loaded while someone collects it. */
    fun panel(id: String): StateFlow<PanelState>

    /** How wide a panel is drawn, for the number of points to ask for. */
    fun setPanelWidth(id: String, widthPx: Int)

    /** Loads the data of all visible panels again. */
    fun refresh()
    fun refreshPanel(id: String)
    /** Loads the dashboard itself again. */
    fun reload()
    fun setRange(range: TimeRange)
    /** Goes to a part of the time range, and can go back. */
    fun zoom(from: Long, to: Long)
    fun zoomBack()
    /** Twice as long. */
    fun zoomOut()
    /** Half a range earlier (-1) or later (1). */
    fun shift(direction: Int)
    fun setRefresh(interval: String?)
    fun pick(variable: String, choice: Choice)
    fun setFilters(variable: String, filters: List<AdHocFilter>)
    suspend fun filterKeys(variable: String): List<Option>
    suspend fun filterValues(variable: String, key: String): List<Option>
    fun setAnnotations(name: String, isOn: Boolean)
    fun setCollapsed(row: String, isCollapsed: Boolean)
    fun setAllCollapsed(isCollapsed: Boolean)
    fun selectTab(group: String, tab: String)
    /** Shows one panel on the whole screen; null goes back to all. */
    fun openPanel(id: String?)
}

/** The moment the user points at, shared by the charts of a dashboard when it says so. Read it only while drawing. */
@Stable
class ChartCursor(val sync: CursorSync = CursorSync.OFF) {
    /** Epoch ms. */
    var time: Long? by mutableStateOf(null)
        private set

    /** The [io.github.yogevm15.grafana.dashboard.load.PlacedPanel.id] being touched. */
    var source: String? by mutableStateOf(null)
        private set

    fun point(panel: String, at: Long?) {
        source = panel.takeIf { at != null }
        time = at
    }

    /** What [panel] should mark: its own moment, or that of another chart. */
    fun shownIn(panel: String): Long? = time?.takeIf { source == panel || sync != CursorSync.OFF }
}
