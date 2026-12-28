package io.github.yogevm15.grafana.alerts.ui.list

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.AlertActions
import io.github.yogevm15.grafana.alerts.AlertsController
import io.github.yogevm15.grafana.alerts.AlertsProblem
import io.github.yogevm15.grafana.alerts.AlertsState
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.RuleSource
import io.github.yogevm15.grafana.alerts.SilenceDone
import io.github.yogevm15.grafana.alerts.SilenceSheet
import io.github.yogevm15.grafana.alerts.ui.LocalAlertClock
import io.github.yogevm15.grafana.alerts.ui.OldDataBanner
import io.github.yogevm15.grafana.alerts.ui.rememberNow
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.ui.components.ScreenBar
import io.github.yogevm15.grafana.ui.components.SearchField
import io.github.yogevm15.grafana.ui.components.SkeletonRows
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.screenBarBehavior
import io.github.yogevm15.grafana.ui.components.timeAgo
import io.github.yogevm15.grafana.ui.components.topAnchor
import io.github.yogevm15.grafana.ui.screens.RefreshBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RuleListScreen(
    controller: AlertsController, actions: AlertActions, initialSearch: String, selected: RuleId?, modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val start = remember(initialSearch) { RuleFilter.ofSearch(initialSearch) }
    val text = rememberTextFieldState(start.second)
    var filter by rememberSaveable(stateSaver = Saver({ it.toJson() }, RuleFilter::fromJson)) { mutableStateOf(start.first) }
    var collapsed by rememberSaveable(stateSaver = Saver({ ArrayList(it) }, { it: ArrayList<String> -> it.toSet() })) { mutableStateOf(emptySet<String>()) }
    val list = rememberRuleList(state.rules, filter, text)
    val isSearching = text.text.isNotBlank()
    val clear = {
        text.clearText()
        filter = filter.cleared()
    }
    // Next to an open rule, Back is about that rule.
    BackHandler(enabled = selected == null && (text.text.toString() != start.second || filter.copy(sort = start.first.sort) != start.first)) {
        text.setTextAndPlaceCursorAtEnd(start.second)
        filter = start.first.copy(sort = filter.sort)
    }
    val snackbars = remember { SnackbarHostState() }
    var silencing by remember { mutableStateOf<Rule?>(null) }
    var isFiltering by rememberSaveable { mutableStateOf(false) }

    val scrollBehavior = screenBarBehavior()
    Scaffold(
        modifier = modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            ScreenBar(
                stringResource(R.string.alerts_list_title), scrollBehavior,
                subtitle = state.rules?.takeIf { it.isNotEmpty() }?.let {
                    joinDetails(pluralStringResource(R.plurals.alerts_list_rules, it.size, it.size), if (state.loadedAt > 0) timeAgo(state.loadedAt, LocalAlertClock.current) else null)
                },
                navigationIcon = {
                    IconButton(onClick = actions.onClose) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    if (list != null && list.total > 0) {
                        FilterButton(filter.sheetCount) { isFiltering = true }
                        SortButton(filter.sort) { filter = filter.copy(sort = it) }
                    }
                    val folders = list?.sections?.filter { it.folder != null }?.map { it.key }.orEmpty()
                    MoreMenu(
                        onRefresh = controller::refresh,
                        onOpenWebPage = { actions.onOpenWebPage(null) },
                        areCollapsed = folders.isNotEmpty() && collapsed.containsAll(folders),
                        onCollapse = if (folders.size < 2 || isSearching) null else { all -> collapsed = if (all) folders.toSet() else emptySet() },
                    )
                },
            )
        },
    ) { inner ->
        val direction = LocalLayoutDirection.current
        val sides = PaddingValues(start = 16.dp + inner.calculateStartPadding(direction), end = 16.dp + inner.calculateEndPadding(direction))
        Column(
            Modifier.fillMaxSize().padding(top = inner.calculateTopPadding())
                .consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            if (list != null && list.total > 0) {
                SearchField(text, stringResource(R.string.alerts_list_search), Modifier.padding(sides).padding(bottom = 4.dp))
            }
            RefreshBox(state.isRefreshing, controller::refresh, Modifier.fillMaxSize()) {
                Rules(
                    state, list, filter, isSearching, collapsed, selected, actions,
                    PaddingValues(
                        start = sides.calculateStartPadding(direction), end = sides.calculateEndPadding(direction),
                        bottom = 24.dp + inner.calculateBottomPadding(),
                    ),
                    onFilter = { filter = it }, onToggle = { collapsed = if (it in collapsed) collapsed - it else collapsed + it },
                    onClear = clear, onRefresh = controller::refresh, onSilence = { silencing = it },
                )
            }
        }
    }
    if (isFiltering && list != null) FilterSheet(filter, list.choices, { filter = it }) { isFiltering = false }
    val confirm = rememberConfirm(snackbars)
    silencing?.let { SilenceSheet(controller, it, null, null, { silencing = null }, confirm) }
}

