package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.frame.QueryAnswers
import io.github.yogevm15.grafana.dashboard.frame.frameOfObjects
import io.github.yogevm15.grafana.dashboard.frame.parseFrameList
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.vars.percentEncode
import io.github.yogevm15.grafana.dashboard.vars.testTree
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Some queries never reach a data source's server part: Grafana's web page answers them, and so does this.

/** The answer to a query that needs no data source, or why there's none. */
internal class LocalAnswer(val frames: List<Frame> = emptyList(), val problem: QueryProblem? = null)

/** What the queries here depend on. */
internal class LocalEnv(
    val rest: GrafanaRest, val window: TimeWindow, val now: Long, val intervalMs: Long, val points: Int,
    /** Another data source, by its UID. */
    val find: suspend (String) -> DataSourceInfo? = { null },
    /** Asks another data source. */
    val ask: suspend (DataSourceInfo, List<JSONObject>) -> QueryAnswers = { _, _ -> QueryAnswers(emptyMap()) },
)

/** Answers a query if the server can't; null when it has to be sent. */
internal suspend fun answerLocally(query: SourceQuery, env: QueryEnv, local: LocalEnv): LocalAnswer? = when {
    env.source.name == DataSources.GRAFANA || env.source.uid == "grafana" -> grafana(query, env, local)
    env.source.type == "grafana-testdata-datasource" || env.source.type == "testdata" -> testData(query, env, local)
    env.source.type == "tempo" -> tempo(query, env, local)
    !env.source.hasBackend -> LocalAnswer(problem = QueryProblem.NeedsBrowser(env.source.name))
    else -> null
}

private suspend fun grafana(query: SourceQuery, env: QueryEnv, local: LocalEnv): LocalAnswer? {
    val model = query.model
    return when (model.text("queryType") ?: "randomWalk") {
        "randomWalk" -> LocalAnswer(randomWalk(query.refId, model, local))
        "snapshot" -> LocalAnswer(parseFrameList(model.arr("snapshot") ?: JSONArray()))
        "timeRegions" -> LocalAnswer(listOfNotNull(regionFrame("", model.obj("timeRegion"), local.window)))
        "annotations" -> {
            val found = grafanaAnnotations(local.rest, env, model.obj("target") ?: model, null, local.window, "", null)
            LocalAnswer(listOf(annotationFrame(found)))
        }
        "search" -> {
            val search = model.obj("search") ?: JSONObject()
            val words = env.fill(search.text("query").orEmpty()).takeIf { it != "*" }
            val found = local.rest.getArray("api/search?" + parameters("query" to words, "limit" to (search.text("limit") ?: "50")))
            LocalAnswer(listOf(searchFrame(found, query.refId)))
        }
        // They come over a connection that only the page has.
        "measurements" -> LocalAnswer(problem = QueryProblem.NeedsBrowser(DataSources.GRAFANA))
        else -> null
    }
}

private fun searchFrame(found: JSONArray, refId: String): Frame {
    val rows = found.objects()
    fun texts(name: String, key: String) = Field(name, FieldType.STRING, rows.map { it.text(key) })
    return Frame(
        refId = refId,
        fields = listOf(texts("kind", "type"), texts("name", "title"), texts("uid", "uid"), texts("url", "url"), texts("location", "folderTitle")) +
            Field("tags", FieldType.OTHER, rows.map { it.arr("tags") }),
    )
}

