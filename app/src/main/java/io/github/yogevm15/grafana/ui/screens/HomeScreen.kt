package io.github.yogevm15.grafana.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.data.FiringAlert
import io.github.yogevm15.grafana.data.RecentDashboard
import io.github.yogevm15.grafana.ui.AppState
import io.github.yogevm15.grafana.ui.components.DashboardRow
import io.github.yogevm15.grafana.ui.components.RowIcon
import io.github.yogevm15.grafana.ui.components.ScreenBar
import io.github.yogevm15.grafana.ui.components.SectionHeader
import io.github.yogevm15.grafana.ui.components.SkeletonRows
import io.github.yogevm15.grafana.ui.components.StaleBanner
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.ownDirection
import io.github.yogevm15.grafana.ui.components.problemText
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes
import io.github.yogevm15.grafana.ui.components.screenBarBehavior
import io.github.yogevm15.grafana.ui.components.timeAgo
import io.github.yogevm15.grafana.ui.components.topAnchor
import java.text.Collator

private const val MAX_STARRED = 8
private const val MAX_RECENT = 6
private const val MAX_ALERTS = 4

class HomeActions(
    val onRefresh: () -> Unit = {},
    val onOpenDashboard: (uid: String, title: String) -> Unit = { _, _ -> },
    val onOpenPage: (path: String) -> Unit = {},
    val onOpenAlerts: () -> Unit = {},
    val onToggleStar: (uid: String) -> Unit = {},
    val onAsk: (prompt: String) -> Unit = {},
    val onBrowse: () -> Unit = {},
    val onBrowseStarred: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: AppState,
    actions: HomeActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    gridState: LazyGridState = rememberLazyGridState(),
) {
    val scrollBehavior = screenBarBehavior()
    Scaffold(
        modifier = modifier.fillMaxSize().consumeWindowInsets(contentPadding).nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            ScreenBar(
                stringResource(R.string.home_hello, state.user?.displayName.orEmpty().trim().substringBefore(' ')), scrollBehavior,
                subtitle = state.urls?.label,
                actions = { RefreshMenu(actions.onRefresh) },
            )
        },
    ) { inner ->
        RefreshBox(state.isRefreshing, actions.onRefresh, Modifier.fillMaxSize().padding(top = inner.calculateTopPadding())) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val isWide = maxWidth >= 720.dp
                val hasLargeText = LocalDensity.current.fontScale >= 1.3f
                val columns = if (isWide) 4 else 2
                val rowSpan: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(2) }
                val cardSpan: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(if (hasLargeText) 2 else 1) }
                val direction = LocalLayoutDirection.current
                val rowSpacing = if (isWide) 8.dp else ListItemDefaults.SegmentedGap
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp + inner.calculateStartPadding(direction),
                        end = 16.dp + inner.calculateEndPadding(direction),
                        top = (4.dp - rowSpacing).coerceAtLeast(0.dp),
                        bottom = 24.dp + inner.calculateBottomPadding() + contentPadding.calculateBottomPadding(),
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(rowSpacing),
                ) {
                    topAnchor()
                    val rowColumns = columns / 2
                    val problem = state.refreshProblem
                    if (problem != null && state.library != null) {
                        fullWidth("stale") { StaleBanner(problem, actions.onRefresh, Modifier.padding(bottom = 12.dp)) }
                    }
                    if (state.offersAssistant) {
                        fullWidth("ask") { AskBox(actions.onAsk, Modifier.padding(bottom = 4.dp)) }
                    }
                    val firing = state.firing.orEmpty()
                    when {
                        firing.isNotEmpty() -> alerts(firing, state.offersAssistant, rowColumns, rowSpan, actions)
                        // That nothing fires is only worth saying when it is known now.
                        state.isQuiet -> noAlerts(R.string.home_no_alerts, isKnown = true, actions)
                        state.areAlertsMissing -> noAlerts(R.string.home_alerts_missing, isKnown = false, actions)
                    }
                    content(state, rowColumns, rowSpan, cardSpan, actions)
                }
            }
        }
    }
}

private fun LazyGridScope.fullWidth(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

private fun LazyGridScope.noAlerts(text: Int, isKnown: Boolean, actions: HomeActions) = fullWidth("no-alerts") {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (isKnown) Icons.Rounded.CheckCircle else Icons.Outlined.Info, contentDescription = null,
            tint = if (isKnown) colors.tertiary else colors.onSurfaceVariant,
        )
        Text(stringResource(text), Modifier.weight(1f), colors.onSurfaceVariant)
        TextButton(onClick = actions.onOpenAlerts) { Text(stringResource(R.string.alerts_list_see_all)) }
    }
}

private fun LazyGridScope.alerts(
    alerts: List<FiringAlert>,
    offersAssistant: Boolean,
    columns: Int,
    span: LazyGridItemSpanScope.() -> GridItemSpan,
    actions: HomeActions,
) {
    fullWidth("alerts-header") {
        SectionHeader(
            stringResource(R.string.home_alerts),
            actionLabel = stringResource(R.string.alerts_list_see_all),
            onAction = actions.onOpenAlerts,
        )
    }
    val shown = alerts.take(MAX_ALERTS)
    itemsIndexed(shown, key = { index, alert -> "alert-$index-${alert.name}" }, span = { _, _ -> span() }, contentType = { _, _ -> "alert" }) { index, alert ->
        AlertRow(alert, offersAssistant, index, shown.size, columns, actions, Modifier.animateItem())
    }
}

