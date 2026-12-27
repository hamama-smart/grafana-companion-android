package io.github.yogevm15.grafana.dashboard.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.load.PlacedSection
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.dashboard.vars.with
import io.github.yogevm15.grafana.ui.components.rowShapes

/** How long a card takes to grow into the whole screen or back. All of [Morph] is a part of it, so that a gesture can lead it. */
internal const val MORPH = 360

/**
 * Lets a card grow into the whole screen and back, as one thing: what is inside is as wide as it is all the time. While it moves, most
 * of the one content has faded out before much of the other is seen, or two charts would lie on top of each other. The screen lies above
 * the card, on both ways.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
internal class Morph(private val shared: SharedTransitionScope, private val visibility: AnimatedVisibilityScope) {
    @Composable
    fun Modifier.growing(panel: String, shape: Shape, isScreen: Boolean): Modifier = with(shared) {
        // A panel of a closed row has no card to come from. This does nothing for the others, which are drawn above everything.
        val alone = if (!isScreen) this@growing else with(visibility) { animateEnterExit(fadeIn(part(0f, 0.6f)), fadeOut(part(0f, 0.6f))) }
        alone.sharedBounds(
            rememberSharedContentState("panel-$panel"), visibility,
            enter = if (isScreen) fadeIn(part(0f, 0.2f)) else EnterTransition.None,
            exit = if (isScreen) fadeOut(part(0.32f, 0.9f)) else ExitTransition.None,
            // Springs would go on for long after it looks still, and make the card too small for a moment.
            boundsTransform = { _, _ -> tween(MORPH, easing = FastOutSlowInEasing) },
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds, clipInOverlayDuringTransition = OverlayClip(shape),
            zIndexInOverlay = if (isScreen) 1f else 0f,
        )
    }

    /** For what is inside: it's laid out once, for its final size, and then only scaled. */
    fun Modifier.content(isScreen: Boolean): Modifier {
        val fading = if (!isScreen) this else with(visibility) {
            animateEnterExit(fadeIn(part(0.12f, 0.5f)), fadeOut(part(0.2f, 0.55f)))
        }
        return with(shared) { fading.fitToWidth().skipToLookaheadSize() }
    }

    private fun part(from: Float, to: Float) = tween<Float>(((to - from) * MORPH).toInt(), (from * MORPH).toInt(), LinearEasing)

    /** Its size is decided around it, so what is inside may be wider, narrower or higher than that. */
    private fun Modifier.fitToWidth() = layout { measurable, constraints ->
        val inside = measurable.measure(constraints)
        val width = if (constraints.hasFixedWidth) constraints.maxWidth else inside.width
        val height = if (constraints.hasFixedHeight) constraints.maxHeight else inside.height
        if (width == inside.width || inside.width == 0) layout(width, height) { inside.place(0, 0) }
        else layout(width, height) {
            inside.placeWithLayer(0, 0) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = width / inside.width.toFloat()
                scaleY = scaleX
            }
        }
    }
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

/** What [count] numbers need to be read on a phone, in a cell this wide. The dashboard was made for more columns and less height. */
internal fun heightFor(cell: Cell, count: Int): Dp {
    if (count < 2) return 0.dp
    val shown = minOf(count, MOST_NUMBERS)
    val panel = cell.placed.panel
    fun rows(columns: Int) = (shown + columns - 1) / columns
    return when (panel.type) {
        "bargauge" -> 60.dp + 38.dp * minOf(shown, 10)
        "gauge" -> 48.dp + 98.dp * rows((cell.width / 96.dp).toInt().coerceAtLeast(1))
        // Without room for a name beside its number, the two stand on each other.
        else -> when {
            cell.width < 166.dp -> 44.dp + 64.dp * shown
            cell.width < 232.dp && count <= 4 -> 48.dp + 48.dp * shown
            else -> 48.dp + 62.dp * rows((cell.width / 100.dp).toInt())
        }
    }
}

/** For panels next to each other: one with many numbers mustn't make a tower of the other. */
private const val MOST_SHARED = 340

/** More than these are scrolled to. */
private const val MOST_NUMBERS = 18

@Composable
private fun Panels(block: Block.Panels, env: PanelEnv, room: Room, list: LazyListState, morph: Morph?, modifier: Modifier) {
    @Composable
    fun Card(cell: Cell, size: Modifier, most: Dp? = null) {
        val isSmall = PANEL_TYPES[cell.placed.panel.type]?.canShareRow == true && (cell.width < 232.dp || cell.height < 180.dp)
        val card = if (morph == null) Modifier else with(morph) { Modifier.growing(cell.placed.id, MaterialTheme.shapes.large, isScreen = false) }
        PanelCard(
            cell.placed, env, isSmall, card.then(size), inside = if (morph == null) Modifier else with(morph) { Modifier.content(isScreen = false) },
            most = most,
        )
    }
    val only = block.cells.singleOrNull()
    val text = room.fontScale.coerceIn(1f, 1.6f)
    if (only != null && (only.width >= room.width - 1.dp || !block.height.isSpecified) && PANEL_TYPES[only.placed.panel.type]?.canShareRow != true) {
        val most = if (block.height.isSpecified) maxOf(block.height, heightFor(only, env.pictures.values(only.placed.id)) * text) else Dp.Infinity
        return Box(modifier.fillMaxWidth()) { Card(only, Modifier.fillMaxWidth(), most) }
    }
    if (room.isNarrow) {
        val wanted = block.cells.map { heightFor(it, env.pictures.values(it.placed.id)) }
        val height = maxOf(block.height, minOf(wanted.max(), maxOf(wanted.min(), MOST_SHARED.dp)) * text)
        val shown by animateDpAsState(height, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "height")
        return Box(modifier.fillMaxWidth().height(shown)) {
            block.cells.forEach { cell -> key(cell.placed.id) { Card(cell, Modifier.offset(cell.x).width(cell.width).fillMaxHeight()) } }
        }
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
    remember(section, env.interpolator) { env.interpolator.with(section.scoped).replace(section.title).trim().isolated() }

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
