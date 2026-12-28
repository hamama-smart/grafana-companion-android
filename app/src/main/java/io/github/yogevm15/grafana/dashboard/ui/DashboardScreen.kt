package io.github.yogevm15.grafana.dashboard.ui

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.ContentActions
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.allPanels
import io.github.yogevm15.grafana.dashboard.load.resolve
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.model.DashboardLink
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.chart.LocalAllowsPopups
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.state.ChartCursor
import io.github.yogevm15.grafana.dashboard.state.DashboardController
import io.github.yogevm15.grafana.dashboard.state.DashboardState
import io.github.yogevm15.grafana.ui.components.HideSystemBars
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.isLowWindow
import io.github.yogevm15.grafana.ui.screens.RefreshBox
import io.github.yogevm15.grafana.ui.screens.TimeRangeSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
@OptIn(ExperimentalSharedTransitionApi::class)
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
    val state by controller.state.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    val pictures = remember(controller) { Pictures() }
    val cursor = remember(state.dashboard) { ChartCursor(state.dashboard?.cursorSync ?: CursorSync.OFF) }
    val host = remember(controller, actions, rest) { ScreenHost(controller, actions, rest) { sheet = it } }
    val env = state.dashboard?.let { dashboard ->
        val picked = remember(state.variables) { state.variables.map { Triple(it.name, it.choice, it.filters) } }
        remember(dashboard, controller, actions, host, pictures, cursor, isDark, state.zone, state.interpolator, picked, state.annotations) {
            PanelEnv(
                dashboard, controller, actions, host, pictures, cursor, isDark, state.zone, state.interpolator, picked, state.annotations,
            ) { sheet = it }
        }
    }
    val place = rememberSaveable(controller, saver = ListPlace.Saved) { ListPlace() }
    val saved = rememberSaveableStateHolder()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val content = remember(actions, clipboard) {
        ContentActions(
            openUrl = actions.onOpenUrl, openPath = actions.onOpenUrl,
            copy = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, it))) } },
        )
    }

    // The panel that fills the screen, which stays while it shrinks back into its card.
    val open = env?.let { state.openPanel }?.let { id -> state.layout?.allPanels()?.firstOrNull { it.id == id } }
    var lastOpen by remember { mutableStateOf(open) }
    if (open != null) {
        lastOpen = open
        place.wanted = open.id
    }
    // Not in a row that is closed, which only a link leads to.
    val hasCard = lastOpen?.let { panel -> state.layout?.openPanels(state.collapsed, state.selectedTabs)?.any { it.id == panel.id } } == true

    CompositionLocalProvider(LocalContentActions provides content) {
        ProvidePulse {
            SharedTransitionLayout(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                val way = rememberBackTransition(open != null) { controller.openPanel(null) }
                way.AnimatedContent(
                    // The list stays where it is, below the panel that grows out of it.
                    transitionSpec = {
                        (if (targetState || hasCard) EnterTransition.None else fadeIn(tween(MORPH * 2 / 3))) togetherWith ExitTransition.KeepUntilTransitionsFinished
                    },
                ) { isOpen ->
                    val morph = remember(this@SharedTransitionLayout, this) { Morph(this@SharedTransitionLayout, this) }
                    val panel = lastOpen
                    CompositionLocalProvider(LocalAllowsPopups provides (way.currentState == way.targetState)) {
                        if (isOpen && panel != null && env != null) {
                            PanelViewer(panel, state, env, morph)
                        } else {
                            // Charts remember that they were seen, and don't draw themselves in again when the list is back.
                            saved.SaveableStateProvider("list") {
                                Overview(state, title, folder, isStarred, env, controller, actions, place, morph) { sheet = it }
                            }
                        }
                    }
                }
            }
        }
        sheet?.let { shown ->
            if (shown == Sheet.Time) {
                TimeRangeSheet(state.range, state.refresh, controller::setRange, controller::setRefresh) { sheet = null }
            } else if (env != null) {
                // One that leads to another is replaced at once, and the new one has to slide in by itself.
                key(shown) { Sheets(shown, state, env, rest) { if (sheet == shown) sheet = null } }
            }
        }
    }
}

/** What the list remembers while a panel fills the screen. */
private class ListPlace {
    /** By the id of the tab; "" when there are none. */
    val lists = HashMap<String, LazyListState>()

    /** The panel to be in sight when the list is back. */
    var wanted: String? = null

    /** Scrolls to the panel that was shown last, unless it's already there. */
    fun bringBack(blocks: List<Block>, list: LazyListState, itemsBefore: Int, room: Int, density: Density) {
        val panel = wanted ?: return
        wanted = null
        val index = blocks.indexOfFirst { b -> b is Block.Panels && b.cells.any { it.placed.id == panel } }
        val cell = (blocks.getOrNull(index) as? Block.Panels)?.cells?.first { it.placed.id == panel } ?: return
        // On a wide screen, a block can be much higher than the screen.
        val inside = with(density) { cell.y.roundToPx() }
        val info = list.layoutInfo
        if (info.visibleItemsInfo.any { it.key == blocks[index].key && it.offset + inside in 0..info.viewportEndOffset - room }) return
        list.requestScrollToItem(index + itemsBefore, inside - room)
    }

