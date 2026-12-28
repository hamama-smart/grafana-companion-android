package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.GrafanaUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job

typealias ConnectAlerts = (
    rest: GrafanaRest, scope: CoroutineScope, isInFront: StateFlow<Boolean>, dataSources: suspend () -> DataSources, onSessionExpired: () -> Unit,
) -> AlertsController

/** The alert rules of whoever is signed in. They belong to one user in one organization of one server. */
class SessionAlerts(private val scope: CoroutineScope, private val connect: (GrafanaRest, CoroutineScope) -> AlertsController) {
    private class Open(val user: GrafanaUser, val scope: CoroutineScope, val controller: AlertsController)

    private var open: Open? = null

    fun of(session: GrafanaSession): AlertsController {
        open?.let { if (it.user.id == session.user.id && it.user.orgId == session.user.orgId) return it.controller }
        clear()
        val own = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
        return connect(GrafanaRest(session), own).also { open = Open(session.user, own, it) }
    }

    fun refresh() {
        open?.controller?.refresh()
    }

    fun refreshOutside() {
        open?.controller?.refreshOutside()
    }

    /** Ends its work and forgets everything of the user. */
    fun clear() {
        open?.scope?.cancel()
        open = null
    }
}
