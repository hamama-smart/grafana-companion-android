package io.github.yogevm15.grafana.ui

import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SpaceDashboard
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.Shortcuts
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.ui.components.Loading
import io.github.yogevm15.grafana.ui.components.problemText
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.Motion
import io.github.yogevm15.grafana.ui.nav.Tab
import io.github.yogevm15.grafana.ui.screens.AlertPanes
import io.github.yogevm15.grafana.ui.screens.AlertRulePage
import io.github.yogevm15.grafana.ui.screens.AlertRulesPage
import io.github.yogevm15.grafana.ui.screens.BrowseActions
import io.github.yogevm15.grafana.ui.screens.BrowseScreen
import io.github.yogevm15.grafana.ui.screens.ConnectScreen
import io.github.yogevm15.grafana.ui.screens.DashboardPage
import io.github.yogevm15.grafana.ui.screens.HomeActions
import io.github.yogevm15.grafana.ui.screens.HomeScreen
import io.github.yogevm15.grafana.ui.screens.LoginActions
import io.github.yogevm15.grafana.ui.screens.LoginScreen
import io.github.yogevm15.grafana.ui.screens.PageActions
import io.github.yogevm15.grafana.ui.screens.PageScreen
import io.github.yogevm15.grafana.ui.screens.SettingsActions
import io.github.yogevm15.grafana.ui.screens.SettingsScreen
import io.github.yogevm15.grafana.ui.screens.UnreachableScreen
import io.github.yogevm15.grafana.ui.screens.WEB_ASSISTANT_PANE
import io.github.yogevm15.grafana.ui.screens.WebAssistantScreen
import io.github.yogevm15.grafana.ui.screens.isRuleList
import io.github.yogevm15.grafana.ui.theme.GrafanaCompanionTheme
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.web.LocalWebPanes
import io.github.yogevm15.grafana.web.ProvideWebPanes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GrafanaCompanionApp(vm: AppViewModel, state: AppState, dark: Boolean) {
    val stack by vm.backStack.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    GrafanaCompanionTheme(dark, state.wallpaperColors) {
        KeepFresh(vm)
        // Dashboards are drawn by the app, so they need no web page.
        val webPages = stack.entries.filterIsInstance<Destination.Page>().filter(stack::isWeb).map { it.key }.toSet()
        ShowNotices(vm, snackbars)
        UpdateShortcuts(vm)
        val signIn by vm.signIn.state.collectAsStateWithLifecycle()
        val loginPages = setOfNotNull(signIn.web?.key)
        val livePanes = when (state.phase) {
            Phase.READY -> webPages + WEB_ASSISTANT_PANE
            Phase.LOGIN -> loginPages
            // Changing the server may still be cancelled.
            Phase.CONNECT -> when (state.connect.returnTo) {
                Phase.READY -> webPages + WEB_ASSISTANT_PANE
                Phase.LOGIN -> loginPages
                else -> emptySet()
            }
            else -> emptySet()
        }
        ProvideWebPanes(vm::createDownloads, vm::notify, vm::checkPageSession, state.urls, livePanes, dark) {
            Surface(Modifier.fillMaxSize()) {
                AnimatedContent(state.phase, transitionSpec = { Motion.fadeThrough() }, label = "phase") { phase ->
                    when (phase) {
                        Phase.STARTING -> Loading(Modifier.fillMaxSize())
                        Phase.CONNECT -> WithSnackbars(snackbars) {
                            ConnectScreen(
                                initialAddress = state.urls?.base?.toString()?.trimEnd('/').orEmpty(),
                                state = state.connect,
                                onConnect = vm::connect,
                                onConnectThrough = vm::connectThrough,
                                onCancel = vm::cancelConnect,
                            )
                        }
                        Phase.LOGIN -> state.urls?.let { urls ->
                            val actions = remember(vm) { LoginActions(vm.signIn, vm::openConnect, vm::checkLogin, vm::cancelSignIn) }
                            WithSnackbars(snackbars) { LoginScreen(urls, state.login, signIn, state.user?.login, dark, actions) }
                        }
                        Phase.UNREACHABLE -> UnreachableScreen(
                            message = state.refreshProblem?.let { problemText(it) }.orEmpty(),
                            onRetry = vm::retryStart,
                            onChangeServer = vm::openConnect,
                        )
                        // Without a session this is on its way out after signing out, with nothing left to show.
                        Phase.READY -> if (state.session != null) MainScreen(vm, state, dark, snackbars)
                    }
                }
            }
        }
    }
}

