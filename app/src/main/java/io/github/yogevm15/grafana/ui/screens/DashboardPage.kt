package io.github.yogevm15.grafana.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.Shortcuts
import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.state.LiveDashboard
import io.github.yogevm15.grafana.dashboard.ui.DashboardActions
import io.github.yogevm15.grafana.dashboard.ui.DashboardScreen
import io.github.yogevm15.grafana.dashboard.vars.with
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.ui.AppViewModel
import io.github.yogevm15.grafana.ui.Notice
import io.github.yogevm15.grafana.ui.components.rememberLinkActions
import io.github.yogevm15.grafana.util.GrafanaUrls
import kotlinx.coroutines.launch

/** A dashboard drawn by the app: connects its screen with the rest of the app. [page] is its id in the back stack. */
@Composable
fun DashboardPage(
    vm: AppViewModel,
    page: Long,
    controller: LiveDashboard,
    urls: GrafanaUrls,
    session: GrafanaSession,
    title: String?,
    /** Null while it isn't in the list of dashboards. */
    dashboard: DashboardSummary?,
    dark: Boolean,
    offersAssistant: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val links = rememberLinkActions(vm::notify)
    val latestTitle by rememberUpdatedState(title)
    val latestDashboard by rememberUpdatedState(dashboard)
    val canGoBack by controller.canGoBack.collectAsStateWithLifecycle()
    // The screen has its own handlers inside, which come first.
    BackHandler(enabled = canGoBack, onBack = controller::goBack)

    val isListed = dashboard != null
    val actions = remember(controller, urls, session, links, offersAssistant, isListed) {
        fun linkTo(panel: PlacedPanel?) = urls.pageLink(controller.path(panel), session.user.orgId)
        DashboardActions(
            onClose = vm::back,
            onToggleStar = { vm.toggleStar(controller.uid) },
            onAskAssistant = if (!offersAssistant) null else { panel ->
                val path = controller.path(panel)
                val open = panel ?: controller.state.value.openPanel?.let(controller::placedPanel)
                vm.askAssistant(AssistantPageContext(
                    controller.uid, latestTitle.orEmpty(), path, open?.panel?.key,
                    open?.let { controller.state.value.interpolator.with(it.scoped).replace(it.panel.title).trim().ifEmpty { null } },
                ))
            },
            onShare = { links.share(latestTitle, linkTo(it)) },
            onCopyLink = { links.copy(latestTitle, linkTo(it)) },
            onOpenInBrowser = { links.open(linkTo(it)) },
            onOpenWebPage = { vm.openPage(controller.path(it), latestTitle, asWebPage = true) },
            onExplore = { panel -> scope.launch { controller.explorePath(panel, session.user.orgId)?.let { vm.openPage(it) } } },
            // The home screen keeps the name, so it has to be the right one.
            onPin = if (!isListed) null else {
                {
                    latestDashboard?.let { if (!Shortcuts.pin(context, it.uid, it.title)) vm.notify(Notice(R.string.notice_no_app)) }
                }
            },
            onOpenUrl = { if (!vm.openLinkFrom(page, it)) links.open(it) },
            onOpenDashboard = vm::openDashboard,
        )
    }
    DashboardScreen(
        controller = controller,
        title = title ?: stringResource(R.string.page_untitled),
        folder = dashboard?.folderTitle,
        isStarred = dashboard?.isStarred,
        isDark = dark,
        actions = actions,
        rest = remember(session) { GrafanaRest(session) },
        modifier = modifier.fillMaxSize(),
    )
}
