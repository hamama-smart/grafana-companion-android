package io.github.yogevm15.grafana.dashboard.state

import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.util.TimeRange
import io.github.yogevm15.grafana.util.parametersOf
import okhttp3.HttpUrl

/**
 * A dashboard and what is shown of it, as Grafana writes it in the address. It is what gets shared, saved with the
 * back stack and passed to the assistant, and it opens the same view on the web.
 */
data class DashboardAddress(
    val uid: String,
    /** The title for people who read the address. Grafana doesn't need it. */
    val slug: String? = null,
    val range: TimeRange? = null,
    val timezone: String? = null,
    /** Empty when it was switched off, null when it's up to the dashboard. */
    val refresh: String? = null,
    /** By name, without "var-". */
    val variables: Map<String, List<String>> = emptyMap(),
    /** The panel that fills the screen, see [addressId]. */
    val panel: String? = null,
    /** The selected tab, by its title. */
    val tab: String? = null,
    val orgId: String? = null,
) {
    fun toPath(): String {
        val url = HttpUrl.Builder().scheme("https").host("x").addPathSegment("d").addPathSegment(uid)
        slug?.let(url::addPathSegment)
        fun put(name: String, value: String?) {
            if (value != null) url.addQueryParameter(name, value)
        }
        put("orgId", orgId)
        put("from", range?.from)
        put("to", range?.to)
        put("timezone", timezone)
        put("refresh", refresh)
        variables.forEach { (name, values) -> values.forEach { put("var-$name", it) } }
        put("dtab", tab)
        put("viewPanel", panel)
        return url.build().run { encodedPath.trimStart('/') + encodedQuery?.let { "?$it" }.orEmpty() }
    }

    companion object {
        /** Null when [path] isn't a dashboard. */
        fun of(path: String): DashboardAddress? {
            val uid = GrafanaUrls.dashboardUidOfPath(path) ?: return null
            val parameters = parametersOf(path)
            fun first(name: String) = parameters.firstOrNull { it.first == name }?.second
            return DashboardAddress(
                uid = uid,
                slug = GrafanaUrls.dashboardSlugOfPath(path),
                range = TimeRange.of(path),
                timezone = first("timezone")?.ifEmpty { null },
                refresh = first("refresh"),
                variables = parameters.filter { it.first.startsWith("var-") }.groupBy({ it.first.removePrefix("var-") }, { it.second }),
                panel = first("viewPanel")?.ifEmpty { null },
                tab = first("dtab")?.ifEmpty { null },
                orgId = first("orgId")?.ifEmpty { null },
            )
        }

        /** "Web servers (EU)" to "web-servers-eu". Null when nothing of the title is left. */
        fun slugOf(title: String): String? = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { null }
    }
}

private fun PlacedPanel.repeatValues(): List<String> = scoped.filterKeys { !it.startsWith("__") }.values.map { it.value?.toString() ?: it.text }

/** How Grafana names a panel in `viewPanel`: "panel-3", or "a\$panel-3" for the one that was repeated for "a". */
fun PlacedPanel.addressId(): String = (repeatValues() + panel.key).joinToString("$")

/** Finds the panel of a `viewPanel`, also as older versions wrote it: "3", or "panel-3-clone-1" for the second of the repeated ones. */
fun List<PlacedPanel>.byAddress(text: String): PlacedPanel? {
    firstOrNull { it.id == text }?.let { return it }
    val values = text.split('$').dropLast(1)
    val name = text.substringAfterLast('$').substringAfterLast('/')
    val key = name.substringBefore("-clone-")
    val same = filter { it.panel.key == key }.ifEmpty { filter { "${it.panel.id}" == key.removePrefix("panel-") } }
    return same.firstOrNull { values.isNotEmpty() && it.repeatValues() == values }
        ?: name.substringAfter("-clone-", "").toIntOrNull()?.let(same::getOrNull)
        ?: same.firstOrNull()
}
