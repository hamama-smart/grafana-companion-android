package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.model.AnnotationQuery
import io.github.yogevm15.grafana.dashboard.model.AutoItem
import io.github.yogevm15.grafana.dashboard.model.Condition
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.GridItem
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Repeat
import io.github.yogevm15.grafana.dashboard.model.Section
import io.github.yogevm15.grafana.dashboard.model.ShowIf
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.util.TimeRange
import java.time.DayOfWeek
import org.json.JSONArray
import org.json.JSONObject

/** Without a setting it's Sunday on the web, wherever the user is. */
internal fun weekStartOf(name: String?): DayOfWeek = DayOfWeek.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DayOfWeek.SUNDAY

/**
 * Reads `spec` of `dashboard.grafana.app/v2` (also v2beta1 and v2alpha1). [library] has the models of panels that live
 * in the library, by uid.
 */
fun parseV2(
    uid: String, spec: JSONObject, library: Map<String, JSONObject> = emptyMap(), folderUid: String? = null, canEdit: Boolean = false,
): Dashboard {
    val reader = PanelReader(library)
    val elements = spec.obj("elements") ?: JSONObject()
    val names = elements.keys().asSequence().toList()
    reader.reserve(names.mapNotNull { elements.obj(it)?.obj("spec")?.opt("id").asDouble()?.toInt() })
    // Panels are known by their id in links, whatever the dashboard calls them.
    val keys = names.mapNotNull { name -> elements.obj(name)?.let { classicPanel(it) }?.let { name to reader.add(it) } }.toMap()
    val layout = V2Layout(keys, reader)
    val root = spec.obj("layout")?.let(layout::read) ?: Layout.Grid(emptyList())
    val time = spec.obj("timeSettings") ?: JSONObject()
    return Dashboard(
        uid = uid,
        title = spec.text("title").orEmpty(),
        description = spec.text("description"),
        tags = spec.arr("tags")?.strings().orEmpty(),
        timezone = time.text("timezone"),
        weekStart = weekStartOf(time.text("weekStart")),
        time = TimeRange(time.text("from") ?: "now-6h", time.text("to") ?: "now"),
        refresh = time.text("autoRefresh"),
        refreshIntervals = time.arr("autoRefreshIntervals")?.strings().orEmpty(),
        hideTimePicker = time.optBoolean("hideTimepicker"),
        cursorSync = when (spec.text("cursorSync")) {
            "Crosshair" -> CursorSync.CROSSHAIR
            "Tooltip" -> CursorSync.TOOLTIP
            else -> CursorSync.OFF
        },
        variables = variables(spec.arr("variables")),
        annotations = spec.arr("annotations")?.objects().orEmpty().map { readAnnotation(classicAnnotation(it)) }.withBuiltIn() +
            layout.annotations + reader.annotations,
        links = readLinks(spec.arr("links")),
        layout = root,
        panels = reader.panels,
        folderUid = folderUid,
        canEdit = canEdit && spec.optBoolean("editable", true),
    )
}

private class V2Layout(private val keys: Map<String, String>, private val reader: PanelReader) {
    /** Of rows and tabs: they only concern the panels in there. */
    val annotations = mutableListOf<AnnotationQuery>()

    fun read(layout: JSONObject): Layout {
        val spec = layout.obj("spec") ?: JSONObject()
        return when (layout.text("kind")) {
            "RowsLayout" -> Layout.Rows(spec.arr("rows")?.objects().orEmpty().map { section(it, "collapse") })
            "TabsLayout" -> Layout.Tabs(spec.arr("tabs")?.objects().orEmpty().map { section(it, null) })
            "AutoGridLayout" -> auto(spec)
            else -> grid(spec.arr("items")?.objects().orEmpty())
        }
    }