/** Tells that a silence was made, and offers to take it back. */
@Composable
private fun rememberConfirm(snackbars: SnackbarHostState): (SilenceDone) -> Unit {
    val scope = rememberCoroutineScope()
    val resources by rememberUpdatedState(LocalResources.current)
    return remember(snackbars, scope) {
        { done ->
            scope.launch {
                snackbars.currentSnackbarData?.dismiss()
                val action = resources.getString(R.string.alert_rule_undo).takeIf { done.undo != null }
                val answer = snackbars.showSnackbar(done.message, action, duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long)
                val problem = if (answer == SnackbarResult.ActionPerformed) done.undo?.invoke() else null
                when (problem) {
                    null -> Unit
                    AlertsProblem.Offline -> snackbars.showSnackbar(resources.getString(R.string.offline_title))
                    AlertsProblem.NotAllowed -> snackbars.showSnackbar(resources.getString(R.string.alert_rule_not_allowed))
                    is AlertsProblem.Failed -> snackbars.showSnackbar(problem.message)
                }
            }
        }
    }
}

/** The arranged rules, null while there are none. Only the first time on the main thread, so that coming back shows the same place at once. */
@Composable
private fun rememberRuleList(rules: List<Rule>?, filter: RuleFilter, text: TextFieldState): RuleList? {
    val latestRules by rememberUpdatedState(rules)
    val latestFilter by rememberUpdatedState(filter)
    var list by remember { mutableStateOf(rules?.let { RuleList.of(it, filter, RuleSearch(text.text.toString())) }) }
    LaunchedEffect(Unit) {
        snapshotFlow { Triple(latestRules, latestFilter, text.text.toString()) }.collectLatest { (rules, filter, typed) ->
            list = rules?.let { withContext(Dispatchers.Default) { RuleList.of(it, filter, RuleSearch(typed)) } }
        }
    }
    return list
}

