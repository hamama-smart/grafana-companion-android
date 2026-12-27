package io.github.yogevm15.grafana.dashboard.state

import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.content.forgetPictures
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.GrafanaUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/** The dashboards that are open, by the id of their page in the back stack. They belong to one user of one server. */
class OpenDashboards(
    private val scope: CoroutineScope,
    private val isInFront: StateFlow<Boolean>,
    private val onMoved: (page: Long, path: String, title: String?) -> Unit,
    private val onSessionExpired: () -> Unit,
    private val connect: (GrafanaRest) -> DashboardSource,
) {
    private var source: DashboardSource? = null
    private var user: GrafanaUser? = null

    /** The one that was used last comes last. */
    private val open = LinkedHashMap<Long, LiveDashboard>(16, 0.75f, true)

    operator fun get(page: Long): LiveDashboard? = open[page]

    /** The dashboard of a page, which starts at [path] when it's new. */
    fun getOrOpen(page: Long, path: String, session: GrafanaSession): LiveDashboard? {
        val uid = DashboardAddress.of(path)?.uid ?: return null
        val from = source(session)
        return open.getOrPut(page) {
            LiveDashboard(uid, path, scope, from, isInFront, { newPath, title -> onMoved(page, newPath, title) }, onSessionExpired)
        }.also { open.values.toList().dropLast(MAX_WITH_DATA).forEach(LiveDashboard::release) }
    }

    /** What the open dashboards get their data from, also for the alert rules, which look at the same data sources. */
    fun source(session: GrafanaSession): DashboardSource {
        // Grafana's own page can switch to another organization, where the same uid is something else.
        if (user != null && (user?.id != session.user.id || user?.orgId != session.user.orgId)) clear()
        user = session.user
        return source ?: connect(GrafanaRest(session)).also { source = it }
    }

    /** Ends those whose page is gone. */
    fun retain(pages: Set<Long>) = (open.keys - pages).forEach { open.remove(it)?.close() }

    /** The same user is signed in again. */
    fun resume() = open.values.forEach(LiveDashboard::resume)

    fun retryOffline() = open.values.forEach(LiveDashboard::retryOffline)

    /** Forgets everything of the user. */
    fun clear() {
        retain(emptySet())
        source?.close()
        source = null
        user = null
        forgetPictures()
    }

    private companion object {
        /** The data of a large dashboard takes up several MB, and there can be many on the way back. */
        const val MAX_WITH_DATA = 3
    }
}