    private fun grid(items: List<JSONObject>): Layout {
        // The first versions had rows among the panels of a grid.
        if (items.any { it.text("kind") == "GridLayoutRow" }) {
            val (rows, panels) = items.partition { it.text("kind") == "GridLayoutRow" }
            return Layout.Rows(
                listOf(Section("", Layout.Grid(panels.mapNotNull(::gridItem)), hideHeader = true)).filter { panels.isNotEmpty() } + rows.map { row ->
                    val spec = row.obj("spec") ?: JSONObject()
                    val own = Layout.Grid(spec.arr("elements")?.objects().orEmpty().mapNotNull(::gridItem))
                    Section(spec.text("title").orEmpty(), own, spec.optBoolean("collapsed"), repeat = repeat(spec))
                },
            )
        }
        return Layout.Grid(items.mapNotNull(::gridItem))
    }

    private fun gridItem(item: JSONObject): GridItem? {
        val spec = item.obj("spec") ?: return null
        fun size(key: String, default: Int) = spec.opt(key).asDouble()?.toInt() ?: default
        return GridItem(keyOf(spec) ?: return null, size("x", 0), size("y", 0), size("width", 12), size("height", 8), repeat(spec))
    }

    private fun auto(spec: JSONObject): Layout = Layout.Auto(
        items = spec.arr("items")?.objects().orEmpty().mapNotNull { item ->
            val own = item.obj("spec") ?: return@mapNotNull null
            AutoItem(keyOf(own) ?: return@mapNotNull null, repeat(own), showIf(own.obj(CONDITIONS)))
        },
        maxColumns = spec.opt("maxColumnCount").asDouble()?.toInt()?.takeIf { it > 0 } ?: 3,
        minColumnWidth = when (spec.text("columnWidthMode")) {
            "narrow" -> 192
            "wide" -> 768
            "custom" -> spec.opt("columnWidth").asDouble()?.toInt()?.takeIf { it > 0 } ?: 448
            else -> 448
        },
        rowHeight = when (spec.text("rowHeightMode")) {
            "short" -> 168
            "tall" -> 512
            "custom" -> spec.opt("rowHeight").asDouble()?.toInt()?.takeIf { it > 0 } ?: 320
            else -> 320
        },
    )

    private fun section(json: JSONObject, collapse: String?): Section {
        val spec = json.obj("spec") ?: JSONObject()
        val layout = spec.obj("layout")?.let(::read) ?: Layout.Grid(emptyList())
        spec.arr("annotations")?.objects()?.let { own ->
            val ids = layout.panels().mapNotNull { reader.panels[it]?.id }.toSet()
            own.mapTo(annotations) { readAnnotation(classicAnnotation(it), only = ids) }
        }
        return Section(
            title = spec.text("title").orEmpty(),
            layout = layout,
            isCollapsed = collapse != null && spec.optBoolean(collapse),
            hideHeader = spec.optBoolean("hideHeader"),
            repeat = repeat(spec),
            showIf = showIf(spec.obj(CONDITIONS)),
            variables = variables(spec.arr("variables")),
        )
    }

    private fun keyOf(item: JSONObject): String? = item.obj("element")?.text("name")?.let(keys::get)

    private fun repeat(spec: JSONObject): Repeat? = spec.obj("repeat")?.let { r ->
        r.text("value")?.let { Repeat(it, r.text("direction") == "v", r.opt("maxPerRow").asDouble()?.toInt()?.takeIf { max -> max > 0 }) }
    }
}

/** The keys of all panels in there. */
private fun Layout.panels(): List<String> = when (this) {
    is Layout.Grid -> items.map { it.panel }
    is Layout.Auto -> items.map { it.panel }
    is Layout.Rows -> rows.flatMap { it.layout.panels() }
    is Layout.Tabs -> tabs.flatMap { it.layout.panels() }
}

internal fun showIf(group: JSONObject?): ShowIf? {
    val spec = group?.obj("spec") ?: return null
    val conditions = spec.arr("items")?.objects().orEmpty().map { item ->
        val own = item.obj("spec") ?: JSONObject()
        when (item.text("kind")) {
            "ConditionalRenderingVariable" -> own.text("variable")?.let { Condition.VariableIs(it, own.text("operator") ?: "equals", own.text("value").orEmpty()) }
            "ConditionalRenderingData" -> Condition.HasData(own.optBoolean("value", true))
            "ConditionalRenderingTimeRangeSize" -> own.text("value")?.let { Condition.TimeRangeAtMost(it) }
            else -> null
        } ?: Condition.Unknown
    }
    return ShowIf(conditions, all = spec.text("condition") != "or", show = spec.text("visibility") != "hide").takeIf { conditions.isNotEmpty() }
}

