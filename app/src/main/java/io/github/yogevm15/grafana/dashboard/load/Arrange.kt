package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Condition
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.GridItem
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.Repeat
import io.github.yogevm15.grafana.dashboard.model.Section
import io.github.yogevm15.grafana.dashboard.model.ShowIf
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.vars.JsRegex
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.dashboard.vars.parseCustom
import io.github.yogevm15.grafana.dashboard.vars.parseCustomJson
import io.github.yogevm15.grafana.dashboard.vars.settle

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
    /** What Grafana's own links call it: the first copy of a repeated panel has its value in front there, too. */
    val path: String = id,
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

/**
 * Lays out repeats and evaluates conditions, for the current values of the variables.
 *
 * The first copy of a repeated panel has the panel's own key as its id, the others what Grafana's links have:
 * `value$panel-3`, with the values of all repeats around it, from the outside in.
 */
fun arrange(dashboard: Dashboard, variables: List<VariableState>, rangeMs: Long): Placed =
    Arrangement(dashboard, variables, rangeMs).place(dashboard.layout, Scope(), "")

/** All panels, in reading order. */
fun Placed.allPanels(): List<PlacedPanel> = when (this) {
    is Placed.Grid -> panels.sortedWith(compareBy({ it.y }, { it.x }))
    is Placed.Auto -> panels
    is Placed.Rows -> rows.flatMap { it.content.allPanels() }
    is Placed.Tabs -> tabs.flatMap { it.content.allPanels() }
}

/** The panel a `viewPanel` link means, also one from an older Grafana: "panel-3", "3", "value$panel-3", "panel-3-clone-1". */
fun Placed.findPanel(link: String): PlacedPanel? {
    val panels = allPanels()
    val key = link.substringAfterLast('$').substringBefore("-clone-").let { if (it.toIntOrNull() != null) "panel-$it" else it }
    return panels.firstOrNull { it.path == link || it.id == link } ?: panels.firstOrNull { it.panel.key == key }
}

/** Where in the dashboard something is: inside of which copies, and which variables only exist there. */
private class Scope(
    val vars: Map<String, ScopedVar> = emptyMap(),
    /** Variables of the sections around it. */
    val states: Map<String, VariableState> = emptyMap(),
    /** The values of the repeats around it. */
    val copyOf: List<String> = emptyList(),
    val isFirstCopy: Boolean = true,
) {
    /** One for each value to repeat [name] for. */
    fun copies(name: String, options: List<Option>): List<Scope> = options.mapIndexed { i, option ->
        Scope(vars + (name to ScopedVar(option.value, option.text)), states - name, copyOf + option.value, isFirstCopy && i == 0)
    }

    fun path(key: String): String = (copyOf + key).joinToString("$")

    fun id(key: String): String = if (isFirstCopy) key else path(key)
}

private class Arrangement(private val dashboard: Dashboard, variables: List<VariableState>, private val rangeMs: Long) {
    private val states = variables.associateBy { it.name }
    private val all = variables
    private val ids = mutableSetOf<String>()

    /** [at] is where the layout is, to tell apart rows and tabs that have nothing else. */
    fun place(layout: Layout, scope: Scope, at: String): Placed = when (layout) {
        is Layout.Grid -> Placed.Grid(grid(layout.items, scope))
        is Layout.Auto -> Placed.Auto(
            layout.items.flatMap { item ->
                copies(item.repeat, scope).mapNotNull { copy ->
                    when (val shown = item.showIf.evaluate(copy, canAskForData = true)) {
                        is Shown.If -> placed(item.panel, copy, needsData = shown.hasData)
                        Shown.Yes -> placed(item.panel, copy)
                        Shown.No -> null
                    }
                }
            },
            layout.maxColumns, layout.minColumnWidth, layout.rowHeight,
        )
        is Layout.Rows -> Placed.Rows(sections(layout.rows, scope, "${at}row"))
        is Layout.Tabs -> Placed.Tabs(sections(layout.tabs, scope, "${at}tab"))
    }

