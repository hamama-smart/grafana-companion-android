package io.github.yogevm15.grafana.ui.screens

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuOpen
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.ui.Notice
import io.github.yogevm15.grafana.ui.components.StarButton
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.WebContent
import io.github.yogevm15.grafana.ui.components.intervalLabel
import io.github.yogevm15.grafana.ui.components.isLowWindow
import io.github.yogevm15.grafana.ui.components.timeRangeLabel
import io.github.yogevm15.grafana.util.ExternalLinks
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.util.TimeRange
import io.github.yogevm15.grafana.util.queryParameter
import io.github.yogevm15.grafana.util.withParameters
import io.github.yogevm15.grafana.web.LocalWebPanes
import io.github.yogevm15.grafana.web.WebPane
import kotlinx.coroutines.launch

class PageActions(
    val onMoved: (url: String, title: String?) -> Unit = { _, _ -> },
    val onSessionExpired: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onToggleStar: (uid: String) -> Unit = {},
    val onAskAssistant: (AssistantPageContext?) -> Unit = {},
    val onPin: (uid: String, title: String) -> Unit = { _, _ -> },
    val onNotice: (Notice) -> Unit = {},
)

/** Any Grafana page: a dashboard, Explore, an alert rule. Dashboards get their own controls. */
@Composable
fun PageScreen(
    paneKey: String,
    urls: GrafanaUrls,
    path: String,
    title: String?,
    dashboard: DashboardSummary?,
    orgId: Long?,
    dark: Boolean,
    offersAssistant: Boolean,
    actions: PageActions,
    modifier: Modifier = Modifier,
) {
    val panes = LocalWebPanes.current
    val pane = remember(panes, paneKey, urls) {
        panes?.get(paneKey, urls, WebPane.Kind.PAGE, dark) { urls.pageUrl(path, dark, kiosk = true, orgId) ?: urls.base.toString() }
    }
    DisposableEffect(pane, actions) {
        pane?.onMoved = { actions.onMoved(pane.url, pane.title) }
        pane?.onLoginRequired = actions.onSessionExpired
        onDispose {}
    }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var isFullScreen by rememberSaveable { mutableStateOf(false) }
    var isPickingTime by rememberSaveable { mutableStateOf(false) }
    val url = pane?.url ?: urls.resolve(path).toString()
    val uid = urls.dashboardUid(url)
    val link = urls.shareUrl(url)

    BackHandler(enabled = pane?.canGoBack == true && pane.failure == null) { pane?.goBack() }
    BackHandler(enabled = isFullScreen) { isFullScreen = false }
    if (isFullScreen) HideSystemBars()

    PageFrame(
        title = title ?: stringResource(R.string.page_untitled),
        folder = dashboard?.folderTitle,
        timeRange = if (uid != null) TimeRange.of(url) else null,
        autoRefresh = queryParameter(url, "refresh"),
        isDashboard = uid != null,
        isStarred = dashboard?.isStarred,
        isMenuHidden = pane?.isKiosk ?: true,
        isFullScreen = isFullScreen,
        offersAssistant = offersAssistant && uid != null,
        onClose = actions.onClose,
        onToggleStar = { dashboard?.let { actions.onToggleStar(it.uid) } },
        onAskAssistant = {
            actions.onAskAssistant(
                uid?.let { AssistantPageContext(it, title.orEmpty(), urls.pathOf(link).orEmpty(), queryParameter(link, "viewPanel")) },
            )
        },
        onRefresh = { if (uid != null) pane?.refreshData() else pane?.reload() },
        onPickTime = { isPickingTime = true },
        onSetFullScreen = { isFullScreen = it },
        menu = PageMenu(
            onShare = { ExternalLinks.share(context, title, link) },
            onCopyLink = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(title, link))) }
                // Android 13 shows its own message.
                if (android.os.Build.VERSION.SDK_INT < 33) actions.onNotice(Notice(R.string.notice_link_copied))
            },
            onOpenInBrowser = {
                if (!ExternalLinks.open(context, link)) actions.onNotice(Notice(R.string.notice_no_app))
            },
            // The home screen keeps the name, so it has to be the right one.
            onPin = dashboard?.let { { actions.onPin(it.uid, it.title) } },
            onToggleMenu = { pane?.showMenu(pane.isKiosk) },
            onReload = { pane?.reload() },
        ),
        modifier = modifier,
    ) {
        if (pane != null) {
            WebContent(
                pane, Modifier.fillMaxSize(),
                StateAction(stringResource(R.string.action_open_in_browser)) { ExternalLinks.open(context, link) },
            )
        }
    }
    if (isPickingTime && pane != null) {
        TimeRangeSheet(
            current = TimeRange.of(url),
            autoRefresh = queryParameter(url, "refresh"),
            onSelect = { range -> withParameters(pane.url, mapOf("from" to range.from, "to" to range.to))?.let(pane::moveTo) },
            onSetAutoRefresh = pane::setAutoRefresh,
            onDismiss = { isPickingTime = false },
        )
    }
}

