package io.github.yogevm15.grafana.assistant.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import io.github.yogevm15.grafana.assistant.engine.ChartData
import io.github.yogevm15.grafana.assistant.engine.ChartSpec
import io.github.yogevm15.grafana.assistant.engine.PROMETHEUS_TYPES
import io.github.yogevm15.grafana.assistant.engine.explorePath
import io.github.yogevm15.grafana.assistant.net.Datasource
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/** What parts of an answer can do. The same instance lives as long as the screen. */
@Immutable
class ContentActions(
    /** Opens a link: Grafana's pages in the app, others in the browser. */
    val openUrl: (String) -> Unit = {},
    val copy: (String) -> Unit = {},
    /** The path of Explore for a query in this language, or null when no data source runs it. */
    val explorePath: (language: String, code: String) -> String? = { _, _ -> null },
    val exploreChart: (ChartSpec) -> Unit = {},
    val openPath: (String) -> Unit = {},
    val openWebAssistant: () -> Unit = {},
    /** The time zone charts are read in. */
    val zone: () -> ZoneId = ZoneId::systemDefault,
    val chartData: suspend (ChartSpec, fresh: Boolean) -> ChartData = { _, _ -> ChartData(emptyList()) },
) {
    /** How tall each chart was when last shown, for the place it takes while it loads again. */
    val chartHeights: MutableMap<ChartSpec, Dp> = HashMap()
}

val LocalContentActions = staticCompositionLocalOf { ContentActions() }

/** Where a link in an answer goes. */
sealed interface LinkTarget {
    /** A page of this Grafana, as a path below its base URL starting with "/". */
    data class Grafana(val path: String) : LinkTarget
    data class External(val url: String) : LinkTarget
}

/** Paths that are files or actions, not pages of the app. */
private val NOT_PAGES = Regex("^/(api|apis|public|render|avatar|logout)(/|$)")

/** [ownUrl] is what the server calls itself, which may differ from the address the app reaches it at. Its tools make links with that. */
fun linkTarget(url: String, baseUrl: String, ownUrl: String = ""): LinkTarget? {
    val link = url.trim()
    if (link.isEmpty() || link.startsWith("#")) return null
    val own = ownUrl.trimEnd('/')
    if (own.isNotEmpty() && (link == own || link.startsWith("$own/") || link.startsWith("$own?"))) return linkTarget("/" + link.removePrefix(own).removePrefix("/"), baseUrl)
    val base = baseUrl.trimEnd('/')
    val subPath = base.substringAfter("://").substringAfter('/', "").let { if (it.isEmpty()) "" else "/$it" }
    val path = when {
        link.startsWith("//") -> return LinkTarget.External("https:$link")
        link == base || link.startsWith("$base/") || link.startsWith("$base?") -> link.removePrefix(base).ifEmpty { "/" }
        link.startsWith("/") -> if (subPath.isNotEmpty() && (link == subPath || link.startsWith("$subPath/"))) link.removePrefix(subPath).ifEmpty { "/" } else link
        Regex("^(https?|mailto|tel):", RegexOption.IGNORE_CASE).containsMatchIn(link) -> return LinkTarget.External(link)
        Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(link) -> return null
        // "d/abc" without the slash.
        else -> "/$link"
    }
    return if (NOT_PAGES.containsMatchIn(path)) LinkTarget.External(base + path) else LinkTarget.Grafana(path)
}

private val SQL = setOf("grafana-postgresql-datasource", "postgres", "mysql", "mssql")

/** The path of Explore with a query from an answer, or null when no data source here runs that language. */
fun exploreQuery(language: String, code: String, datasources: List<Datasource>, orgId: Long): String? {
    val (types, field) = when (language) {
        "promql" -> PROMETHEUS_TYPES to "expr"
        "logql" -> setOf("loki") to "expr"
        "traceql" -> setOf("tempo") to "query"
        "sql" -> SQL to "rawSql"
        "postgresql", "postgres" -> setOf("grafana-postgresql-datasource", "postgres") to "rawSql"
        "mysql" -> setOf("mysql") to "rawSql"
        else -> return null
    }
    val fitting = datasources.filter { it.type in types }
    val ds = fitting.firstOrNull { it.isDefault } ?: fitting.firstOrNull() ?: return null
    val query = JSONObject().put("refId", "A").put("datasource", JSONObject().put("type", ds.type).put("uid", ds.uid)).put(field, code)
    if (field == "rawSql") query.put("format", "table").put("rawQuery", true).put("editorMode", "code")
    if (language == "traceql") query.put("queryType", "traceql")
    return explorePath(orgId, ds.uid, JSONArray().put(query), "now-1h", "now")
}
