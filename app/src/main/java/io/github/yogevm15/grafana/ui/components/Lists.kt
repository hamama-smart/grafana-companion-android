package io.github.yogevm15.grafana.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.ui.isolated

/** The shape of a row by its place in the group, or a shape of its own when rows stand side by side. */
@Composable
fun rowShapes(index: Int, count: Int, columns: Int = 1): ListItemShapes =
    if (columns == 1) ListItemDefaults.segmentedShapes(index, count) else ListItemDefaults.segmentedShapes(0, 1)

@Composable
fun rowColors() = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 4.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (actionLabel != null) TextButton(onClick = onAction) { Text(actionLabel) }
    }
}

/** An icon on a tonal shape, at the start of a row. */
@Composable
fun RowIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    shape: Shape = MaterialTheme.shapes.medium,
) {
    Box(modifier.size(40.dp).clip(shape).background(container), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
    }
}

@Composable
fun DashboardRow(
    title: String,
    details: String?,
    shapes: ListItemShapes,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    isStarred: Boolean? = null,
    onToggleStar: () -> Unit = {},
) {
    SegmentedListItem(
        onClick = onOpen,
        shapes = shapes,
        colors = rowColors(),
        modifier = modifier.heightIn(min = 72.dp),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = { RowIcon(Icons.Rounded.SpaceDashboard) },
        supportingContent = details?.takeIf { it.isNotEmpty() }?.let { text ->
            { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        trailingContent = isStarred?.let { starred -> { StarButton(title, starred, onToggleStar) } },
    ) {
        Text(title.isolated(), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun StarButton(title: String, isStarred: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    val label = stringResource(R.string.star_named, title)
    val state = stringResource(if (isStarred) R.string.state_starred else R.string.state_not_starred)
    IconToggleButton(
        checked = isStarred,
        onCheckedChange = {
            haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
            onToggle()
        },
        colors = IconButtonDefaults.iconToggleButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            checkedContentColor = MaterialTheme.colorScheme.primary,
        ),
        modifier = modifier.semantics {
            contentDescription = label
            stateDescription = state
        },
    ) {
        Icon(if (isStarred) Icons.Rounded.Star else Icons.Outlined.StarOutline, contentDescription = null)
    }
}

/**
 * An empty first item. A lazy grid keeps its first visible item where it is, so
 * without this what is added above that one, such as firing alerts, would be out of sight.
 */
fun LazyGridScope.topAnchor() = item(key = "top", span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.fillMaxWidth()) }

/** Grey rows in place of a list that is loading for the first time. */
@Composable
fun SkeletonRows(count: Int, modifier: Modifier = Modifier) {
    val pulse by rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 1f,
        targetValue = 0.45f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "alpha",
    )
    val loading = stringResource(R.string.page_loading)
    val bar = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(
        modifier = modifier.fillMaxWidth().graphicsLayer { alpha = pulse }.clearAndSetSemantics { contentDescription = loading },
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        repeat(count) { index ->
            Row(
                Modifier.fillMaxWidth()
                    .clip(rowShapes(index, count).shape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(Modifier.size(40.dp).clip(MaterialTheme.shapes.medium).background(bar))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.fillMaxWidth(if (index % 2 == 0) 0.6f else 0.45f).height(14.dp).clip(RoundedCornerShape(7.dp)).background(bar))
                    Spacer(Modifier.fillMaxWidth(0.3f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(bar))
                }
            }
        }
    }
}
