package io.github.yogevm15.grafana.dashboard.chart

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.field.contrast

class TooltipRow(
    val name: String, val value: String, val color: Color = Color.Unspecified, /** The one under the finger. */ val isEmphasized: Boolean = false,
    val isDashed: Boolean = false,
)

/** Digits of the same width, so numbers below each other line up and don't jump when they change. */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

/**
 * The card with the values under the finger. Place it with [Modifier] so that the finger doesn't cover it, or let [ChartPopup] do that.
 * [more] is how many rows were left out. [footer] is for links.
 */
@Composable
fun ChartTooltip(
    title: String?, rows: List<TooltipRow>, modifier: Modifier = Modifier, more: Int = 0, footer: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val text = MaterialTheme.typography.bodySmall
    Surface(
        modifier.widthIn(max = 296.dp),
        shape = MaterialTheme.shapes.medium,
        color = scheme.surfaceContainerHighest,
        contentColor = scheme.onSurface,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.width(IntrinsicSize.Max).padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (title != null) Text(
                title, Modifier.padding(bottom = 1.dp), style = MaterialTheme.typography.labelMedium.tabular, color = scheme.onSurfaceVariant,
            )
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (row.color != Color.Unspecified) Swatch(row.color, Modifier.padding(end = 8.dp), isDashed = row.isDashed)
                    Text(
                        row.name, Modifier.weight(1f).padding(end = 16.dp), style = text.copy(textDirection = TextDirection.ContentOrLtr),
                        maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                        color = if (row.isEmphasized) scheme.onSurface else scheme.onSurfaceVariant,
                        fontWeight = if (row.isEmphasized) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    Text(
                        row.value, style = text.tabular.copy(textDirection = TextDirection.Ltr),
                        fontWeight = if (row.isEmphasized) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                    )
                }
            }
            if (more > 0) {
                Text(
                    pluralStringResource(R.plurals.dash_timeseries_more, more, more), style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            footer?.invoke(this)
        }
    }
}

/** The short bar in the color of a series that stands before its name. */
@Composable
internal fun Swatch(color: Color, modifier: Modifier = Modifier, isHollow: Boolean = false, isDashed: Boolean = false) {
    if (isDashed && !isHollow) return Column(modifier.height(12.dp), Arrangement.SpaceBetween) {
        repeat(2) { Box(Modifier.width(4.dp).height(5.dp).background(color, CircleShape)) }
    }
    val scheme = MaterialTheme.colorScheme
    // A dark blue on a dark card still has to be found.
    val isFaint = color.alpha < 0.3f || contrast(color, scheme.surfaceContainerLow) < 1.5
    val shape = modifier.width(4.dp).height(12.dp).then(if (isHollow) Modifier else Modifier.background(color, CircleShape))
    Box(if (isHollow || isFaint) shape.border(if (isHollow) 1.dp else 0.5.dp, if (isFaint) scheme.outline else color, CircleShape) else shape)
}

/** Whether windows may stand above a chart. They can't go with it while it grows into the whole screen, or shrinks back. */
internal val LocalAllowsPopups = compositionLocalOf { true }

/**
 * Shows [content] in a window of its own, so it may be larger than the chart it belongs to. It stands beside [x], in pixels from the left
 * of the chart around it, on the side with more room, and rather high, away from the hand. [top] and [bottom] are the part of the chart
 * with the data.
 */
@Composable
fun ChartPopup(x: Float, top: Float, bottom: Float, onDismiss: () -> Unit, direction: LayoutDirection, content: @Composable () -> Unit) {
    if (!LocalAllowsPopups.current) return
    val density = LocalDensity.current
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(120)) }
    Popup(
        remember(x, top, bottom, density) { Beside(x, top, bottom, density) },
        onDismiss,
        PopupProperties(focusable = false, dismissOnBackPress = false, clippingEnabled = true),
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            // The margin leaves room for the shadow, which a window would cut.
            Box(Modifier.graphicsLayer { alpha = appear.value }.padding(MARGIN)) { content() }
        }
    }
}

private val MARGIN = 8.dp

private class Beside(val x: Float, val top: Float, val bottom: Float, val density: Density) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val gap = with(density) { 6.dp.toPx() }
        val at = anchorBounds.left + x
        val right = at + gap
        val left = at - gap - popupContentSize.width
        val fitsRight = right + popupContentSize.width <= windowSize.width
        val px = when {
            fitsRight && (at < windowSize.width / 2f || left < 0) -> right
            left >= 0 -> left
            // No room on either side: above the finger, over the line.
            else -> at - popupContentSize.width / 2f
        }
        // Rather above the chart than under the finger.
        val lowest = anchorBounds.top + top + (bottom - top) * 0.6f - popupContentSize.height
        val py = minOf(anchorBounds.top + top - with(density) { MARGIN.toPx() }, lowest)
        return IntOffset(
            px.toInt().coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            py.toInt().coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}
