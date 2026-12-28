package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.AnnotationQuery
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.DashboardLink
import io.github.yogevm15.grafana.dashboard.model.DataLink
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.model.Transformation
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.model.Variable.Hide
import io.github.yogevm15.grafana.dashboard.model.Variable.Refresh
import io.github.yogevm15.grafana.dashboard.model.Variable.Sort
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.parseMatcher
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.vars.toMap
import java.time.DayOfWeek
import org.json.JSONArray
import org.json.JSONObject

// What dashboards of both formats are made of. Panels and annotations are read in their classic form.

/** What a week starts with in ranges such as "now/w"; null when [name] leaves it open. */
internal fun weekStart(name: String?): DayOfWeek? = when (name) {
    "monday" -> DayOfWeek.MONDAY
    "saturday" -> DayOfWeek.SATURDAY
    "sunday" -> DayOfWeek.SUNDAY
    else -> null
}

/** The object at [key], made when there's none. */
internal fun JSONObject.child(key: String): JSONObject = obj(key) ?: JSONObject().also { put(key, it) }

/** The list at [key], made when there's none. */
internal fun JSONObject.list(key: String): JSONArray = arr(key) ?: JSONArray().also { put(key, it) }

/** Only the objects of a list, each replaced by what [change] makes of it. */
internal fun JSONArray.map(change: (JSONObject) -> JSONObject?): JSONArray = JSONArray().also { new -> objects().mapNotNull(change).forEach(new::put) }

internal fun JSONObject.copy(without: Set<String> = emptySet()): JSONObject =
    JSONObject().also { new -> keys().forEach { if (it !in without) new.put(it, copyOf(opt(it))) } }

private fun copyOf(value: Any?): Any? = when (value) {
    is JSONObject -> value.copy()
    is JSONArray -> JSONArray().also { new -> (0 until value.length()).forEach { new.put(copyOf(value.opt(it))) } }
    else -> value
}

/** One text or a list of them. */
private fun texts(value: Any?): List<String> = when (value) {
    null, JSONObject.NULL -> emptyList()
    is JSONArray -> (0 until value.length()).mapNotNull { i -> value.opt(i)?.takeIf { it != JSONObject.NULL }?.toString() }
    else -> listOf(value.toString())
}

private fun JSONObject.isOn(key: String): Boolean = opt(key).let { it == true || it == "true" || (it is Number && it.toInt() == 1) }

/** Old dashboards only have a name. */
internal fun dataSourceRef(value: Any?): DataSourceRef? = when (value) {
    is String -> value.takeIf { it.isNotEmpty() }?.let { DataSourceRef(null, it) }
    is JSONObject -> dataSourceRef(value.text("type"), value.text("uid"))
    else -> null
}

internal fun dataSourceRef(type: String?, uid: String?): DataSourceRef? =
    if (type.isNullOrEmpty() && uid.isNullOrEmpty()) null else DataSourceRef(type?.ifEmpty { null }, uid?.ifEmpty { null })

private val DataSourceRef.isMixed get() = uid == DataSources.MIXED
internal val DataSourceRef.isExpression get() = uid == DataSources.EXPRESSION || type == DataSources.EXPRESSION || uid == "-100"

/** When to run a query, on its way from the new format through the classic one, which doesn't have this. */
internal const val CONDITIONS = "conditionalRendering"

/** The panels of a dashboard while it's read: hands out ids and collects what old panels leave to the dashboard. */
internal class PanelReader(private val library: Map<String, JSONObject>) {
    val panels = LinkedHashMap<String, Panel>()
    val annotations = mutableListOf<AnnotationQuery>()
    private val ids = mutableSetOf<Int>()
    private var highest = 0

    /** Ids that are already there, so that new ones don't take them. */
    fun reserve(used: Iterable<Int>) {
        highest = maxOf(highest, used.maxOrNull() ?: 0)
    }

    private fun idFor(wanted: Int?): Int {
        val id = if (wanted != null && wanted > 0 && wanted !in ids) wanted else ++highest
        highest = maxOf(highest, id)
        ids += id
        return id
    }

    /** Reads a panel in the classic format and returns its key. */
    fun add(saved: JSONObject): String {
        val id = idFor(saved.opt("id").asDouble()?.toInt())
        val key = "panel-$id"
        panels[key] = read(saved, key, id)
        return key
    }

    /** What the library has for a panel, with the title and time of its place in the dashboard. */
    private fun fromLibrary(saved: JSONObject): JSONObject {
        val ref = saved.obj("libraryPanel") ?: return saved
        val model = ref.obj("model") ?: library[ref.text("uid")] ?: return saved
        val panel = model.copy(without = setOf("id", "gridPos"))
        return panel.put("id", saved.opt("id")).put("title", saved.text("title") ?: model.text("title")).put("libraryPanel", ref)
    }

