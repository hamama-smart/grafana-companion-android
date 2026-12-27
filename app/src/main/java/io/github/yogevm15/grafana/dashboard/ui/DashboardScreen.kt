package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.state.DashboardController

/** What the app around the dashboard does. */
@Stable
class DashboardActions(
    val onClose: () -> Unit = {},
    val onToggleStar: () -> Unit = {},
    /** Null when there's no assistant. The panel is the one the question is about, if any. */
    val onAskAssistant: ((panel: PlacedPanel?) -> Unit)? = null,
    val onShare: (panel: PlacedPanel?) -> Unit = {},
    val onCopyLink: (panel: PlacedPanel?) -> Unit = {},
    val onOpenInBrowser: (panel: PlacedPanel?) -> Unit = {},
    /** Grafana's own page inside the app. */
    val onOpenWebPage: (panel: PlacedPanel?) -> Unit = {},
    /** The queries of the panel in Explore; null when it has none. */
    val onExplore: (panel: PlacedPanel) -> Unit = {},
    val onPin: (() -> Unit)? = null,
    /** Any link: another dashboard, a page of this server, or another site. */
    val onOpenUrl: (String) -> Unit = {},
    val onOpenDashboard: (uid: String, title: String?) -> Unit = { _, _ -> },
)

/** The whole dashboard: its bar, variables, rows, tabs and panels. */
@Composable
fun DashboardScreen(
    controller: DashboardController,
    /** Known before the dashboard is loaded. */
    title: String,
    folder: String?,
    /** Null when it isn't known. */
    isStarred: Boolean?,
    isDark: Boolean,
    actions: DashboardActions,
    rest: GrafanaRest?,
    modifier: Modifier = Modifier,
) {
}