    companion object {
        /** So that the dashboard is still there where it was after a look at another screen. */
        val Saved = listSaver<ListPlace, Any>(
            save = { place -> place.lists.flatMap { (tab, list) -> listOf(tab, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) } },
            restore = { saved ->
                ListPlace().apply { saved.chunked(3).forEach { (tab, index, offset) -> lists[tab as String] = LazyListState(index as Int, offset as Int) } }
            },
        )
    }
}

/** Where all panels are: the bar, the controls, and the list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Overview(
    state: DashboardState, title: String, folder: String?, isStarred: Boolean?, env: PanelEnv?, controller: DashboardController, actions: DashboardActions,
    place: ListPlace, morph: Morph, show: (Sheet) -> Unit,
) {
    val width = LocalWindowInfo.current.containerDpSize.width
    var isFullScreen by rememberSaveable { mutableStateOf(false) }
    BackHandler(isFullScreen) { isFullScreen = false }
    if (isFullScreen) HideSystemBars()

    val dashboard = state.dashboard
    val layout = state.layout
    val tabs = (layout as? Placed.Tabs)?.tabs.orEmpty()
    val tab = tabs.getOrNull(selectedTab(tabs, state.selectedTabs))
    val list = place.lists.getOrPut(tab?.id.orEmpty()) { LazyListState() }
    val behavior = rememberBarBehavior()

    val isOneLine = isLowWindow() || width >= 840.dp
    val hasTime = dashboard?.hideTimePicker != true
    val hasZoomOut = hasTime && fitsZoomOut(state)
    val variables = state.variables.filter { it.variable.isShown && !it.isLocal }
    val rows = remember(layout) { layout?.rows().orEmpty() }

    CollapsingBar(
        behavior, isHidden = isFullScreen, isLifted = list.canScrollBackward,
        bar = {
            DashboardBar(
                dashboard?.title?.ifBlank { null } ?: title, folder, isStarred, isOneLine, actions,
                menu = dashboardMenu(
                    actions, dashboard != null,
                    allClosed = if (rows.isEmpty()) null else rows.none { it.isOpen(state.collapsed) },
                    hasAnnotations = dashboard?.annotations.orEmpty().any { !it.isHidden },
                    hasDetails = dashboard?.description != null || dashboard?.tags.orEmpty().isNotEmpty(),
                    showsZoomOut = dashboard != null && hasTime && !hasZoomOut,
                    onZoomOut = controller::zoomOut, onCollapseAll = controller::setAllCollapsed, onFullScreen = { isFullScreen = true },
                    onReload = controller::reload, show = show,
                ),
                controls = if (dashboard == null && state.problem != null) null else ({
                    TimeControls(state, controller, hasZoomOut, isOneLine) { show(Sheet.Time) }
                }),
            )
            val links = dashboard?.links.orEmpty()
            if (env != null && (variables.isNotEmpty() || links.isNotEmpty())) {
                ControlChips(
                    variables, links, controller, show, sideInsets(WindowInsets.safeDrawing, sidePadding(width)),
                    linkTitle = { linkTitle(it, env) }, onLink = { openLink(it, state, env) },
                )
            } else if (!isOneLine) {
                Spacer(Modifier.size(4.dp))
            }
        },
        pinned = {
            if (tabs.size > 1 && env != null) {
                PrimaryScrollableTabRow(
                    tabs.indexOf(tab), Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                    containerColor = Color.Transparent, edgePadding = 8.dp,
                ) { tabs.forEach { SectionTab(it, it == tab, tabs.first().id, env) } }
            }
        },
        floating = {
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .windowInsetsPadding(
                        if (isFullScreen) WindowInsets.displayCutout else WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                        ),
                    ),
                Arrangement.Center,
            ) { ZoomBack(state, list, controller::zoomBack) }
            if (isFullScreen) {
                FilledTonalIconButton(
                    onClick = { isFullScreen = false },
                    modifier = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.displayCutout).padding(12.dp),
                ) { Icon(Icons.Rounded.FullscreenExit, contentDescription = stringResource(R.string.page_exit_full_screen)) }
            }
        },
    ) {
        PullToLoad(state, controller) {
            val sides = sideInsets(if (isFullScreen) WindowInsets.displayCutout else WindowInsets.safeDrawing, 0.dp)
            val bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
            val top = if (isFullScreen) WindowInsets.displayCutout.asPaddingValues().calculateTopPadding() else 0.dp
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val direction = LocalLayoutDirection.current
                val side = sidePadding(maxWidth)
                val padding = PaddingValues(
                    start = sides.calculateStartPadding(direction) + side, end = sides.calculateEndPadding(direction) + side,
                    // Room for what floats above the end of the list.
                    top = top + 8.dp, bottom = bottom + if (state.canZoomBack || isFullScreen) 88.dp else 16.dp,
                )
                val room = Room(
                    maxWidth - padding.calculateStartPadding(direction) - padding.calculateEndPadding(direction),
                    LocalDensity.current.fontScale,
                )
                val problem = state.problem
                when {
                    dashboard == null && problem != null -> Scrolling(padding) { DashboardProblemMessage(problem, controller, actions) }
                    dashboard == null || layout == null || env == null -> DashboardSkeleton(room, Modifier.padding(padding))
                    layout.allPanels().isEmpty() && rows.isEmpty() && tabs.isEmpty() -> Scrolling(padding) {
                        StateMessage(
                            Icons.Rounded.SpaceDashboard, stringResource(R.string.dash_shell_empty_title),
                            text = stringResource(R.string.dash_shell_empty_text),
                        )
                    }
                    else -> {
                        val content = tab?.content ?: layout
                        val hidden = hiddenPanels(layout, controller)
                        val blocks = remember(content, room, state.collapsed, state.selectedTabs, hidden) {
                            listOfNotNull(tab?.takeIf { it.variables.isNotEmpty() }?.let { Block.SectionVariables(it) }) +
                                arrangeBlocks(content, room, state.collapsed, state.selectedTabs, hidden)
                        }
                        val density = LocalDensity.current
                        val headline = with(density) { 56.dp.roundToPx() }
                        // Before the list is measured, so that a panel shrinks to where its card will be.
                        DisposableEffect(blocks, list) {
                            place.bringBack(blocks, list, if (problem == null) 0 else 1, headline, density)
                            onDispose {}
                        }
                        PanelList(
                            blocks, state.variables, env, room, list, padding, morph,
                            banner = if (problem == null) null else ({ ProblemBanner(problem, controller::reload) }),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun sideInsets(insets: WindowInsets, more: Dp): PaddingValues {
    val direction = LocalLayoutDirection.current
    val padding = insets.asPaddingValues()
    return PaddingValues(start = padding.calculateStartPadding(direction) + more, end = padding.calculateEndPadding(direction) + more)
}

/** Only shows its sign for loading that was asked for by pulling. The dashboard also refreshes on its own. */
@Composable
private fun PullToLoad(state: DashboardState, controller: DashboardController, content: @Composable () -> Unit) {
    var isPulled by remember { mutableStateOf(false) }
    LaunchedEffect(isPulled, state.isLoading) {
        // Loading starts a moment after it was asked for.
        delay(400)
        if (!state.isLoading) isPulled = false
    }
    RefreshBox(
        isPulled,
        onRefresh = {
            isPulled = true
            if (state.dashboard == null) controller.reload() else controller.refresh()
        },
        Modifier.fillMaxSize(),
    ) { content() }
}