@Composable
private fun AlertRow(
    alert: FiringAlert,
    offersAssistant: Boolean,
    index: Int,
    count: Int,
    columns: Int,
    actions: HomeActions,
    modifier: Modifier = Modifier,
) {
    val details = joinDetails(
        alert.since?.let { timeAgo(it) },
        if (alert.count > 1) pluralStringResource(R.plurals.alert_instances, alert.count, alert.count) else null,
        alert.source,
        alert.summary ?: alert.folder,
    )
    val prompt = stringResource(R.string.home_ask_why_prompt, alert.name)
    SegmentedListItem(
        onClick = { alert.path?.let(actions.onOpenPage) },
        shapes = rowShapes(index, count, columns),
        colors = rowColors(),
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = {
            RowIcon(
                Icons.Rounded.NotificationsActive,
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
            )
        },
        supportingContent = { Text(details, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = if (offersAssistant) {
            {
                IconButton(onClick = { actions.onAsk(prompt) }) {
                    Icon(
                        Icons.Outlined.AutoAwesome,
                        contentDescription = stringResource(R.string.home_ask_why_named, alert.name),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        } else {
            null
        },
    ) {
        Text(ownDirection(alert.name), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private fun LazyGridScope.content(
    state: AppState,
    columns: Int,
    rowSpan: LazyGridItemSpanScope.() -> GridItemSpan,
    cardSpan: LazyGridItemSpanScope.() -> GridItemSpan,
    actions: HomeActions,
) {
    val library = state.library
    if (library == null) {
        fullWidth("loading") {
            val problem = state.refreshProblem
            if (problem == null) {
                SkeletonRows(6, Modifier.padding(top = 12.dp))
            } else {
                StateMessage(
                    Icons.Rounded.CloudOff, stringResource(R.string.offline_title), text = problemText(problem), isError = true,
                    action = StateAction(stringResource(R.string.action_retry), actions.onRefresh),
                )
            }
        }
        return
    }
    val starred = library.dashboards.filter { it.isStarred }.sortedWith(compareBy(Collator.getInstance()) { it.title })
    val recents = state.recents.take(MAX_RECENT)
    if (starred.isEmpty() && recents.isEmpty()) {
        fullWidth("empty") {
            StateMessage(
                Icons.Outlined.StarOutline,
                stringResource(R.string.home_empty_title),
                text = stringResource(R.string.home_empty_text),
                action = StateAction(stringResource(R.string.home_empty_action), actions.onBrowse),
            )
        }
        return
    }
    if (starred.isNotEmpty()) {
        fullWidth("starred-header") {
            SectionHeader(
                stringResource(R.string.home_starred),
                actionLabel = stringResource(R.string.action_show_all).takeIf { starred.size > MAX_STARRED },
                onAction = actions.onBrowseStarred,
            )
        }
        itemsIndexed(starred.take(MAX_STARRED), key = { _, d -> "star-${d.uid}" }, span = { _, _ -> cardSpan() }, contentType = { _, _ -> "card" }) { _, dashboard ->
            StarredCard(dashboard, { actions.onOpenDashboard(dashboard.uid, dashboard.title) }, Modifier.padding(bottom = if (columns == 1) 6.dp else 0.dp).animateItem())
        }
    }
    if (recents.isNotEmpty()) {
        fullWidth("recent-header") { SectionHeader(stringResource(R.string.home_recent)) }
        itemsIndexed(recents, key = { _, d -> "recent-${d.uid}" }, span = { _, _ -> rowSpan() }, contentType = { _, _ -> "row" }) { index, recent ->
            RecentRow(recent, library.dashboards.firstOrNull { it.uid == recent.uid }, index, recents.size, columns, actions, Modifier.animateItem())
        }
    }
}

@Composable
private fun RecentRow(
    recent: RecentDashboard,
    dashboard: DashboardSummary?,
    index: Int,
    count: Int,
    columns: Int,
    actions: HomeActions,
    modifier: Modifier = Modifier,
) {
    DashboardRow(
        title = dashboard?.title ?: recent.title,
        details = joinDetails(timeAgo(recent.openedAt), if (dashboard != null) dashboard.folderTitle else recent.folderTitle),
        shapes = rowShapes(index, count, columns),
        onOpen = { actions.onOpenDashboard(recent.uid, recent.title) },
        isStarred = dashboard?.isStarred,
        onToggleStar = { actions.onToggleStar(recent.uid) },
        modifier = modifier,
    )
}

@Composable
private fun StarredCard(dashboard: DashboardSummary, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.largeIncreased,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 132.dp).padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Icon(Icons.Rounded.SpaceDashboard, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.size(12.dp))
            Column {
                Text(ownDirection(dashboard.title), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                dashboard.folderTitle?.let {
                    Text(ownDirection(it), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** A question typed here goes straight to the assistant. */
@Composable
private fun AskBox(onAsk: (String) -> Unit, modifier: Modifier = Modifier) {
    val text = rememberTextFieldState()
    val focus = LocalFocusManager.current
    val canSend by remember { derivedStateOf { text.text.isNotBlank() } }
    fun send() {
        val prompt = text.text.toString().trim()
        if (prompt.isEmpty()) return
        text.clearText()
        focus.clearFocus()
        onAsk(prompt)
    }
    TextField(
        state = text,
        modifier = modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.home_ask_hint)) },
        leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        trailingIcon = {
            FilledIconButton(
                onClick = ::send,
                enabled = canSend,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.padding(end = 4.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = stringResource(R.string.home_ask_send))
            }
        },
        lineLimits = TextFieldLineLimits.MultiLine(1, 4),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        onKeyboardAction = { send() },
        shape = MaterialTheme.shapes.extraLarge,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}
