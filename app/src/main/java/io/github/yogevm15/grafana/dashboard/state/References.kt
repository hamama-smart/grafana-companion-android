package io.github.yogevm15.grafana.dashboard.state

import io.github.yogevm15.grafana.dashboard.model.Condition
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.Section
import io.github.yogevm15.grafana.dashboard.model.ShowIf
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.vars.referencedVariables

/** Where a query goes: the panel's own choice counts, unless it leaves it to the queries. */
internal fun Panel.sourceOf(query: PanelQuery): DataSourceRef? =
    dataSource?.takeIf { it.uid != null && it.uid != DataSources.MIXED && it.uid != DataSources.EXPRESSION && query.dataSource?.uid != DataSources.EXPRESSION }
        ?: query.dataSource ?: dataSource

/** Which variables the parts of a dashboard are made from, so that a change only loads again what it changes. */
internal class References(
    private val dashboard: Dashboard,
    /** Those of the dashboard and of its rows and tabs. */
    private val variables: List<Variable>,
    /** A variable and those made from it. */
    private val dependentOn: (String) -> Set<String>,
) {
    private val all = variables.map { it.name }.toSet()
    private val byPanel = mutableMapOf<String, Set<String>>()

    /** Those that decide which panels, rows and tabs there are, and which of their queries run. */
    val layout: Set<String> = mutableSetOf<String>().also { set ->
        set.collect(dashboard.layout)
        dashboard.panels.values.forEach { panel -> panel.queries.forEach { set.collect(it.showIf) } }
    }

    /** Those that load again for another time range, and everything made from them. */
    val timed: Set<String> = variables.flatMap { v ->
        when {
            v is Variable.Query && v.refresh == Variable.Refresh.ON_TIME_CHANGE -> dependentOn(v.name)
            // It's only worked out when it's used.
            v is Variable.Interval && v.auto -> dependentOn(v.name) - v.name
            else -> emptySet()
        }
    }.toSet()

    fun of(panel: Panel): Set<String> = byPanel.getOrPut(panel.key) { find(dashboard.panels[panel.key] ?: panel, mutableSetOf()) }

    private fun find(panel: Panel, seen: MutableSet<Int>): Set<String> {
        if (!seen.add(panel.id)) return emptySet()
        val parts = buildList<Any?> {
            add(panel.title)
            add(panel.description)
            add(panel.dataSource?.uid)
            panel.queries.forEach {
                add(it.dataSource?.uid)
                add(it.model)
            }
            panel.transformations.forEach {
                add(it.options)
                add(it.filter?.options)
            }
            panel.links.forEach {
                add(it.title)
                add(it.url)
            }
            panel.queryOptions.run { addAll(listOf(minInterval, timeFrom, timeShift, timeCompare)) }
        }
        val named = referencedVariables(parts).known().toMutableSet()
        // Filters go into every query, whether it mentions them or not.
        if (panel.queries.isNotEmpty()) variables.filter { it is Variable.AdHoc || it is Variable.GroupBy }.mapTo(named) { it.name }
        reusedBy(panel).forEach { named += find(it, seen) }
        // A value may be made from other variables in turn.
        var before = -1
        while (before != named.size) {
            before = named.size
            variables.filter { it.name in named }.forEach { v ->
                named += referencedVariables(v.current.values + listOfNotNull((v as? Variable.Listed)?.allValue)).known()
            }
        }
        return named
    }

    /** The panels whose data [panel] shows in place of its own. */
    fun reusedBy(panel: Panel): List<Panel> = panel.queries
        .filter { panel.sourceOf(it)?.uid == DataSources.DASHBOARD }
        .mapNotNull { query -> query.model.text("panelId")?.toIntOrNull()?.let { id -> dashboard.panels.values.firstOrNull { it.id == id } } }

    /** Whether [panel] shows the data of [other], directly or through more panels. */
    fun leadsTo(panel: Panel, other: Panel, seen: MutableSet<Int> = mutableSetOf()): Boolean =
        panel.id == other.id || seen.add(panel.id) && reusedBy(panel).any { leadsTo(it, other, seen) }

    private fun Set<String>.known(): Set<String> = if ("__all_variables" in this) all else this intersect all

    private fun MutableSet<String>.collect(layout: Layout) {
        fun sections(list: List<Section>) = list.forEach {
            it.repeat?.let { r -> add(r.variable) }
            collect(it.showIf)
            collect(it.layout)
        }
        when (layout) {
            is Layout.Grid -> layout.items.forEach { item -> item.repeat?.let { add(it.variable) } }
            is Layout.Auto -> layout.items.forEach { item ->
                item.repeat?.let { add(it.variable) }
                collect(item.showIf)
            }
            is Layout.Rows -> sections(layout.rows)
            is Layout.Tabs -> sections(layout.tabs)
        }
    }

    private fun MutableSet<String>.collect(showIf: ShowIf?) {
        showIf?.conditions?.filterIsInstance<Condition.VariableIs>()?.mapTo(this) { it.variable }
    }
}
