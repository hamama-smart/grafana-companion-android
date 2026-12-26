package io.github.yogevm15.grafana.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.data.BrowseSort
import io.github.yogevm15.grafana.data.FolderEntry
import io.github.yogevm15.grafana.ui.AppState
import io.github.yogevm15.grafana.ui.BrowseState
import io.github.yogevm15.grafana.ui.components.DashboardRow
import io.github.yogevm15.grafana.ui.components.RowIcon
import io.github.yogevm15.grafana.ui.components.ScreenBar
import io.github.yogevm15.grafana.ui.components.SectionHeader
import io.github.yogevm15.grafana.ui.components.SkeletonRows
import io.github.yogevm15.grafana.ui.components.StaleBanner
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.problemText
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes
import io.github.yogevm15.grafana.ui.components.screenBarBehavior
import io.github.yogevm15.grafana.ui.components.topAnchor
import io.github.yogevm15.grafana.ui.nav.Motion

class BrowseActions(
    val onRefresh: () -> Unit = {},
    val onOpenDashboard: (uid: String, title: String) -> Unit = { _, _ -> },
    val onOpenFolder: (uid: String?) -> Unit = {},
    val onToggleStar: (uid: String) -> Unit = {},
    val onSetTags: (Set<String>) -> Unit = {},
    val onSetStarredOnly: (Boolean) -> Unit = {},
    val onSetSort: (BrowseSort) -> Unit = {},
    val onClearFilters: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(
    state: AppState,
    browse: BrowseState,
    searchText: TextFieldState,
    actions: BrowseActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val filter = browse.filter
    val trail = browse.index?.trail(filter.folderUid).orEmpty()
    val folder = trail.lastOrNull()
    val goUp = { actions.onOpenFolder(trail.getOrNull(trail.size - 2)?.uid) }
    BackHandler(enabled = folder != null) { goUp() }
    BackHandler(enabled = filter.isSearching) { actions.onClearFilters() }

    val scrollBehavior = screenBarBehavior()
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    Scaffold(
        modifier = modifier.fillMaxSize().consumeWindowInsets(contentPadding).nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            ScreenBar(
                folder?.title ?: stringResource(R.string.tab_browse), scrollBehavior,
                subtitle = trail.dropLast(1).joinToString(" / ") { it.title }.ifEmpty { null },
                navigationIcon = {
                    if (folder != null) {
                        IconButton(onClick = goUp) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
                actions = { RefreshMenu(actions.onRefresh) },
            )
        },
    ) { inner ->
        val direction = LocalLayoutDirection.current
        val sidePadding = PaddingValues(
            start = 16.dp + inner.calculateStartPadding(direction),
            end = 16.dp + inner.calculateEndPadding(direction),
        )
        Column(Modifier.fillMaxSize().padding(top = inner.calculateTopPadding()).consumeWindowInsets(sides)) {
            SearchField(searchText, folder?.title, Modifier.padding(sidePadding).padding(bottom = 4.dp))
            RefreshBox(state.isRefreshing, actions.onRefresh, Modifier.fillMaxSize()) {
                val folderStates = rememberSaveableStateHolder()
                AnimatedContent(
                    targetState = trail.size to folder?.uid,
                    transitionSpec = {
                        if (targetState.first >= initialState.first) Motion.forward(direction) else Motion.backward(direction)
                    },
                    // A folder that moves to another depth is still the same one.
                    contentKey = { it.second },
                    label = "folder",
                ) { (_, folderUid) ->
                    folderStates.SaveableStateProvider(folderUid ?: "root") {
                        // The folder that is leaving keeps its rows until it is out of sight.
                        val shown = remember { mutableStateOf(browse) }
                        if (folderUid == folder?.uid) shown.value = browse
                        Results(
                            state, shown.value, actions,
                            PaddingValues(
                                start = sidePadding.calculateStartPadding(direction),
                                end = sidePadding.calculateEndPadding(direction),
                                bottom = 24.dp + inner.calculateBottomPadding() + contentPadding.calculateBottomPadding(),
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchField(text: TextFieldState, folder: String?, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    TextField(
        state = text,
        modifier = modifier.fillMaxWidth(),
        placeholder = {
            Text(
                if (folder == null) stringResource(R.string.browse_search) else stringResource(R.string.browse_search_folder, folder),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = if (text.text.isEmpty()) {
            null
        } else {
            {
                IconButton(onClick = { text.clearText() }) {
                    Icon(Icons.Rounded.Clear, contentDescription = stringResource(R.string.browse_clear))
                }
            }
        },
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        onKeyboardAction = { focus.clearFocus() },
        shape = MaterialTheme.shapes.extraLarge,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun Results(state: AppState, browse: BrowseState, actions: BrowseActions, padding: PaddingValues) {
    val gridState = rememberLazyGridState()
    val focus = LocalFocusManager.current
    LaunchedEffect(gridState.isScrollInProgress) {
        if (gridState.isScrollInProgress) focus.clearFocus()
    }
    val filter = browse.filter
    // New words mean new results, best first.
    var lastQuery by rememberSaveable { mutableStateOf(filter.query) }
    LaunchedEffect(filter.query) {
        if (filter.query != lastQuery) gridState.scrollToItem(0)
        lastQuery = filter.query
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = if (maxWidth >= 720.dp) 2 else 1
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(if (columns == 1) ListItemDefaults.SegmentedGap else 8.dp),
        ) {
            topAnchor()
            val problem = state.refreshProblem
            if (problem != null && state.library != null) {
                fullWidth("stale") { StaleBanner(problem, actions.onRefresh, Modifier.padding(top = 8.dp)) }
            }
            fullWidth("filters") { FilterRow(browse, actions) }
            val result = browse.result
            when {
                result == null && problem != null && state.library == null -> fullWidth("problem") {
                    StateMessage(
                        Icons.Rounded.CloudOff, stringResource(R.string.offline_title), text = problemText(problem), isError = true,
                        action = StateAction(stringResource(R.string.action_retry), actions.onRefresh),
                    )
                }
                result == null -> fullWidth("loading") { SkeletonRows(8, Modifier.padding(top = 8.dp)) }
                result.folders.isEmpty() && result.dashboards.isEmpty() -> fullWidth("empty") { Empty(browse, actions) }
                else -> {
                    if (result.folders.isNotEmpty()) {
                        fullWidth("folders-header") { SectionHeader(stringResource(R.string.browse_folders)) }
                        itemsIndexed(result.folders, key = { _, f -> "folder-${f.folder.uid}" }, contentType = { _, _ -> "folder" }) { index, entry ->
                            FolderRow(entry, index, result.folders.size, columns, {
                                actions.onClearFilters()
                                actions.onOpenFolder(entry.folder.uid)
                            }, Modifier.animateItem())
                        }
                    }
                    if (result.dashboards.isNotEmpty()) {
                        fullWidth("dashboards-header") { SectionHeader(stringResource(R.string.browse_dashboards)) }
                        itemsIndexed(result.dashboards, key = { _, d -> d.uid }, contentType = { _, _ -> "dashboard" }) { index, dashboard ->
                            DashboardRow(
                                title = dashboard.title,
                                details = joinDetails(
                                    if (filter.isSearching) browse.index?.folderPath(dashboard.folderUid) ?: dashboard.folderTitle else null,
                                    dashboard.tags.take(3).joinToString(", ").ifEmpty { null },
                                ),
                                shapes = rowShapes(index, result.dashboards.size, columns),
                                onOpen = { actions.onOpenDashboard(dashboard.uid, dashboard.title) },
                                isStarred = dashboard.isStarred,
                                onToggleStar = { actions.onToggleStar(dashboard.uid) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun LazyGridScope.fullWidth(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

@Composable
private fun Empty(browse: BrowseState, actions: BrowseActions) {
    when {
        browse.filter.isSearching -> StateMessage(
            Icons.Outlined.SearchOff, stringResource(R.string.browse_no_match_title), text = stringResource(R.string.browse_no_match_text),
            action = StateAction(stringResource(R.string.action_clear_filters), actions.onClearFilters),
        )
        browse.index?.trail(browse.filter.folderUid).isNullOrEmpty() -> StateMessage(
            Icons.Rounded.SpaceDashboard, stringResource(R.string.browse_empty_title), text = stringResource(R.string.browse_empty_text),
            action = StateAction(stringResource(R.string.action_refresh), actions.onRefresh),
        )
        else -> StateMessage(Icons.Outlined.FolderOpen, stringResource(R.string.browse_empty_folder))
    }
}

@Composable
private fun FolderRow(entry: FolderEntry, index: Int, count: Int, columns: Int, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val size = pluralStringResource(R.plurals.dashboard_count, entry.dashboardCount, entry.dashboardCount)
    SegmentedListItem(
        onClick = onOpen,
        shapes = rowShapes(index, count, columns),
        colors = rowColors(),
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = {
            RowIcon(
                Icons.Rounded.Folder,
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        },
        supportingContent = {
            Text(joinDetails(entry.location, size), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
    ) {
        Text(entry.folder.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun FilterRow(browse: BrowseState, actions: BrowseActions) {
    val filter = browse.filter
    var isPickingTags by remember { mutableStateOf(false) }
    var isSorting by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = filter.starredOnly,
            onClick = { actions.onSetStarredOnly(!filter.starredOnly) },
            label = { Text(stringResource(R.string.browse_starred)) },
            leadingIcon = {
                Icon(if (filter.starredOnly) Icons.Rounded.Check else Icons.Outlined.StarOutline, null, Modifier.size(FilterChipDefaults.IconSize))
            },
        )
        if (browse.index?.tags?.isNotEmpty() == true) {
            FilterChip(
                selected = filter.tags.isNotEmpty(),
                onClick = { isPickingTags = true },
                label = { Text(if (filter.tags.isEmpty()) stringResource(R.string.browse_tags) else filter.tags.joinToString(", ")) },
                trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(FilterChipDefaults.IconSize)) },
            )
        }
        Box {
            AssistChip(
                onClick = { isSorting = true },
                label = { Text(stringResource(if (filter.sort == BrowseSort.NAME) R.string.browse_sort else sortLabel(filter.sort))) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, null, Modifier.size(AssistChipDefaults.IconSize)) },
            )
            DropdownMenu(expanded = isSorting, onDismissRequest = { isSorting = false }) {
                BrowseSort.entries.forEach { sort ->
                    DropdownMenuItem(
                        text = { Text(stringResource(sortLabel(sort))) },
                        trailingIcon = if (sort == filter.sort) {
                            { Icon(Icons.Rounded.Check, contentDescription = null) }
                        } else {
                            null
                        },
                        onClick = {
                            isSorting = false
                            actions.onSetSort(sort)
                        },
                    )
                }
            }
        }
    }
    if (isPickingTags) TagSheet(browse.index?.tags.orEmpty(), filter.tags, actions.onSetTags) { isPickingTags = false }
}

private fun sortLabel(sort: BrowseSort) = when (sort) {
    BrowseSort.NAME -> R.string.browse_sort_name
    BrowseSort.NAME_REVERSED -> R.string.browse_sort_name_reversed
    BrowseSort.RECENT -> R.string.browse_sort_recent
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagSheet(tags: List<Pair<String, Int>>, selected: Set<String>, onSelect: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) { TagPicker(tags, selected, onSelect) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TagPicker(tags: List<Pair<String, Int>>, selected: Set<String>, onSelect: (Set<String>) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.browse_tags), style = MaterialTheme.typography.titleLargeEmphasized,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            TextButton(onClick = { onSelect(emptySet()) }, enabled = selected.isNotEmpty()) {
                Text(stringResource(R.string.action_clear_filters))
            }
        }
        Spacer(Modifier.size(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tags.forEach { (tag, count) ->
                FilterChip(
                    selected = tag in selected,
                    onClick = { onSelect(if (tag in selected) selected - tag else selected + tag) },
                    label = { Text("$tag  $count") },
                    leadingIcon = if (tag in selected) {
                        { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}