private fun variables(list: JSONArray?): List<Variable> = list?.objects().orEmpty().mapNotNull { v ->
    val spec = v.obj("spec") ?: return@mapNotNull null
    val kind = v.text("kind")?.removeSuffix("Variable")?.lowercase() ?: return@mapNotNull null
    val query = spec.obj("query")
    readVariable(
        kind, spec,
        source = dataSourceRef(spec.opt("datasource")) ?: if (query != null) sourceOf(query) else sourceOf(v),
        query = if (query != null) query.obj("spec") ?: JSONObject() else spec.opt("query"),
    )
}

/** The data source of a query or variable. The first version had the type as the kind of the query. */
private fun sourceOf(query: JSONObject) = dataSourceRef(
    type = query.text("group") ?: query.text("kind")?.takeIf { it != "DataQuery" && !it.endsWith("Variable") },
    uid = query.obj("datasource")?.let { it.text("name") ?: it.text("uid") },
)

private fun refJson(json: JSONObject?, query: JSONObject?): JSONObject? =
    json ?: query?.let(::sourceOf)?.let { JSONObject().put("type", it.type).put("uid", it.uid) }

/** The same annotation in the classic format. */
private fun classicAnnotation(annotation: JSONObject): JSONObject {
    val spec = annotation.obj("spec") ?: return JSONObject()
    val query = spec.obj("query")
    val classic = spec.copy(without = setOf("query", "legacyOptions"))
    spec.obj("legacyOptions")?.let { old -> old.keys().forEach { if (!classic.has(it)) classic.put(it, old.opt(it)) } }
    return classic.put("target", query?.obj("spec")).put("datasource", refJson(spec.obj("datasource"), query))
}

/** The same panel in the classic format, where old settings are at home. */
private fun classicPanel(element: JSONObject): JSONObject? {
    val spec = element.obj("spec") ?: return null
    if (element.text("kind") == "LibraryPanel") {
        return JSONObject().put("type", "library-panel").put("id", spec.opt("id")).put("title", spec.opt("title")).put("libraryPanel", spec.obj("libraryPanel"))
    }
    val viz = spec.obj("vizConfig") ?: JSONObject()
    val look = viz.obj("spec") ?: JSONObject()
    val data = spec.obj("data")?.obj("spec") ?: JSONObject()
    val query = data.obj("queryOptions") ?: JSONObject()
    val panel = JSONObject()
    listOf("id", "title", "description", "transparent", "links").forEach { panel.put(it, spec.opt(it)) }
    listOf("maxDataPoints", "interval", "timeFrom", "timeShift", "timeCompare", "hideTimeOverride").forEach { panel.put(it, query.opt(it)) }
    panel.put("type", viz.text("group") ?: viz.text("kind")).put("pluginVersion", viz.text("version") ?: look.text("pluginVersion"))
    panel.put("options", look.obj("options")).put("fieldConfig", look.obj("fieldConfig"))
    val targets = data.arr("queries")?.objects().orEmpty().mapNotNull { it.obj("spec") }.map { q ->
        val own = q.obj("query")
        val target = own?.obj("spec")?.copy(without = setOf("datasource")) ?: JSONObject()
        target.put("refId", q.opt("refId")).put("hide", q.optBoolean("hidden"))
            .put("datasource", refJson(q.obj("datasource"), own)).put(CONDITIONS, q.obj(CONDITIONS))
    }
    val sources = targets.mapNotNull { dataSourceRef(it.opt("datasource")) }.filter { !it.isExpression }.distinct()
    if (sources.size > 1) panel.put("datasource", JSONObject().put("type", "mixed").put("uid", DataSources.MIXED))
    panel.put("targets", JSONArray().apply { targets.forEach(::put) })
    return panel.put("transformations", data.arr("transformations")?.map { t ->
        // It was the kind that told what it does, before it had a field of its own.
        val own = t.obj("spec") ?: JSONObject()
        own.copy().put("id", t.text("group") ?: own.text("id") ?: t.text("kind"))
    })
}
