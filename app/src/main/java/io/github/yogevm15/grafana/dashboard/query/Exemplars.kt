package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.explorePath
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.text
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/** One request picked out of the many a metric counts, usually with the ID of its trace. */
class Exemplar(val value: Double, val labels: List<Pair<String, String>>, /** To the trace. */ val links: List<ResolvedLink> = emptyList())

internal val Frame.isExemplars: Boolean get() = meta.custom.text("resultType") == "exemplar"

/** Reads a table of exemplars. The settings of their data source say which label leads where. */
internal fun exemplarsOf(
    frame: Frame, source: DataSourceInfo? = null, sources: DataSources? = null, window: TimeWindow = TimeWindow(0, 0),
): List<Annotation> {
    val time = frame.time ?: return emptyList()
    val value = frame.fields.firstOrNull {
        it.type == FieldType.NUMBER && it.name == "Value"
    } ?: frame.fields.firstOrNull { it.type == FieldType.NUMBER } ?: return emptyList()
    val labels = frame.fields.filter { it !== time && it !== value }
    val destinations = source?.settings?.arr("exemplarTraceIdDestinations")?.objects().orEmpty()
    return time.values.indices.mapNotNull { i ->
        val at = time.values[i] as? Long ?: return@mapNotNull null
        val number = value.numbers.getOrNull(i)?.takeIf { it.isFinite() } ?: return@mapNotNull null
        val texts = labels.mapNotNull { f -> f.values.getOrNull(i)?.toString()?.takeIf { it.isNotEmpty() }?.let { f.name to it } }
        val links = destinations.mapNotNull { d ->
            texts.firstOrNull { it.first == d.text("name") }?.let { traceLink(d, it.second, sources, window) }
        }
        Annotation(at, at, null, "", emptyList(), null, "", exemplar = Exemplar(number, texts, links))
    }
}

private fun traceLink(destination: JSONObject, trace: String, sources: DataSources?, window: TimeWindow): ResolvedLink? {
    val label = destination.text("urlDisplayLabel")
    destination.text("url")?.let { url ->
        val encoded = URLEncoder.encode(trace, "UTF-8").replace("+", "%20")
        val filled = url.replace("\${__value.raw}", encoded).replace("\$__value.raw", encoded)
        return ResolvedLink(label ?: destination.text("name").orEmpty(), filled, opensOutside = true)
    }
    val uid = destination.text("datasourceUid") ?: return null
    val target = sources?.all?.firstOrNull { it.uid == uid }
    val query = JSONObject().put("refId", "A").put("query", trace).put("datasource", JSONObject().put("type", target?.type).put("uid", uid))
    if (target?.type == "tempo") query.put("queryType", "traceql")
    // Without a number, Grafana stays with the organization of the session.
    val path = explorePath(0, uid, JSONArray().put(query), "${window.from}", "${window.to}").replace("&orgId=0", "")
    return ResolvedLink(label ?: target?.name ?: destination.text("name").orEmpty(), path)
}
