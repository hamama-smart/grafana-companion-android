package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.GridItem
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Repeat
import io.github.yogevm15.grafana.dashboard.model.Section
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.util.TimeRange
import kotlin.math.ceil
import org.json.JSONArray
import org.json.JSONObject

internal const val COLUMNS = 24

/**
 * Reads the classic format, as in `api/dashboards/uid/…`, of any age. [library] has the models of panels that live in
 * the library, by uid.
 */
fun parseClassic(
    uid: String, dashboard: JSONObject, library: Map<String, JSONObject> = emptyMap(), folderUid: String? = null, canEdit: Boolean = false,
): Dashboard {
    val version = dashboard.opt("schemaVersion").asDouble()?.toInt() ?: 0
    val reader = PanelReader(library)
    val saved = (dashboard.arr("panels")?.objects().orEmpty().ifEmpty { dashboard.arr("rows")?.let(::panelsOfRows).orEmpty() })
        // Copies that Grafana once saved along with the repeated panel.
        .filter { it.text("repeatPanelId") == null && !it.optBoolean("repeatedByRow") }
        .sortedWith(compareBy({ it.position("y", 0) }, { it.position("x", 0) }))
    reader.reserve((saved + saved.flatMap { it.nested() }).mapNotNull { it.opt("id").asDouble()?.toInt() })
    val layout = classicLayout(saved, reader, version)
    val time = dashboard.obj("time")
    val picker = dashboard.obj("timepicker")
    return Dashboard(
        uid = uid,
        title = dashboard.text("title").orEmpty(),
        description = dashboard.text("description"),
        tags = dashboard.arr("tags")?.strings().orEmpty(),
        timezone = dashboard.text("timezone"),
        weekStart = weekStartOf(dashboard.text("weekStart")),
        time = TimeRange(time?.text("from") ?: "now-6h", time?.text("to") ?: "now"),
        refresh = dashboard.str("refresh")?.ifBlank { null },
        refreshIntervals = picker?.arr("refresh_intervals")?.strings().orEmpty(),
        hideTimePicker = picker?.optBoolean("hidden") == true,
        cursorSync = when (dashboard.opt("graphTooltip").asDouble()?.toInt() ?: if (dashboard.optBoolean("sharedCrosshair")) 1 else 0) {
            1 -> CursorSync.CROSSHAIR
            2 -> CursorSync.TOOLTIP
            else -> CursorSync.OFF
        },
        variables = dashboard.obj("templating")?.arr("list")?.objects().orEmpty().mapNotNull { v ->
            readVariable(v.text("type")?.takeIf { it != "filter" } ?: "query", v, dataSourceRef(v.opt("datasource")), v.opt("query"))
        },
        annotations = dashboard.obj("annotations")?.arr("list")?.objects().orEmpty().map { readAnnotation(it) }.withBuiltIn() + reader.annotations,
        links = readLinks(dashboard.arr("links")),
        layout = layout,
        panels = reader.panels,
        folderUid = folderUid,
        canEdit = canEdit && dashboard.optBoolean("editable", true),
    )
}

private fun JSONObject.position(key: String, default: Int): Int = obj("gridPos")?.opt(key).asDouble()?.toInt() ?: default

private fun JSONObject.nested(): List<JSONObject> = arr("panels")?.objects().orEmpty()

private fun classicLayout(saved: List<JSONObject>, reader: PanelReader, version: Int): Layout {
    fun item(panel: JSONObject): GridItem {
        val key = reader.add(panel.inVersion(version))
        return GridItem(key, panel.position("x", 0), panel.position("y", 0), panel.position("w", 12), panel.position("h", 8), repeat(panel))
    }

    if (saved.none { it.text("type") == "row" }) return Layout.Grid(saved.map(::item))
    val sections = mutableListOf<Section>()
    var row: JSONObject? = null
    val items = mutableListOf<GridItem>()
    fun close() {
        if (row != null || items.isNotEmpty()) {
            val top = items.minOfOrNull { it.y } ?: 0
            sections += Section(
                title = row?.text("title").orEmpty(),
                layout = Layout.Grid(items.map { it.copy(y = it.y - top) }),
                isCollapsed = row?.optBoolean("collapsed") == true,
                hideHeader = row == null,
                repeat = row?.text("repeat")?.let { Repeat(it) },
            )
        }
        items.clear()
    }
    saved.forEach { panel ->
        if (panel.text("type") == "row") {
            close()
            row = panel
            panel.nested().mapTo(items, ::item)
        } else {
            items += item(panel)
        }
    }
    close()
    return Layout.Rows(sections)
}

