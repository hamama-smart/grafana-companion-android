package io.github.yogevm15.grafana.ui.nav

import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.ui.list.key
import io.github.yogevm15.grafana.util.GrafanaUrls
import org.json.JSONArray
import org.json.JSONObject

enum class Tab { HOME, BROWSE, ASSISTANT, SETTINGS }

/** A place in the app. [key] identifies it in the back stack. */
sealed interface Destination {
    val key: String

    data class TopLevel(val tab: Tab) : Destination {
        override val key get() = "tab-$tab"
    }

    /** A Grafana page. [path] is where it starts; where it is now is kept in [PageState]. */
    data class Page(val id: Long, val path: String) : Destination {
        override val key get() = "page-$id"
    }

    /** Grafana's own assistant page, in which it can build and edit dashboards. */
    data object WebAssistant : Destination {
        override val key get() = "web-assistant"
    }

    /** All alert rules, or those that match [search], in Grafana's words such as `state:firing`. */
    data class AlertRules(val search: String = "") : Destination {
        override val key get() = "$KEY$search"

        companion object { const val KEY = "alert-rules-" }
    }

    data class AlertRule(val id: RuleId) : Destination {
        override val key get() = "$KEY${id.key()}"

        companion object { const val KEY = "alert-rule-" }
    }
}

/** Where a page is now, so that it reopens with the same time range and variables. */
data class PageState(
    val path: String,
    val title: String? = null,
    /** Shown as Grafana's own page. Dashboards usually aren't, but the user may ask for it, for example to edit one. */
    val isWeb: Boolean = !GrafanaUrls.isNativeDashboard(path),
)

/**
 * The screens Back goes through. The first one is always Home. Immutable, so
 * the rules can be tested on their own.
 */
data class BackStack(
    val entries: List<Destination> = listOf(HOME),
    val pages: Map<Long, PageState> = emptyMap(),
    private val nextId: Long = 1,
) {
    val current: Destination get() = entries.last()

    /** The tab to highlight: the last one on the way here. */
    val currentTab: Tab get() = entries.filterIsInstance<Destination.TopLevel>().last().tab

    /** Tapping a tab starts over from it, one step from Home. */
    fun selectTab(tab: Tab) = of(if (tab == Tab.HOME) listOf(HOME) else listOf(HOME, Destination.TopLevel(tab)))

    /** Goes to the assistant so that Back returns to the current screen. */
    fun openAssistant() = push(Destination.TopLevel(Tab.ASSISTANT))

    fun openWebAssistant() = push(Destination.WebAssistant)

    fun openAlertRules(search: String = "") = push(Destination.AlertRules(search))

    /** [replacesOpenRule] when the list stays next to it: the next rule then takes the place of the one before. */
    fun openAlertRule(id: RuleId, replacesOpenRule: Boolean = false): BackStack {
        val rule = Destination.AlertRule(id)
        return if (replacesOpenRule && current is Destination.AlertRule && current != rule) back().push(rule) else push(rule)
    }

    fun isWeb(page: Destination.Page): Boolean = (pages[page.id] ?: PageState(page.path)).isWeb

    fun openPage(path: String, title: String? = null, isWeb: Boolean = !GrafanaUrls.isNativeDashboard(path)): BackStack {
        // A dashboard that is open already comes back as it was left, unless the link asks for something else.
        val uid = GrafanaUrls.dashboardUidOfPath(path)?.takeIf { '?' !in path && '#' !in path }
        val open = entries.filterIsInstance<Destination.Page>()
            .lastOrNull { uid != null && isWeb(it) == isWeb && GrafanaUrls.dashboardUidOfPath(pages[it.id]?.path ?: it.path) == uid }
        if (open != null) return copy(entries = entries - open + open)
        val page = Destination.Page(nextId, path)
        val stack = copy(pages = pages + (page.id to PageState(path, title, isWeb)), nextId = nextId + 1).push(page)
        // Every page is kept in memory, and a web page takes a lot of it. Drop the oldest when there are too many.
        val (web, native) = stack.entries.filterIsInstance<Destination.Page>().partition(stack::isWeb)
        val oldest = (web.dropLast(MAX_WEB_PAGES) + native.dropLast(MAX_DASHBOARDS)).toSet()
        return if (oldest.isEmpty()) stack else stack.of(stack.entries - oldest)
    }

    fun back(): BackStack = if (entries.size == 1) this else of(entries.dropLast(1))

    /** Leaves out a page that only led to another one. */
    fun removePage(id: Long): BackStack = of(entries.filterNot { it is Destination.Page && it.id == id })

    fun updatePage(id: Long, state: PageState): BackStack =
        if (id in pages && pages[id] != state) copy(pages = pages + (id to state)) else this

    private fun push(destination: Destination) =
        if (current == destination) this else of(entries.filter { it != destination || it == HOME } + destination)

    private fun of(entries: List<Destination>): BackStack {
        val ids = entries.filterIsInstance<Destination.Page>().map { it.id }.toSet()
        return copy(entries = entries, pages = pages.filterKeys { it in ids })
    }

    fun toJson(): String = JSONObject()
        .put("next", nextId)
        .put(
            "entries",
            JSONArray(entries.map { entry ->
                when (entry) {
                    is Destination.TopLevel -> JSONObject().put("tab", entry.tab.name)
                    is Destination.Page -> {
                        val state = pages[entry.id] ?: PageState(entry.path)
                        JSONObject().put("page", entry.id).put("path", state.path).put("title", state.title).put("isWeb", state.isWeb)
                    }
                    Destination.WebAssistant -> JSONObject().put("web", true)
                    is Destination.AlertRules -> JSONObject().put("alerts", entry.search)
                    is Destination.AlertRule -> entry.id.run {
                        JSONObject().put("rule", name).put("source", source).put("uid", uid).put("namespace", namespace).put("group", group).put("variant", variant)
                    }
                }
            }),
        )
        .toString()

    companion object {
        private val HOME = Destination.TopLevel(Tab.HOME)
        private const val MAX_WEB_PAGES = 4
        private const val MAX_DASHBOARDS = 10

        fun fromJson(text: String?): BackStack = try {
            val json = JSONObject(text!!)
            val list = json.getJSONArray("entries")
            val pages = mutableMapOf<Long, PageState>()
            val entries = (0 until list.length()).map { list.getJSONObject(it) }.map { item ->
                when {
                    item.has("tab") -> Destination.TopLevel(Tab.valueOf(item.getString("tab")))
                    item.has("page") -> Destination.Page(item.getLong("page"), item.getString("path")).also {
                        val isWeb = item.optBoolean("isWeb", !GrafanaUrls.isNativeDashboard(it.path))
                        pages[it.id] = PageState(it.path, item.optString("title").ifBlank { null }, isWeb)
                    }
                    item.has("alerts") -> Destination.AlertRules(item.getString("alerts"))
                    item.has("rule") -> Destination.AlertRule(
                        item.run {
                            RuleId(
                                getString("source"), optString("uid").ifEmpty { null }, optString("namespace"), optString("group"), getString("rule"),
                                optString("variant"),
                            )
                        },
                    )
                    else -> Destination.WebAssistant
                }
            }
            if (entries.firstOrNull() == HOME) BackStack(entries, pages, json.getLong("next")) else BackStack()
        } catch (_: Exception) {
            BackStack()
        }
    }
}
