package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.ui.components.StarButton

/** One line of the overflow menu. */
internal class MenuEntry(val icon: ImageVector, val label: Int, val run: () -> Unit)

/** The title line. [controls] stand in it when there's room or no height to spare, else below it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DashboardBar(
    title: String, folder: String?, isStarred: Boolean?, isOneLine: Boolean, actions: DashboardActions, menu: List<List<MenuEntry>>,
    controls: (@Composable RowScope.() -> Unit)?,
) {
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    Column {
        TopAppBar(
            title = { BarTitle(title, folder) },
            navigationIcon = { BackButton(actions.onClose) },
            actions = {
                if (isOneLine) controls?.invoke(this)
                actions.onAskAssistant?.let { ask -> AskButton { ask(null) } }
                if (isStarred != null) StarButton(title, isStarred, actions.onToggleStar)
                OverflowMenu(menu)
            },
            windowInsets = sides,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        )
        if (!isOneLine && controls != null) {
            Row(
                Modifier.fillMaxWidth().windowInsetsPadding(sides).padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                controls()
            }
        }
    }
}

/**
 * Names of dashboards are often long, and differ at the end. So a long one gets smaller first, and then takes the line of its [folder].
 * Whatever is [important] keeps its line.
 */
@Composable
internal fun BarTitle(title: String, folder: String?, important: Boolean = false) = BoxWithConstraints {
    val style = MaterialTheme.typography.titleLarge
    val measurer = rememberTextMeasurer()
    val room = constraints.maxWidth
    val fits = remember(title, room, style, measurer) {
        measurer.measure(title, style.copy(fontSize = SMALL_TITLE), softWrap = false, maxLines = 1).size.width <= room
    }
    val isOneLine = folder != null && (fits || important)
    Column {
        Text(
            title.isolated(), Modifier.semantics { heading() }, overflow = TextOverflow.Ellipsis, maxLines = if (isOneLine) 1 else 2,
            autoSize = TextAutoSize.StepBased(if (fits) SMALL_TITLE else 14.sp, if (fits) style.fontSize else SMALL_TITLE, 1.sp),
            // Two lines have to fit into the bar.
            style = if (isOneLine) style else style.copy(lineHeight = TextUnit.Unspecified),
        )
        if (isOneLine) Text(
            folder.isolated(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

private val SMALL_TITLE = 18.sp

@Composable
internal fun BackButton(onClick: () -> Unit) = IconButton(onClick = onClick) {
    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
}

@Composable
internal fun AskButton(onClick: () -> Unit) = IconButton(onClick = onClick) {
    Icon(Icons.Outlined.AutoAwesome, contentDescription = stringResource(R.string.page_ask), tint = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun OverflowMenu(groups: List<List<MenuEntry>>) {
    var isOpen by remember { mutableStateOf(false) }
    val shown = groups.filter { it.isNotEmpty() }
    Box {
        IconButton(onClick = { isOpen = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more)) }
        DropdownMenuPopup(isOpen, onDismissRequest = { isOpen = false }) {
            shown.forEachIndexed { i, group ->
                DropdownMenuGroup(
                    MenuDefaults.groupShape(i, shown.size),
                    Modifier.padding(bottom = if (i < shown.lastIndex) MenuDefaults.GroupSpacing else 0.dp),
                ) {
                    group.forEachIndexed { n, entry ->
                        DropdownMenuItem(
                            onClick = {
                                isOpen = false
                                entry.run()
                            },
                            text = { Text(stringResource(entry.label)) },
                            shape = MenuDefaults.itemShape(n, group.size).shape,
                            leadingIcon = { Icon(entry.icon, contentDescription = null) },
                        )
                    }
                }
            }
        }
    }
}

/** What the dashboard's menu offers. [allClosed] is null when it has no rows to open or close. */
internal fun dashboardMenu(
    actions: DashboardActions, hasDashboard: Boolean, allClosed: Boolean?, hasAnnotations: Boolean, hasDetails: Boolean, showsZoomOut: Boolean,
    onZoomOut: () -> Unit, onCollapseAll: (Boolean) -> Unit, onFullScreen: () -> Unit, onReload: () -> Unit, show: (Sheet) -> Unit,
): List<List<MenuEntry>> = listOf(
    listOfNotNull(
        MenuEntry(Icons.Rounded.Fullscreen, R.string.page_full_screen, onFullScreen).takeIf { hasDashboard },
        MenuEntry(Icons.Rounded.ZoomOut, R.string.dash_shell_zoom_out, onZoomOut).takeIf { showsZoomOut },
        when (allClosed) {
            null -> null
            true -> MenuEntry(Icons.Rounded.UnfoldMore, R.string.dash_shell_open_rows) { onCollapseAll(false) }
            false -> MenuEntry(Icons.Rounded.UnfoldLess, R.string.dash_shell_close_rows) { onCollapseAll(true) }
        },
        MenuEntry(Icons.Rounded.Bookmarks, R.string.dash_shell_annotations) { show(Sheet.Annotations) }.takeIf { hasAnnotations },
        MenuEntry(Icons.Outlined.Info, R.string.dash_shell_about) { show(Sheet.About) }.takeIf { hasDetails },
        MenuEntry(Icons.Rounded.Refresh, R.string.dash_shell_reload, onReload),
    ),
    listOfNotNull(
        MenuEntry(Icons.Rounded.Share, R.string.page_share) { actions.onShare(null) },
        MenuEntry(Icons.Rounded.ContentCopy, R.string.page_copy_link) { actions.onCopyLink(null) },
        actions.onPin?.let { MenuEntry(Icons.AutoMirrored.Rounded.AddToHomeScreen, R.string.page_pin, it) },
        MenuEntry(Icons.Rounded.OpenInBrowser, R.string.action_open_in_browser) { actions.onOpenInBrowser(null) },
        MenuEntry(Icons.Rounded.Language, R.string.dash_shell_open_web) { actions.onOpenWebPage(null) },
    ),
)
