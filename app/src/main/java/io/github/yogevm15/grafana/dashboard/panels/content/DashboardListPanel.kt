package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.assistant.net.fetch
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.ui.components.DashboardRow
import io.github.yogevm15.grafana.ui.components.rowShapes
import io.github.yogevm15.grafana.util.GrafanaUrls
import java.io.IOException
import java.text.Collator
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject

/** The path with its parameters; those that are null or empty are left out. */
internal fun withQuery(path: String, parameters: List<Pair<String, String?>>): String {
    val url = "https://x/".toHttpUrl().newBuilder()
    parameters.forEach { (name, value) -> if (!value.isNullOrEmpty()) url.addQueryParameter(name, value) }
    return path + url.build().encodedQuery?.let { "?$it" }.orEmpty()
}

/** Null when it isn't known, as in a preview. */
internal fun PanelProps.dashboardUid(): String? = filledIn("\${__dashboard.uid}")

/** Null when [template] still has something in it that nobody knew. */
internal fun PanelProps.filledIn(template: String): String? = interpolator.replace(template).takeIf { it.isNotBlank() && '$' !in it }

private class DashboardGroup(val isStarred: Boolean, val dashboards: List<DashboardSummary>)

/** Starred dashboards, and those found by name, tag or folder. What was viewed last is only known to the browser it was viewed in. */
@Composable
fun DashboardListPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val loader = rememberLoader(props, props.moment()) { loadDashboards(props.host.rest ?: awaitCancellation(), options, props) }
    val stars = remember { mutableStateMapOf<String, Boolean>() }
    val scope = rememberCoroutineScope()
    val hasHeadings = options.optBoolean("showHeadings", true)
    val hasFolders = options.optBoolean("showFolderNames", true)
    val onlyRecent = options.optBoolean("showRecentlyViewed") && !options.optBoolean("showSearch") && !options.optBoolean("showStarred", true)
    val empty = when {
        onlyRecent -> R.string.dash_content_dashboards_recent
        options.optBoolean("showSearch") -> R.string.browse_no_match_title
        else -> R.string.dash_content_dashboards_no_stars
    }
    ListPanel(
        loader, if (onlyRecent || options.optBoolean("showSearch")) Icons.Rounded.SpaceDashboard else Icons.Outlined.StarOutline,
        stringResource(empty), modifier,
    ) { groups ->
        groups.forEach { group ->
            if (hasHeadings) item(contentType = "heading") {
                ListHeading(stringResource(if (group.isStarred) R.string.home_starred else R.string.dash_content_dashboards_found))
            }
            itemsIndexed(
                group.dashboards, key = { _, d -> "${group.isStarred}-${d.uid}" }, contentType = { _, _ -> "row" },
            ) { index, dashboard ->
                val isStarred = stars[dashboard.uid] ?: dashboard.isStarred
                DashboardRow(
                    dashboard.title, dashboard.folderTitle.takeIf { hasFolders }, rowShapes(index, group.dashboards.size),
                    { open(dashboard, props) }, isStarred = isStarred,
                    onToggleStar = {
                        val rest = props.host.rest ?: return@DashboardRow
                        stars[dashboard.uid] = !isStarred
                        scope.launch { if (!setStar(rest, dashboard.uid, !isStarred)) stars[dashboard.uid] = isStarred }
                    },
                )
            }
        }
    }
}

private fun open(dashboard: DashboardSummary, props: PanelProps) {
    val options = props.panel.options
    val kept = listOfNotNull(
        if (options.optBoolean("keepTime")) props.filledIn("\${__url_time_range}") ?: "from=${props.window.from}&to=${props.window.to}" else null,
        if (options.optBoolean("includeVars")) props.filledIn("\${__all_variables}") else null,
    )
    if (kept.isEmpty()) props.host.openDashboard(dashboard.uid, dashboard.title)
    else props.host.openUrl("/" + GrafanaUrls.dashboardPath(dashboard.uid) + "?" + kept.joinToString("&"))
}

private suspend fun loadDashboards(rest: GrafanaRest, options: JSONObject, props: PanelProps): List<DashboardGroup> = coroutineScope {
    val limit = (options.opt("maxItems").asDouble()?.toInt() ?: 10).coerceIn(1, 1000)
    suspend fun search(vararg parameters: Pair<String, String?>): List<DashboardSummary> {
        val found = rest.getArray(withQuery(
            "api/search", listOf("type" to "dash-db", "limit" to "$limit") + parameters,
        )).objects().mapNotNull(GrafanaApiClient::parseDashboard)
        val collator = Collator.getInstance()
        return found.distinctBy { it.uid }.sortedWith { a, b -> collator.compare(a.title, b.title) }
    }
    val starred = async { if (options.optBoolean("showStarred", true)) search("starred" to "true") else emptyList() }
    val found = async {
        if (!options.optBoolean("showSearch")) return@async emptyList()
        val tags = options.arr("tags")?.strings().orEmpty().map { "tag" to props.interpolator.replace(it, format = "text") }
        // An empty folder means the dashboards in none; a missing one means all of them.
        val folder = (options.opt("folderUID") as? String)?.ifEmpty { "general" }
        search(
            "query" to options.text("query")?.let { props.interpolator.replace(it, format = "text") }, "folderUIDs" to folder,
            *tags.toTypedArray(),
        )
    }
    listOf(DashboardGroup(true, starred.await()), DashboardGroup(false, found.await())).filter { it.dashboards.isNotEmpty() }
}

private suspend fun setStar(rest: GrafanaRest, uid: String, isStarred: Boolean): Boolean = try {
    suspend fun send(path: String) = rest.session.request("api/user/stars/dashboard/$path").let { request ->
        rest.session.fetch((if (isStarred) request.post("".toRequestBody()) else request.delete()).build())
    }
    val answer = send("uid/$uid")
    // Grafana 8 only knows them by number.
    if (answer.code == 404) send("${rest.getObject("api/dashboards/uid/$uid").getJSONObject("dashboard").getLong("id")}").ok else answer.ok
} catch (_: IOException) {
    false
} catch (_: HttpStatusException) {
    false
} catch (_: JSONException) {
    false
}
