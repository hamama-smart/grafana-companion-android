package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.allPanels
import io.github.yogevm15.grafana.dashboard.load.arrange
import io.github.yogevm15.grafana.dashboard.load.findPanel
import io.github.yogevm15.grafana.dashboard.model.AutoItem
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
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrangeTest {
    private val hour = 3_600_000L

    private fun custom(name: String, picked: List<String>, options: List<String> = picked, isAll: Boolean = false, allValue: String? = null) = VariableState(
        Variable.Custom(name, null, null, Variable.Hide.NO, Choice(), true, true, allValue, true, emptyList(), options.joinToString(",")),
        listOf(Option("All", Choice.ALL)) + options.map { Option("The $it", it) },
        if (isAll) Choice.of(Choice.ALL) else Choice(picked.map { Option("The $it", it) }),
    )

    private fun place(layout: Layout, vararg variables: VariableState, range: Long = hour, panels: List<Panel> = (1..6).map { Panel("panel-$it", it, "stat", "P$it") }): Placed =
        arrange(Dashboard("u", "D", layout = layout, panels = panels.associateBy { it.key }), variables.toList(), range)

    private fun grid(vararg items: GridItem) = Layout.Grid(items.toList())

    private fun PlacedPanel.at() = "$id $x,$y ${w}x$h"

    private fun Placed.at() = allPanels().map { it.at() }

    @Test
    fun `copies side by side push down what is below`() {
        val layout = grid(GridItem("panel-1", 6, 0, 6, 4, Repeat("v", maxPerRow = 2)), GridItem("panel-2", 0, 4, 24, 3), GridItem("panel-3", 0, 20, 12, 3))
        assertEquals(
            listOf("panel-1 0,0 12x4", "b\$panel-1 12,0 12x4", "c\$panel-1 0,4 12x4", "panel-2 0,8 24x3", "panel-3 0,11 12x3"),
            place(layout, custom("v", listOf("a", "b", "c"))).at(),
        )
        // Four in a row unless it says something else, and one alone has it all.
        assertEquals(listOf(0, 6, 12, 18, 0), place(grid(GridItem("panel-1", 0, 0, 6, 4, Repeat("v"))), custom("v", listOf("a", "b", "c", "d", "e"))).allPanels().map { it.x })
        assertEquals(listOf("panel-1 0,0 24x4"), place(grid(GridItem("panel-1", 0, 0, 6, 4, Repeat("v"))), custom("v", listOf("a"))).at())
        // Five don't divide 24 evenly, but leave no gap.
        val five = place(grid(GridItem("panel-1", 0, 0, 6, 4, Repeat("v", maxPerRow = 5))), custom("v", listOf("a", "b", "c", "d", "e"))).allPanels()
        assertEquals(24, five.sumOf { it.w })
        five.zipWithNext { a, b -> assertEquals(a.x + a.w, b.x) }
    }

    @Test
    fun `copies below each other leave the panels beside them alone`() {
        val layout = grid(GridItem("panel-1", 0, 0, 12, 4, Repeat("v", isVertical = true)), GridItem("panel-2", 12, 0, 12, 4), GridItem("panel-3", 0, 4, 12, 4), GridItem("panel-4", 12, 4, 12, 4))
        assertEquals(
            listOf("panel-1 0,0 12x4", "panel-2 12,0 12x4", "b\$panel-1 0,4 12x4", "panel-4 12,4 12x4", "panel-3 0,8 12x4"),
            place(layout, custom("v", listOf("a", "b"))).at(),
        )
    }

    @Test
    fun `what to repeat for`() {
        val layout = grid(GridItem("panel-1", 0, 0, 6, 4, Repeat("v", isVertical = true)))
        fun values(state: VariableState?) = place(layout, *listOfNotNull(state).toTypedArray()).allPanels().map { it.scoped["v"]?.value }
        // "All" is every value, even when queries get something else for it.
        assertEquals(listOf<Any?>("a", "b", "c"), values(custom("v", emptyList(), listOf("a", "b", "c"), isAll = true, allValue = ".*")))
        assertEquals(listOf<Any?>("a", "b"), values(custom("v", listOf("a", "b", "a"), listOf("a", "b", "c"))))
        // One stays, with nothing set, when there's nothing to repeat for.
        assertEquals(listOf<Any?>(null), values(custom("v", emptyList())))
        assertEquals(listOf<Any?>(null), values(null))
        assertEquals(listOf<Any?>(null), values(VariableState(Variable.Constant("v", null, null, Variable.Hide.NO, Choice.of("x")), choice = Choice.of("x"))))
        assertEquals("The b", place(layout, custom("v", listOf("a", "b"))).allPanels()[1].scoped.getValue("v").text)
    }

    @Test
    fun `rows and panels repeat inside each other`() {
        val inner = grid(GridItem("panel-1", 0, 0, 6, 4, Repeat("p")), GridItem("panel-2", 0, 4, 6, 4, Repeat("r")))
        val placed = place(Layout.Rows(listOf(Section("Row \$r", inner, repeat = Repeat("r")), Section("Empty", grid()))), custom("r", listOf("a", "b")), custom("p", listOf("x", "y")))
        val rows = (placed as Placed.Rows).rows
        assertEquals(listOf("row-0", "b\$row-0", "row-1"), rows.map { it.id })
        assertEquals("b", rows[1].scoped.getValue("r").value)
        // A panel that repeats for the same variable as its row is there once.
        assertEquals(listOf("panel-1", "a\$y\$panel-1", "panel-2"), rows[0].content.allPanels().map { it.id })
        assertEquals(listOf("b\$x\$panel-1", "b\$y\$panel-1", "b\$panel-2"), rows[1].content.allPanels().map { it.id })
        assertEquals(mapOf("r" to "b", "p" to "y"), rows[1].content.allPanels()[1].scoped.mapValues { it.value.value })
        assertEquals(Placed.Grid(emptyList()), rows[2].content)

        fun found(link: String) = placed.findPanel(link)?.id
        assertEquals("panel-1", found("panel-1"))
        assertEquals("panel-1", found("a\$x\$panel-1"))
        assertEquals("b\$y\$panel-1", found("b\$y\$panel-1"))
        assertEquals("panel-2", found("2"))
        assertEquals("panel-2", found("panel-2-clone-1"))
        assertEquals("panel-2", found("gone\$panel-2"))
        assertNull(found("panel-9"))
    }

    @Test
    fun `tabs, automatic grids and the same panel twice`() {
        val auto = Layout.Auto(listOf(AutoItem("panel-1", Repeat("v")), AutoItem("panel-2"), AutoItem("panel-1"), AutoItem("gone")), 4, 100, 200)
        val placed = place(Layout.Tabs(listOf(Section("T", auto, repeat = Repeat("v")))), custom("v", listOf("a", "b"))) as Placed.Tabs
        assertEquals(listOf("tab-0", "b\$tab-0"), placed.tabs.map { it.id })
        val ids = placed.allPanels().map { it.id }
        assertEquals(6, ids.size)
        assertEquals(6, ids.toSet().size)
        assertEquals(Triple(4, 100, 200), (placed.tabs[0].content as Placed.Auto).let { Triple(it.maxColumns, it.minColumnWidth, it.rowHeight) })
    }

    @Test
    fun `odd places are put right`() {
        assertEquals(
            listOf("panel-2 0,0 24x1", "panel-1 14,1 10x4", "panel-3 0,5 24x200"),
            place(grid(GridItem("panel-1", 20, 3, 10, 4), GridItem("panel-2", -5, -2, 99, 0), GridItem("panel-3", 0, Int.MAX_VALUE, 24, Int.MAX_VALUE), GridItem("gone", 0, 0, 24, 9))).at(),
        )
        // On top of each other: the later one moves down.
        assertEquals(listOf("panel-1 0,0 12x4", "panel-2 6,4 12x4"), place(grid(GridItem("panel-1", 0, 0, 12, 4), GridItem("panel-2", 6, 0, 12, 4))).at())
    }

    @Test
    fun `variables of a row are there for its panels`() {
        val own = Variable.Custom("own", null, null, Variable.Hide.NO, Choice(), true, false, null, true, emptyList(), "a, The B : b, c\\,d")
        fun rows(variable: Variable) = Layout.Rows(listOf(Section("R", grid(GridItem("panel-1", 0, 0, 6, 4, Repeat("own", isVertical = true)), GridItem("panel-2", 6, 0, 6, 4)), variables = listOf(variable))))
        // It hides another one of the same name.
        val saved = place(rows(own), custom("own", listOf("outside"))) as Placed.Rows
        assertEquals(listOf("a", "a"), saved.allPanels().map { it.scoped.getValue("own").value })
        assertEquals(listOf(own), saved.rows.single().variables)
        val all = place(rows(own.copy(includeAll = true))).allPanels()
        assertEquals(listOf("a", "b", "c,d"), all.filter { it.panel.id == 1 }.map { it.scoped.getValue("own").value })
        assertEquals(listOf("a", "b", "c,d"), all.single { it.panel.id == 2 }.scoped.getValue("own").value)
        // One that's loaded as all others is filled in as all others; only what repeats has it set.
        val picked = VariableState(own, listOf(Option("a", "a"), Option("b", "b")), Choice.of("b"), isLocal = true)
        assertEquals(listOf("b", null), place(rows(own), picked).allPanels().map { it.scoped["own"]?.value })
    }

    private fun shown(showIf: ShowIf, vararg variables: VariableState, range: Long = hour): Any? =
        (place(Layout.Auto(listOf(AutoItem("panel-1", showIf = showIf))), *variables, range = range) as Placed.Auto).panels.singleOrNull().let { if (it == null) "hidden" else it.needsData }

    @Test
    fun `conditions on variables and time`() {
        fun variable(operator: String, value: String, state: VariableState = custom("v", listOf("a", "b"))) = shown(ShowIf(listOf(Condition.VariableIs("v", operator, value))), state) != "hidden"
        assertTrue(variable("equals", "a"))
        assertTrue(!variable("equals", "c"))
        assertTrue(!variable("notEquals", "b"))
        assertTrue(variable("matches", "^B|b$"))
        assertTrue(!variable("notMatches", "[ab]"))
        assertTrue(variable("equals", "", custom("v", emptyList())))
        assertTrue(variable("equals", "c", custom("v", emptyList(), listOf("a", "c"), isAll = true)))
        // What can't be decided shows the panel.
        assertTrue(variable("matches", "["))
        assertTrue(shown(ShowIf(listOf(Condition.VariableIs("other", "equals", "x"), Condition.Unknown))) != "hidden")

        val short = ShowIf(listOf(Condition.TimeRangeAtMost("7d")))
        assertNull(shown(short, range = 24 * hour))
        assertEquals("hidden", shown(short, range = 8 * 24 * hour))
        assertEquals("hidden", shown(short.copy(show = false)))
        // Which copy it is counts in a repeated row.
        val row = Section("R", grid(GridItem("panel-1", 0, 0, 6, 4)), repeat = Repeat("v"), showIf = ShowIf(listOf(Condition.VariableIs("v", "equals", "b"))))
        assertEquals(listOf("b\$panel-1"), place(Layout.Rows(listOf(row)), custom("v", listOf("a", "b"))).allPanels().map { it.id })
    }

    @Test
    fun `conditions on data are left to the screen`() {
        val data = Condition.HasData(true)
        val no = Condition.TimeRangeAtMost("1s")
        val yes = Condition.TimeRangeAtMost("1y")
        assertEquals(true, shown(ShowIf(listOf(data))))
        assertEquals(false, shown(ShowIf(listOf(data), show = false)))
        assertEquals(true, shown(ShowIf(listOf(data, yes))))
        assertEquals("hidden", shown(ShowIf(listOf(data, no))))
        assertEquals(null, shown(ShowIf(listOf(data, no), show = false)))
        assertEquals(true, shown(ShowIf(listOf(data, no), all = false)))
        assertEquals(null, shown(ShowIf(listOf(data, yes), all = false)))
        assertEquals("hidden", shown(ShowIf(listOf(data, Condition.HasData(false)))))
        assertEquals(null, shown(ShowIf(listOf(data, Condition.HasData(false)), all = false)))
    }

    @Test
    fun `queries with a condition`() {
        val always = PanelQuery("A", false, null, JSONObject())
        val short = PanelQuery("B", false, null, JSONObject(), ShowIf(listOf(Condition.TimeRangeAtMost("2h"))))
        val panel = Panel("panel-1", 1, "stat", "P", queries = listOf(always, short))
        fun refs(range: Long) = place(grid(GridItem("panel-1", 0, 0, 6, 4)), range = range, panels = listOf(panel)).allPanels().single().panel.queries.map { it.refId }
        assertEquals(listOf("A", "B"), refs(hour))
        assertEquals(listOf("A"), refs(3 * hour))
    }
}
