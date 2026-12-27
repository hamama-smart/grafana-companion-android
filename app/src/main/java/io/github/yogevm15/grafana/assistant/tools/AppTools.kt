package io.github.yogevm15.grafana.assistant.tools

import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.assistant.engine.BadChartException
import io.github.yogevm15.grafana.assistant.engine.ChartData
import io.github.yogevm15.grafana.assistant.engine.ChartSpec
import io.github.yogevm15.grafana.assistant.engine.ChartType
import io.github.yogevm15.grafana.assistant.engine.QueryFailedException
import io.github.yogevm15.grafana.assistant.engine.StepLink
import io.github.yogevm15.grafana.assistant.engine.ToolResult
import io.github.yogevm15.grafana.assistant.engine.chartFromArgs
import io.github.yogevm15.grafana.assistant.engine.chartRequest
import io.github.yogevm15.grafana.assistant.engine.explorePath
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.int
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.parseFrames
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.summarize
import io.github.yogevm15.grafana.assistant.engine.toolDefinition
import io.github.yogevm15.grafana.assistant.engine.truncate
import io.github.yogevm15.grafana.assistant.net.GrafanaInfo
import io.github.yogevm15.grafana.assistant.net.fetch
import io.github.yogevm15.grafana.assistant.net.get
import io.github.yogevm15.grafana.assistant.net.toBody
import io.github.yogevm15.grafana.data.GrafanaSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant

const val CHART_TOOL = "show_chart"

/** What the app's own tools need to know when they run. */
class ToolEnv(
    val session: GrafanaSession,
    val info: GrafanaInfo?,
    /** What the user came from. */
    val context: AssistantPageContext?,
    /** Opens a Grafana page in the app if the chat is on screen; false leaves it to the card in the answer. */
    val open: suspend (path: String) -> Boolean,
    /** Keeps a chart's data, so showing it doesn't run the queries again. */
    val onChart: (ChartSpec, ChartData) -> Unit = { _, _ -> },
)

private class AppTool(val definition: JSONObject, val run: suspend (JSONObject, ToolEnv) -> ToolResult) {
    val name: String = definition.getJSONObject("function").getString("name")
}

/** The tools this app adds to Grafana's own. */
object AppTools {
    private val all = listOf(
        AppTool(
            define(
                "get_current",
                "What the user was looking at when they opened the assistant: the dashboard with its time range and " +
                    "variables, and its panels as classic dashboard JSON.",
                "{}",
            ),
        ) { _, env -> current(env) },
        AppTool(
            define(
                "open_dashboard",
                "Open a dashboard in the app for the user, without changing it. This leaves the chat, so only use it when " +
                    "the user asked to open or see a dashboard; otherwise link to it in your answer.",
                """{"uid": {"type": "string"},
                    "panel_id": {"type": "number", "description": "Show only this panel."},
                    "from": {"type": "string", "description": "Start of the time range, e.g. \"now-24h\"."},
                    "to": {"type": "string"}}""",
                "uid",
            ),
        ) { args, env -> openDashboard(args, env) },
        AppTool(
            define(
                "open_explore",
                "Open Explore in the app with a query (and time range) filled in, e.g. to show raw data behind a panel. " +
                    "This leaves the chat, so only use it when the user asked for it. Nothing to save.",
                """{"datasource_uid": {"type": "string"},
                    "queries": {"type": "array", "items": {"type": "object"}, "description": "Queries in the data source format, e.g. [{\"rawSql\": \"…\", \"format\": \"table\"}]."},
                    "from": {"type": "string", "description": "e.g. \"now-24h\"."},
                    "to": {"type": "string"}}""",
                "datasource_uid",
            ),
        ) { args, env -> openExplore(args, env) },
        AppTool(
            define(
                CHART_TOOL,
                "Show the user a live chart inside your answer. Use it whenever a picture says more than numbers: trends, " +
                    "comparisons, anomalies, or when the user asks to see or plot something. It runs the queries through the " +
                    "data source and returns a short summary of the series. The chart appears where you call it, so do not " +
                    "repeat its numbers in a table or draw charts as text; say what stands out. It is not saved anywhere.",
                """{"title": {"type": "string", "description": "Short title, in the user's language."},
                    "type": {"type": "string", "enum": ${JSONArray(ChartType.entries.map { it.id })},
                      "description": "timeseries (default) for values over time; bargauge or barchart to compare; stat or gauge for one number; piechart for shares; table for rows."},
                    "datasourceUid": {"type": "string"},
                    "queries": {"type": "array", "items": {"type": "object"},
                      "description": "Queries as in a panel of this data source, e.g. [{\"expr\": \"rate(http_requests_total[5m])\", \"legendFormat\": \"{{handler}}\"}] for Prometheus or [{\"rawSql\": \"SELECT ${'$'}__timeGroup(t, '5m') AS time, avg(v) AS value FROM x WHERE ${'$'}__timeFilter(t) GROUP BY 1 ORDER BY 1\", \"format\": \"time_series\"}] for SQL (\"format\": \"table\" for rows)."},
                    "from": {"type": "string", "description": "Start, e.g. \"now-6h\" or an ISO time. Default \"now-1h\"."},
                    "to": {"type": "string", "description": "End. Default \"now\"."},
                    "unit": {"type": "string", "description": "Grafana unit id, e.g. \"bytes\", \"percent\", \"s\", \"celsius\", \"reqps\"."},
                    "decimals": {"type": "number"},
                    "stacked": {"type": "boolean", "description": "Stack the series (timeseries only)."}}""",
                "title", "datasourceUid", "queries",
            ),
        ) { args, env -> chart(args, env) },
        AppTool(
            define(
                "offer_web_version",
                "Show the user a button that opens the web version of this assistant, for things that need Grafana's editor: " +
                    "creating or changing dashboards, panels, alert rules, contact points, silences and so on. Nothing is changed by this.",
                """{"request": {"type": "string", "description": "The complete request to give to the web version, in the user's language, with the names, UIDs and queries it needs."}}""",
                "request",
            ),
        ) { args, _ ->
            val request = args.str("request")?.trim().orEmpty()
            if (request.isEmpty()) fail("request is required.")
            else ToolResult(
                "The user sees a button that opens the web version, and can copy the request. Nothing was changed.",
                link = StepLink(StepLink.Kind.WebAssistant, request),
            )
        },
        AppTool(
            define("user_info", "Who the signed-in user is: login, name, email, role, Grafana server admin or not.", "{}"),
        ) { _, env ->
            val u = env.session.user
            ToolResult(
                JSONObject().put("login", u.login).put("name", u.name).put("email", u.email).put("orgId", u.orgId)
                    .put("orgRole", u.role).put("isGrafanaAdmin", u.isGrafanaAdmin).put("timezone", env.info?.zone?.id).toString(),
            )
        },
        AppTool(
            define(
                "list_snapshots",
                "List dashboard snapshots the user can see (name, key, creation and expiry). Read one with get_snapshot and its key.",
                """{"query": {"type": "string", "description": "Filter by name."}, "limit": {"type": "number"}}""",
            ),
        ) { args, env -> snapshots(args, env) },
    )

