package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.load.PlacedSection
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.dashboard.vars.with
import io.github.yogevm15.grafana.ui.components.rowShapes

/** Lets a card grow into the whole screen and back. */
@OptIn(ExperimentalSharedTransitionApi::class)
internal class Morph(private val shared: SharedTransitionScope, private val visibility: AnimatedVisibilityScope) {
    @Composable
    fun modifier(panel: String, shape: Shape): Modifier = with(shared) {
        val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Rect>()
        Modifier.sharedBounds(
            rememberSharedContentState("panel-$panel"), visibility,
            // The new one covers the old one, which stays that long, or the list would shine through both.
            enter = fadeIn(tween(150)), exit = ExitTransition.None,
            boundsTransform = { _, _ -> spec }, resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds, clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }

    /** For what is inside: it has its final size from the start, and more or less of it is seen. */
    fun Modifier.content(): Modifier = with(shared) { skipToLookaheadSize() }
}

/** All panels, rows and inner tabs of a dashboard. Only what is on the screen or close to it exists. */
@Composable
internal fun PanelList(
    blocks: List<Block>, variables: List<VariableState>, env: PanelEnv, room: Room, list: LazyListState, padding: PaddingValues,
    morph: Morph?, modifier: Modifier = Modifier, banner: (@Composable () -> Unit)? = null,
) {
    val fades = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val moves = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    LazyColumn(modifier.fillMaxSize(), list, padding) {
        if (banner != null) item("banner", "banner") { Box(Modifier.padding(bottom = room.gap).animateItem(fades, moves, fades)) { banner() } }
        blocks.forEachIndexed { i, block ->
            val next = blocks.getOrNull(i + 1)
            val below = when (block) {
                is Block.RowTitle -> if (block.isOpen) 0.dp else if (block.index < block.count - 1) ListItemDefaults.SegmentedGap else room.gap
                is Block.Panels -> if (next is Block.RowTitle && next.isOpen) 4.dp else room.gap
                else -> room.gap
            }
            when (block) {
                is Block.RowTitle -> {
                    val title: @Composable LazyItemScope.() -> Unit = {
                        RowTitle(
                            block, env, isStuck(list, i + if (banner == null) 0 else 1),
                            Modifier.animateItem(fades, moves, fades).padding(bottom = below),
                        )
                    }
                    // The name of a long row stays in sight, and closes it from anywhere.
                    if (block.isOpen && block.depth == 0) stickyHeader(block.key, "row") { title() } else item(block.key, "row") { title() }
                }
                is Block.Panels -> item(block.key, block.cells.singleOrNull()?.placed?.panel?.type ?: "panels") {
                    Panels(block, env, room, list, morph, Modifier.animateItem(fades, moves, fades).padding(bottom = below))
                }
                is Block.TabTitles -> item(block.key, "tabs") {
                    InnerTabs(block, env, Modifier.animateItem(fades, moves, fades).padding(bottom = below))
                }
                is Block.SectionVariables -> item(block.key, "variables") {
                    val names = block.section.variables.map { it.name }
                    ControlChips(
                        variables.filter { it.isLocal && it.name in names }, emptyList(), env.controller, env.show, PaddingValues(0.dp),
                        Modifier.animateItem(fades, moves, fades).padding(bottom = 4.dp),
                    )
                }
            }
        }
    }
}

/** Of a card that only says that there is no data. */
private val EMPTY_HEIGHT = 96.dp

@Composable
private fun Panels(block: Block.Panels, env: PanelEnv, room: Room, list: LazyListState, morph: Morph?, modifier: Modifier) {
    @Composable
    fun Card(cell: Cell, size: Modifier) {
        val isSmall = PANEL_TYPES[cell.placed.panel.type]?.canShareRow == true && (cell.width < 232.dp || cell.height < 180.dp)
        PanelCard(
            cell.placed, env, isSmall, inside = morph?.run { Modifier.content() } ?: Modifier,
            modifier = (morph?.modifier(cell.placed.id, MaterialTheme.shapes.large) ?: Modifier).then(size),
        )
    }
    if (!block.height.isSpecified) return Box(modifier.fillMaxWidth()) { Card(block.cells.first(), Modifier.fillMaxWidth()) }
    val only = block.cells.singleOrNull()
    if (only != null && room.isNarrow && PANEL_TYPES[only.placed.panel.type]?.canShareRow == false) {
        // An empty chart doesn't need the room of a full one.
        val height = if (env.pictures.isNothing(only.placed.id)) minOf(
            EMPTY_HEIGHT * room.fontScale.coerceAtLeast(1f), block.height,
        ) else block.height
        val shown by animateDpAsState(height, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "height")
        val space = if (PANEL_TYPES[only.placed.panel.type]?.shrinks == true) Modifier.heightIn(max = shown) else Modifier.height(shown)
        return Box(modifier.fillMaxWidth()) { Card(only, Modifier.fillMaxWidth().then(space)) }
    }
    // Panels of different heights can make one long block of a whole dashboard. Only a part of it is drawn then.
    val isLong = block.height > 1200.dp
    Box(modifier.fillMaxWidth().height(block.height)) {
        block.cells.forEach { cell ->
            key(cell.placed.id) {
                val space = Modifier.offset(cell.x, cell.y).size(cell.width, cell.height)
                if (!isLong || isNear(block.key, cell, list)) Card(cell, space)
                else Surface(space, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {}
            }
        }
    }
}

@Composable
private fun isNear(block: String, cell: Cell, list: LazyListState): Boolean {
    val density = LocalDensity.current
    val isNear by remember(block, cell, list, density) {
        val top = with(density) { cell.y.toPx() }
        val bottom = top + with(density) { cell.height.toPx() }
        derivedStateOf {
            val info = list.layoutInfo
            val screen = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            val start = info.visibleItemsInfo.firstOrNull { it.key == block }?.offset?.toFloat() ?: screen
            start + top < info.viewportEndOffset + screen / 2 && start + bottom > info.viewportStartOffset - screen / 2
        }
    }
    return isNear
}

@Composable
internal fun sectionTitle(section: PlacedSection, env: PanelEnv): String =
    remember(section, env.interpolator) { env.interpolator.with(section.scoped).replace(section.title).trim() }

/** At least what is free beside the list. */
private val SIDES = 48.dp

@Composable
private fun isStuck(list: LazyListState, index: Int): Boolean {
    val isStuck by remember(list, index) {
        derivedStateOf { list.firstVisibleItemIndex.let { it > index || it == index && list.firstVisibleItemScrollOffset > 0 } }
    }
    return isStuck
}

/** Closed rows look like a list to choose from, an open one like the headline of its panels. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RowTitle(block: Block.RowTitle, env: PanelEnv, isStuck: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val color by animateColorAsState(
        if (block.isOpen && !isStuck) colors.surface else colors.surfaceContainer, MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "row",
    )
    val turn by animateFloatAsState(if (block.isOpen) 0f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "chevron")
    val sideways = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 90f else -90f
    val title = sectionTitle(block.section, env).ifEmpty { stringResource(R.string.dash_shell_row_untitled) }
    val state = stringResource(if (block.isOpen) R.string.dash_shell_row_open else R.string.dash_shell_row_closed)
    Surface(
        onClick = { env.controller.setCollapsed(block.section.id, block.isOpen) },
        modifier = modifier.fillMaxWidth().drawBehind {
            // A part of the bar while it's stuck to it, so it reaches from side to side.
            if (block.isOpen) drawRect(color, Offset(-SIDES.toPx(), 0f), Size(size.width + 2 * SIDES.toPx(), size.height))
        }.semantics {
            heading()
            stateDescription = state
        },
        shape = if (block.isOpen) RectangleShape else rowShapes(block.index, block.count).shape,
        color = color,
    ) {
        Row(
            Modifier.heightIn(min = if (block.isOpen) 48.dp else 60.dp).padding(horizontal = if (block.isOpen) 4.dp else 16.dp, vertical = 8.dp),
            Arrangement.spacedBy(if (block.isOpen) 8.dp else 12.dp), Alignment.CenterVertically,
        ) {
            // Points down when open, and to where the text goes on when closed.
            Icon(
                Icons.Rounded.KeyboardArrowDown, null, tint = if (block.isOpen) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = turn * sideways },
            )
            Text(
                title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = if (block.isOpen && block.depth == 0) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleSmall,
            )
            if (!block.isOpen && block.panels > 0) {
                Text(
                    pluralStringResource(R.plurals.dash_shell_panels, block.panels, block.panels),
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InnerTabs(block: Block.TabTitles, env: PanelEnv, modifier: Modifier) {
    SecondaryScrollableTabRow(block.selected, modifier.fillMaxWidth(), edgePadding = 0.dp, containerColor = MaterialTheme.colorScheme.surface) {
        block.tabs.forEachIndexed { i, tab -> SectionTab(tab, i == block.selected, block.group, env) }
    }
}

@Composable
internal fun SectionTab(tab: PlacedSection, isSelected: Boolean, group: String, env: PanelEnv) {
    Tab(
        isSelected, onClick = { env.controller.selectTab(group, tab.id) },
        text = { Text(
            sectionTitle(tab, env).ifEmpty { stringResource(R.string.dash_shell_tab_untitled) }, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        ) },
        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
