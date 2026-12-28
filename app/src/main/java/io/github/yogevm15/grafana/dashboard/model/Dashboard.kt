package io.github.yogevm15.grafana.dashboard.model

import io.github.yogevm15.grafana.util.TimeRange
import java.time.DayOfWeek
import org.json.JSONObject

/**
 * A dashboard as saved in Grafana, whichever format it was saved in. Everything is
 * still as written: variables aren't filled in, and repeats aren't laid out.
 */
class Dashboard(
    val uid: String,
    val title: String,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    /** "browser", "utc" or a zone's name; null means the user's own setting. */
    val timezone: String? = null,
    weekStart: DayOfWeek? = null,
    val time: TimeRange = TimeRange("now-6h", "now"),
    /** How often it reloads on its own, such as "30s"; null when it doesn't. */
    val refresh: String? = null,
    val refreshIntervals: List<String> = emptyList(),
    val hideTimePicker: Boolean = false,
    val cursorSync: CursorSync = CursorSync.OFF,
    val variables: List<Variable> = emptyList(),
    val annotations: List<AnnotationQuery> = emptyList(),
    val links: List<DashboardLink> = emptyList(),
    val layout: Layout = Layout.Grid(emptyList()),
    /** By [Panel.key]. */
    val panels: Map<String, Panel> = emptyMap(),
    val folderUid: String? = null,
    val canEdit: Boolean = false,
) {
    private val hasWeekStart = weekStart != null

    /** What "this week" begins with. Without a choice of the dashboard or the user, it's Sunday. */
    @Volatile
    var weekStart: DayOfWeek = weekStart ?: DayOfWeek.SUNDAY
        private set

    /** Takes what the user or the organization chose, unless the dashboard says something else. */
    fun preferWeekStart(day: DayOfWeek) {
        if (!hasWeekStart) weekStart = day
    }
}

/** Whether pointing at one chart also shows that moment on the others. */
enum class CursorSync { OFF, CROSSHAIR, TOOLTIP }

/** One panel for each value of a variable, side by side or below each other. */
data class Repeat(val variable: String, val isVertical: Boolean = false, val maxPerRow: Int? = null)

sealed interface Layout {
    /** Panels at fixed places on 24 columns. */
    data class Grid(val items: List<GridItem>) : Layout

    /** Panels that share the width evenly. */
    data class Auto(
        val items: List<AutoItem>,
        val maxColumns: Int = 3,
        /** In dp. */
        val minColumnWidth: Int = 400,
        /** In dp. */
        val rowHeight: Int = 320,
    ) : Layout

    data class Rows(val rows: List<Section>) : Layout

    data class Tabs(val tabs: List<Section>) : Layout
}

/** [y] and [h] count units of 30 px plus 8 px between them. */
data class GridItem(val panel: String, val x: Int, val y: Int, val w: Int, val h: Int, val repeat: Repeat? = null)

data class AutoItem(val panel: String, val repeat: Repeat? = null, val showIf: ShowIf? = null)

/** A row or a tab. */
data class Section(
    val title: String,
    val layout: Layout,
    val isCollapsed: Boolean = false,
    /** Holds the panels above the first row, or a row that was told not to show its title. */
    val hideHeader: Boolean = false,
    val repeat: Repeat? = null,
    val showIf: ShowIf? = null,
    /** Variables that only exist in here. */
    val variables: List<Variable> = emptyList(),
)

/** When to show a panel, row or tab. */
data class ShowIf(val conditions: List<Condition>, val all: Boolean = true, /** False to hide it instead. */ val show: Boolean = true)

sealed interface Condition {
    /** [operator] is equals, notEquals, matches or notMatches. */
    data class VariableIs(val variable: String, val operator: String, val value: String) : Condition

    data class HasData(val value: Boolean) : Condition

    /** The time range is at most this long, such as "7d". */
    data class TimeRangeAtMost(val value: String) : Condition

    /** Something this app doesn't know, taken as true. */
    data object Unknown : Condition
}

class DataSourceRef(val type: String?, /** A UID, a name in old dashboards, or a variable such as "${'$'}{ds}". */ val uid: String?) {
    override fun equals(other: Any?) = other is DataSourceRef && other.type == type && other.uid == uid
    override fun hashCode() = 31 * type.hashCode() + uid.hashCode()
    override fun toString() = "$type/$uid"
}

class Panel(
    /** Unique in the dashboard, such as "panel-3". Used in `viewPanel` links. */
    val key: String,
    val id: Int,
    /** The plugin that draws it. Old types are already replaced by their successors. */
    val type: String,
    val title: String,
    val description: String? = null,
    val isTransparent: Boolean = false,
    val links: List<DataLink> = emptyList(),
    /** The options of the plugin, never null. */
    val options: JSONObject = JSONObject(),
    val fieldConfig: FieldConfigSource = FieldConfigSource(),
    val dataSource: DataSourceRef? = null,
    val queries: List<PanelQuery> = emptyList(),
    val transformations: List<Transformation> = emptyList(),
    val queryOptions: QueryOptions = QueryOptions(),
    /** Set when the panel lives in the library. */
    val libraryPanelName: String? = null,
)

class PanelQuery(
    val refId: String,
    val isHidden: Boolean,
    val dataSource: DataSourceRef?,
    /** What the data source gets, without the datasource, refId and hide. */
    val model: JSONObject,
    /** Taken into account by [io.github.yogevm15.grafana.dashboard.load.arrange], which leaves out the queries that aren't wanted now. */
    val showIf: ShowIf? = null,
)

data class QueryOptions(
    val maxDataPoints: Int? = null,
    /** The shortest interval, such as "30s". */
    val minInterval: String? = null,
    /** Such as "1h": replaces the start of the dashboard's time range. */
    val timeFrom: String? = null,
    /** Such as "1d": moves the time range back. */
    val timeShift: String? = null,
    /** Such as "1d", or "__previousPeriod": also asks for the data of an earlier time, to compare with. */
    val timeCompare: String? = null,
    val hideTimeOverride: Boolean = false,
)

class Transformation(
    val id: String,
    val options: JSONObject,
    val isDisabled: Boolean = false,
    /** Which frames it works on. The others pass through. */
    val filter: Matcher? = null,
    /** "annotations" for those that work on annotations, else null. */
    val topic: String? = null,
)

class AnnotationQuery(
    val name: String,
    val isEnabled: Boolean,
    val isHidden: Boolean,
    val color: String?,
    /** Grafana's own annotations and alert changes of this dashboard. */
    val isBuiltIn: Boolean,
    val dataSource: DataSourceRef?,
    val query: JSONObject,
    /** The ids of the panels to show it on, or to leave out. */
    val panelIds: Set<Int>? = null,
    val excludePanels: Boolean = false,
    /** Which fields hold the time, title, text and tags. */
    val mappings: JSONObject? = null,
)

data class DashboardLink(
    val title: String,
    /** "link", or "dashboards" for all with one of [tags]. */
    val type: String,
    val url: String?,
    val tags: List<String> = emptyList(),
    val asDropdown: Boolean = false,
    val includeVars: Boolean = false,
    val keepTime: Boolean = false,
    val tooltip: String? = null,
    val icon: String? = null,
    val targetBlank: Boolean = false,
)