    val names: Set<String> = all.mapTo(LinkedHashSet()) { it.name }
    val definitions: List<JSONObject> = all.map { it.definition }

    suspend fun run(name: String, args: JSONObject, env: ToolEnv): ToolResult = all.first { it.name == name }.run(args, env)

    private fun define(name: String, description: String, properties: String, vararg required: String): JSONObject =
        toolDefinition(
            name,
            description,
            JSONObject().put("type", "object").put("properties", JSONObject(properties)).also {
                if (required.isNotEmpty()) it.put("required", JSONArray(required.toList()))
            },
        )

    private fun fail(text: String) = ToolResult(text, isError = true)

    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** A text or a number: models write times and ids as either. */
    private fun JSONObject.word(key: String): String? = opt(key)?.takeIf { it is String || it is Number }?.toString()?.trim()?.ifEmpty { null }

    private suspend fun dashboard(uid: String, env: ToolEnv): Pair<JSONObject?, ToolResult?> {
        val res = env.session.get("api/dashboards/uid/${encode(uid)}")
        val body = parseObject(res.body)
        if (res.ok && body != null) return body to null
        return null to fail(
            when (res.code) {
                404 -> "There is no dashboard with the UID \"$uid\". Find it with search_dashboards."
                403 -> "The user has no permission to see the dashboard \"$uid\"."
                else -> res.message ?: "Grafana answered ${res.code}."
            },
        )
    }

    private suspend fun current(env: ToolEnv): ToolResult {
        val ctx = env.context
            ?: return ToolResult("""{"kind":"none","note":"The user opened the assistant on its own; no dashboard is attached. Ask which one they mean, or find it with search_dashboards."}""")
        val (body, error) = dashboard(ctx.dashboardUid, env)
        if (error != null) return error
        val dashboard = body?.obj("dashboard") ?: JSONObject()
        val place = JSONObject()
            .put("kind", if (ctx.panelId == null) "dashboard" else "panel")
            .put("uid", ctx.dashboardUid)
            .put("path", ctx.path)
            .putOpt("panelId", ctx.panelId)
            .putOpt("folder", body?.obj("meta")?.str("folderTitle"))
            .putOpt("panel", ctx.panelId?.let { findPanel(dashboard, it) })
        // The dashboard comes last: a long one is cut off, which must not take the panel in question.
        return ToolResult(truncate("${place.toString().dropLast(1)},\"dashboard\":$dashboard}"))
    }