class PageMenu(
    val onShare: () -> Unit = {},
    val onCopyLink: () -> Unit = {},
    val onOpenInBrowser: () -> Unit = {},
    val onPin: (() -> Unit)? = null,
    val onToggleMenu: () -> Unit = {},
    val onReload: () -> Unit = {},
)

/** The native controls around a page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageFrame(
    title: String,
    folder: String?,
    timeRange: TimeRange?,
    autoRefresh: String?,
    isDashboard: Boolean,
    isStarred: Boolean?,
    isMenuHidden: Boolean,
    isFullScreen: Boolean,
    offersAssistant: Boolean,
    onClose: () -> Unit,
    onToggleStar: () -> Unit,
    onAskAssistant: () -> Unit,
    onRefresh: () -> Unit,
    onPickTime: () -> Unit,
    onSetFullScreen: (Boolean) -> Unit,
    menu: PageMenu,
    modifier: Modifier = Modifier,
    page: @Composable () -> Unit,
) {
    val window = LocalWindowInfo.current.containerDpSize
    // On a phone held sideways every line counts, and there is room next to the title.
    val isOneLine = isLowWindow() || window.width >= 840.dp
    val timeControls: @Composable RowScope.() -> Unit = { TimeControls(timeRange, autoRefresh, onPickTime, onRefresh) }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = if (isFullScreen) WindowInsets.displayCutout.union(WindowInsets.ime) else WindowInsets.safeDrawing,
        topBar = {
            if (!isFullScreen) {
                Surface {
                    Column {
                        TopAppBar(
                            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            subtitle = { if (folder != null) Text(folder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            navigationIcon = {
                                IconButton(onClick = onClose) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                                }
                            },
                            actions = {
                                if (isDashboard && isOneLine) timeControls()
                                if (offersAssistant) {
                                    IconButton(onClick = onAskAssistant) {
                                        Icon(
                                            Icons.Outlined.AutoAwesome, contentDescription = stringResource(R.string.page_ask),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                if (isStarred != null) StarButton(title, isStarred, onToggleStar)
                                MoreMenu(menu, isMenuHidden) { onSetFullScreen(true) }
                            },
                        )
                        if (isDashboard && !isOneLine) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) { timeControls() }
                        }
                    }
                }
            }
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner).imePadding()) {
            page()
            if (isFullScreen) {
                FilledTonalIconButton(
                    onClick = { onSetFullScreen(false) },
                    modifier = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.displayCutout).padding(12.dp),
                ) { Icon(Icons.Rounded.FullscreenExit, contentDescription = stringResource(R.string.page_exit_full_screen)) }
            }
        }
    }
}

@Composable
private fun RowScope.TimeControls(
    range: TimeRange?,
    autoRefresh: String?,
    onPickTime: () -> Unit,
    onRefresh: () -> Unit,
) {
    AssistChip(
        onClick = onPickTime,
        label = {
            Text(
                range?.let { timeRangeLabel(it) } ?: stringResource(R.string.time_title),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = { Icon(Icons.Rounded.Schedule, null, Modifier.size(AssistChipDefaults.IconSize)) },
        trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(AssistChipDefaults.IconSize)) },
        modifier = Modifier.weight(1f, fill = false),
    )
    Spacer(Modifier.size(8.dp))
    if (autoRefresh.isNullOrEmpty()) {
        IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.action_refresh)) }
    } else {
        val interval = intervalLabel(autoRefresh)
        AssistChip(
            onClick = onRefresh,
            label = { Text(interval, maxLines = 1) },
            leadingIcon = {
                Icon(
                    Icons.Rounded.Refresh, contentDescription = stringResource(R.string.time_refresh_every, interval),
                    modifier = Modifier.size(AssistChipDefaults.IconSize),
                )
            },
        )
    }
}

@Composable
private fun MoreMenu(menu: PageMenu, isMenuHidden: Boolean, onFullScreen: () -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    @Composable
    fun Item(icon: ImageVector, label: Int, action: () -> Unit) = DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        onClick = {
            isOpen = false
            action()
        },
    )
    Box {
        IconButton(onClick = { isOpen = true }) {
            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            Item(Icons.Rounded.Share, R.string.page_share, menu.onShare)
            Item(Icons.Rounded.ContentCopy, R.string.page_copy_link, menu.onCopyLink)
            Item(Icons.Rounded.OpenInBrowser, R.string.action_open_in_browser, menu.onOpenInBrowser)
            HorizontalDivider()
            Item(Icons.Rounded.Fullscreen, R.string.page_full_screen, onFullScreen)
            if (isMenuHidden) {
                Item(Icons.Rounded.Menu, R.string.page_show_menu, menu.onToggleMenu)
            } else {
                Item(Icons.AutoMirrored.Rounded.MenuOpen, R.string.page_hide_menu, menu.onToggleMenu)
            }
            Item(Icons.Rounded.Refresh, R.string.action_reload, menu.onReload)
            menu.onPin?.let { Item(Icons.AutoMirrored.Rounded.AddToHomeScreen, R.string.page_pin, it) }
        }
    }
}

@Composable
private fun HideSystemBars() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}
