package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.FieldColor
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.roundToInt
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

// Graphs of nodes and edges that Grafana's page makes itself.

private class Column(val name: String, val type: FieldType, val config: FieldConfig = FieldConfig()) {
    val values = ArrayList<Any?>()
}

private fun graphFrame(name: String, refId: String, columns: List<Column>) =
    Frame(name, refId, columns.map { Field(it.name, it.type, it.values, config = it.config) }, FrameMeta(preferredVisualization = "nodeGraph"))

private fun arc(name: String, title: String, color: String) =
    Column("arc__$name", FieldType.NUMBER, FieldConfig(displayName = title, color = FieldColor("fixed", color)))

private const val REQUESTS = "traces_service_graph_request_total"
private const val SECONDS = "traces_service_graph_request_server_seconds_sum"
private const val FAILED = "traces_service_graph_request_failed_total"

/** Which services call which, from what Tempo counts about them in a Prometheus. */
internal suspend fun serviceMap(query: SourceQuery, env: QueryEnv, local: LocalEnv): LocalAnswer {
    val uid = env.source.settings.obj("serviceMap")?.text("datasourceUid")
    val metrics = uid?.let { local.find(it) } ?: return LocalAnswer(problem = QueryProblem.Failed("No service graph data source found", query.refId))
    val own = query.model.opt("serviceMapQuery")
    val filters = (if (own is JSONArray) own.strings() else listOfNotNull(query.model.text("serviceMapQuery"))).map { env.fill(it) }.ifEmpty { listOf("") }
    val hasNamespaces = query.model.optBoolean("serviceMapIncludeNamespace")
    val by = "client, server" + if (hasNamespaces) ", client_service_namespace, server_service_namespace" else ""
    val range = "[${(local.window.span / 1000).coerceAtLeast(1)}s]"
    val expressions = listOf(REQUESTS, SECONDS, FAILED).associateWith { m -> filters.joinToString(" or ") { "sum by ($by) (rate($m$it$range))" } } +
        // Those a service sends data about itself, or only its callers do.
        ("${REQUESTS}_labels" to filters.joinToString(" or ") { "group by (client, connection_type, ${by.removePrefix("client, ")}) ($REQUESTS$it)" })
    val answers = local.ask(
        metrics,
        expressions.map { (name, expression) ->
            JSONObject().put("refId", name).put("expr", expression).put("instant", true).put("range", false).put("format", "table")
        },
    )
    answers.byRefId.values.firstNotNullOfOrNull { it.error }?.let { return LocalAnswer(problem = QueryProblem.Failed(it, query.refId)) }
    fun series(name: String) = answers.byRefId[name]?.frames.orEmpty().flatMap { it.fields }.filter { it.type == FieldType.NUMBER && it.size > 0 }
    return LocalAnswer(serviceFrames(query.refId, series(REQUESTS), series(SECONDS), series(FAILED), series("${REQUESTS}_labels")))
}

/** What's counted for a service or a connection, each second. */
private class Traffic(val labels: Map<String, String>) {
    var requests = 0.0
    var seconds = 0.0
    var failed = 0.0

    /** In ms; NaN for one that isn't asked anything. */
    val duration: Double get() = if (requests > 0) seconds / requests * 1000 else Double.NaN
    val rate: Double get() = if (requests > 0) requests else Double.NaN
    val failures: Double get() = if (requests > 0) minOf(failed / requests, 1.0) else 0.0
}

/** Each field is a series of its last value, labelled with a client and a server. Calls count for who gets them. */
internal fun serviceFrames(refId: String, requests: List<Field>, seconds: List<Field>, failed: List<Field>, kinds: List<Field>): List<Frame> {
    fun Field.name(side: String) = listOfNotNull(labels["${side}_service_namespace"]?.ifEmpty { null }, labels[side].orEmpty()).joinToString("/")
    fun sideOf(f: Field, side: String) = mapOf("title" to f.labels[side].orEmpty(), "subtitle" to f.labels["${side}_service_namespace"].orEmpty())
    val nodes = LinkedHashMap<String, Traffic>()
    val edges = LinkedHashMap<Pair<String, String>, Traffic>()
    fun collect(series: List<Field>, add: Traffic.(Double) -> Unit) = series.forEach { f ->
        val value = f.numbers.last().takeIf { it.isFinite() } ?: return@forEach
        val client = f.name("client")
        val server = f.name("server")
        edges.getOrPut(client to server) { Traffic(f.labels) }.add(value)
        nodes.getOrPut(client) { Traffic(sideOf(f, "client")) }
        nodes.getOrPut(server) { Traffic(sideOf(f, "server")) }.add(value)
    }
    collect(requests) { this.requests += it }
    collect(seconds) { this.seconds += it }
    collect(failed) { this.failed += it }
    val isOwn = HashMap<String, Boolean>()
    kinds.forEach { f -> isOwn.merge(f.name("server"), f.labels["connection_type"].orEmpty().let { it.isEmpty() || it == "messaging_system" }, Boolean::or) }

    val duration = FieldConfig(displayName = "Average response time", unit = "ms/r")
    val rate = FieldConfig(displayName = "Requests per second", unit = "r/sec")
    val nodeColumns = listOf(
        Column("id", FieldType.STRING), Column("title", FieldType.STRING, FieldConfig(displayName = "Service name")),
        Column("subtitle", FieldType.STRING, FieldConfig(displayName = "Service namespace")), Column("mainstat", FieldType.NUMBER, duration),
        Column("secondarystat", FieldType.NUMBER, rate), arc("success", "Success", "green"), arc("failed", "Failed", "red"), Column("isinstrumented", FieldType.BOOLEAN),
    )
    nodes.forEach { (id, t) ->
        nodeColumns.row(id, t.labels["title"], t.labels["subtitle"], t.duration, t.rate, 1 - t.failures, t.failures, isOwn[id] ?: true)
    }
    val edgeColumns = listOf("id", "source", "target").map { Column(it, FieldType.STRING) } +
        Column("mainstat", FieldType.NUMBER, duration) + Column("secondarystat", FieldType.NUMBER, rate)
    edges.forEach { (ends, t) -> edgeColumns.row("${ends.first}_${ends.second}", ends.first, ends.second, t.duration, t.rate) }
    return listOf(graphFrame("Nodes", refId, nodeColumns), graphFrame("Edges", refId, edgeColumns))
}