@Composable
private fun WithSnackbars(snackbars: SnackbarHostState, content: @Composable () -> Unit) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbars, Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) },
    ) { inner -> Box(Modifier.consumeWindowInsets(inner)) { content() } }
}

@Composable
private fun MainScreen(vm: AppViewModel, state: AppState, dark: Boolean, snackbars: SnackbarHostState) {
    val stack by vm.backStack.collectAsStateWithLifecycle()
    val window = LocalWindowInfo.current.containerDpSize
    val current = stack.current
    val isTab = current is Destination.TopLevel
    val hasRail = hasRail()
    // On a phone held sideways a page gets the whole width.
    val showRail = hasRail && (isTab || window.height >= 480.dp)
    val showBar = !hasRail && isTab
    val homeGrid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val onSelectTab: (Tab) -> Unit = { tab ->
        if (current == Destination.TopLevel(tab)) {
            // Tapping the tab again goes back to its start.
            when (tab) {
                Tab.HOME -> scope.launch { homeGrid.animateScrollToItem(0) }
                Tab.BROWSE -> {
                    vm.clearFilters()
                    vm.openFolder(null)
                }
                else -> Unit
            }
        } else {
            vm.selectTab(tab)
        }
    }

    TabFrame(stack.currentTab, state.firing?.size ?: 0, onSelectTab, showBar, showRail, snackbars) { barPadding ->
        Screens(vm, state, dark, homeGrid, barPadding)
    }
}

/** The tabs at the bottom or the side, around the current screen. */
@Composable
internal fun TabFrame(
    selected: Tab,
    alertCount: Int,
    onSelect: (Tab) -> Unit,
    showBar: Boolean,
    showRail: Boolean,
    snackbars: SnackbarHostState,
    content: @Composable (PaddingValues) -> Unit,
) {
    var barHeight by remember { mutableIntStateOf(0) }
    Row(Modifier.fillMaxSize()) {
        if (showRail) TabRail(selected, alertCount, onSelect)
        Scaffold(
            modifier = Modifier.weight(1f).then(
                if (showRail) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier,
            ),
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                Box(Modifier.onSizeChanged { barHeight = it.height }) {
                    androidx.compose.animation.AnimatedVisibility(showBar, enter = expandVertically(), exit = shrinkVertically()) {
                        TabBar(selected, alertCount, onSelect)
                    }
                }
            },
            snackbarHost = {
                // The Scaffold puts it above the bar. The keyboard may reach higher.
                SnackbarHost(snackbars, Modifier.windowInsetsPadding(WindowInsets.safeDrawing.exclude(WindowInsets(bottom = barHeight))))
            },
            content = content,
        )
    }
}