private fun repeat(panel: JSONObject): Repeat? = panel.text("repeat")?.let { variable ->
    // Before Grafana 6 one said how narrow a panel may get, not how many there may be in a row.
    val fromSpan = panel.opt("minSpan").asDouble()?.takeIf { it > 0 }?.let { span -> listOf(24, 12, 8, 6, 4, 3, 2, 1).first { it <= COLUMNS / span || it == 1 } }
    Repeat(variable, panel.text("repeatDirection") == "v", panel.opt("maxPerRow").asDouble()?.toInt()?.takeIf { it > 0 } ?: fromSpan)
}

/** What Grafana changed in panels at some version and that can't be told from the panel itself. */
private fun JSONObject.inVersion(version: Int): JSONObject {
    if (version !in 1..41) return this
    val panel = copy()
    val fields = panel.child("fieldConfig")
    // A series that isn't drawn was also missing from the tooltip, without saying so.
    fields.list("overrides").objects().flatMap { it.arr("properties")?.objects().orEmpty() }.forEach { p ->
        p.obj("value")?.let { if (p.text("id") == "custom.hideFrom" && it.optBoolean("viz")) it.put("tooltip", true) }
    }
    if (version < 35 && panel.text("type") == "timeseries" && fields.obj("defaults")?.obj("custom")?.text("axisPlacement") == "hidden") {
        fields.list("overrides").put(
            JSONObject().put("matcher", JSONObject().put("id", "byType").put("options", "time"))
                .put("properties", JSONArray().put(JSONObject().put("id", "custom.axisPlacement").put("value", "auto"))),
        )
    }
    if (version < 31) panel.arr("transformations")?.objects()?.let { steps ->
        panel.put("transformations", JSONArray().apply {
            steps.forEach {
                put(it)
                if (it.text("id") == "labelsToFields") put(JSONObject().put("id", "merge").put("options", JSONObject()))
            }
        })
    }
    return panel
}

/**
 * Before Grafana 5 a dashboard was a list of rows with panels next to each other, each some twelfths wide. Gives the
 * panels a place on the grid, and rows that show their title a panel of their own, as Grafana did when it changed.
 */
private fun panelsOfRows(rows: JSONArray): List<JSONObject> {
    val all = rows.objects().filter { it.text("repeatIteration") == null }
    val showsRows = all.any { it.optBoolean("collapse") || it.optBoolean("showTitle") || it.text("repeat") != null }
    var nextId = all.flatMap { it.nested() }.maxOfOrNull { it.opt("id").asDouble()?.toInt() ?: 0 } ?: 0
    var top = 0
    return buildList {
        all.forEach { row ->
            val isCollapsed = row.optBoolean("collapse")
            val height = gridHeight(row.opt("height"))
            val header = JSONObject().put("type", "row").put("id", ++nextId).put("title", row.text("title"))
                .put("collapsed", isCollapsed).put("repeat", row.text("repeat"))
            if (showsRows) {
                add(header.put("gridPos", place(0, top, COLUMNS, 1)))
                top++
            }
            var x = 0
            var bottom = top
            var lineTop = top
            val panels = row.nested().map { panel ->
                val w = ((panel.opt("span").asDouble()?.toInt()?.takeIf { it > 0 } ?: 4) * 2).coerceAtMost(COLUMNS)
                val h = panel.text("height")?.let { gridHeight(it) } ?: height
                if (x + w > COLUMNS) {
                    x = 0
                    lineTop = bottom
                }
                val place = place(x, lineTop, w, h)
                x += w
                bottom = maxOf(bottom, lineTop + h)
                val span = panel.opt("minSpan").asDouble()?.let { minOf(it * 2, 24.0) }
                panel.copy().put("gridPos", place).put("minSpan", span)
            }
            if (showsRows && isCollapsed) header.put("panels", JSONArray().apply { panels.forEach(::put) }) else addAll(panels)
            if (!isCollapsed) top = maxOf(bottom, top + height)
        }
    }
}

private fun place(x: Int, y: Int, w: Int, h: Int) = JSONObject().put("x", x).put("y", y).put("w", w).put("h", h)

/** From "250px" or a number to units of the grid. */
private fun gridHeight(height: Any?): Int = ceil(maxOf(height?.toString()?.removeSuffix("px").asDouble() ?: 250.0, 90.0) / 38).toInt()