    private fun read(saved: JSONObject, key: String, id: Int): Panel {
        val panel = fromLibrary(saved).copy().put("id", id)
        // The settings of panels from before Grafana 7 were next to their title. Newer servers put them in here.
        (panel.obj("options")?.remove("__angularMigration") as? JSONObject)?.let { old ->
            panel.put("autoMigrateFrom", old.text("autoMigrateFrom"))
            old.obj("originalOptions")?.let { settings -> settings.keys().forEach { if (!panel.has(it)) panel.put(it, settings.opt(it)) } }
        }
        renewPanel(panel).mapTo(annotations) { readAnnotation(it) }

        val own = dataSourceRef(panel.opt("datasource"))
        val names = mutableSetOf<String>()
        val targets = panel.arr("targets")?.objects().orEmpty()
        targets.mapNotNullTo(names) { it.text("refId") }
        val queries = targets.map { target ->
            val saved = dataSourceRef(target.opt("datasource"))
            // A panel with one data source sends all its queries there, whatever they say.
            val source = if (saved == null || (own != null && !own.isMixed && !own.isExpression && !saved.isExpression)) own else saved
            PanelQuery(
                refId = target.text("refId") ?: refIds().first { it !in names }.also(names::add),
                isHidden = target.isOn("hide"),
                dataSource = source?.takeIf { saved != null || !it.isMixed },
                model = target.copy(without = setOf("refId", "hide", "datasource", CONDITIONS)),
                showIf = showIf(target.obj(CONDITIONS)),
            )
        }
        return Panel(
            key = key,
            id = id,
            type = panel.text("type") ?: "timeseries",
            title = panel.text("title").orEmpty(),
            description = panel.text("description"),
            isTransparent = panel.isOn("transparent"),
            links = panel.arr("links")?.objects().orEmpty().map(::panelLink),
            options = panel.child("options"),
            fieldConfig = parseFieldConfigSource(panel.obj("fieldConfig")),
            dataSource = own ?: queries.firstNotNullOfOrNull { q -> q.dataSource?.takeIf { !it.isExpression } },
            queries = queries,
            transformations = panel.arr("transformations")?.objects().orEmpty().mapNotNull { t ->
                Transformation(
                    id = t.text("id") ?: return@mapNotNull null,
                    options = t.obj("options") ?: JSONObject(),
                    isDisabled = t.isOn("disabled"),
                    filter = parseMatcher(t.obj("filter")),
                    topic = t.text("topic")?.takeIf { it != "series" },
                )
            },
            queryOptions = QueryOptions(
                maxDataPoints = panel.opt("maxDataPoints").asDouble()?.toInt()?.takeIf { it > 0 },
                minInterval = panel.text("interval")?.trimStart('>', ' '),
                timeFrom = panel.text("timeFrom"),
                timeShift = panel.text("timeShift"),
                timeCompare = panel.text("timeCompare"),
                hideTimeOverride = panel.isOn("hideTimeOverride"),
            ),
            libraryPanelName = panel.obj("libraryPanel")?.let { it.text("name") ?: it.text("uid") },
        )
    }
}

/** A, B, … Z, AA, AB… */
private fun refIds(): Sequence<String> = generateSequence(0) { it + 1 }.map { n ->
    generateSequence(n) { (it / 26 - 1).takeIf { rest -> rest >= 0 } }.map { 'A' + it % 26 }.joinToString("").reversed()
}