    private suspend fun openDashboard(args: JSONObject, env: ToolEnv): ToolResult {
        val uid = args.str("uid")?.trim().orEmpty()
        if (uid.isEmpty()) return fail("uid is required")
        val (body, error) = dashboard(uid, env)
        if (error != null) return error
        val title = body?.obj("dashboard")?.str("title") ?: uid
        val query = listOfNotNull(
            args.word("panel_id")?.let { "viewPanel=${encode(it)}" },
            args.word("from")?.let { "from=${encode(it)}" },
            args.word("to")?.let { "to=${encode(it)}" },
        ).joinToString("&")
        val path = "/d/${encode(uid)}" + if (query.isEmpty()) "" else "?$query"
        val opened = env.open(path)
        return ToolResult(
            if (opened) "Opened the dashboard \"$title\" in the app." else "The chat isn't on screen, so the user sees a button that opens the dashboard \"$title\".",
            link = StepLink(StepLink.Kind.Dashboard, title, path),
        )
    }

    private suspend fun openExplore(args: JSONObject, env: ToolEnv): ToolResult {
        val uid = args.str("datasource_uid").orEmpty()
        val source = env.info?.datasources?.firstOrNull { it.uid == uid }
        if (env.info != null && source == null) return fail("There is no data source with the UID \"$uid\". Find it with list_datasources.")
        val queries = args.arr("queries")?.objects().orEmpty().ifEmpty { listOf(JSONObject()) }.mapIndexed { i, q ->
            if (q.str("refId") == null) q.put("refId", ('A' + i % 26).toString())
            q.put("datasource", JSONObject().put("uid", uid).putOpt("type", source?.type))
        }
        val path = explorePath(
            env.session.user.orgId, uid, JSONArray(queries),
            args.word("from") ?: "now-1h", args.word("to") ?: "now",
        )
        val opened = env.open(path)
        return ToolResult(
            if (opened) "Opened Explore with the query." else "The chat isn't on screen, so the user sees a button that opens Explore with the query.",
            link = StepLink(StepLink.Kind.Explore, source?.name.orEmpty(), path),
        )
    }

    private suspend fun chart(args: JSONObject, env: ToolEnv): ToolResult {
        val info = env.info ?: return fail("Grafana's data sources could not be read, so no chart can be shown.")
        val spec = try {
            chartFromArgs(args, info::typeOf, Instant.now(), info.zone)
        } catch (e: BadChartException) {
            return fail(e.message!!)
        }
        val data = try {
            runChart(env.session, spec)
        } catch (e: QueryFailedException) {
            return fail("The query failed: ${e.message}")
        }
        if (data.isEmpty) {
            return fail(
                "The queries returned no data for this time range, so no chart was shown. " +
                    "Check the query, the time range and the names used.",
            )
        }
        env.onChart(spec, data)
        return ToolResult("The user sees the chart \"${spec.title}\".\n${summarize(data, spec.unit, spec.decimals)}".trim(), chart = spec)
    }

    private suspend fun snapshots(args: JSONObject, env: ToolEnv): ToolResult {
        val query = args.str("query")?.ifEmpty { null }?.let { "&query=${encode(it)}" }.orEmpty()
        val res = env.session.get("api/dashboard/snapshots?limit=${(args.int("limit") ?: 50).coerceIn(1, 500)}$query")
        if (!res.ok) return fail(res.message ?: "Grafana answered ${res.code} listing snapshots.")
        val list = JSONArray(res.body).objects().map { s ->
            JSONObject().also { o -> listOf("name", "key", "created", "expires", "externalUrl").forEach { k -> o.putOpt(k, s.str(k)?.ifEmpty { null }) } }
        }
        return ToolResult(JSONArray(list).toString())
    }
}

/** A panel of classic dashboard JSON, also in a row, by what an address calls it: "3", "panel-3" or "value$panel-3" for a copy. */
fun findPanel(dashboard: JSONObject, panelId: String): JSONObject? {
    val id = panelId.substringAfterLast('$').substringBefore("-clone-").removePrefix("panel-")
    fun find(panels: List<JSONObject>): JSONObject? = panels.firstNotNullOfOrNull { p ->
        p.takeIf { it.opt("id")?.toString() == id } ?: p.arr("panels")?.objects()?.let(::find)
    }
    return dashboard.arr("panels")?.objects()?.let(::find)
}

private const val QUERY_TIMEOUT_MS = 60_000L

/** Runs a chart's queries. Throws [QueryFailedException] with the data source's message when they fail. */
suspend fun runChart(session: GrafanaSession, spec: ChartSpec): ChartData {
    val request = session.request("api/ds/query").post(chartRequest(spec).toBody()).build()
    val res = withTimeoutOrNull(QUERY_TIMEOUT_MS) { session.fetch(request) } ?: throw QueryFailedException("The query took too long.")
    return withContext(Dispatchers.Default) {
        if (parseObject(res.body)?.obj("results") == null) throw QueryFailedException(res.message ?: "Grafana answered ${res.code}.")
        ChartData(parseFrames(res.body))
    }
}