    private fun sections(sections: List<Section>, scope: Scope, at: String): List<PlacedSection> = sections.flatMapIndexed { i, section ->
        copies(section.repeat, scope).mapNotNull { copy ->
            if (section.showIf.evaluate(copy, canAskForData = false) == Shown.No) return@mapNotNull null
            val inner = copy.withVariables(section.variables)
            PlacedSection(
                id = unique(copy.id("$at-$i")), title = section.title, content = place(section.layout, inner, "$at-$i-"), isCollapsed = section.isCollapsed,
                hideHeader = section.hideHeader, scoped = inner.vars, variables = section.variables,
            )
        }
    }

    private fun Scope.withVariables(own: List<Variable>): Scope {
        if (own.isEmpty()) return this
        val loaded = own.mapNotNull { v -> all.firstOrNull { it.variable == v } }
        // One that shares its name with another isn't known elsewhere, so its value has to come along.
        val hidden = own.filter { v -> loaded.none { it.variable == v } }.map { it.asSaved() }
        return Scope(
            vars - own.map { it.name }.toSet() + hidden.mapNotNull { state -> state.scoped()?.let { state.name to it } },
            states + (loaded + hidden).associateBy { it.name }, copyOf, isFirstCopy,
        )
    }

    private fun copies(repeat: Repeat?, scope: Scope): List<Scope> =
        repeat?.let { scope.copies(it.variable, valuesFor(it.variable, scope)) }?.ifEmpty { null } ?: listOf(scope)

    /** Empty when there's nothing to repeat: the variable has no value or isn't one with values to pick. */
    private fun valuesFor(name: String, scope: Scope): List<Option> {
        val state = scope.states[name] ?: if (name in scope.vars) return emptyList() else states[name] ?: return emptyList()
        val variable = state.variable as? Variable.Listed ?: return emptyList()
        // "All" is always each of the values, even when queries get something else for it.
        val options = if (state.choice.isAll) state.options.ifEmpty { variable.options } else state.choice.options
        return options.filter { it.value != Choice.ALL }.distinctBy { it.value }
    }

    private fun placed(key: String, scope: Scope, x: Int = 0, y: Int = 0, w: Int = COLUMNS, h: Int = 8, needsData: Boolean? = null): PlacedPanel? {
        val panel = dashboard.panels[key] ?: return null
        val queries = panel.queries.filter { it.showIf.evaluate(scope, canAskForData = false) != Shown.No }
        val shown = if (queries.size == panel.queries.size) panel else panel.with(queries)
        return PlacedPanel(unique(scope.id(key)), shown, scope.vars, x, y, w, h, needsData, scope.path(key))
    }

    private fun unique(id: String): String = generateSequence(id) { "$it'" }.first(ids::add)

    private class Block(val item: GridItem, val copies: List<Scope>) {
        val h = item.h.coerceIn(1, MAX_HEIGHT)
        /** Copies side by side always have the whole width. */
        val isAcross = item.repeat?.isVertical == false
        val w = if (isAcross) COLUMNS else item.w.coerceIn(1, COLUMNS)
        val x = item.x.coerceIn(0, COLUMNS - w)
        val columns = if (isAcross) minOf(copies.size, item.repeat?.maxPerRow ?: 4) else 1
        val height = h * ((copies.size + columns - 1) / columns)
        var y = item.y.coerceAtLeast(0)
        val bottom get() = y + height

        fun isBeside(other: Block) = x + w <= other.x || other.x + other.w <= x
    }

    /** As Grafana's grid does: everything moves up until it touches something, and down when a repeated panel needs the room. */
    private fun grid(items: List<GridItem>, scope: Scope): List<PlacedPanel> {
        val blocks = items.filter { it.panel in dashboard.panels }.map { Block(it, copies(it.repeat, scope)) }.sortedWith(compareBy({ it.y }, { it.x }))
        val settled = mutableListOf<Block>()
        blocks.forEach { block ->
            val inWay = settled.filter { !it.isBeside(block) }
            block.y = minOf(block.y, settled.maxOfOrNull { it.bottom } ?: 0)
            fun hit() = inWay.firstOrNull { it.y < block.bottom && block.y < it.bottom }
            if (hit() == null) {
                block.y = inWay.filter { it.bottom <= block.y }.maxOfOrNull { it.bottom } ?: 0
            } else {
                while (true) block.y = hit()?.bottom ?: break
            }
            settled += block
        }
        return settled.flatMap { block ->
            block.copies.mapIndexedNotNull { i, copy ->
                val column = i % block.columns
                val left = if (block.isAcross) column * COLUMNS / block.columns else block.x
                val right = if (block.isAcross) (column + 1) * COLUMNS / block.columns else block.x + block.w
                placed(block.item.panel, copy, left, block.y + i / block.columns * block.h, (right - left).coerceAtLeast(1), block.h)
            }
        }.sortedWith(compareBy({ it.y }, { it.x }))
    }