/** Made-up series, for trying things out. */
private fun randomWalk(refId: String, options: JSONObject, local: LocalEnv): List<Frame> {
    fun number(key: String) = options.opt(key).asDouble()
    val spread = number("spread") ?: 1.0
    val noise = number("noise") ?: 0.0
    val drop = (number("dropPercent") ?: 0.0) / 100
    val start = number("startValue") ?: (Random.nextDouble() * 100)
    val min = number("min") ?: Double.NEGATIVE_INFINITY
    val max = number("max") ?: Double.POSITIVE_INFINITY
    return List((number("seriesCount")?.toInt() ?: 1).coerceIn(0, 1000)) { series ->
        val times = ArrayList<Any?>()
        val values = ArrayList<Any?>()
        var walker = start
        var time = local.window.from
        var i = 0
        while (i++ < 10_000 && time < local.window.to) {
            var next = walker + Random.nextDouble() * noise
            if (next < min) next = min.also { walker = it }
            if (next > max) next = max.also { walker = it }
            if (drop <= 0 || Random.nextDouble() >= drop) {
                times += time
                values += next
            }
            walker += (Random.nextDouble() - 0.5) * spread
            time += local.intervalMs
        }
        Frame(
            refId = refId,
            fields = listOf(
                Field("time", FieldType.TIME, times, config = FieldConfig(interval = local.intervalMs.toDouble())),
                Field("$refId-series${if (series > 0) series else ""}", FieldType.NUMBER, values),
            ),
            meta = FrameMeta("timeseries-multi"),
        )
    }
}

private suspend fun testData(query: SourceQuery, env: QueryEnv, local: LocalEnv): LocalAnswer? {
    val model = TestDataDialect.prepare(query, listOf(query), env)
    val input = model.text("stringInput").orEmpty()
    return when (model.text("scenarioId")) {
        "raw_frame" -> try {
            LocalAnswer(parseFrameList(JSONArray(model.text("rawFrameContent") ?: "[]")).map { it.copy(refId = query.refId) })
        } catch (e: JSONException) {
            LocalAnswer(problem = QueryProblem.Failed(e.message ?: "Invalid JSON", query.refId))
        }
        "live" -> LocalAnswer(listOf(signal(query.refId, null, JSONObject(), local)))
        "streaming_client" -> {
            val stream = model.obj("stream") ?: JSONObject()
            when (stream.text("type") ?: "signal") {
                "signal" -> LocalAnswer(listOf(signal(query.refId, model.text("alias"), stream, local)))
                "logs" -> LocalAnswer(listOf(logLines(query.refId, model.text("alias"), stream, local)))
                else -> LocalAnswer(problem = QueryProblem.NeedsBrowser(env.source.name))
            }
        }
        "grafana_api" -> {
            val answer = local.rest.text("api/${input.trimStart('/')}").trim()
            val rows = if (answer.startsWith("[")) JSONArray(answer) else JSONArray().put(JSONObject(answer))
            LocalAnswer(listOf(frameOfObjects(rows, query.refId)))
        }
        "annotations" -> {
            val count = (model.opt("lines").asDouble()?.toInt() ?: 10).coerceIn(1, 1000)
            val times = List(count) { local.window.from + local.window.span * it / count }
            LocalAnswer(
                listOf(
                    Frame(
                        refId = query.refId,
                        fields = listOf(
                            Field("time", FieldType.TIME, times),
                            Field("text", FieldType.STRING, times.map { "This is the text, <a href=\"https://grafana.com\">Grafana.com</a>" }),
                            Field("tags", FieldType.OTHER, times.map { JSONArray(listOf("text", "server")) }),
                        ),
                        meta = FrameMeta(topic = "annotations"),
                    ),
                ),
            )
        }
        "variables-query" -> testTree(input).let { names ->
            LocalAnswer(listOf(Frame(refId = query.refId, fields = listOf(Field("value", FieldType.STRING, names), Field("text", FieldType.STRING, names)))))
        }
        "steps" -> {
            val steps = (model.text("csvContent") ?: "a\nb\nc").lines().map { it.trim() }.filter { it.isNotEmpty() }
            val name = model.text("alias") ?: "step"
            LocalAnswer(
                listOf(
                    Frame(
                        refId = query.refId,
                        fields = listOf(
                            Field("time", FieldType.TIME, listOf(local.now)), Field("index", FieldType.NUMBER, listOf(0.0)),
                            Field(name, FieldType.STRING, listOf(steps.firstOrNull())),
                        ) + steps.mapIndexed { i, step -> Field("$name-$step", FieldType.BOOLEAN, listOf(i == 0)) },
                    ),
                ),
            )
        }
        "node_graph" -> LocalAnswer(testGraph(query.refId, model.obj("nodes")))
        "flame_graph", "trace" -> LocalAnswer(problem = QueryProblem.NeedsBrowser(env.source.name))
        "server_error_500" -> when {
            input.isNotEmpty() || model.text("errorType") == "server_panic" -> null
            else -> LocalAnswer(problem = QueryProblem.Failed("Scenario returned an error because the input was empty.", query.refId))
        }
        else -> null
    }
}