/** Links once named a dashboard and had their settings apart from the address. */
private fun panelLink(link: JSONObject): DataLink {
    val url = link.text("url") ?: link.text("dashboard")?.let { "dashboard/db/" + it.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-') }
        ?: link.text("dashUri")?.let { "dashboard/$it" } ?: "/"
    val extra = listOfNotNull("\$__url_time_range".takeIf { link.isOn("keepTime") }, "\$__all_variables".takeIf { link.isOn("includeVars") }, link.text("params"))
    return DataLink(link.text("title").orEmpty(), extra.fold(url, ::withQuery), link.isOn("targetBlank"))
}

internal fun readLinks(links: JSONArray?): List<DashboardLink> = links?.objects().orEmpty().mapNotNull { link ->
    val type = link.text("type") ?: "link"
    val url = link.text("url")
    if (type != "dashboards" && url == null) return@mapNotNull null
    DashboardLink(
        title = link.text("title").orEmpty(),
        type = type,
        url = url,
        tags = link.arr("tags")?.strings().orEmpty(),
        asDropdown = link.isOn("asDropdown"),
        includeVars = link.isOn("includeVars"),
        keepTime = link.isOn("keepTime"),
        tooltip = link.text("tooltip"),
        icon = link.text("icon"),
        targetBlank = link.isOn("targetBlank"),
    )
}

private val ANNOTATION_SETTINGS = setOf("enable", "hide", "iconColor", "name", "builtIn", "filter", "mappings", "datasource", "target", "snapshotData", "placement")

/** [json] is in the classic format, [only] the panels of the section it belongs to. */
internal fun readAnnotation(json: JSONObject, only: Set<Int>? = null): AnnotationQuery {
    val isBuiltIn = json.isOn("builtIn")
    val filter = json.obj("filter")
    val ids = filter?.arr("ids")?.let { ids -> (0 until ids.length()).mapNotNull { ids.opt(it).asDouble()?.toInt() } }?.toSet()?.ifEmpty { null }
    val excludes = filter?.isOn("exclude") == true
    val query = json.obj("target")?.copy(without = setOf("refId", "datasource")) ?: JSONObject()
    // Before queries of annotations had an object of their own, their settings were next to the name.
    json.keys().forEach { if (it !in ANNOTATION_SETTINGS && !query.has(it)) query.put(it, json.opt(it)) }
    if (isBuiltIn) query.put("type", "dashboard")
    return AnnotationQuery(
        name = json.text("name").orEmpty(),
        isEnabled = json.isOn("enable"),
        isHidden = json.isOn("hide"),
        color = json.text("iconColor"),
        isBuiltIn = isBuiltIn,
        dataSource = if (isBuiltIn) DataSourceRef("grafana", DataSources.GRAFANA) else dataSourceRef(json.opt("datasource")),
        query = query,
        panelIds = when {
            only == null -> ids
            ids == null -> only
            excludes -> only - ids
            else -> only intersect ids
        },
        excludePanels = excludes && only == null,
        mappings = json.obj("mappings")?.takeIf { it.length() > 0 },
    )
}

/** Grafana shows its own annotations also when a dashboard doesn't say anything about them. */
internal fun List<AnnotationQuery>.withBuiltIn(): List<AnnotationQuery> = if (any { it.isBuiltIn }) this else listOf(
    readAnnotation(JSONObject().put("name", "Annotations & Alerts").put("builtIn", 1).put("enable", true).put("hide", true).put("iconColor", "rgba(0, 211, 255, 1)")),
) + this

/** What is picked, as saved. Nothing at all is an empty choice. */
private fun choice(current: JSONObject?, options: JSONArray?): Choice {
    val saved = current?.takeIf { texts(it.opt("value")).isNotEmpty() }
        ?: options?.objects()?.filter { it.isOn("selected") }?.takeIf { it.isNotEmpty() }?.let { picked ->
            fun all(key: String) = JSONArray().apply { picked.forEach { put(it.opt(key)) } }
            JSONObject().put("value", all("value")).put("text", all("text"))
        } ?: return Choice()
    val values = texts(saved.opt("value"))
    if (Choice.ALL in values) return Choice.of(Choice.ALL)
    val names = texts(saved.opt("text")).let { if (it.size == 1 && values.size > 1) it[0].split(" + ") else it }
    if (values == listOf("") && names.all { it.isEmpty() }) return Choice()
    return Choice(values.mapIndexed { i, value -> Option(names.getOrNull(i)?.takeIf { names.size == values.size } ?: value, value) })
}

/** The saved options, but not "All", which is a setting of the variable. */
private fun options(list: JSONArray?): List<Option> = list?.objects().orEmpty().mapNotNull { o ->
    val value = texts(o.opt("value")).firstOrNull() ?: texts(o.opt("text")).firstOrNull() ?: return@mapNotNull null
    if (value == Choice.ALL) null else Option(texts(o.opt("text")).firstOrNull() ?: value, value, o.obj("properties")?.toMap().orEmpty())
}

private fun filters(list: JSONArray?): List<AdHocFilter> = list?.objects().orEmpty().mapNotNull { f ->
    val value = f.opt("value")?.takeIf { it != JSONObject.NULL }?.toString().orEmpty()
    AdHocFilter(f.text("key") ?: return@mapNotNull null, f.text("operator") ?: "=", value, f.arr("values")?.strings()?.ifEmpty { null } ?: listOf(value))
}

private fun hide(value: Any?): Hide = when (value?.toString()) {
    "1", "hideLabel" -> Hide.LABEL
    "2", "hideVariable" -> Hide.YES
    else -> Hide.NO
}

private fun refresh(value: Any?): Refresh = when (value?.toString()) {
    "1", "true", "onDashboardLoad" -> Refresh.ON_LOAD
    "2", "onTimeRangeChanged" -> Refresh.ON_TIME_CHANGE
    else -> Refresh.NEVER
}

private val SORTS = listOf(
    "disabled", "alphabeticalAsc", "alphabeticalDesc", "numericalAsc", "numericalDesc", "alphabeticalCaseInsensitiveAsc",
    "alphabeticalCaseInsensitiveDesc", "naturalAsc", "naturalDesc",
)

private fun sort(value: Any?): Sort = Sort.entries.getOrNull((value as? Number)?.toInt() ?: SORTS.indexOf(value?.toString())) ?: Sort.NONE

/** Where the new format keeps a query that was only a text. */
private const val OLD_TEXT = "__legacyStringValue"

/** The settings of variables have the same names in both formats; [kind], [source] and [query] are at different places. */
internal fun readVariable(kind: String, v: JSONObject, source: DataSourceRef?, query: Any?): Variable? {
    val name = v.text("name") ?: return null
    val label = v.text("label")
    val description = v.text("description")
    val hide = hide(v.opt("hide"))
    val current = choice(v.obj("current"), v.arr("options"))
    val options = options(v.arr("options"))
    val isMulti = v.isOn("multi")
    val includeAll = v.isOn("includeAll")
    val allValue = v.text("allValue")
    val allowCustom = v.optBoolean("allowCustomValue", true)
    val text = query as? String ?: ""
    return when (kind) {
        "query" -> Variable.Query(
            name, label, description, hide, current, isMulti, includeAll, allValue, allowCustom, options,
            dataSource = source,
            query = if (query is JSONObject && query.text(OLD_TEXT) == null) query.copy(without = setOf(OLD_TEXT)) else JSONObject().put("query", (query as? JSONObject)?.text(OLD_TEXT) ?: text),
            regex = v.text("regex"),
            regexApplyTo = v.text("regexApplyTo"),
            sort = sort(v.opt("sort")),
            refresh = refresh(v.opt("refresh")),
            staticOptions = options(v.arr("staticOptions")),
            staticOptionsFirst = v.text("staticOptionsOrder") != "after",
        )
        "custom" -> Variable.Custom(
            name, label, description, hide, current, isMulti, includeAll, allValue, allowCustom, options,
            // Some generated dashboards only have the list.
            query = text.ifEmpty { options.joinToString(",") { o -> if (o.text == o.value) o.value else "${o.text} : ${o.value}" } },
            isJson = v.text("valuesFormat") == "json",
        )
        "datasource" -> Variable.DataSource(
            name, label, description, hide, current, isMulti, includeAll, allValue, allowCustom, options,
            pluginId = v.text("pluginId") ?: text, regex = v.text("regex"),
        )
        "interval" -> interval(name, label, description, hide, current, text.ifEmpty { options.joinToString(",") { it.value } }, v)
        "text", "textbox" -> {
            val value = current.values.firstOrNull { it.isNotEmpty() } ?: text
            Variable.Text(name, label, description, hide, Choice.of(value))
        }
        "constant" -> Variable.Constant(name, label, description, hide, Choice.of(text))
        "switch" -> {
            val on = v.text("enabledValue") ?: options.getOrNull(0)?.value ?: "true"
            val off = v.text("disabledValue") ?: options.getOrNull(1)?.value ?: "false"
            val value = v.obj("current")?.let { texts(it.opt("value")).firstOrNull() } ?: v.opt("current")?.takeIf { it is String || it is Boolean }?.toString()
            Variable.Switch(name, label, description, hide, Choice.of(value ?: off), on, off)
        }
        "adhoc" -> Variable.AdHoc(name, label, description, hide, Choice(), source, filters(v.arr("filters")), filters(v.arr("baseFilters")))
        "groupby" -> {
            val picked = current.takeIf { it.options.isNotEmpty() } ?: choice(v.obj("defaultValue"), null)
            Variable.GroupBy(name, label, description, hide, picked, source, options)
        }
        else -> null
    }
}

private fun interval(name: String, label: String?, description: String?, hide: Hide, saved: Choice, query: String, v: JSONObject): Variable {
    val auto = v.isOn("auto")
    val steps = query.split(',').map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
    val value = saved.values.firstOrNull()
    val current = when {
        auto && value?.startsWith("\$__auto") == true -> Choice.of("\$__auto", "auto")
        value in steps || steps.isEmpty() -> saved
        else -> Choice.of(steps.first())
    }
    return Variable.Interval(
        name, label, description, hide, current, query, auto,
        autoCount = v.opt("auto_count").asDouble()?.toInt()?.takeIf { it > 0 } ?: 30, autoMin = v.text("auto_min") ?: "10s",
    )
}