@Composable
private fun Rules(
    state: AlertsState, list: RuleList?, filter: RuleFilter, isSearching: Boolean, collapsed: Set<String>, selected: RuleId?, actions: AlertActions,
    padding: PaddingValues, onFilter: (RuleFilter) -> Unit, onToggle: (String) -> Unit, onClear: () -> Unit, onRefresh: () -> Unit, onSilence: (Rule) -> Unit,
) {
    val grid = rememberLazyGridState()
    val focus = LocalFocusManager.current
    LaunchedEffect(grid) { snapshotFlow { grid.isScrollInProgress }.collect { if (it) focus.clearFocus() } }
    // Another choice is another list. When the same one is loaded again, it stays where it is.
    val choice by rememberUpdatedState(filter to isSearching)
    LaunchedEffect(grid) { snapshotFlow { choice }.drop(1).collect { grid.scrollToItem(0) } }
    // Only the lines that show it follow the time.
    val now = rememberUpdatedState(rememberNow())
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = if (maxWidth >= 720.dp) 2 else 1
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns), state = grid, modifier = Modifier.fillMaxSize(), contentPadding = padding,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(if (columns == 1) ListItemDefaults.SegmentedGap else 8.dp),
        ) {
            topAnchor()
            val problem = state.problem
            if (list == null) {
                wide("first") { FirstLoad(problem, onRefresh) }
                return@LazyVerticalGrid
            }
            if (problem != null) wide("stale") { Stale(problem, state.loadedAt, onRefresh) }
            if (list.total == 0) {
                if (state.brokenSources.isNotEmpty()) wide("broken") { BrokenSources(state.brokenSources) }
                wide("none") {
                    StateMessage(
                        Icons.Outlined.NotificationsNone, stringResource(R.string.alerts_list_none_title), text = stringResource(R.string.alerts_list_none_text),
                        action = StateAction(stringResource(R.string.action_refresh), onRefresh),
                        secondAction = StateAction(stringResource(R.string.dash_shell_open_web)) { actions.onOpenWebPage(null) },
                    )
                }
                return@LazyVerticalGrid
            }
            wide("states") { StatusChips(list.counts, filter, onFilter) }
            if (state.brokenSources.isNotEmpty()) wide("broken") { BrokenSources(state.brokenSources) }
            if (problem == null && !isSearching && !filter.isActive && filter.sort == RuleSort.WORST && list.sections.firstOrNull()?.key != RuleList.PROBLEMS) {
                wide("quiet") { AllQuiet(list) }
            }
            if (list.shown == 0) wide("nothing") {
                val action = StateAction(stringResource(R.string.action_clear_filters), onClear)
                if (problem == null && !isSearching && filter.cleared().copy(statuses = setOf(RuleStatus.FIRING)) == filter) {
                    StateMessage(Icons.Rounded.Check, stringResource(R.string.alerts_list_quiet_title), text = quietText(list), action = action)
                } else {
                    StateMessage(
                        Icons.Outlined.SearchOff, stringResource(R.string.browse_no_match_title), text = stringResource(R.string.browse_no_match_text),
                        action = action,
                    )
                }
            }
            list.sections.forEach { section ->
                // What was found should show, whatever was collapsed before.
                val canCollapse = section.folder != null && !isSearching
                val isOpen = !canCollapse || section.key !in collapsed
                if (section.key != RuleList.ALL) {
                    stickyHeader(key = "header-${section.key}", contentType = "header") {
                        SectionBar(section, isOpen, if (canCollapse) { { onToggle(section.key) } } else null, Modifier.animateItem())
                    }
                }
                if (isOpen) section.groups.forEach { group ->
                    // A single group is named together with its folder.
                    val hasBar = section.groups.size > 1
                    val isGroupOpen = !hasBar || !canCollapse || group.key !in collapsed
                    if (hasBar) wide("group-${group.key}", "group") {
                        GroupBar(group, isGroupOpen, if (canCollapse) { { onToggle(group.key) } } else null)
                    }
                    if (isGroupOpen) itemsIndexed(group.items, key = { _, item -> item.key }, contentType = { _, _ -> "rule" }) { index, item ->
                        RuleRow(
                            item, index, group.items.size, columns, now, showsFolder = section.folder == null, isSelected = item.rule.id == selected,
                            state.canSilence, actions, onSilence, Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }
}

private fun LazyGridScope.wide(key: String, type: String = key, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = type) { content() }

@Composable
private fun FirstLoad(problem: AlertsProblem?, onRefresh: () -> Unit) {
    val retry = StateAction(stringResource(R.string.action_retry), onRefresh)
    when (problem) {
        null -> SkeletonRows(8, Modifier.padding(top = 12.dp))
        AlertsProblem.NotAllowed -> StateMessage(
            Icons.Rounded.Lock, stringResource(R.string.alerts_list_not_allowed_title), text = stringResource(R.string.alerts_list_not_allowed_text), action = retry,
        )
        AlertsProblem.Offline -> StateMessage(
            Icons.Rounded.CloudOff, stringResource(R.string.offline_title), text = stringResource(R.string.alerts_list_offline_text), isError = true, action = retry,
        )
        is AlertsProblem.Failed -> StateMessage(
            Icons.Rounded.CloudOff, stringResource(R.string.alerts_list_failed_title), text = problem.message, isError = true, action = retry,
        )
    }
}

@Composable
private fun StatusChips(counts: Map<RuleStatus, Int>, filter: RuleFilter, onFilter: (RuleFilter) -> Unit) {
    val shown = RuleStatus.entries.filter { it == RuleStatus.FIRING || it in filter.statuses || (counts[it] ?: 0) > 0 }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        shown.forEach { status ->
            val isSelected = status in filter.statuses
            val look = statusLook(status)
            val name = stringResource(look.label)
            val count = counts[status] ?: 0
            val description = stringResource(R.string.alerts_list_choice, name, count)
            FilterChip(
                selected = isSelected,
                onClick = { onFilter(filter.copy(statuses = if (isSelected) filter.statuses - status else filter.statuses + status)) },
                label = { Text("$name  $count", Modifier.semantics { contentDescription = description }) },
                leadingIcon = {
                    val isLoud = !isSelected && count > 0 && (status == RuleStatus.FIRING || status == RuleStatus.ERROR)
                    Icon(
                        if (isSelected) Icons.Rounded.Check else look.icon, null, Modifier.size(FilterChipDefaults.IconSize),
                        tint = if (isLoud) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
        }
    }
}

/** Stays at the top while the rules of the section scroll by below it. */
@Composable
private fun SectionBar(section: RuleSection, isOpen: Boolean, onToggle: (() -> Unit)?, modifier: Modifier = Modifier) {
    val folder = section.folder
    val source = section.source?.takeUnless { it.isGrafana }?.name
    val only = section.groups.singleOrNull()?.takeIf { folder != null }
    Bar(
        if (folder == null) Icons.Rounded.NotificationsActive else Icons.Rounded.Folder,
        if (folder == null) stringResource(R.string.alerts_list_problems) else folder.ifEmpty { stringResource(R.string.alerts_list_no_folder) },
        joinDetails(source, only?.name?.takeIf { it.isNotEmpty() && it != folder }), section.count, isOpen, onToggle, modifier,
    )
}

@Composable
private fun Bar(
    icon: ImageVector, title: String, details: String, count: Int, isOpen: Boolean, onToggle: (() -> Unit)?, modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val state = stringResource(if (isOpen) R.string.alerts_list_expanded else R.string.alerts_list_collapsed)
    Row(
        modifier.fillMaxWidth().background(colors.surface).clip(MaterialTheme.shapes.medium)
            .then(if (onToggle == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onToggle).semantics { stateDescription = state })
            .heightIn(min = 56.dp).padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(
                title.isolated(), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (details.isNotEmpty()) {
                Text(details, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Count(count)
        if (onToggle != null) Chevron(isOpen)
    }
}

@Composable
private fun Count(count: Int) = Text(
    "$count", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
)

@Composable
private fun Chevron(isOpen: Boolean) {
    val turn by animateFloatAsState(if (isOpen) 180f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "chevron")
    Icon(Icons.Rounded.ExpandMore, contentDescription = null, Modifier.size(20.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun GroupBar(group: RuleGroup, isOpen: Boolean, onToggle: (() -> Unit)?) {
    val state = stringResource(if (isOpen) R.string.alerts_list_expanded else R.string.alerts_list_collapsed)
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .then(if (onToggle == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onToggle).semantics { stateDescription = state })
            .heightIn(min = 48.dp).padding(start = 36.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            group.name.isolated(), Modifier.weight(1f), MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Count(group.items.size)
        if (onToggle != null) Chevron(isOpen)
    }
}

/** Nothing to do. Worth saying in a friendly way. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AllQuiet(list: RuleList) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), MaterialTheme.shapes.extraLarge, colors.tertiaryContainer, colors.onTertiaryContainer,
    ) {
        Row(Modifier.padding(20.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
            Box(Modifier.size(64.dp).clip(MaterialShapes.Sunny.toShape()).background(colors.tertiary), Alignment.Center) {
                Icon(Icons.Rounded.Check, contentDescription = null, Modifier.size(32.dp), tint = colors.onTertiary)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.alerts_list_quiet_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized)
                Text(quietText(list), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun quietText(list: RuleList): String {
    val silenced = list.counts[RuleStatus.SILENCED] ?: 0
    val text = pluralStringResource(R.plurals.alerts_list_quiet_text, list.total, list.total)
    return if (silenced == 0) text else text + " " + pluralStringResource(R.plurals.alerts_list_quiet_silenced, silenced, silenced)
}

@Composable
private fun Stale(problem: AlertsProblem, loadedAt: Long, onRetry: () -> Unit) {
    val day = if (DateUtils.isToday(loadedAt)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
    val time = DateUtils.formatDateTime(LocalContext.current, loadedAt, DateUtils.FORMAT_SHOW_TIME or day)
    OldDataBanner(
        problem, onRetry, Modifier.padding(top = 4.dp, bottom = 4.dp), stringResource(R.string.alerts_list_stale_text, time).takeIf { loadedAt > 0 },
    )
}

/** One quiet line, with the reasons behind a tap: a data source without rules of its own is common. */
@Composable
private fun BrokenSources(sources: List<Pair<RuleSource, String>>) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val state = stringResource(if (isOpen) R.string.alerts_list_expanded else R.string.alerts_list_collapsed)
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) { isOpen = !isOpen }
            .semantics { stateDescription = state }.padding(start = 4.dp, end = 12.dp),
    ) {
        Row(Modifier.heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(Icons.Outlined.Info, contentDescription = null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
            Text(
                sources.singleOrNull()?.let { stringResource(R.string.alerts_list_broken_one, it.first.name.isolated()) }
                    ?: pluralStringResource(R.plurals.alerts_list_broken_many, sources.size, sources.size),
                Modifier.weight(1f), colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
            Chevron(isOpen)
        }
        AnimatedVisibility(isOpen) {
            Column(Modifier.padding(start = 32.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
                sources.forEach { (source, reason) ->
                    Column {
                        if (sources.size > 1) Text(source.name.isolated(), style = MaterialTheme.typography.titleSmall)
                        Text(reason, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterButton(count: Int, onClick: () -> Unit) {
    val label = if (count == 0) stringResource(R.string.alerts_list_filter) else stringResource(R.string.alerts_list_filters_on, count)
    IconButton(onClick = onClick, Modifier.semantics { contentDescription = label }) {
        BadgedBox(badge = { if (count > 0) Badge(containerColor = MaterialTheme.colorScheme.primary) { Text("$count") } }) {
            Icon(Icons.Rounded.Tune, contentDescription = null)
        }
    }
}

@Composable
private fun SortButton(sort: RuleSort, onSort: (RuleSort) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { isOpen = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = stringResource(R.string.alerts_list_sort)) }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            RuleSort.entries.forEach { entry ->
                val label = when (entry) {
                    RuleSort.WORST -> R.string.alerts_list_sort_worst
                    RuleSort.NAME -> R.string.alerts_list_sort_name
                    RuleSort.CHANGED -> R.string.alerts_list_sort_changed
                }
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    trailingIcon = if (entry == sort) {
                        { Icon(Icons.Rounded.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        isOpen = false
                        onSort(entry)
                    },
                )
            }
        }
    }
}

@Composable
private fun MoreMenu(onRefresh: () -> Unit, onOpenWebPage: () -> Unit, areCollapsed: Boolean, onCollapse: ((Boolean) -> Unit)?) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { isOpen = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more)) }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            @Composable
            fun entry(icon: ImageVector, label: Int, run: () -> Unit) = DropdownMenuItem(
                text = { Text(stringResource(label)) }, leadingIcon = { Icon(icon, contentDescription = null) },
                onClick = {
                    isOpen = false
                    run()
                },
            )
            entry(Icons.Rounded.Refresh, R.string.action_refresh, onRefresh)
            if (onCollapse != null) {
                if (areCollapsed) {
                    entry(Icons.Rounded.UnfoldMore, R.string.alerts_list_expand_all) { onCollapse(false) }
                } else {
                    entry(Icons.Rounded.UnfoldLess, R.string.alerts_list_collapse_all) { onCollapse(true) }
                }
            }
            entry(Icons.Outlined.Language, R.string.dash_shell_open_web, onOpenWebPage)
        }
    }
}
