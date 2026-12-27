package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.fieldName
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.AnnotationQuery
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.vars.intervalMs
import org.json.JSONArray
import org.json.JSONObject

/** Those kept in Grafana itself: of the dashboard with its alert changes, or of all with certain tags. */
internal suspend fun grafanaAnnotations(
    rest: GrafanaRest, env: QueryEnv, target: JSONObject, dashboardUid: String?, window: TimeWindow, name: String, color: String?,
): List<Annotation> {
    val base = parameters("from" to "${window.from}", "to" to "${window.to}", "limit" to (target.text("limit") ?: "100"))
    val which = if (target.text("type") != "tags") {
        parameters("dashboardUID" to (dashboardUid?.ifEmpty { null } ?: return emptyList()))
    } else {
        val tags = target.arr("tags")?.strings().orEmpty().flatMap { env.interpolator.valuesOf(it, env.scoped) }
        if (tags.isEmpty()) return emptyList()
        parameters(*tags.map { "tags" to it }.toTypedArray(), "matchAny" to target.optBoolean("matchAny").toString())
    }
    return rest.getArray("api/annotations?$base&$which").objects().mapNotNull { a ->
        val time = a.opt("time").asDouble()?.toLong() ?: return@mapNotNull null
        Annotation(
            time, a.opt("timeEnd").asDouble()?.toLong()?.takeIf { it > time } ?: time,
            title = a.text("title") ?: a.text("alertName"), text = a.text("text").orEmpty(), tags = a.arr("tags")?.strings().orEmpty(),
            color = stateColor(a.text("newState")) ?: color, source = name, newState = a.text("newState"), panelId = a.opt("panelId").asDouble()?.toInt()?.takeIf { it > 0 },
        )
    }
}

/** Alert changes wear the color of their new state, whatever the query says. */
private fun stateColor(state: String?): String? = when (state?.lowercase()?.substringBefore(' ')) {
    "alerting", "error" -> "red"
    "pending", "recovering" -> "yellow"
    "normal", "ok" -> "green"
    "nodata", "paused" -> "#808080"
    else -> null
}

/** The query as it's sent. Older ones keep it next to the annotation's own settings. */
internal fun annotationModel(source: DataSourceInfo, saved: JSONObject, target: JSONObject): JSONObject {
    fun either(key: String) = target.text(key) ?: saved.text(key)
    return when (Dialect.of(source, target)) {
        PrometheusDialect -> target.with(
            "expr" to either("expr"), "interval" to (target.text("interval") ?: saved.text("step") ?: "60s"),
            "range" to true, "instant" to false, "format" to "time_series", "legendFormat" to null, "step" to null,
        )
        LokiDialect -> target.with("expr" to either("expr"), "queryType" to "range", "instant" to null, "maxLines" to (either("maxLines")?.toIntOrNull() ?: 100))
        LuceneDialect -> if (target.arr("metrics") != null) target else {
            val documents = JSONObject().put("id", "1").put("type", "raw_data").put("settings", JSONObject().put("size", "500"))
            JSONObject().put("query", either("query").orEmpty()).put("timeField", either("timeField") ?: "@timestamp")
                .put("bucketAggs", JSONArray()).put("metrics", JSONArray().put(documents))
        }
        InfluxDialect -> if (saved.obj("target") != null || either("rawSql") != null) target
        else target.with("query" to either("query"), "rawQuery" to true, "resultFormat" to "table")
        SqlDialect -> target.with("rawSql" to (either("rawSql") ?: either("rawQuery")), "format" to "table")
        TestDataDialect -> if (target.text("scenarioId") != null) target else JSONObject().put("scenarioId", "annotations").put("lines", 10)
        else -> target
    }
}

/** Turns the answer to an annotation query into annotations, as the page does for this data source. */
internal fun readAnnotations(source: DataSourceInfo, query: AnnotationQuery, frames: List<Frame>): List<Annotation> {
    val saved = query.query
    return when (Dialect.of(source, saved.obj("target") ?: saved)) {
        PrometheusDialect -> frames.flatMap { activePeriods(it, query) }
        LokiDialect -> frames.flatMap { frame ->
            val time = frame.time ?: return@flatMap emptyList()
            val lines = frame.fields.firstOrNull { it.type == FieldType.STRING } ?: return@flatMap emptyList()
            val labels = frame.fields.firstOrNull { it.type == FieldType.OTHER }
            val wanted = names(saved, "tagKeys")
            List(frame.rows) { row ->
                val own = labels?.values?.getOrNull(row) as? JSONObject ?: JSONObject()
                val all = own.keys().asSequence().associateWith { own.opt(it)?.toString().orEmpty() }
                val at = time.times[row]
                Annotation(
                    at, at, setting(saved, "titleFormat")?.let { withLabels(it, all) }, lines.values[row]?.toString().orEmpty(),
                    all.filter { (key, value) -> value.isNotBlank() && (wanted.isEmpty() || key in wanted) }.values.map { it.trim() }.distinct(),
                    query.color, query.name,
                )
            }
        }
        LuceneDialect -> frames.flatMap { frame ->
            val renamed = mapOf(
                "time" to (setting(saved, "timeField") ?: "@timestamp"), "timeEnd" to setting(saved, "timeEndField"),
                "text" to setting(saved, "textField"), "tags" to setting(saved, "tagsField"),
            )
            eventsOf(frame, mappingsOf(renamed), query.color, query.name)
        }
        InfluxDialect -> {
            val renamed = mapOf(
                "timeEnd" to setting(saved, "timeEndColumn"), "title" to setting(saved, "titleColumn"),
                "text" to setting(saved, "textColumn"), "tags" to setting(saved, "tagsColumn"),
            )
            frames.flatMap { eventsOf(it, query.mappings ?: mappingsOf(renamed), query.color, query.name) }
        }
        else -> frames.flatMap { eventsOf(it, query.mappings, query.color, query.name) }
    }
}

