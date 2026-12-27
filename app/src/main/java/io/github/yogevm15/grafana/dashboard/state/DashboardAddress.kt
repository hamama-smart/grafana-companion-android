package io.github.yogevm15.grafana.dashboard.state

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
    /** The panel that fills the screen, see [io.github.yogevm15.grafana.dashboard.load.PlacedPanel.path]. */
    val panel: String? = null,
    /** The selected tab, see [tabName]. */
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

        /**
         * What the tab at [index] of those with these [titles] is called. Grafana 13.1 changed the names, but goes on
         * understanding the old ones, so those are used where they are enough to tell the tabs apart.
         */
        fun tabName(titles: List<String>, index: Int): String? {
            val old = oldTabNames(titles)
            val new = newTabNames(titles)
            val isClear = old.count { it == old[index] } == 1 && new.withIndex().none { (i, name) -> i != index && name == old[index] }
            return if (isClear && old[index].isNotEmpty()) old[index] else new[index].ifEmpty { null }
        }

        /** The tab called [name], in Grafana's new or old way; -1 when there's none. */
        fun tabIndex(titles: List<String>, name: String): Int = newTabNames(titles).indexOf(name).takeIf { it >= 0 } ?: oldTabNames(titles).indexOf(name)

        private fun newTabNames(titles: List<String>): List<String> {
            val names = titles.map { it.replace(Regex(" +"), "-") }
            return names.mapIndexed { i, name -> names.take(i).count { it == name }.let { before -> if (before == 0) name else "${name}__${before + 1}" } }
        }

        private fun oldTabNames(titles: List<String>) = titles.map { it.lowercase().replace(Regex("[^a-z0-9_ ]+"), "").replace(Regex(" +"), "-") }

        /** "Web servers (EU)" to "web-servers-eu". Null when nothing of the title is left. */
        fun slugOf(title: String): String? = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { null }
    }
}