/** Panels that are only there when they have data, or when they have none. They're loaded without being shown to know. */
@Composable
private fun hiddenPanels(layout: Placed, controller: DashboardController): Set<String> {
    val asked = remember(layout) { layout.allPanels().filter { it.needsData != null } }
    if (asked.isEmpty()) return emptySet()
    val hidden by produceState(asked.map { it.id }.toSet(), asked, controller) {
        combine(asked.map { controller.panel(it.id) }) { states ->
            asked.filterIndexed { i, p -> states[i].frames?.let { frames -> frames.any { it.rows > 0 } != p.needsData } ?: (p.id in value) }.map { it.id }.toSet()
        }.collect { value = it }
    }
    return hidden
}

/** What panels ask for, done by the controller, the app or a sheet of this screen. */
private class ScreenHost(
    private val controller: DashboardController, private val actions: DashboardActions, override val rest: GrafanaRest?,
    private val show: (Sheet) -> Unit,
) : PanelHost {
    override val live get() = controller.live

    override fun openLinks(title: String, links: List<ResolvedLink>) {
        val only = links.singleOrNull() ?: links.firstOrNull { it.oneClick }
        if (only != null) openUrl(only.url) else if (links.isNotEmpty()) show(Sheet.Links(title, links))
    }

    override fun openUrl(url: String) = actions.onOpenUrl(url)
    override fun openDashboard(uid: String, title: String?) = actions.onOpenDashboard(uid, title)
    override fun zoom(from: Long, to: Long) {
        if (to > from) controller.zoom(from, to)
    }
}

@Composable
private fun linkTitle(link: DashboardLink, env: PanelEnv): String =
    env.interpolator.replace(link.title).ifBlank { link.tags.joinToString(", ") }.ifBlank { stringResource(R.string.dash_shell_link) }

private fun openLink(link: DashboardLink, state: DashboardState, env: PanelEnv) {
    if (link.type == "dashboards") env.show(Sheet.LinkedDashboards(link))
    else link.resolve(env.interpolator, env.parameters(), state.range)?.let { env.actions.onOpenUrl(it.url) }
}
