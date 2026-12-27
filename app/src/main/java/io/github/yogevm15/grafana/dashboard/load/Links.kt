package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.model.DashboardLink
import io.github.yogevm15.grafana.dashboard.model.DataLink
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.util.TimeRange

/** Adds [query] to an address, which may have one already. */
internal fun withQuery(url: String, query: String): String {
    if (query.isEmpty()) return url
    val page = url.substringBefore('#')
    val separator = if ('?' !in page) "?" else if (page.endsWith('?') || page.endsWith('&')) "" else "&"
    return page + separator + query + url.removePrefix(page)
}

private fun query(parameters: List<Pair<String, String>>) = parameters.joinToString("&") { (name, value) -> "${encoded(name)}=${encoded(value)}" }

/** What a link says about [parameters] itself stays as it is. */
private fun String.with(parameters: List<Pair<String, String>>): String {
    val own = substringBefore('#').substringAfter('?', "").split('&').map { it.substringBefore('=') }.toSet()
    return withQuery(this, query(parameters.filter { encoded(it.first) !in own && it.first !in own }))
}

private fun TimeRange.toParameters() = listOf("from" to from, "to" to to)

private fun String.isSafe() = !trimStart().startsWith("javascript:", ignoreCase = true) && !trimStart().startsWith("data:", ignoreCase = true)

/**
 * Fills in a link of the dashboard; null when it leads nowhere. [currentParameters] are the variables as in the
 * address ("var-name" to its value).
 */
fun DashboardLink.resolve(interpolator: Interpolator, currentParameters: List<Pair<String, String>>, range: TimeRange): ResolvedLink? {
    val address = url?.let { interpolator.replace(it) }?.takeIf { it.isNotBlank() && it.isSafe() } ?: return null
    val name = interpolator.replace(title).ifBlank { tooltip?.let { interpolator.replace(it) } ?: address }
    return ResolvedLink(name, address.with(extras(currentParameters, range)), opensOutside = targetBlank)
}

/** The link to one of the dashboards that [dashboardsByTag] found. */
fun DashboardLink.toDashboard(uid: String, title: String, currentParameters: List<Pair<String, String>>, range: TimeRange): ResolvedLink =
    ResolvedLink(title, GrafanaUrls.dashboardPath(uid).with(extras(currentParameters, range)), opensOutside = targetBlank)

private fun DashboardLink.extras(currentParameters: List<Pair<String, String>>, range: TimeRange) =
    (if (keepTime) range.toParameters() else emptyList()) + if (includeVars) currentParameters else emptyList()

private val TIME_RANGE = Regex("\\$\\{__url_time_range(:[^}]*)?\\}|\\\$__url_time_range")
private val ALL_VARIABLES = Regex("\\$\\{__all_variables(:[^}]*)?\\}|\\\$__all_variables")

/** Fills in a link of a panel. [interpolator] knows the panel's own variables. */
fun DataLink.resolve(interpolator: Interpolator, currentParameters: List<Pair<String, String>>, range: TimeRange): ResolvedLink? {
    val address = url.replace(TIME_RANGE) { query(range.toParameters()) }.replace(ALL_VARIABLES) { query(currentParameters) }
        .let { interpolator.replace(it) }.takeIf { it.isNotBlank() && it.isSafe() } ?: return null
    return ResolvedLink(interpolator.replace(title).ifBlank { address }, address, opensOutside = targetBlank, oneClick = oneClick)
}

/** The uids and titles of the dashboards that a link of the type "dashboards" stands for. */
suspend fun dashboardsByTag(rest: GrafanaRest, link: DashboardLink): List<Pair<String, String>> =
    rest.getArray("api/search?type=dash-db&limit=100" + link.tags.joinToString("") { "&tag=${encoded(it)}" }).objects()
        .mapNotNull { (it.text("uid") ?: return@mapNotNull null) to it.text("title").orEmpty() }
