package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.load.parseClassic
import io.github.yogevm15.grafana.dashboard.load.parseV2
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Condition
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.GridItem
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.Repeat
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParseTest {
    private fun classic(json: String) = parseClassic("u", JSONObject(json))
    private fun v2(json: String) = parseV2("u", JSONObject(json))

    /** One panel of a dashboard in the classic format. */
    private fun panel(json: String, version: Int = 42): Panel = classic("""{"schemaVersion": $version, "panels": [$json]}""").panels.values.single()

    private fun Panel.override(name: String) = fieldConfig.overrides.filter { it.matcher.options == name }.flatMap { it.properties }.toMap()

    private fun json(value: Any?) = value as JSONObject

    @Test
    fun `nothing at all is an empty dashboard`() {
        for (d in listOf(classic("{}"), v2("{}"))) {
            assertEquals("now-6h", d.time.from)
            assertTrue(d.panels.isEmpty())
            assertTrue(d.annotations.single().isBuiltIn)
            assertEquals(Layout.Grid(emptyList()), d.layout)
        }
        // Lists and objects at the wrong places are taken as missing.
        assertTrue(classic("""{"panels": {"a": 1}, "templating": [], "time": "now", "tags": "x", "refresh": false}""").panels.isEmpty())
        assertEquals("timeseries", panel("{}").type)
    }

    @Test
    fun `the settings of a dashboard in both formats`() {
        fun check(d: Dashboard) {
            assertEquals("Servers", d.title)
            assertEquals(listOf("a", "b"), d.tags)
            assertEquals("now-1h", d.time.from)
            assertEquals("30s", d.refresh)
            assertEquals(listOf("10s", "30s"), d.refreshIntervals)
            assertEquals("utc", d.timezone)
            assertEquals(java.time.DayOfWeek.MONDAY, d.weekStart)
            assertEquals(CursorSync.TOOLTIP, d.cursorSync)
            assertTrue(d.hideTimePicker)
            assertEquals("Docs", d.links.single().title)
            assertTrue(d.links.single().keepTime && d.links.single().targetBlank && !d.links.single().includeVars)
        }
        val links = """"links": [{"title": "Docs", "type": "link", "url": "https://x.org", "keepTime": true, "targetBlank": true}, {"title": "nowhere", "type": "link"}]"""
        check(classic("""{"title": "Servers", "tags": ["a", "b"], "time": {"from": "now-1h", "to": "now"}, "refresh": "30s", "timezone": "utc", "weekStart": "monday", "graphTooltip": 2,
            "timepicker": {"hidden": true, "refresh_intervals": ["10s", "30s"]}, $links}"""))
        check(v2("""{"title": "Servers", "tags": ["a", "b"], "cursorSync": "Tooltip", $links,
            "timeSettings": {"from": "now-1h", "to": "now", "autoRefresh": "30s", "autoRefreshIntervals": ["10s", "30s"], "timezone": "utc", "weekStart": "monday", "hideTimepicker": true}}"""))
        assertEquals(CursorSync.CROSSHAIR, classic("""{"sharedCrosshair": true}""").cursorSync)
    }

    @Test
    fun `panels belong to the row above them`() {
        val d = classic(
            """{"schemaVersion": 30, "panels": [
            {"id": 5, "type": "text", "gridPos": {"x": 0, "y": 20, "w": 12, "h": 4}},
            {"id": 1, "type": "stat", "gridPos": {"x": 0, "y": 0, "w": 6, "h": 4}},
            {"id": 2, "type": "row", "title": "Open", "collapsed": false, "gridPos": {"x": 0, "y": 4, "w": 24, "h": 1}, "panels": []},
            {"id": 3, "type": "stat", "gridPos": {"x": 0, "y": 5, "w": 6, "h": 4}, "repeat": "host", "repeatDirection": "v"},
            {"id": 4, "type": "row", "title": "Closed ${"$"}dc", "collapsed": true, "repeat": "dc", "gridPos": {"x": 0, "y": 9, "w": 24, "h": 1}, "panels": [
                {"id": 6, "type": "stat", "gridPos": {"x": 12, "y": 30, "w": 12, "h": 6}, "repeat": "", "maxPerRow": 2}]},
            {"id": 7, "type": "row", "title": "Empty", "gridPos": {"x": 0, "y": 40, "w": 24, "h": 1}}]}""",
        )
        val rows = (d.layout as Layout.Rows).rows
        assertEquals(listOf("", "Open", "Closed \$dc", "Empty"), rows.map { it.title })
        assertEquals(listOf(true, false, false, false), rows.map { it.hideHeader })
        assertEquals(listOf(false, false, true, false), rows.map { it.isCollapsed })
        assertEquals(Repeat("dc"), rows[2].repeat)
        assertEquals(listOf(GridItem("panel-3", 0, 0, 6, 4, Repeat("host", isVertical = true))), (rows[1].layout as Layout.Grid).items)
        // The panel after a closed row is in there as well.
        assertEquals(setOf("panel-5", "panel-6"), (rows[2].layout as Layout.Grid).items.map { it.panel }.toSet())
        assertEquals(Layout.Grid(emptyList()), rows[3].layout)
        assertEquals(setOf("panel-1", "panel-3", "panel-5", "panel-6"), d.panels.keys)
    }

    @Test
    fun `ids are unique, and copies saved by old versions are left out`() {
        val d = classic(
            """{"panels": [{"id": 3, "title": "a"}, {"id": 3, "title": "b"}, {"title": "c"}, {"id": 9, "title": "copy", "repeatPanelId": 3}, {"id": "4", "title": "d"},
            {"id": 0, "title": "e", "repeatPanelId": null}]}""",
        )
        assertEquals(listOf("a" to 3, "b" to 5, "c" to 6, "d" to 4, "e" to 7), d.panels.values.map { it.title to it.id })
        assertEquals(d.panels.values.map { "panel-${it.id}" }, d.panels.keys.toList())
    }

    @Test
    fun `dashboards from before the grid`() {
        val rows = """[
            {"title": "One", "height": "250px", "panels": [{"id": 1, "span": 8, "type": "text"}, {"id": 2, "span": 4, "height": "100px", "type": "text"},
             {"id": 3, "span": 12, "type": "text", "minSpan": 3, "repeat": "x"}]},
            {"title": "Two", "height": 380, "SHOW": 1, "panels": [{"id": 4, "type": "text"}]}]"""
        val plain = (classic("""{"schemaVersion": 14, "rows": ${rows.replace("\"SHOW\": 1,", "")}}""").layout as Layout.Grid).items
        assertEquals(
            listOf(GridItem("panel-1", 0, 0, 16, 7), GridItem("panel-2", 16, 0, 8, 3), GridItem("panel-3", 0, 7, 24, 7, Repeat("x", maxPerRow = 4)), GridItem("panel-4", 0, 14, 8, 10)),
            plain,
        )
        // As soon as one row shows its title or can be closed, all of them do.
        for (show in listOf("\"showTitle\": true", "\"collapse\": true", "\"repeat\": \"dc\"")) {
            val sections = (classic("""{"schemaVersion": 14, "rows": ${rows.replace("\"SHOW\": 1", show)}}""").layout as Layout.Rows).rows
            assertEquals(listOf("One", "Two"), sections.map { it.title })
            assertEquals(show, "collapse" in show, sections[1].isCollapsed)
            assertEquals("panel-4", (sections[1].layout as Layout.Grid).items.single().panel)
        }
    }

    @Test
    fun `where queries go`() {
        fun sources(json: String) = panel(json).queries.map { it.refId to it.dataSource }
        val prom = DataSourceRef("prometheus", "p")
        // Without the panel's word, each its own; with it, all go there, except for expressions and in mixed panels.
        assertEquals(listOf("A" to prom, "B" to null), sources("""{"targets": [{"refId": "A", "datasource": {"type": "prometheus", "uid": "p"}}, {}]}"""))
        assertEquals(
            listOf("A" to DataSourceRef(null, "Old name"), "C" to DataSourceRef(null, "Old name"), "B" to DataSourceRef("__expr__", "__expr__")),
            sources("""{"datasource": "Old name", "targets": [{"refId": "A"}, {"refId": "C", "datasource": {"uid": "p"}}, {"datasource": {"type": "__expr__", "uid": "__expr__"}}]}"""),
        )
        assertEquals(
            listOf("A" to prom, "B" to null),
            sources("""{"datasource": {"uid": "-- Mixed --"}, "targets": [{"refId": "A", "datasource": {"type": "prometheus", "uid": "p"}}, {"refId": "B"}]}"""),
        )
        val p = panel("""{"datasource": {"type": "prometheus", "uid": "p"}, "interval": ">10s", "maxDataPoints": "100", "timeFrom": "1h", "timeShift": "", "hideTimeOverride": true,
            "targets": [{"refId": "A", "hide": true, "expr": "up", "datasource": null}]}""")
        assertTrue(p.queries.single().isHidden)
        assertEquals("""{"expr":"up"}""", p.queries.single().model.toString())
        assertEquals(prom, p.dataSource)
        assertEquals("QueryOptions(maxDataPoints=100, minInterval=10s, timeFrom=1h, timeShift=null, timeCompare=null, hideTimeOverride=true)", p.queryOptions.toString())
    }

    /** A panel of a dashboard in the new format, written as v2 (2), v2beta1 (1) or v2alpha1 (0) do. */
    private fun v2Panel(version: Int): String {
        val query = if (version > 0) """"query": {"kind": "DataQuery", "group": "prometheus", "version": "v0", "datasource": {"name": "p"}, "spec": {"expr": "up"}}"""
        else """"query": {"kind": "prometheus", "spec": {"expr": "up"}}, "datasource": {"type": "prometheus", "uid": "p"}"""
        val viz = if (version > 0) """"kind": "VizConfig", "group": "stat", "version": "12.0.0"""" else """"kind": "stat""""
        val limit = if (version == 2) """{"kind": "Transformation", "group": "limit", "spec": {"options": {"limitField": 3}}}""" else """{"kind": "limit", "spec": {"id": "limit", "options": {"limitField": 3}}}"""
        return """{"kind": "Panel", "spec": {"id": 7, "title": "Load", "description": "", "links": [], "transparent": true, "vizConfig": {$viz, "spec": {"options": {},
            "fieldConfig": {"defaults": {"unit": "s"}, "overrides": []}}}, "data": {"kind": "QueryGroup", "spec": {"queries": [{"kind": "PanelQuery", "spec": {"refId": "Q", "hidden": true, $query}}],
            "transformations": [$limit], "queryOptions": {"maxDataPoints": 50, "interval": "1m"}}}}}"""
    }

    @Test
    fun `panels in all versions of the new format`() {
        for (version in 0..2) {
            val d = v2(
                """{"elements": {"some name": ${v2Panel(version)}}, "layout": {"kind": "GridLayout", "spec": {"items": [{"kind": "GridLayoutItem", "spec": {
                "x": 1, "y": 2, "width": 3, "height": 4, "element": {"kind": "ElementReference", "name": "some name"}, "repeat": {"mode": "variable", "value": "v", "direction": "v", "maxPerRow": 2}}},
                {"kind": "GridLayoutItem", "spec": {"element": {"name": "gone"}}}]}}}""",
            )
            assertEquals(Layout.Grid(listOf(GridItem("panel-7", 1, 2, 3, 4, Repeat("v", true, 2)))), d.layout)
            val panel = d.panels.getValue("panel-7")
            assertEquals("stat", panel.type)
            assertEquals("s", panel.fieldConfig.defaults.unit)
            assertTrue(panel.isTransparent)
            assertNull(panel.description)
            assertEquals(DataSourceRef("prometheus", "p"), panel.queries.single().dataSource)
            assertEquals("Q", panel.queries.single().refId)
            assertTrue(panel.queries.single().isHidden)
            assertEquals("""{"expr":"up"}""", panel.queries.single().model.toString())
            assertEquals("limit", panel.transformations.single().id)
            assertEquals("""{"limitField":3}""", panel.transformations.single().options.toString())
            assertEquals(50, panel.queryOptions.maxDataPoints)
        }
    }

    @Test
    fun `rows, tabs and automatic grids inside each other`() {
        val d = v2(
            """{"elements": {"a": ${v2Panel(2)}, "b": ${v2Panel(2)}}, "layout": {"kind": "TabsLayout", "spec": {"tabs": [
            {"kind": "TabsLayoutTab", "spec": {"title": "T", "repeat": {"mode": "variable", "value": "dc"}, "layout": {"kind": "RowsLayout", "spec": {"rows": [
                {"kind": "RowsLayoutRow", "spec": {"title": "R", "collapse": true, "hideHeader": true, "variables": [{"kind": "CustomVariable", "spec": {"name": "own", "query": "1,2"}}],
                 "annotations": [{"kind": "AnnotationQuery", "spec": {"name": "deploys", "enable": true, "query": {"kind": "DataQuery", "group": "loki", "datasource": {"name": "l"}, "spec": {"expr": "x"}}}}],
                 "layout": {"kind": "AutoGridLayout", "spec": {"maxColumnCount": 2, "columnWidthMode": "narrow", "rowHeightMode": "custom", "rowHeight": 99, "items": [
                    {"kind": "AutoGridLayoutItem", "spec": {"element": {"name": "a"}, "repeat": {"mode": "variable", "value": "own"}, "conditionalRendering": {"kind": "ConditionalRenderingGroup", "spec": {
                        "visibility": "hide", "condition": "or", "items": [
                        {"kind": "ConditionalRenderingVariable", "spec": {"variable": "own", "operator": "notEquals", "value": "1"}}, {"kind": "ConditionalRenderingData", "spec": {"value": false}},
                        {"kind": "ConditionalRenderingTimeRangeSize", "spec": {"value": "7d"}}, {"kind": "ConditionalRenderingMoon", "spec": {}}]}}}}]}}}}]}}}},
            {"kind": "TabsLayoutTab", "spec": {"title": "U", "layout": {"kind": "GridLayout", "spec": {"items": [{"kind": "GridLayoutItem", "spec": {"element": {"name": "b"}}}]}}}}]}}}""",
        )
        // Both elements had the same id.
        assertEquals(listOf("panel-7", "panel-8"), d.panels.keys.sorted())
        val (first, second) = (d.layout as Layout.Tabs).tabs
        assertEquals(Repeat("dc"), first.repeat)
        assertEquals("U", second.title)
        val row = (first.layout as Layout.Rows).rows.single()
        assertTrue(row.isCollapsed && row.hideHeader)
        assertEquals("own", row.variables.single().name)
        assertTrue(d.variables.isEmpty())
        val auto = row.layout as Layout.Auto
        assertEquals(listOf(2, 192, 99), listOf(auto.maxColumns, auto.minColumnWidth, auto.rowHeight))
        val showIf = auto.items.single().showIf!!
        assertFalse(showIf.show || showIf.all)
        assertEquals(listOf(Condition.VariableIs("own", "notEquals", "1"), Condition.HasData(false), Condition.TimeRangeAtMost("7d"), Condition.Unknown), showIf.conditions)
        // The annotations of a row are only for its own panels.
        val own = d.annotations.single { it.name == "deploys" }
        assertEquals(setOf(d.panels.getValue(auto.items.single().panel).id), own.panelIds)
        assertEquals(DataSourceRef("loki", "l"), own.dataSource)
    }

    @Test
    fun `the first new format had rows in a grid`() {
        val d = v2("""{"elements": {"a": ${v2Panel(0)}}, "layout": {"kind": "GridLayout", "spec": {"items": [
            {"kind": "GridLayoutRow", "spec": {"title": "R", "collapsed": true, "elements": [{"kind": "GridLayoutItem", "spec": {"element": {"name": "a"}, "x": 0, "y": 0, "width": 4, "height": 5}}]}}]}}}""")
        val row = (d.layout as Layout.Rows).rows.single()
        assertEquals("R", row.title)
        assertEquals(GridItem("panel-7", 0, 0, 4, 5), (row.layout as Layout.Grid).items.single())
    }

    @Test
    fun `panels from the library`() {
        val model = JSONObject("""{"id": 99, "type": "graph", "title": "Shared", "datasource": "P", "yaxes": [{"format": "bytes", "show": true}], "lines": true, "targets": [{"refId": "A"}]}""")
        val library = mapOf("lib" to model)
        val ref = """"libraryPanel": {"uid": "lib", "name": "Lib"}"""
        val new = parseV2("u", JSONObject("""{"elements": {"x": {"kind": "LibraryPanel", "spec": {"id": 4, "title": "", $ref}}}}"""), library)
        val old = parseClassic("u", JSONObject("""{"panels": [{"id": 4, $ref}]}"""), library)
        val inline = classic("""{"panels": [{"id": 4, "libraryPanel": {"uid": "lib", "name": "Lib", "model": $model}}]}""")
        for (p in listOf(new, old, inline).map { it.panels.getValue("panel-4") }) {
            assertEquals(listOf("timeseries", "Shared", "bytes", "Lib"), listOf(p.type, p.title, p.fieldConfig.defaults.unit, p.libraryPanelName))
            assertEquals(DataSourceRef(null, "P"), p.queries.single().dataSource)
        }
        // One that isn't there any more keeps its place.
        val gone = v2("""{"elements": {"x": {"kind": "LibraryPanel", "spec": {"id": 4, "title": "T", $ref}}}}""").panels.getValue("panel-4")
        assertEquals(listOf("library-panel", "T", "Lib"), listOf(gone.type, gone.title, gone.libraryPanelName))
    }

    @Test
    fun `all kinds of variables in both formats`() {
        val old = classic(
            """{"templating": {"list": [
            {"name": "q", "type": "query", "label": "Q", "hide": 1, "datasource": "P", "query": "label_values(up, job)", "regex": "/a/", "refresh": 2, "sort": 1, "multi": true, "includeAll": true, "allValue": ".*",
             "current": {"text": ["a", "b"], "value": ["1", "2"]}, "options": [{"text": "All", "value": "${"$"}__all"}, {"text": "a", "value": "1", "properties": {"region": "eu"}}]},
            {"name": "c", "type": "custom", "hide": 2, "query": "x,y", "current": {"text": "All", "value": "${"$"}__all"}, "includeAll": true},
            {"name": "d", "type": "datasource", "query": "prometheus", "regex": "/x/", "current": {"text": "P", "value": "p"}},
            {"name": "i", "type": "interval", "query": "1m,10m", "auto": true, "auto_count": 10, "auto_min": "5s", "current": {"text": "auto", "value": "${"$"}__auto_interval_i"}},
            {"name": "t", "type": "textbox", "query": "hello", "current": {}}, {"name": "k", "type": "constant", "query": "7"},
            {"name": "s", "type": "switch", "current": {"value": "yes"}, "options": [{"text": "Enabled", "value": "yes"}, {"text": "Disabled", "value": "no"}]},
            {"name": "f", "type": "adhoc", "datasource": {"type": "prometheus", "uid": "p"}, "filters": [{"key": "a", "operator": "=|", "value": "1", "values": ["1", "2"]}], "baseFilters": [{"key": "b", "operator": "!=", "value": "3"}]},
            {"name": "g", "type": "groupby", "datasource": {"type": "prometheus", "uid": "p"}, "current": {"text": ["job"], "value": ["job"]}}, {"type": "custom"}, {"name": "?", "type": "future"}]}}""",
        ).variables
        val new = v2(
            """{"variables": [
            {"kind": "QueryVariable", "spec": {"name": "q", "label": "Q", "hide": "hideLabel", "query": {"kind": "DataQuery", "group": "", "datasource": {"name": "P"}, "spec": {"__legacyStringValue": "label_values(up, job)"}},
             "regex": "/a/", "refresh": "onTimeRangeChanged", "sort": "alphabeticalAsc", "multi": true, "includeAll": true, "allValue": ".*", "current": {"text": ["a", "b"], "value": ["1", "2"]},
             "options": [{"text": "a", "value": "1", "properties": {"region": "eu"}}]}},
            {"kind": "CustomVariable", "spec": {"name": "c", "hide": "hideVariable", "query": "x,y", "current": {"text": "All", "value": "${"$"}__all"}, "includeAll": true}},
            {"kind": "DatasourceVariable", "spec": {"name": "d", "pluginId": "prometheus", "regex": "/x/", "current": {"text": "P", "value": "p"}}},
            {"kind": "IntervalVariable", "spec": {"name": "i", "query": "1m,10m", "auto": true, "auto_count": 10, "auto_min": "5s", "current": {"text": "auto", "value": "${"$"}__auto"}}},
            {"kind": "TextVariable", "spec": {"name": "t", "query": "hello", "current": {"text": "", "value": ""}}}, {"kind": "ConstantVariable", "spec": {"name": "k", "query": "7"}},
            {"kind": "SwitchVariable", "spec": {"name": "s", "current": "yes", "enabledValue": "yes", "disabledValue": "no"}},
            {"kind": "AdhocVariable", "group": "prometheus", "datasource": {"name": "p"}, "spec": {"name": "f", "filters": [{"key": "a", "operator": "=|", "value": "1", "values": ["1", "2"]}], "baseFilters": [{"key": "b", "operator": "!=", "value": "3"}]}},
            {"kind": "GroupByVariable", "group": "prometheus", "datasource": {"name": "p"}, "spec": {"name": "g", "current": {"text": "", "value": ""}, "defaultValue": {"text": ["job"], "value": ["job"]}}}]}""",
        ).variables
        assertEquals(new.map { it.toString() }, old.map { it.toString() })
        val q = old[0] as Variable.Query
        assertEquals(Choice(listOf(Option("a", "1"), Option("b", "2"))), q.current)
        assertEquals(listOf(Option("a", "1", mapOf("region" to "eu"))), q.options)
        assertEquals("""{"query":"label_values(up, job)"}""", q.query.toString())
        assertEquals(listOf(Variable.Refresh.ON_TIME_CHANGE, Variable.Sort.ALPHA_ASC, Variable.Hide.LABEL), listOf(q.refresh, q.sort, q.hide))
        assertTrue(old[1].current.isAll)
        assertEquals("prometheus", (old[2] as Variable.DataSource).pluginId)
        assertEquals("\$__auto", old[3].current.values.single())
        assertEquals("hello", old[4].current.values.single())
        assertEquals("yes", old[6].current.values.single())
        assertEquals(listOf("1", "2"), (old[7] as Variable.AdHoc).filters.single().values)
        // A saved interval that isn't offered any more.
        val interval = classic("""{"templating": {"list": [{"name": "i", "type": "interval", "query": "1m, 10m", "current": {"value": "3h"}}]}}""").variables.single()
        assertEquals("1m", interval.current.values.single())
    }

    @Test
    fun `annotations say where to look and where to show it`() {
        val old = classic("""{"annotations": {"list": [
            {"builtIn": 1, "name": "Annotations & Alerts", "enable": true, "hide": true, "datasource": "-- Grafana --", "type": "dashboard", "iconColor": "red"},
            {"name": "Restarts", "enable": true, "datasource": {"type": "prometheus", "uid": "p"}, "expr": "changes(x[1m])", "step": "1m", "titleFormat": "T", "filter": {"exclude": true, "ids": [3, 4]}, "mappings": {"title": {"source": "field"}}},
            {"name": "Tagged", "enable": false, "target": {"refId": "Anno", "type": "tags", "tags": ["deploy"], "limit": 10}}]}}""").annotations
        val new = v2("""{"annotations": [
            {"kind": "AnnotationQuery", "spec": {"builtIn": true, "name": "Annotations & Alerts", "enable": true, "hide": true, "iconColor": "red", "query": {"kind": "DataQuery", "group": "grafana", "spec": {}}, "legacyOptions": {"type": "dashboard"}}},
            {"kind": "AnnotationQuery", "spec": {"name": "Restarts", "enable": true, "hide": false, "query": {"kind": "DataQuery", "group": "prometheus", "datasource": {"name": "p"}, "spec": {}},
             "legacyOptions": {"expr": "changes(x[1m])", "step": "1m", "titleFormat": "T"}, "filter": {"exclude": true, "ids": [3, 4]}, "mappings": {"title": {"source": "field"}}}},
            {"kind": "AnnotationQuery", "spec": {"name": "Tagged", "enable": false, "query": {"kind": "DataQuery", "group": "", "spec": {"refId": "Anno", "type": "tags", "tags": ["deploy"], "limit": 10}}}}]}""").annotations
        for (list in listOf(old, new)) {
            assertEquals(listOf(true, false, false), list.map { it.isBuiltIn })
            assertEquals(listOf(true, true, false), list.map { it.isEnabled })
            assertEquals("dashboard", list[0].query.text("type"))
            assertEquals(setOf("expr", "step", "titleFormat"), list[1].query.keys().asSequence().toSet())
            assertEquals(setOf(3, 4), list[1].panelIds)
            assertTrue(list[1].excludePanels)
            assertEquals(DataSourceRef("prometheus", "p"), list[1].dataSource)
            assertEquals(setOf("type", "tags", "limit"), list[2].query.keys().asSequence().toSet())
        }
    }

    // Panels of old kinds. What they should become was compared with Grafana's own web page.

    private val graph = """{"id": 2, "type": "graph", "title": "G", "lines": true, "linewidth": 2, "fill": 3, "points": false, "bars": false, "nullPointMode": "connected", "steppedLine": true, "stack": true, "percentage": false,
        "legend": {"show": true, "values": true, "alignAsTable": true, "rightSide": true, "avg": true, "current": true, "max": false, "hideZero": true},
        "tooltip": {"shared": true, "sort": 2}, "aliasColors": {"errors": "#ff0000"},
        "yaxes": [{"format": "ms", "label": "Time", "logBase": 10, "min": "0", "max": null, "show": true}, {"format": "short", "show": false}],
        "seriesOverrides": [{"alias": "/err.*/", "yaxis": 2, "bars": true, "dashes": true, "dashLength": 4}, {"alias": "low", "fillBelowTo": "high", "lines": false, "stack": false, "transform": "negative-Y"}, {"fill": 1}],
        "thresholds": [{"op": "gt", "value": 90, "colorMode": "critical", "fill": true, "line": true}, {"op": "gt", "value": 70, "colorMode": "custom", "fillColor": "blue", "line": true}],
        "timeRegions": [{"fromDayOfWeek": 1, "from": "09:00", "to": "17:00", "fill": true, "colorMode": "custom", "fillColor": "green"}], "xaxis": {"mode": "time", "show": false}}"""

    @Test
    fun `old graphs become time series`() {
        val d = classic("""{"schemaVersion": 16, "panels": [$graph]}""")
        val p = d.panels.getValue("panel-2")
        assertEquals("timeseries", p.type)
        val f = p.fieldConfig.defaults
        assertEquals(listOf("ms", 0.0, null), listOf(f.unit, f.min, f.max))
        val c = f.custom
        assertEquals(listOf("line", "never", "stepAfter", "Time"), listOf("drawStyle", "showPoints", "lineInterpolation", "axisLabel").map { c.text(it) })
        assertEquals(35.0, c.opt("fillOpacity").asDouble()!!, 0.0)
        assertEquals(true, c.opt("spanNulls"))
        assertEquals("normal", c.obj("stacking")?.text("mode"))
        assertEquals("log", c.obj("scaleDistribution")?.text("type"))
        assertEquals("line+area", c.obj("thresholdsStyle")?.text("mode"))
        assertEquals(listOf(Double.NEGATIVE_INFINITY to "transparent", 70.0 to "blue", 90.0 to "red"), f.thresholds!!.steps.map { it.value to it.color })

        assertEquals("#ff0000", json(p.override("errors")["color"]).text("fixedColor"))
        val errors = p.override("/err.*/")
        assertEquals(listOf("short", "bars", "hidden"), listOf("unit", "custom.drawStyle", "custom.axisPlacement").map { errors[it] })
        assertEquals("[4,10]", json(errors["custom.lineStyle"]).arr("dash").toString().replace(".0", ""))
        val low = p.override("low")
        assertEquals("high", low["custom.fillBelowTo"])
        assertEquals("none", json(low["custom.stacking"]).text("mode"))
        assertEquals("negative-Y", low["custom.transform"])
        assertEquals("byRegexp", p.fieldConfig.overrides.first { it.matcher.options == "/err.*/" }.matcher.id)
        assertEquals("hidden", p.override("time")["custom.axisPlacement"])

        val legend = p.options.obj("legend")!!
        assertEquals(listOf("table", "right", "true"), listOf("displayMode", "placement", "showLegend").map { legend.text(it) })
        assertEquals(setOf("mean", "lastNotNull"), legend.arr("calcs")!!.strings().toSet())
        assertEquals("multi" to "desc", p.options.obj("tooltip")!!.let { it.text("mode") to it.text("sort") })

        val region = d.annotations.last()
        assertEquals(setOf(2), region.panelIds)
        assertEquals("green", region.color)
        assertEquals("09:00", region.query.obj("timeRegion")?.text("from"))
    }

    @Test
    fun `the new format carries old settings along`() {
        val old = JSONObject(graph)
        listOf("id", "type", "title").forEach(old::remove)
        val p = v2("""{"elements": {"panel-2": {"kind": "Panel", "spec": {"id": 2, "title": "G", "vizConfig": {"kind": "VizConfig", "group": "timeseries", "spec": {"fieldConfig": {"defaults": {}, "overrides": []},
            "options": {"__angularMigration": {"autoMigrateFrom": "graph", "originalOptions": $old}}}}}}}}""").panels.getValue("panel-2")
        val same = classic("""{"schemaVersion": 16, "panels": [$graph]}""").panels.getValue("panel-2")
        assertEquals(same.options.toString(), p.options.toString())
        assertEquals(same.fieldConfig.defaults.toString(), p.fieldConfig.defaults.toString())
        assertEquals(same.fieldConfig.overrides.map { it.properties.toString() }, p.fieldConfig.overrides.map { it.properties.toString() })
    }

    @Test
    fun `graphs of series and histograms`() {
        val bars = panel("""{"type": "graph", "xaxis": {"mode": "series", "values": ["total"]}, "yaxes": [{"format": "ms"}], "transformations": [{"id": "limit"}]}""")
        assertEquals("barchart", bars.type)
        assertEquals("ms", bars.fieldConfig.defaults.unit)
        assertEquals(listOf("limit", "reduce", "transpose"), bars.transformations.map { it.id })
        assertEquals("""["sum"]""", bars.transformations[1].options.arr("reducers").toString())
        val gauge = panel("""{"type": "graph", "legend": {"values": true, "show": true}, "xaxis": {"mode": "series", "values": ["current"]}}""")
        assertEquals("bargauge", gauge.type)
        assertEquals("""["lastNotNull"]""", gauge.options.obj("reduceOptions")?.arr("calcs").toString())
        assertEquals("palette-classic", gauge.fieldConfig.defaults.color?.mode)
        val histogram = panel("""{"type": "graph", "stack": true, "percentage": true, "xaxis": {"mode": "histogram"}}""")
        assertEquals("histogram", histogram.type)
        assertEquals("percent", histogram.fieldConfig.defaults.custom.obj("stacking")?.text("mode"))
    }

    @Test
    fun `old single stats become stats and gauges`() {
        val common = """"valueName": "avg", "format": "percent", "decimals": 1, "colors": ["green", "orange", "red"], "thresholds": "70, 90", "nullText": "none", "tableColumn": "Load",
            "mappingType": 1, "valueMaps": [{"op": "=", "value": "null", "text": "N/A"}, {"value": "1", "text": "up"}], "rangeMaps": [{"from": "1", "to": "2", "text": "x"}]"""
        val stat = panel("""{"type": "singlestat", $common, "colorBackground": true, "sparkline": {"show": true, "lineColor": "blue"}, "gauge": {"show": false}}""")
        assertEquals("stat", stat.type)
        assertEquals(listOf("background", "area", "horizontal"), listOf("colorMode", "graphMode", "orientation").map { stat.options.text(it) })
        assertEquals("""["mean"]""", stat.options.obj("reduceOptions")?.arr("calcs").toString())
        assertTrue(Regex(stat.options.obj("reduceOptions")!!.text("fields")!!.trim('/')).matches("Load"))
        val f = stat.fieldConfig.defaults
        assertEquals(listOf("percent", 1, "none"), listOf(f.unit, f.decimals, f.noValue))
        assertEquals(listOf(Double.NEGATIVE_INFINITY to "green", 70.0 to "orange", 90.0 to "red"), f.thresholds!!.steps.map { it.value to it.color })
        assertEquals(2, f.mappings.size)
        assertEquals("null", (f.mappings[0] as ValueMapping.Special).match)
        assertEquals("up", (f.mappings[1] as ValueMapping.Values).results.getValue("1").text)

        val gauge = panel("""{"type": "singlestat", $common, "gauge": {"show": true, "minValue": 5, "maxValue": 50, "thresholdLabels": true, "thresholdMarkers": true}}""")
        assertEquals("gauge", gauge.type)
        assertEquals(5.0 to 50.0, gauge.fieldConfig.defaults.min to gauge.fieldConfig.defaults.max)
        assertEquals(true, gauge.options.opt("showThresholdLabels"))
        assertEquals(true, gauge.options.opt("showThresholdMarkers"))
        assertNull(panel("""{"type": "singlestat", "thresholds": "", "colors": ["green", "red"]}""").fieldConfig.defaults.thresholds)
    }

    @Test
    fun `the first stats kept field settings among their options`() {
        val p = panel("""{"type": "gauge", "pluginVersion": "6.5.0", "options": {"fieldOptions": {"calcs": ["current"], "values": false, "defaults": {"unit": "bytes", "max": 10, "title": "Free",
            "mappings": [{"type": 2, "from": "0", "to": "1", "text": "low"}]}, "overrides": [], "thresholds": [{"value": null, "color": "green"}, {"value": 80, "color": "red"}]}, "showThresholdMarkers": true}}""")
        val f = p.fieldConfig.defaults
        assertEquals(listOf("bytes", 10.0, "Free", "thresholds"), listOf(f.unit, f.max, f.displayName, f.color?.mode))
        assertEquals(2, f.thresholds!!.steps.size)
        assertEquals("low", (f.mappings.single() as ValueMapping.Range).result.text)
        assertEquals("""["lastNotNull"]""", p.options.obj("reduceOptions")?.arr("calcs").toString())
        assertFalse(p.options.has("fieldOptions"))
        val listed = panel("""{"type": "bargauge", "pluginVersion": "6.5.0-pre", "options": {"fieldOptions": {"calcs": ["mean"], "defaults": {"unit": "percent", "color": "purple",
            "thresholds": [{"color": "red"}, {"color": "yellow", "value": 50}]}}}}""").fieldConfig.defaults
        assertEquals(listOf("red", "yellow"), listed.thresholds!!.steps.map { it.color })
        assertEquals(50.0, listed.thresholds!!.steps[1].value, 0.0)
        assertEquals("purple", listed.color?.fixedColor)
        assertEquals(0.0 to 100.0, listed.min to listed.max)
        val later = panel("""{"type": "bargauge", "pluginVersion": "8.0.0", "options": {}, "fieldConfig": {"defaults": {"unit": "percent"}}}""").fieldConfig.defaults
        assertEquals(null to null, later.min to later.max)
        // Gauges had no line of the last values and were flat, so an old one stays like that.
        assertEquals(false, p.options.opt("sparkline"))
        assertEquals(false, p.options.obj("effects")?.opt("gradient"))
        assertFalse(panel("""{"type": "gauge", "pluginVersion": "13.1.0", "options": {}}""").options.has("sparkline"))
        val first = panel("""{"type": "stat", "options": {"valueOptions": {"stat": "max", "unit": "s"}, "minValue": 1, "maxValue": 2}}""")
        assertEquals("s", first.fieldConfig.defaults.unit)
        assertEquals("""["max"]""", first.options.obj("reduceOptions")?.arr("calcs").toString())
    }

    @Test
    fun `tables of every age`() {
        val styles = """"styles": [{"pattern": "/.*/", "type": "number", "unit": "short", "decimals": 2, "align": "right"}, {"pattern": "Time", "type": "date", "alias": "When", "dateFormat": "HH:mm", "align": "auto"},
            {"pattern": "/id.*/", "type": "hidden"}, {"pattern": "State", "type": "string", "colorMode": "row", "colors": ["red", "green"], "thresholds": ["1"], "link": true, "linkUrl": "/d/x?var-a=${"$"}__cell_2&b=${"$"}{__cell:raw}",
            "mappingType": 1, "valueMaps": [{"value": "1", "text": "OK"}]}]"""
        for (type in listOf("table-old", "table")) {
            val p = panel("""{"type": "$type", "columns": [{"value": "avg", "text": "Avg"}, {"value": "current"}], "transform": "timeseries_aggregations", "showHeader": false, $styles}""", version = 20)
            assertEquals("table", p.type)
            assertEquals("""["mean","lastNotNull"]""", p.transformations.single().options.arr("reducers").toString())
            assertEquals(listOf("short", 2, "right"), p.fieldConfig.defaults.let { listOf(it.unit, it.decimals, it.custom.text("align")) })
            assertEquals(listOf("When", "time: HH:mm", null), p.override("Time").let { listOf(it["displayName"], it["unit"], it["custom.align"]) })
            assertEquals(true, p.override("/id.*/")["custom.hideFrom.viz"])
            val state = p.override("State")
            assertEquals("color-background", json(state["custom.cellOptions"]).text("type"))
            assertEquals("/d/x?var-a=\${__data.fields[2]}&b=\${__value.raw}", (state["links"] as JSONArray).objects().single().text("url"))
            assertTrue("mappings" in state && "thresholds" in state)
            assertEquals(false, p.options.opt("showHeader"))
        }
        val p = panel("""{"type": "table", "options": {"footer": {"show": true, "reducer": ["sum"], "fields": ["Value"], "enablePagination": true}}, "fieldConfig": {"defaults": {"custom": {"displayMode": "lcd-gauge"}},
            "overrides": [{"matcher": {"id": "byName", "options": "a"}, "properties": [{"id": "custom.displayMode", "value": "color-background-solid"}, {"id": "custom.hidden", "value": true}]},
            {"matcher": {"id": "byName", "options": "b"}, "properties": [{"id": "custom.cellOptions", "value": {"type": "auto", "wrapText": true}}]}]}}""")
        assertEquals("gauge" to "lcd", p.fieldConfig.defaults.custom.obj("cellOptions")!!.let { it.text("type") to it.text("mode") })
        assertEquals("basic", json(p.override("a")["custom.cellOptions"]).text("mode"))
        assertEquals(true, p.override("a")["custom.hideFrom.viz"])
        assertEquals(true, p.override("b")["custom.wrapText"])
        assertEquals("""["sum"]""", p.override("Value")["custom.footer.reducers"].toString())
        assertEquals("""{"enablePagination":true}""", p.options.toString())
    }

    @Test
    fun `other panels of old kinds`() {
        val pie = panel("""{"type": "grafana-piechart-panel", "aliasColors": {"a": "red"}, "pieType": "donut", "valueName": "total", "format": "bytes", "legendType": "On graph", "legend": {"show": true, "values": true}}""")
        assertEquals(listOf("piechart", "donut", "bytes", 0), listOf(pie.type, pie.options.text("pieType"), pie.fieldConfig.defaults.unit, pie.fieldConfig.defaults.decimals))
        assertEquals("""["name","value"]""", pie.options.arr("displayLabels").toString())
        assertEquals(false, pie.options.obj("legend")?.opt("showLegend"))

        val states = panel("""{"type": "natel-discrete-panel", "units": "short", "colorMaps": [{"text": "down", "color": "red"}], "valueMaps": [{"value": "0", "text": "down"}], "rangeMaps": [{"from": "1", "to": "5", "text": "down"}]}""")
        assertEquals("state-timeline", states.type)
        assertEquals("red", (states.fieldConfig.defaults.mappings[0] as ValueMapping.Values).results.getValue("0").color)
        assertEquals("red", (states.fieldConfig.defaults.mappings[1] as ValueMapping.Range).result.color)

        val o = panel("""{"type": "heatmap", "dataFormat": "timeseries", "xBucketSize": "1m", "yAxis": {"format": "s", "logBase": 2, "splitFactor": 3, "min": "1", "show": true}, "hideZeroBuckets": true, "yBucketBound": "upper",
            "cards": {"cardPadding": 0, "cardRound": 4}, "color": {"mode": "spectrum", "colorScheme": "interpolateRdYlGn", "min": 9, "max": 2}}""").options
        assertEquals("RdYlGn", o.obj("color")?.text("scheme"))
        assertEquals("2" to "true", o.obj("color")?.text("min")?.removeSuffix(".0") to o.obj("color")?.text("reverse"))
        assertEquals("size" to "1m", o.obj("calculation")?.obj("xBuckets")!!.let { it.text("mode") to it.text("value") })
        assertEquals("2", o.obj("calculation")?.obj("yBuckets")?.obj("scale")?.text("log"))
        assertEquals(listOf("ge", "s"), listOf(o.obj("rowsFrame")?.text("layout"), o.obj("yAxis")?.text("unit")))

        val text = panel("""{"type": "text2", "content": "# Hi", "mode": "text"}""")
        assertEquals(listOf("text", "# Hi", "markdown"), listOf(text.type, text.options.text("content"), text.options.text("mode")))
        assertEquals("html", panel("""{"type": "text", "options": {"content": "", "mode": "html"}}""").options.text("mode"))
        assertEquals("5", panel("""{"type": "dashlist", "limit": 5, "starred": true, "options": {}}""").options.text("maxItems"))

        val points = panel("""{"type": "xychart", "options": {"seriesMapping": "manual", "series": [{"x": "a", "y": "b", "pointColor": {"fixed": "red"}, "pointSize": {"field": "s", "max": 30}}]}}""")
        val series = points.options.arr("series")!!.objects().single()
        assertEquals("a", series.obj("x")?.obj("matcher")?.text("options"))
        assertEquals("s", series.obj("size")?.obj("matcher")?.text("options"))
        assertEquals("red", json(points.override("b")["color"]).text("fixedColor"))
        assertEquals("manual", points.options.text("mapping"))
    }

    @Test
    fun `small things that changed names`() {
        val p = panel("""{"type": "timeseries", "options": {"legend": {"displayMode": "hidden"}, "tooltipOptions": {"mode": "multi"}}, "fieldConfig": {"defaults": {"custom": {"hideFrom": {"graph": true}, "axisPlacement": "hidden"},
            "links": [{"title": "t", "url": "/d/x?a=${"$"}__series_name&b=${"$"}{__value_time}"}]}}, "transformations": [{"id": "labelsToFields"}, {"id": "timeSeriesTable", "options": {"refIdToStat": {"A": "mean"}}}]}""", version = 20)
        assertEquals("false", p.options.obj("legend")?.text("showLegend"))
        assertEquals("multi", p.options.obj("tooltip")?.text("mode"))
        assertEquals(true, p.fieldConfig.defaults.custom.obj("hideFrom")?.opt("viz"))
        assertEquals("/d/x?a=\${__series.name}&b=\${__value.time}", p.fieldConfig.defaults.links.single().url)
        assertEquals(listOf("labelsToFields", "merge", "timeSeriesTable"), p.transformations.map { it.id })
        assertEquals("mean", p.transformations.last().options.obj("A")?.text("stat"))
        assertEquals("auto", p.override("time")["custom.axisPlacement"])
        val link = panel("""{"links": [{"title": "Old", "type": "dashboard", "dashboard": "My Dash", "keepTime": true, "includeVars": true, "params": "a=1"}]}""").links.single()
        assertEquals("dashboard/db/my-dash?\$__url_time_range&\$__all_variables&a=1", link.url)
    }

    @Test
    fun `what is read isn't changed`() {
        val json = JSONObject("""{"schemaVersion": 16, "panels": [$graph]}""")
        val before = json.toString()
        parseClassic("u", json)
        assertEquals(before, json.toString())
    }
}