/** The made-up graphs of TestData. */
internal fun testGraph(refId: String, options: JSONObject?): List<Frame> {
    val type = options?.text("type") ?: "random"
    val count = (options?.opt("count").asDouble()?.toInt() ?: 10).coerceIn(0, 5000)
    val seed = options?.opt("seed").asDouble()?.toInt()
    return when (type) {
        "feature_showcase" -> showcase(refId)
        "response_small" -> randomGraph(refId, 9, 3)
        "response_medium" -> randomGraph(refId, 45, 4)
        "random edges" -> randomGraph(refId, count, seed ?: 1).drop(1)
        else -> randomGraph(refId, count, seed ?: Random.nextInt())
    }
}

private fun nodeColumns() = listOf(
    Column("id", FieldType.STRING), Column("title", FieldType.STRING), Column("subtitle", FieldType.STRING),
    Column("mainstat", FieldType.NUMBER, FieldConfig(displayName = "Transactions per second")),
    Column("secondarystat", FieldType.NUMBER, FieldConfig(displayName = "Average duration")),
    arc("success", "Success", "green"), arc("errors", "Errors", "red"),
    Column("icon", FieldType.STRING), Column("noderadius", FieldType.NUMBER), Column("highlighted", FieldType.BOOLEAN),
    Column("detail__test_value", FieldType.NUMBER, FieldConfig(displayName = "Test value")),
)

private fun edgeColumns() = listOf("id", "source", "target").map { Column(it, FieldType.STRING) } + listOf(
    Column("mainstat", FieldType.NUMBER), Column("secondarystat", FieldType.NUMBER), Column("thickness", FieldType.NUMBER),
    Column("color", FieldType.STRING), Column("strokedasharray", FieldType.STRING),
)

private fun List<Column>.row(vararg values: Any?) = forEachIndexed { i, c -> c.values += values.getOrNull(i) }

/** A tree with a few connections across, always the same for a [seed]. */
private fun randomGraph(refId: String, count: Int, seed: Int): List<Frame> {
    val random = Random(seed)
    fun part() = (random.nextDouble() * 100).roundToInt() / 100.0
    val nodes = nodeColumns()
    val edges = edgeColumns()
    val ids = List(count) { if (it == 0) "root" else "service:$it" }
    ids.forEachIndexed { i, id ->
        val success = if (i == 0) 1.0 else part()
        nodes.row(id, id, if (i == 0) "client" else "service", part(), part(), success, 1 - success, "", 40.0, false, null)
    }
    val connected = LinkedHashSet<Pair<Int, Int>>()
    val calls = IntArray(count)
    for (i in 1 until count) {
        var from = random.nextInt(i)
        while (calls[from] == 3) from = (from + 1) % i
        calls[from]++
        connected += from to i
    }
    if (count > 2) repeat(count / 2) { (random.nextInt(count) to random.nextInt(count)).let { if (it.first != it.second) connected += it } }
    for ((from, to) in connected) edges.row("${ids[from]}--${ids[to]}", ids[from], ids[to], part() * 100, null, 1.0 + random.nextInt(6), null, null)
    return listOf(graphFrame("nodes", refId, nodes), graphFrame("edges", refId, edges))
}

/** One of everything a graph can show. */
private fun showcase(refId: String): List<Frame> {
    val nodes = nodeColumns()
    nodes.row("root", "root", "client", 1234.0, 5678.0, 0.5, 0.5, "", 40.0, false, 1.0)
    nodes.row("app", "app service", "with icon", 1.2, 2.3, 1.0, 0.0, "apps", 40.0, false, 42.0)
    nodes.row("auth", "auth service", "highlighted", 3.4, 4.5, 0.0, 1.0, "", 40.0, true, null)
    nodes.row("db", "db", "bigger size", 9876.1, 124.0, 0.9, 0.1, "database", 60.0, false, 1357.0)
    val edges = edgeColumns()
    edges.row("root-app", "root", "app", 3.4, 4.5, 4.0, null, null)
    edges.row("root-auth", "root", "auth", 113.4, 4.5, 8.0, "red", null)
    edges.row("auth-db", "auth", "db", 1139.4, 477.5, 2.0, "blue", "2 2")
    return listOf(graphFrame("nodes", refId, nodes), graphFrame("edges", refId, edges))
}