/** What a stream of random values would have shown up to now. */
private fun signal(refId: String, alias: String?, stream: JSONObject, local: LocalEnv): Frame {
    val speed = (stream.opt("speed").asDouble() ?: 250.0).coerceAtLeast(10.0)
    val spread = stream.opt("spread").asDouble() ?: 3.5
    val noise = stream.opt("noise").asDouble() ?: 2.2
    val bands = (stream.opt("bands").asDouble()?.toInt() ?: 1).coerceIn(0, 50)
    val count = local.points.coerceIn(2, 1000)
    val times = List(count) { local.now - ((count - 1 - it) * speed).toLong() }
    val columns = List(1 + bands * 2) { ArrayList<Any?>(count) }
    var value = Random.nextDouble() * 100
    repeat(count) {
        value += (Random.nextDouble() - 0.5) * spread
        var min = value
        var max = value
        columns[0] += value
        for (band in 0 until bands) {
            min -= Random.nextDouble() * noise
            max += Random.nextDouble() * noise
            columns[1 + band * 2] += min
            columns[2 + band * 2] += max
        }
    }
    val names = listOf(alias ?: "value") + (1..bands).flatMap { band -> (if (bands > 1) " $band" else "").let { listOf("Min$it", "Max$it") } }
    val fields = names.zip(columns) { name, values -> Field(name, FieldType.NUMBER, values) }
    return Frame(refId = refId, fields = listOf(Field("time", FieldType.TIME, times)) + fields)
}

private val WORDS = listOf("lorem", "ipsum", "dolor", "sit", "amet", "consectetur", "adipiscing", "elit", "sed", "do", "eiusmod", "tempor")

private fun logLines(refId: String, alias: String?, stream: JSONObject, local: LocalEnv): Frame {
    val speed = (stream.opt("speed").asDouble() ?: 250.0).coerceAtLeast(10.0)
    val count = local.points.coerceIn(2, 100)
    return Frame(
        name = alias ?: "Logs $refId", refId = refId,
        fields = listOf(
            Field("line", FieldType.STRING, List(count) { List(8) { WORDS.random() }.joinToString(" ") }),
            Field("time", FieldType.TIME, List(count) { local.now - ((count - 1 - it) * speed).toLong() }),
        ),
        meta = FrameMeta(preferredVisualization = "logs"),
    )
}

private val TEMPO_METRICS = Regex("""\|\s*(rate|\w+_over_time|compare|topk|bottomk)\s*\(""")
private val TRACE_ID = Regex("[0-9a-fA-F]{16,32}")

