package io.github.yogevm15.grafana.ui

import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.CookieGrafanaSession
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.data.FiringAlert
import io.github.yogevm15.grafana.data.GrafanaFolder
import io.github.yogevm15.grafana.data.GrafanaUser
import io.github.yogevm15.grafana.data.Library
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.RecentDashboard
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.util.GrafanaUrls

/** A made-up server for the screenshots. */
object Fakes {
    val urls = GrafanaUrls.of("https://grafana.example.com")!!
    private val user = GrafanaUser(1, 1, "sam", "Sam Rivera", "sam@example.com", "Editor", false, "Example Inc.")

    private fun d(uid: String, title: String, folder: GrafanaFolder?, starred: Boolean = false, vararg tags: String) =
        DashboardSummary(uid, title, "/d/$uid", folder?.uid, folder?.title, tags.toList(), starred)

    private val infra = GrafanaFolder("infra", "Infrastructure")
    private val db = GrafanaFolder("db", "Databases", "infra")
    private val shop = GrafanaFolder("shop", "Online shop")
    private val teams = GrafanaFolder("teams", "Team dashboards")
    private val hebrew = GrafanaFolder("sales", "מכירות")

    val library = Library(
        dashboards = listOf(
            d("node", "Node exporter full", infra, true, "linux", "prometheus"),
            d("web", "Web servers", infra, true, "linux", "nginx"),
            d("k8s", "Kubernetes cluster overview", infra, false, "kubernetes", "prometheus"),
            d("pg", "PostgreSQL overview", db, true, "sql"),
            d("redis", "Redis", db, false, "cache"),
            d("orders", "Orders and revenue", shop, true, "business"),
            d("checkout", "Checkout latency by country and payment provider", shop, false, "business", "slo"),
            d("home", "Home energy", null, false, "home"),
            d("weather", "Weather station", null, true, "home"),
            d("net", "Network traffic", null),
            d("he", "סיכום מכירות יומי", hebrew, false, "business"),
        ),
        folders = listOf(infra, db, shop, teams, hebrew),
    )

    private val now = System.currentTimeMillis()
    private const val MINUTE = 60_000L

    val recents = listOf(
        RecentDashboard("checkout", "Checkout latency by country and payment provider", "Online shop", now - 4 * MINUTE),
        RecentDashboard("node", "Node exporter full", "Infrastructure", now - 50 * MINUTE),
        RecentDashboard("redis", "Redis", "Databases", now - 5 * 60 * MINUTE),
        RecentDashboard("home", "Home energy", null, now - 30 * 60 * MINUTE),
    )

    val alerts = listOf(
        FiringAlert("Disk almost full", "Less than 5% left on /var", "critical", "Infrastructure", 1, now - 12 * MINUTE, "d/node"),
        FiringAlert("High checkout latency", "p95 is above 800 ms", "warning", "Online shop", 3, now - 95 * MINUTE, "d/checkout"),
    )

    val ready = AppState(
        phase = Phase.READY,
        urls = urls,
        version = "13.4.0",
        session = CookieGrafanaSession(urls.base, user, SessionHttp(MemoryCookieStore())),
        library = library,
        recents = recents,
        alerts = alerts,
        assistant = AssistantStatus.Available(true, "Example Large", 4),
    )
}