    private sealed interface Shown {
        data object Yes : Shown
        data object No : Shown
        data class If(val hasData: Boolean) : Shown
    }

    /** What can't be known doesn't count, as in Grafana. */
    private fun ShowIf?.evaluate(scope: Scope, canAskForData: Boolean): Shown {
        if (this == null) return Shown.Yes
        val results = conditions.mapNotNull { c ->
            when (c) {
                is Condition.HasData -> if (canAskForData) Shown.If(c.value) else null
                is Condition.TimeRangeAtMost -> duration(c.value)?.let { yesNo(rangeMs <= it) }
                is Condition.VariableIs -> holds(c, scope)?.let(::yesNo)
                Condition.Unknown -> null
            }
        }
        if (results.isEmpty()) return Shown.Yes
        // One of these settles it, and the opposite says nothing.
        val decides = if (all) Shown.No else Shown.Yes
        val open = results.filterIsInstance<Shown.If>().distinct()
        val result = if (decides in results || open.size > 1) decides else open.firstOrNull() ?: yesNo(all)
        return when {
            show -> result
            result is Shown.If -> Shown.If(!result.hasData)
            else -> yesNo(result == Shown.No)
        }
    }

    private fun yesNo(value: Boolean): Shown = if (value) Shown.Yes else Shown.No

    private fun holds(condition: Condition.VariableIs, scope: Scope): Boolean? {
        val name = condition.variable
        val state = scope.states[name]
        val values = when {
            state != null -> state.values()
            name in scope.vars -> listOf(scope.vars.getValue(name).value.toString())
            else -> (states[name] ?: return null).values()
        }.ifEmpty { listOf("") }
        val isNot = condition.operator in listOf("notEquals", "!=", "notMatches", "!~")
        val holds = if (condition.operator in listOf("matches", "=~", "notMatches", "!~")) {
            val regex = JsRegex.parseOrNull("/${condition.value}/") ?: return null
            values.any(regex::matches)
        } else {
            condition.value in values
        }
        return holds != isNot
    }
}

private const val MAX_HEIGHT = 200

private fun VariableState.values(): List<String> {
    val listed = variable as? Variable.Listed
    return if (choice.isAll) listOf(Choice.ALL) + (listed?.allValue?.let(::listOf) ?: options.map { it.value }) else choice.values
}

/** The value as others see it, null when there's none. */
private fun VariableState.scoped(): ScopedVar? {
    if (choice.isAll) {
        val every = options.map { it.value }.filter { it != Choice.ALL }
        return ScopedVar(every.ifEmpty { (variable as? Variable.Listed)?.allValue ?: return null }, "All")
    }
    val picked = choice.options.ifEmpty { return null }
    return if (picked.size == 1) ScopedVar(picked[0].value, picked[0].text) else ScopedVar(picked.map { it.value }, picked.joinToString(" + ") { it.text })
}

/** A variable of a row or tab with what was saved, or else its first value. */
private fun Variable.asSaved(): VariableState {
    if (this !is Variable.Listed) return VariableState(this, choice = current)
    val options = options.ifEmpty { if (this is Variable.Custom) (if (isJson) parseCustomJson(query) else parseCustom(query)).orEmpty() else emptyList() }
    return VariableState(this, options, settle(current, options, keepUnknown = true))
}

private fun Panel.with(queries: List<PanelQuery>) = Panel(
    key, id, type, title, description, isTransparent, links, options, fieldConfig, dataSource, queries, transformations, queryOptions, libraryPanelName,
)

private val UNITS = mapOf(
    "ms" to 1L, "s" to 1000L, "m" to 60_000L, "h" to 3_600_000L, "d" to 86_400_000L, "w" to 604_800_000L, "M" to 2_592_000_000L, "y" to 31_536_000_000L,
)

/** "7d" in ms. */
private fun duration(text: String): Long? = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(ms|[smhdwMy])").matchEntire(text.trim())
    ?.let { (it.groupValues[1].toDouble() * UNITS.getValue(it.groupValues[2])).toLong() }
