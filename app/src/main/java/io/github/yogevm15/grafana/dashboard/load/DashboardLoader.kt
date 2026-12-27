package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import org.json.JSONObject

/** The dashboard is saved in a way this app can't read. */
class UnreadableDashboard(message: String) : Exception(message)

class DashboardLoader(private val rest: GrafanaRest) {
    /** Loads a dashboard from the newest API the server has. */
    suspend fun load(uid: String): Dashboard = TODO("load")
}

/** Reads `spec` of `dashboard.grafana.app/v2` (also v2beta1 and v2alpha1). */
fun parseV2(uid: String, spec: JSONObject): Dashboard = TODO("load")

/** Reads the classic format, as in `api/dashboards/uid/…`, of any age. */
fun parseClassic(uid: String, dashboard: JSONObject): Dashboard = TODO("load")
