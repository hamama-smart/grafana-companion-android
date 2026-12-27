package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.VariableState

/** A panel on the screen. A repeated one is there several times, each with its own [scoped] variables. */
data class PlacedPanel(
    /** Unique on the screen, and the same after each refresh. */
    val id: String,
    val panel: Panel,
    val scoped: Map<String, ScopedVar> = emptyMap(),
    /** Its place on 24 columns. In an automatic grid, only the order counts. */
    val x: Int = 0, val y: Int = 0, val w: Int = 24, val h: Int = 8,
    /** Shown only when it has data (true) or when it has none (false). */
    val needsData: Boolean? = null,
)

/** The dashboard's layout with repeats laid out and hidden parts left out. */
sealed interface Placed {
    data class Grid(val panels: List<PlacedPanel>) : Placed
    data class Auto(val panels: List<PlacedPanel>, val maxColumns: Int, val minColumnWidth: Int, val rowHeight: Int) : Placed
    data class Rows(val rows: List<PlacedSection>) : Placed
    data class Tabs(val tabs: List<PlacedSection>) : Placed
}

data class PlacedSection(
    val id: String,
    /** With variables still to be filled in, by [scoped] too. */
    val title: String,
    val content: Placed,
    val isCollapsed: Boolean = false,
    val hideHeader: Boolean = false,
    val scoped: Map<String, ScopedVar> = emptyMap(),
    val variables: List<Variable> = emptyList(),
)

/** Lays out repeats and evaluates conditions, for the current values of the variables. */
fun arrange(dashboard: Dashboard, variables: List<VariableState>, rangeMs: Long): Placed = TODO("load")

/** All panels, in reading order. */
fun Placed.allPanels(): List<PlacedPanel> = when (this) {
    is Placed.Grid -> panels.sortedWith(compareBy({ it.y }, { it.x }))
    is Placed.Auto -> panels
    is Placed.Rows -> rows.flatMap { it.content.allPanels() }
    is Placed.Tabs -> tabs.flatMap { it.content.allPanels() }
}
