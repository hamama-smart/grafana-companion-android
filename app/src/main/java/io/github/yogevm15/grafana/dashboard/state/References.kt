package io.github.yogevm15.grafana.dashboard.state

import io.github.yogevm15.grafana.assistant.engine.int
import io.github.yogevm15.grafana.dashboard.model.Condition
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.Section
import io.github.yogevm15.grafana.dashboard.model.ShowIf
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.query.DataSources

/** Which variables the parts of a dashboard are made from, so that a change only loads again what it changes. */
internal class References(private val dashboard: Dashboard) {
    private val all = dashboard.variables.map { it.name }.toSet()
    private val byPanel = mutableMapOf<String, Set<String>>()

    /** Those that decide which panels, rows and tabs there are. */
    val layout: Set<String> = mutableSetOf<String>().also { it.collect(dashboard.layout) }

    /** Those whose values depend on the time range, and everything made from them. */
    val timed: Set<String> = dashboard.variables
        .filter { it is Variable.Query && it.refresh == Variable.Refresh.ON_TIME_CHANGE }
        .flatMap { listOf(it.name) + dependents(it.name) }.toSet()

    /** The variables that load again when [name] changes. */
    fun dependents(name: String): Set<String> {
        val found = mutableSetOf<String>()
        var last = setOf(name)
        while (last.isNotEmpty()) {
            last = dashboard.variables.filter { v -> v.name !in found && v.name != name && last.any { it in sourceOf(v) } }.map { it.name }.toSet()
            found += last
        }
        return found
    }

    fun of(panel: Panel): Set<String> = byPanel.getOrPut(panel.key) { find(panel, mutableSetOf()) }

    private fun find(panel: Panel, seen: MutableSet<Int>): Set<String> {
        if (!seen.add(panel.id)) return emptySet()
        val texts = buildList {
            add(panel.title)
            add(panel.description)
            add(panel.dataSource?.uid)
            panel.queries.forEach {
                add(it.dataSource?.uid)
                add(it.model.toString())
            }
            panel.transformations.forEach {
                add(it.options.toString())
                add(it.filter?.options?.toString())
            }
            panel.links.forEach {
                add(it.title)
                add(it.url)
            }
            panel.queryOptions.run { addAll(listOf(minInterval, timeFrom, timeShift)) }
        }
        val named = texts.filterNotNull().flatMap(::namesIn).toMutableSet()
        // Filters go into every query, whether it mentions them or not.
        if (panel.queries.isNotEmpty()) dashboard.variables.filter { it is Variable.AdHoc || it is Variable.GroupBy }.mapTo(named) { it.name }
        reusedBy(panel)?.let { named += find(it, seen) }
        // A value may be made from other variables in turn.
        var before = -1
        while (before != named.size) {
            before = named.size
            dashboard.variables.filter { it.name in named }.forEach { v -> v.current.values.forEach { named += namesIn(it) } }
        }
        return named
    }

    /** The panel whose data [panel] shows, if it has none of its own. */
    fun reusedBy(panel: Panel): Panel? {
        val query = panel.queries.firstOrNull { (it.dataSource ?: panel.dataSource)?.uid == DataSources.DASHBOARD } ?: return null
        val id = query.model.int("panelId") ?: return null
        return dashboard.panels.values.firstOrNull { it.id == id }
    }

    private fun sourceOf(variable: Variable): Set<String> = when (variable) {
        is Variable.Query -> listOf(variable.query.toString(), variable.regex, variable.dataSource?.uid)
        is Variable.Custom -> listOf(variable.query)
        is Variable.DataSource -> listOf(variable.regex)
        is Variable.Interval -> listOf(variable.query)
        is Variable.AdHoc -> listOf(variable.dataSource?.uid)
        is Variable.GroupBy -> listOf(variable.dataSource?.uid)
        else -> emptyList()
    }.filterNotNull().flatMap(::namesIn).toSet()

    private fun namesIn(text: String): Set<String> {
        if ('$' !in text && "[[" !in text) return emptySet()
        val names = NAME.findAll(text).mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }.toSet()
        return if ("__all_variables" in names) all else names intersect all
    }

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

    private companion object {
        val NAME = Regex("""\$(\w+)|\$\{(\w+)[^}]*\}|\[\[(\w+)[^\]]*\]\]""")
    }
}