@Composable
private fun Screens(
    vm: AppViewModel,
    latestState: AppState,
    latestDark: Boolean,
    homeGrid: LazyGridState,
    latestBarPadding: PaddingValues,
) {
    // NavDisplay keeps an entry's content until the back stack changes, so a
    // plain parameter would stay as it was when the screen opened.
    val state by rememberUpdatedState(latestState)
    val dark by rememberUpdatedState(latestDark)
    val barPadding by rememberUpdatedState(latestBarPadding)
    val stack by vm.backStack.collectAsStateWithLifecycle()
    val direction = LocalLayoutDirection.current
    // A tab keeps its place in the list and its half-typed text while other tabs are open.
    val tabStates = rememberSaveableStateHolder()
    val context = LocalContext.current
    // Side by side, unless a phone held sideways leaves little height for it.
    val window = LocalWindowInfo.current.containerDpSize
    val hasPanes = window.width >= 840.dp && window.height >= 480.dp
    val panes = remember(hasPanes) { if (hasPanes) listOf(AlertPanes()) else emptyList() }
    val isListBesideRule by rememberUpdatedState(hasPanes)
    val touch = remember(vm) {
        NavEntryDecorator<Destination> { entry ->
            val isOpen = {
                val current = vm.backStack.value.current
                current.key == entry.contentKey || isListBesideRule && current is Destination.AlertRule && entry.isRuleList()
            }
            Box(Modifier.touchableWhile(isOpen), propagateMinConstraints = true) { entry.Content() }
        }
    }
    fun Scene<Destination>.isTab() = entries.lastOrNull()?.contentKey.toString().startsWith("tab-")

    NavDisplay(
        backStack = stack.entries,
        onBack = vm::back,
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), touch),
        sceneStrategies = panes,
        transitionSpec = { if (targetState.isTab() && initialState.isTab()) Motion.fadeThrough() else Motion.forward(direction) },
        popTransitionSpec = { if (targetState.isTab() && initialState.isTab()) Motion.fadeThrough() else Motion.backward(direction) },
        predictivePopTransitionSpec = { Motion.predictiveBack() },
        entryProvider = { destination ->
            NavEntry(destination, contentKey = destination.key) {
                val urls = state.urls ?: return@NavEntry
                when (destination) {
                    is Destination.TopLevel -> tabStates.SaveableStateProvider(destination.key) {
                        TabContent(destination.tab, vm, state, dark, homeGrid, barPadding)
                    }
                    is Destination.Page -> {
                        val page = stack.pages[destination.id]
                        val path = page?.path ?: destination.path
                        val uid = GrafanaUrls.dashboardUidOfPath(path)
                        val dashboard = uid?.let { id -> state.library?.dashboards?.firstOrNull { it.uid == id } }
                        // Kept for the way out, when the page is already gone.
                        val live = remember(vm, destination.id) { vm.dashboard(destination.id) }
                        val session = state.session
                        if (live != null) {
                            if (session != null) {
                                DashboardPage(
                                    vm, destination.id, live, urls, session, dashboard?.title ?: page?.title, dashboard, dark, state.offersAssistant,
                                )
                            }
                            return@NavEntry
                        }
                        // On its way out after signing out.
                        if (page?.isWeb == false) return@NavEntry
                        val actions = remember(vm, destination.id) {
                            PageActions(
                                onMoved = { url, title -> vm.onPageMoved(destination.id, url, title) },
                                takesOver = { vm.takesOver(destination.id, it) },
                                onSessionExpired = vm::onSessionExpired,
                                onClose = vm::back,
                                onToggleStar = vm::toggleStar,
                                onAskAssistant = { vm.askAssistant(context = it) },
                                onPin = { dashboardUid, title ->
                                    if (!Shortcuts.pin(context, dashboardUid, title)) vm.notify(Notice(R.string.notice_no_app))
                                },
                                onNotice = vm::notify,
                            )
                        }
                        PageScreen(
                            paneKey = destination.key, urls = urls, path = path, title = dashboard?.title ?: page?.title,
                            dashboard = dashboard,
                            orgId = state.user?.orgId, dark = dark, offersAssistant = state.offersAssistant, actions = actions,
                        )
                    }
                    is Destination.AlertRules -> state.session?.let { session ->
                        AlertRulesPage(vm, destination.search, urls, session, state.offersAssistant, hasPanes, (stack.current as? Destination.AlertRule)?.id)
                    }
                    is Destination.AlertRule -> state.session?.let { session ->
                        AlertRulePage(vm, destination.id, urls, session, dark, state.offersAssistant)
                    }
                    Destination.WebAssistant -> WebAssistantScreen(
                        urls = urls, orgId = state.user?.orgId, dark = dark, title = stringResource(R.string.web_assistant_title),
                        onClose = vm::back, onSessionExpired = vm::onSessionExpired,
                    )
                }
            }
        },
    )
}