private fun setting(saved: JSONObject, key: String): String? = saved.text(key) ?: saved.obj("target")?.text(key)
private fun names(saved: JSONObject, key: String): List<String> = setting(saved, key).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

private fun mappingsOf(fields: Map<String, String?>) = JSONObject().also { all ->
    fields.forEach { (key, field) -> if (field != null) all.put(key, JSONObject().put("source", "field").put("value", field)) }
}

private val STEP_OF_QUERY = Regex("""Step:\s*(\S+)""")

/** A series means something happens while it's above zero. Points next to each other make a period. */
private fun activePeriods(frame: Frame, query: AnnotationQuery): List<Annotation> {
    val field = frame.fields.getOrNull(1) ?: return emptyList()
    val times = frame.fields[0].times
    val values = field.numbers
    val isTime = setting(query.query, "useValueForTime").let { it == "on" || it == "true" }
    val step = frame.meta.executedQuery?.let { STEP_OF_QUERY.find(it) }?.let { intervalMs(it.groupValues[1]) } ?: 60_000
    val wanted = names(query.query, "tagKeys")
    val tags = field.labels.filterKeys { it in wanted }.values.toList()
    val title = setting(query.query, "titleFormat")?.let { withLabels(it, field.labels) }
    val text = setting(query.query, "textFormat")?.let { withLabels(it, field.labels) }.orEmpty()
    val found = ArrayList<Annotation>()
    var start = 0L
    var end = -1L
    fun close() {
        if (end >= 0) found += Annotation(start, end, title, text, tags, query.color, query.name)
    }
    for (i in 0 until minOf(times.size, values.size)) {
        if (values[i].isNaN() || !isTime && values[i] <= 0) continue
        val at = if (isTime) values[i].toLong() else times[i]
        if (end < 0 || at > end + step || at < start) {
            close()
            start = at
        }
        end = at
    }
    close()
    return found
}

private val LABEL = Regex("""\{\{\s*(.+?)\s*\}\}""")
private fun withLabels(format: String, labels: Map<String, String>) = LABEL.replace(format) { labels[it.groupValues[1]] ?: it.groupValues[1] }

/** Reads annotations from a table, by the names of its columns or as [mappings] say. */
internal fun eventsOf(frame: Frame, mappings: JSONObject?, color: String?, source: String): List<Annotation> {
    val byName = HashMap<String, Field>()
    for (field in frame.fields) {
        byName[field.name.lowercase()] = field
        byName[fieldName(field, frame, listOf(frame)).lowercase()] = field
    }
    /** The field for a part of the annotation, or a fixed text. */
    fun part(key: String, otherwise: () -> Field? = { null }): (Int) -> Any? {
        val mapping = mappings?.obj(key)
        return when (mapping?.text("source")) {
            "skip" -> { _ -> null }
            "text" -> mapping.text("value").let { text -> { _ -> text } }
            else -> (byName[(mapping?.text("value") ?: key).lowercase()] ?: otherwise()).let { field -> { row -> field?.values?.getOrNull(row) } }
        }
    }
    val time = part("time") { frame.time }
    val end = part("timeEnd")
    val title = part("title")
    val text = part("text") { frame.fields.firstOrNull { it.type == FieldType.STRING } }
    val tags = part("tags")
    val state = part("newState")
    val panel = part("panelId")
    val own = byName["color"]?.takeIf { it.type == FieldType.STRING }
    return (0 until frame.rows).mapNotNull { row ->
        val at = (time(row) as? Number)?.toLong() ?: return@mapNotNull null
        Annotation(
            at, (end(row) as? Number)?.toLong()?.takeIf { it > at } ?: at, title(row)?.toString(), text(row)?.toString().orEmpty(),
            when (val t = tags(row)) {
                is JSONArray -> t.strings()
                null -> emptyList()
                else -> t.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }
            },
            own?.values?.getOrNull(row)?.toString()?.ifEmpty { null } ?: color, source, state(row)?.toString(), (panel(row) as? Number)?.toInt()?.takeIf { it > 0 },
        )
    }
}

/** The other way round, for panels that list annotations as data. */
internal fun annotationFrame(annotations: List<Annotation>) = Frame(
    fields = listOf(
        Field("time", FieldType.TIME, annotations.map { it.time }),
        Field("timeEnd", FieldType.TIME, annotations.map { it.timeEnd }),
        Field("title", FieldType.STRING, annotations.map { it.title }),
        Field("text", FieldType.STRING, annotations.map { it.text }),
        Field("tags", FieldType.OTHER, annotations.map { JSONArray(it.tags) }),
        Field("newState", FieldType.STRING, annotations.map { it.newState }),
        Field("source", FieldType.STRING, annotations.map { it.source }),
        Field("color", FieldType.STRING, annotations.map { it.color }),
    ),
    meta = FrameMeta(preferredVisualization = "table"),
)
