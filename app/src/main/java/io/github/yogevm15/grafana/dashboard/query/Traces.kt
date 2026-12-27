package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.frame.parseAnswers
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.vars.percentEncode
import org.json.JSONArray
import org.json.JSONObject

// One trace, by its ID. All data sources give the same columns, whatever their own format is.

internal val TRACE_SOURCES = setOf("tempo", "jaeger", "zipkin")

/** Tempo's queries are written in one field: only digits of an ID, or TraceQL. */
private val TRACE_ID = Regex("[0-9a-fA-F]+")

internal suspend fun traces(query: SourceQuery, env: QueryEnv, local: LocalEnv): LocalAnswer? {
    val source = env.source
    val id = env.fill(query.model.text("query").orEmpty()).trim()
    val kind = query.model.text("queryType")
    val isById = if (source.type == "tempo") (kind == null || kind == "traceql" || kind == "traceId") && TRACE_ID.matches(id) else kind == null && id.isNotEmpty()
    return when {
        isById -> try {
            LocalAnswer(traceById(local.rest, source.type, source.uid, id, query.refId, source.hasBackend))
        } catch (e: RefusedException) {
            LocalAnswer(problem = QueryProblem.Failed(e.reason.orEmpty(), query.refId))
        }
        source.type == "tempo" -> searchTempo(query, env, local)
        kind == null -> LocalAnswer()
        kind == "upload" || !source.hasBackend -> LocalAnswer(problem = QueryProblem.NeedsBrowser(source.name))
        else -> null
    }
}

/** A trace whenever it was: without a range of time, which data sources would only look in. */
internal suspend fun traceById(
    rest: GrafanaRest, type: String, uid: String, id: String, refId: String = "A", hasBackend: Boolean = true,
): List<Frame> {
    if (!hasBackend) {
        val proxy = "api/datasources/proxy/uid/${percentEncode(uid)}/api/"
        return listOf(
            if (type == "zipkin") zipkinTrace(rest.getArray("${proxy}v2/trace/${percentEncode(id)}"), refId)
            else jaegerTrace(rest.getObject("${proxy}traces/${percentEncode(id)}"), refId),
        )
    }
    val query = JSONObject().put("refId", refId).put("query", id).put("datasource", JSONObject().put("type", type).put("uid", uid))
    if (type == "tempo") query.put("queryType", "traceId")
    val answer = rest.postText(
        "api/ds/query?ds_type=${percentEncode(type)}", JSONObject().put("queries", JSONArray().put(query)).put("from", "0").put("to", "0"),
    )
    val result = runCatching { parseAnswers(answer.body) }.getOrNull()
    val own = result?.byRefId?.get(refId)
    if (own?.error != null || !answer.ok) throw RefusedException(answer.code, own?.error ?: result?.message ?: "HTTP ${answer.code}")
    return own?.frames.orEmpty().map { it.copy(refId = refId) }
}

/** As older servers hand it on from Jaeger, with times in µs. */
internal fun jaegerTrace(answer: JSONObject, refId: String): Frame {
    val trace = answer.arr("data")?.optJSONObject(0) ?: JSONObject()
    return traceFrame(trace.arr("spans")?.objects().orEmpty(), refId) { span ->
        val process = trace.obj("processes")?.obj(span.text("processID").orEmpty())
        val references = span.arr("references")?.objects().orEmpty()
        val parent = references.firstOrNull { it.text("refType") == "CHILD_OF" }?.text("spanID")
        val logs = span.arr("logs")?.objects().orEmpty().map { it.with("timestamp" to millis(it, "timestamp")) }
        listOf(
            span.text("traceID"), span.text("spanID"), parent, span.text("operationName"), process?.text("serviceName"), process?.arr("tags"),
            millis(span, "startTime"), millis(span, "duration"), JSONArray(logs),
            JSONArray(references.filter { it.text("spanID") != parent }), span.arr("tags"), span.arr("warnings"),
        )
    }
}

/** As older servers hand it on from Zipkin, with times in µs. */
internal fun zipkinTrace(spans: JSONArray, refId: String): Frame = traceFrame(spans.objects(), refId) { span ->
    val place = span.obj("localEndpoint") ?: span.obj("remoteEndpoint") ?: JSONObject()
    val tags = span.obj("tags") ?: JSONObject()
    val logs = span.arr("annotations")?.objects().orEmpty().map {
        JSONObject().put("timestamp", millis(it, "timestamp")).put("fields", JSONArray().put(pair("annotation", it.text("value"))))
    }
    val shown = tags.keys().asSequence().map { pair(it, tags.opt(it)) }.toMutableList()
    span.text("kind")?.let { shown.add(0, pair("kind", it)) }
    listOf(
        span.text("traceId"), span.text("id"), span.text("parentId"), span.text("name"), place.text("serviceName"),
        JSONArray(listOf("ipv4", "ipv6", "port").filter(place::has).map { pair(it, place.opt(it)) }),
        millis(span, "timestamp"), millis(span, "duration"), JSONArray(logs), null, JSONArray(shown), null,
    )
}

private fun pair(key: String, value: Any?) = JSONObject().put("key", key).put("value", value)

private fun millis(json: JSONObject, key: String): Double = (json.opt(key).asDouble() ?: 0.0) / 1000

private val COLUMNS = listOf(
    "traceID", "spanID", "parentSpanID", "operationName", "serviceName", "serviceTags", "startTime", "duration", "logs", "references", "tags", "warnings",
)

/** [row] gives the values of a span, in the order of [COLUMNS]. */
internal fun <T> traceFrame(spans: List<T>, refId: String, row: (T) -> List<Any?>): Frame {
    val rows = spans.map(row)
    val fields = COLUMNS.mapIndexed { i, name ->
        val type = when (name) {
            "startTime", "duration" -> FieldType.NUMBER
            "serviceTags", "logs", "references", "tags", "warnings" -> FieldType.OTHER
            else -> FieldType.STRING
        }
        Field(name, type, rows.map { it[i] })
    }
    return Frame("Trace", refId, fields, FrameMeta(preferredVisualization = "trace"))
}