/**
 * A screen on its way out still lies under the finger for a moment. A second tap there would go back once more, or open
 * another screen on top of the one that was just asked for.
 */
private fun Modifier.touchableWhile(isOpen: () -> Boolean) = pointerInput(isOpen) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).let { event -> if (!isOpen()) event.changes.forEach { it.consume() } }
    }
}

@Composable
private fun TabContent(
    tab: Tab,
    vm: AppViewModel,
    state: AppState,
    dark: Boolean,
    homeGrid: LazyGridState,
    padding: PaddingValues,
) {
    when (tab) {
        Tab.HOME -> HomeScreen(
            state,
            remember(vm) {
                HomeActions(
                    onRefresh = { vm.refresh() },
                    onOpenDashboard = vm::openDashboard,
                    onOpenPage = { vm.openPage(it) },
                    onOpenAlerts = vm::openAlertRules,
                    onToggleStar = vm::toggleStar,
                    onAsk = { vm.askAssistant(prompt = it, autoSend = true, newConversation = true) },
                    onBrowse = { vm.selectTab(Tab.BROWSE) },
                    onBrowseStarred = vm::browseStarred,
                )
            },
            padding,
            gridState = homeGrid,
        )
        Tab.BROWSE -> {
            val browse by vm.browse.collectAsStateWithLifecycle()
            BrowseScreen(
                state, browse, vm.searchText,
                remember(vm) {
                    BrowseActions(
                        onRefresh = { vm.refresh() },
                        onOpenDashboard = vm::openDashboard,
                        onOpenFolder = vm::openFolder,
                        onToggleStar = vm::toggleStar,
                        onSetTags = vm::setTags,
                        onSetStarredOnly = vm::setStarredOnly,
                        onSetSort = vm::setSort,
                        onClearFilters = vm::clearFilters,
                    )
                },
                padding,
            )
        }
        Tab.ASSISTANT -> {
            val launch by vm.assistantLaunch.collectAsStateWithLifecycle()
            AssistantHost(
                state, launch,
                remember(vm) {
                    AssistantActions(
                        onLaunchHandled = vm::onAssistantLaunchHandled,
                        onOpenInGrafana = { vm.openPage(it) },
                        onOpenWebAssistant = vm::openWebAssistant,
                        onSessionEnded = vm::onSessionExpired,
                        onCheckAgain = { vm.refresh(byUser = false) },
                    )
                },
                withSystemBars(padding),
            )
        }
        Tab.SETTINGS -> {
            val panes = LocalWebPanes.current
            val context = LocalContext.current.applicationContext
            SettingsScreen(
                state,
                remember(vm, panes) {
                    SettingsActions(
                        onSetTheme = vm::setThemeMode,
                        onSetWallpaperColors = vm::setWallpaperColors,
                        onChangeServer = vm::openConnect,
                        onSignOut = { deleteChats ->
                            vm.signOut {
                                // First the pages: a running one could save its chat again.
                                panes?.retain(emptySet())
                                endAssistant(context, deleteChats)
                            }
                        },
                    )
                },
                padding,
            )
        }
    }
}

/** What the system's bars cover on top of the app's own [bars]. */
@Composable
private fun withSystemBars(bars: PaddingValues): PaddingValues {
    val direction = LocalLayoutDirection.current
    val system = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
    return PaddingValues(
        // The rail already stands clear of the edge.
        start = if (hasRail()) 0.dp else system.calculateStartPadding(direction),
        top = system.calculateTopPadding(),
        end = system.calculateEndPadding(direction),
        bottom = maxOf(system.calculateBottomPadding(), bars.calculateBottomPadding()),
    )
}

@Composable
private fun hasRail() = LocalWindowInfo.current.containerDpSize.width >= 600.dp

private data class TabItem(val tab: Tab, val label: Int, val icon: ImageVector, val selectedIcon: ImageVector)

