package io.github.yogevm15.grafana.dashboard.panels.category

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.ChartTooltip
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.rememberScreenEdges
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * A tap, and a drag that starts sideways or after holding still, so moving up and down still scrolls the page.
 * [dragsSideways] is false where the chart itself scrolls sideways.
 */
@Composable
internal fun Modifier.picks(onTap: (Offset) -> Unit, onDrag: (Offset) -> Unit, dragsSideways: Boolean = true): Modifier {
    val tap by rememberUpdatedState(onTap)
    val move by rememberUpdatedState(onDrag)
    val edges = rememberScreenEdges()
    return then(edges.place).pointerInput(dragsSideways, edges) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var start: PointerInputChange? = null
            var up: PointerInputChange? = null
            val isHeld = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                if (dragsSideways && down.position !in edges) start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                else up = waitForUpOrCancellation()
                true
            } == null
            val dragged = start
            if (isHeld || dragged != null) {
                move(dragged?.position ?: down.position)
                drag((dragged ?: down).id) { it.consume(); move(it.position) }
                return@awaitEachGesture
            }
            val last = up ?: currentEvent.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (!last.pressed && !last.isConsumed && (last.position - down.position).getDistance() < viewConfiguration.touchSlop) {
                last.consume()
                tap(last.position)
            }
        }
    }
}

/** What's shown about the mark under the finger. */
internal class Picked(
    val title: String?,
    val rows: List<TooltipRow>,
    /** The mark, in px of the chart, to stay clear of. */
    val around: Rect,
    /** Next to it rather than above or below it. */
    val isBeside: Boolean,
    val more: Int = 0,
    val links: List<ResolvedLink> = emptyList(),
)

/** The tooltip above a chart, with a button for the links of what was picked. Fades away with the last of it still in place. [direction] is that of its texts. */
@Composable
internal fun PickedCard(card: Picked?, direction: LayoutDirection, onLinks: (List<ResolvedLink>) -> Unit, modifier: Modifier = Modifier) {
    val picked = card?.takeIf { it.rows.isNotEmpty() || it.links.isNotEmpty() }
    var last by remember { mutableStateOf(picked) }
    if (picked != null && last !== picked) last = picked
    val shown = animateFloatAsState(if (picked != null) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "tooltip")
    val seen = last ?: return
    if (picked == null && shown.value == 0f) return
    Layout({
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            ChartTooltip(
                seen.title.takeIf { seen.rows.isNotEmpty() }, seen.rows,
                Modifier.graphicsLayer { alpha = shown.value.coerceIn(0f, 1f); (0.92f + 0.08f * shown.value).let { scaleX = it; scaleY = it } }, seen.more,
                footer = if (seen.links.isEmpty()) null else { { LinkButton(seen.links) { onLinks(seen.links) } } },
            )
        }
    }, modifier.fillMaxSize()) { measurables, constraints ->
        val gap = 10.dp.roundToPx()
        val placeable = measurables.first().measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = constraints.maxHeight))
        val at = clearOf(seen.around, seen.isBeside, IntSize(placeable.width, placeable.height), IntSize(constraints.maxWidth, constraints.maxHeight), gap)
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(at) }
    }
}

@Composable
private fun LinkButton(links: List<ResolvedLink>, onClick: () -> Unit) {
    TextButton(onClick, Modifier.height(36.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.padding(end = 6.dp).size(16.dp))
        Text(links.singleOrNull()?.title?.ifBlank { null } ?: stringResource(R.string.dash_timeseries_links), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A place for something of [size] inside [room] that doesn't cover [mark], or as little of it as possible. */
internal fun clearOf(mark: Rect, beside: Boolean, size: IntSize, room: IntSize, gap: Int): IntOffset {
    fun along(low: Float, high: Float, own: Int, all: Int): Int? {
        // After it when there's room, else in front of it.
        val after = high + gap
        val before = low - gap - own
        return (if (after + own <= all) after else if (before >= 0) before else null)?.roundToInt()
    }
    fun centered(low: Float, high: Float, own: Int, all: Int) = ((low + high - own) / 2).roundToInt().coerceIn(0, (all - own).coerceAtLeast(0))
    fun far(low: Float, high: Float, own: Int, all: Int) = if (low > all - high) 0 else (all - own).coerceAtLeast(0)
    return if (beside) {
        IntOffset(along(mark.left, mark.right, size.width, room.width) ?: far(mark.left, mark.right, size.width, room.width), 0)
    } else {
        IntOffset(
            centered(mark.left, mark.right, size.width, room.width),
            along(mark.top, mark.bottom, size.height, room.height) ?: far(mark.top, mark.bottom, size.height, room.height),
        )
    }
}

/** Says why there's nothing to draw. */
@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize(), Alignment.Center) {
        val style = if (maxHeight < 72.dp || maxWidth < 160.dp) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium
        val lines = with(LocalDensity.current) { (maxHeight / style.lineHeight.toDp()).toInt() }.coerceAtLeast(1)
        Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

/** `options.tooltip` of a panel. */
internal class TooltipOptions(options: JSONObject) {
    private val tooltip = options.obj("tooltip")
    val isShown: Boolean = tooltip?.text("mode") != "none"
    val isMulti: Boolean = tooltip?.text("mode") == "multi"
    private val sort = tooltip?.text("sort")
    private val hideZeros = tooltip?.optBoolean("hideZeros") == true

    /** The rows to show when there's room for [most]: at least the picked one. */
    fun rows(all: List<Pair<Double, TooltipRow>>, most: Int): Pair<List<TooltipRow>, Int> {
        var rows = if (isMulti) all.filter { (v, row) -> row.isEmphasized || !(hideZeros && v == 0.0) } else all.filter { it.second.isEmphasized }
        if (sort == "desc") rows = rows.sortedByDescending { it.first } else if (sort == "asc") rows = rows.sortedBy { it.first }
        if (rows.size <= most) return rows.map { it.second } to 0
        val kept = rows.take(most.coerceAtLeast(1)).toMutableList()
        if (kept.none { it.second.isEmphasized }) rows.firstOrNull { it.second.isEmphasized }?.let { kept[kept.lastIndex] = it }
        return kept.map { it.second } to rows.size - kept.size
    }
}
