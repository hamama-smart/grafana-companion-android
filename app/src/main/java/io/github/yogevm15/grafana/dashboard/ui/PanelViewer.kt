package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.allPanels
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.state.DashboardState
import io.github.yogevm15.grafana.ui.components.isLowWindow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** One panel on the whole screen. The others are a step to the side away. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PanelViewer(panel: PlacedPanel, state: DashboardState, env: PanelEnv, morph: Morph?) {
    val pages = remember(state.layout, state.collapsed, state.selectedTabs, panel.id) {
        val open = state.layout?.openPanels(state.collapsed, state.selectedTabs).orEmpty()
        // A link can lead to a panel in a closed row.
        if (open.any { it.id == panel.id }) open else state.layout?.allPanels()?.takeIf { all -> all.any { it.id == panel.id } } ?: listOf(panel)
    }
    val index = pages.indexOfFirst { it.id == panel.id }.coerceAtLeast(0)
    val pager = rememberPagerState(index) { pages.size }
    val haptics = LocalHapticFeedback.current
    val isOpen by rememberUpdatedState(state.openPanel != null)
    val currentPages by rememberUpdatedState(pages)
    LaunchedEffect(index) { if (pager.currentPage != index && !pager.isScrollInProgress) pager.scrollToPage(index) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            // A panel also gets another number when others appear or go.
            val id = currentPages.getOrNull(page)?.id
            if (!isOpen || id == null || id == env.controller.state.value.openPanel) return@collect
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            env.controller.openPanel(id)
        }
    }

    val current = pages.getOrElse(pager.currentPage) { panel }
    val isLow = isLowWindow()
    val isOneLine = isLow || LocalWindowInfo.current.containerDpSize.width >= 840.dp
    val currentState = panelState(current, env)
    // Charts need sideways gestures for themselves, so pages turn by swiping the bars.
    val swipe = Modifier.scrollable(
        pager, Orientation.Horizontal, reverseDirection = ScrollableDefaults.reverseDirection(
            LocalLayoutDirection.current, Orientation.Horizontal, false,
        ),
        flingBehavior = PagerDefaults.flingBehavior(pager),
    )
    Surface(
        (if (morph == null) Modifier else with(morph) { Modifier.growing(
            panel.id, MaterialTheme.shapes.extraLarge, isScreen = true,
        ) }).fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column((if (morph == null) Modifier else with(morph) { Modifier.content(isScreen = true) }).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Column(swipe) {
                val controls: @Composable RowScope.() -> Unit = {
                    TimeControls(
                        state.copy(isLoading = currentState.isLoading), env.controller, hasZoomOut = isLow, isOneLine,
                    ) { env.show(Sheet.Time) }
                }
                TopAppBar(
                    title = {
                        BarTitle(
                            env.title(current).ifEmpty {
                                stringResource(R.string.dash_shell_panel_untitled)
                            }, ownTimeLabel(current.panel.queryOptions), important = true,
                        )
                    },
                    navigationIcon = { BackButton { env.controller.openPanel(null) } },
                    actions = {
                        if (isOneLine) controls()
                        if (isLow) Steps(pager, pages, env, state)
                        env.actions.onAskAssistant?.let { ask -> AskButton { ask(current) } }
                        PanelMarks(current, currentState, contentOf(PANEL_TYPES[current.panel.type], currentState, env.pictures[current.id]), env)
                        IconButton(onClick = { env.show(Sheet.PanelMenu(current)) }) { Icon(
                            Icons.Rounded.MoreVert, stringResource(R.string.action_more),
                        ) }
                    },
                    windowInsets = WindowInsets(0),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                )
                if (!isOneLine) Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
                ) { controls() }
            }
            val type = PANEL_TYPES[current.panel.type]
            HorizontalPager(
                pager, Modifier.weight(1f).fillMaxWidth(), key = { pages.getOrNull(it)?.id ?: it },
                userScrollEnabled = type == null || type.canShareRow || type.hugsContent,
            ) { page -> pages.getOrNull(page)?.let { Page(it, env) } }
            if (!isLow) Toolbar(pager, pages, current, state, env, swipe.align(Alignment.CenterHorizontally))
        }
    }
}

@Composable
private fun Page(placed: PlacedPanel, env: PanelEnv) {
    val state = panelState(placed, env)
    val type = PANEL_TYPES[placed.panel.type]
    val picture = pictureOf(placed, state, env)
    Column(Modifier.fillMaxSize().padding(top = 4.dp)) {
        PanelContent(placed, env, type, state, picture, contentOf(type, state, picture), isSmall = false, isExpanded = true)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Toolbar(pager: PagerState, pages: List<PlacedPanel>, current: PlacedPanel, state: DashboardState, env: PanelEnv, modifier: Modifier) {
    HorizontalFloatingToolbar(expanded = true, modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Steps(pager, pages, env, state)
        if (state.dashboard?.hideTimePicker != true) {
            IconButton(onClick = env.controller::zoomOut) { Icon(Icons.Rounded.ZoomOut, stringResource(R.string.dash_shell_zoom_out)) }
        }
        IconButton(onClick = { env.show(Sheet.Inspect(current)) }) { Icon(Icons.Rounded.TableChart, stringResource(R.string.dash_shell_inspect)) }
    }
}

@Composable
private fun RowScope.Steps(pager: PagerState, pages: List<PlacedPanel>, env: PanelEnv, state: DashboardState) {
    if (state.canZoomBack) {
        FilledTonalIconButton(onClick = env.controller::zoomBack) { Icon(
            Icons.AutoMirrored.Rounded.Undo, stringResource(R.string.dash_shell_zoom_back),
        ) }
    }
    if (pages.size < 2) return
    val scope = rememberCoroutineScope()
    @Composable
    fun Step(icon: ImageVector, label: Int, to: Int) = IconButton(
        onClick = { scope.launch { pager.animateScrollToPage(to) } }, enabled = to in pages.indices,
    ) {
        Icon(icon, stringResource(label))
    }
    Step(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, R.string.dash_shell_previous, pager.currentPage - 1)
    Text(
        stringResource(
            R.string.dash_shell_position, pager.currentPage + 1, pages.size,
        ), Modifier.widthIn(min = 40.dp).align(Alignment.CenterVertically),
        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), textAlign = TextAlign.Center,
    )
    Step(Icons.AutoMirrored.Rounded.KeyboardArrowRight, R.string.dash_shell_next, pager.currentPage + 1)
}