private val TABS = listOf(
    TabItem(Tab.HOME, R.string.tab_home, Icons.Outlined.Home, Icons.Rounded.Home),
    TabItem(Tab.BROWSE, R.string.tab_browse, Icons.Outlined.SpaceDashboard, Icons.Rounded.SpaceDashboard),
    TabItem(Tab.ASSISTANT, R.string.tab_assistant, Icons.Outlined.AutoAwesome, Icons.Rounded.AutoAwesome),
    TabItem(Tab.SETTINGS, R.string.tab_settings, Icons.Outlined.Settings, Icons.Rounded.Settings),
)

@Composable
private fun TabBar(selected: Tab, alertCount: Int, onSelect: (Tab) -> Unit) {
    val density = LocalDensity.current
    // The longest name needs 60 dp. Larger letters than fit would lose the ends of the names.
    val most = (LocalWindowInfo.current.containerDpSize.width / TABS.size / 60.dp).coerceAtLeast(1f)
    ShortNavigationBar {
        TABS.forEach { item ->
            ShortNavigationBarItem(
                selected = item.tab == selected,
                onClick = { onSelect(item.tab) },
                icon = { TabIcon(item, item.tab == selected, alertCount) },
                label = {
                    CompositionLocalProvider(LocalDensity provides if (density.fontScale > most) Density(density.density, most) else density) {
                        Text(stringResource(item.label), maxLines = 1)
                    }
                },
            )
        }
    }
}

@Composable
private fun TabRail(selected: Tab, alertCount: Int, onSelect: (Tab) -> Unit) {
    WideNavigationRail {
        TABS.forEach { item ->
            WideNavigationRailItem(
                selected = item.tab == selected,
                onClick = { onSelect(item.tab) },
                icon = { TabIcon(item, item.tab == selected, alertCount) },
                label = { Text(stringResource(item.label), maxLines = 1) },
                railExpanded = false,
            )
        }
    }
}

@Composable
private fun TabIcon(item: TabItem, isSelected: Boolean, alertCount: Int) {
    val icon = @Composable { Icon(if (isSelected) item.selectedIcon else item.icon, contentDescription = null) }
    if (item.tab == Tab.HOME && alertCount > 0) {
        BadgedBox(badge = { Badge { Text("$alertCount") } }) { icon() }
    } else {
        icon()
    }
}

@Composable
private fun KeepFresh(vm: AppViewModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            launch {
                callbackFlow {
                    val manager = context.getSystemService(ConnectivityManager::class.java)
                    val callback = object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            trySend(Unit)
                        }
                    }
                    manager.registerDefaultNetworkCallback(callback)
                    awaitClose { manager.unregisterNetworkCallback(callback) }
                }.collect { vm.onNetworkAvailable() }
            }
            vm.keepFresh()
        }
    }
    LaunchedEffect(vm, lifecycle) {
        // Also while another app shows next to this one.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.isInFront.value = true
            try {
                awaitCancellation()
            } finally {
                vm.isInFront.value = false
            }
        }
    }
}

@Composable
private fun ShowNotices(vm: AppViewModel, snackbars: SnackbarHostState) {
    val resources = LocalResources.current
    LaunchedEffect(vm, resources) {
        vm.notices.collect { notice ->
            // A newer message replaces the one on show.
            snackbars.currentSnackbarData?.dismiss()
            launch {
                val result = snackbars.showSnackbar(
                    resources.getString(notice.text, *notice.args.map { if (it is String) it.isolated() else it }.toTypedArray()),
                    notice.action?.let { resources.getString(it.label) },
                    duration = if (notice.action == null) SnackbarDuration.Short else SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) notice.action?.run?.invoke()
            }
        }
    }
}

@Composable
private fun UpdateShortcuts(vm: AppViewModel) {
    val context = LocalContext.current
    LaunchedEffect(vm) {
        vm.state
            .map { state -> state.library?.dashboards.orEmpty().filter(DashboardSummary::isStarred).take(4) to state.offersAssistant }
            .distinctUntilChanged()
            .collect { (starred, offersAssistant) ->
                withContext(Dispatchers.Default) { Shortcuts.update(context, starred, offersAssistant) }
            }
    }
}