/** Tempo's search and its map of services only go through the page. Metrics and single traces have a server part. */
private suspend fun tempo(query: SourceQuery, env: QueryEnv, local: LocalEnv): LocalAnswer? {
    val model = query.model
    if (model.text("queryType") == "serviceMap") return serviceMap(query, env, local)
    val search = when (model.text("queryType")) {
        "traceql" -> env.fill(model.text("query") ?: "{}", "pipe").takeUnless { TEMPO_METRICS.containsMatchIn(it) || TRACE_ID.matches(it.trim()) }
        "traceqlSearch", "nativeSearch" -> traceQuery(model.arr("filters")?.objects().orEmpty(), env)
        else -> null
    } ?: return null
    val path = "api/datasources/proxy/uid/${percentEncode(env.source.uid)}/api/search?" + parameters(
        "q" to search, "limit" to (model.text("limit") ?: "20"), "spss" to (model.text("spss") ?: "3"),
        "start" to "${local.window.from / 1000}", "end" to "${local.window.to / 1000}",
    )
    val traces = local.rest.getObject(path).arr("traces")?.objects().orEmpty()
    fun column(name: String, title: String, type: FieldType, unit: String? = null, value: (JSONObject) -> Any?) =
        Field(name, type, traces.map(value), config = FieldConfig(displayNameFromDS = title, unit = unit))
    val fields = listOf(
        column("traceID", "Trace ID", FieldType.STRING, "string") { it.text("traceID") },
        column("startTime", "Start time", FieldType.TIME) { t -> t.text("startTimeUnixNano")?.toLongOrNull()?.let { it / 1_000_000 } },
        column("traceService", "Service", FieldType.STRING) { it.text("rootServiceName") },
        column("traceName", "Name", FieldType.STRING) { it.text("rootTraceName") },
        column("traceDuration", "Duration", FieldType.NUMBER, "ms") { it.opt("durationMs").asDouble() ?: 0.0 },
    )
    return LocalAnswer(listOf(Frame("Traces", query.refId, fields, FrameMeta(preferredVisualization = "table"))))
}

/** The TraceQL query of a form with filters. */
internal fun traceQuery(filters: List<JSONObject>, env: QueryEnv): String = filters.mapNotNull { f ->
    val tag = f.text("tag") ?: return@mapNotNull null
    val list = f.opt("value")
    val values = (if (list is JSONArray) list.strings() else listOfNotNull(f.text("value"))).map { env.fill(it, "pipe") }.filter { it.isNotEmpty() }
    if (values.isEmpty()) return@mapNotNull null
    val scope = f.text("scope")?.takeIf { it != "intrinsic" && it != "unscoped" }
    val name = if (f.text("scope") == "unscoped") ".$tag" else listOfNotNull(scope, tag).joinToString(".")
    val isText = f.text("valueType").let { it == null || it == "string" }
    val value = values.joinToString("|").let { if (isText) quoted(it) else it }
    "$name${if (values.size > 1) "=~" else f.text("operator") ?: "="}$value"
}.joinToString(" && ", "{", "}")

/** The same data as another panel. Filters of the dashboard can apply to it too. */
internal fun List<Frame>.filteredBy(filters: List<AdHocFilter>): List<Frame> {
    if (filters.isEmpty()) return this
    return map { frame ->
        val tests = filters.mapNotNull { filter ->
            val wants = when (filter.operator) {
                "=" -> true
                "!=" -> false
                else -> return@mapNotNull null
            }
            val field = frame.fields.firstOrNull { it.name == filter.key }
            when {
                field == null -> if (wants) { _: Int -> false } else null
                field.type == FieldType.NUMBER -> filter.value.toDoubleOrNull().let { v -> { row: Int -> (field.values.getOrNull(row) == v) == wants } }
                field.type == FieldType.STRING -> { row: Int -> (field.values.getOrNull(row) == filter.value) == wants }
                else -> null
            }
        }
        val rows = (0 until frame.rows).filter { row -> tests.all { it(row) } }
        if (rows.size == frame.rows) frame else frame.copy(fields = frame.fields.map { f -> f.copy(values = rows.map { f.values.getOrNull(it) }) })
    }
}

/** Leaves out those without a value. */
internal fun parameters(vararg pairs: Pair<String, String?>): String =
    pairs.mapNotNull { (key, value) -> value?.let { "$key=${percentEncode(it)}" } }.joinToString("&")
