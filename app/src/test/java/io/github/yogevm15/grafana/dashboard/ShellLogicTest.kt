package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.AnnotationQuery
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.ui.Content
import io.github.yogevm15.grafana.dashboard.ui.Mark
import io.github.yogevm15.grafana.dashboard.ui.annotationsFor
import io.github.yogevm15.grafana.dashboard.ui.contentOf
import io.github.yogevm15.grafana.dashboard.ui.marksOf
import io.github.yogevm15.grafana.dashboard.ui.offered
import io.github.yogevm15.grafana.dashboard.ui.queryTexts
import io.github.yogevm15.grafana.dashboard.ui.searchOptions
import io.github.yogevm15.grafana.dashboard.ui.toCsv
import io.github.yogevm15.grafana.dashboard.ui.toggled
import io.github.yogevm15.grafana.dashboard.ui.withFilter
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellLogicTest {
    private fun o(vararg names: String) = names.map { Option(it, it) }

    @Test fun `options have what is picked on top, each once`() {
        val all = listOf(Option("All", Choice.ALL)) + o("a", "b", "b", "c")
        assertEquals(o("a", "b", "c"), offered(all, emptyList()))
        assertEquals("one that is gone stays until it's unpicked", o("c", "old", "a", "b"), offered(all, o("c", "old")))
        assertEquals(o("a", "b", "c"), offered(all, listOf(Option("All", Choice.ALL))))
    }

    @Test fun `search finds every word in text or value`() {
        val options = listOf(Option("Web 1", "10.0.0.1:9090"), Option("Web 2", "10.0.0.2:9090"), Option("Mail", "10.0.0.3:25"))
        assertEquals(2, searchOptions(options, "WEB").size)
        assertEquals("Web 2", searchOptions(options, "web .2:").single().text)
        assertEquals(options, searchOptions(options, "  "))
        assertTrue(searchOptions(options, "x").isEmpty())
    }

    @Test fun `several values are ticked one by one`() {
        val a = Option("a", "a")
        assertEquals(listOf("a"), toggled(Choice.of(Choice.ALL), a).values)
        assertEquals(listOf("b", "a"), toggled(Choice.of("b"), a).values)
        assertEquals(emptyList<String>(), toggled(Choice.of("a"), a).values)
    }

    @Test fun `a filter is added or replaced`() {
        val (x, y, z) = listOf("x", "y", "z").map { AdHocFilter(it, "=", "1") }
        assertEquals(listOf(x, y), withFilter(listOf(x), null, y))
        assertEquals(listOf(z, y), withFilter(listOf(x, y), 0, z))
        assertEquals("the one that was edited is gone", listOf(x, z), withFilter(listOf(x), 5, z))
    }

    @Test fun `tables are written for spreadsheets`() {
        val frame = Frame("f", "A", listOf(times(2, NOW, NOW + 60_000), numbers("a,b", 1.5, null), texts("Name", "say \"hi\"", "=1+1"), numbers("big", 12000000.0, Double.NaN)))
        val csv = toCsv(processFields(listOf(frame), FieldConfigSource(), FieldEnv(false, UTC)), UTC)
        assertEquals("Time,\"a,b\",Name,big\r\n2026-12-27 12:00:00,1.5,\"say \"\"hi\"\"\",12000000\r\n2026-12-27 12:01:00,,'=1+1,\r\n", csv)
        assertEquals("", toCsv(emptyList(), UTC))
    }

    @Test fun `queries are shown as they ran`() {
        fun query(id: String, model: JSONObject, isHidden: Boolean = false) = PanelQuery(id, isHidden, null, model)
        val queries = listOf(
            query("A", JSONObject().put("expr", "up")), query("B", JSONObject().put("rawSql", "select 1")), query("C", JSONObject().put("expr", "x"), isHidden = true),
            query("D", JSONObject().put("scenarioId", "random")),
        )
        val texts = queryTexts(queries, listOf(Frame(refId = "A", meta = FrameMeta(executedQuery = "Expr: up"))), Interpolator.None)
        assertEquals(listOf("A", "B", "D"), texts.map { it.refId })
        assertEquals(listOf("Expr: up", "select 1"), texts.take(2).map { it.text })
        assertEquals("sql", texts[1].language)
        assertTrue("random" in texts[2].text)
    }

    @Test fun `annotations go to their panels`() {
        fun query(name: String, ids: Set<Int>?, exclude: Boolean = false, isBuiltIn: Boolean = false) = AnnotationQuery(name, true, false, null, isBuiltIn, null, JSONObject(), ids, exclude)
        fun event(source: String, panel: Int? = null) = Annotation(1, 1, null, source, emptyList(), null, source, panelId = panel)
        val dashboard = Dashboard("a", "a", annotations = listOf(query("all", null), query("only", setOf(1)), query("others", setOf(1), true), query("mine", null, isBuiltIn = true)))
        val events = listOf(event("all"), event("only"), event("others"), event("mine", 1), event("mine", 2), event("mine", 0))
        assertEquals(listOf("all", "only", "mine", "mine"), annotationsFor(panel("timeseries"), dashboard, events).map { it.text })
    }

    @Test fun `old data stays when loading fails`() {
        val type = PANEL_TYPES.getValue("timeseries")
        val problem = QueryProblem.Failed("no")
        assertEquals(Content.LOADING, contentOf(type, PanelState(isLoading = true), null))
        assertEquals(Content.PROBLEM, contentOf(type, PanelState(problem = problem), null))
        assertEquals(Content.ELSEWHERE, contentOf(null, PanelState(), null))
        assertEquals(Content.ELSEWHERE, contentOf(type, PanelState(problem = QueryProblem.NeedsBrowser("x")), null))
        assertEquals(Content.DATA, contentOf(PANEL_TYPES.getValue("text"), PanelState(), null))
        assertEquals(listOf(Mark.FIRING, Mark.FAILED), marksOf(PanelState(problem = problem, alertState = "alerting"), Content.DATA, false))
        assertEquals("the panel says it itself", emptyList<Mark>(), marksOf(PanelState(problem = problem), Content.PROBLEM, false))
    }
}
