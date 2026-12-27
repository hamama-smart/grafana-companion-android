package io.github.yogevm15.grafana.dashboard.chart

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.query.Annotation
import java.time.ZoneId
import kotlin.math.abs
import org.json.JSONObject

/** An annotation with its color worked out, and the line below the chart it's marked on. */
internal class Mark(val annotation: Annotation, val color: Color, val lane: Int = 0) {
    val isRegion: Boolean get() = annotation.timeEnd > annotation.time
}

/** `options.annotations` of a panel. */
internal class MarkOptions(
    /** Those of each query are marked on a line of their own. */
    val hasLanes: Boolean = false, val hasLines: Boolean = true, /** Of the periods, behind the data. */ val regionOpacity: Float = 0.1f,
) {
    companion object {
        fun of(options: JSONObject): MarkOptions {
            val annotations = options.obj("annotations")
            val hasLanes = annotations?.optBoolean("multiLane") == true
            // With lines for each query, the chart itself stays clear unless the dashboard says otherwise.
            val width = annotations?.obj("lines")?.opt("width").asDouble()
            val opacity = annotations?.obj("regions")?.opt("opacity").asDouble()
            return MarkOptions(
                hasLanes, if (width != null) width > 0 else !hasLanes, (opacity ?: if (hasLanes) 0.0 else 0.1).toFloat().coerceIn(0f, 1f),
            )
        }
    }
}

/** How much height the marks of one line take. */
internal val LANE_HEIGHT = 8.dp

/** The color Grafana gives annotations that have none. */
private val DEFAULT = Color(0xFF00D3FF)

/** What there is to mark from [from] to [to]. */
internal fun marksOf(annotations: List<Annotation>, from: Double, to: Double, isDark: Boolean, hasLanes: Boolean = false): List<Mark> {
    val lanes = lanesOf(annotations, hasLanes)
    return annotations.filter { maxOf(it.timeEnd, it.time) >= from && it.time <= to }.map { a ->
        Mark(
            a, a.color?.let { namedColor(it, isDark) }?.takeIf { it.isSpecified && it.alpha > 0 } ?: DEFAULT,
            lanes.indexOf(a.source).coerceAtLeast(0),
        )
    }
}

/** The queries that get a line of their own. More than a few would push the chart away. */
internal fun lanesOf(annotations: List<Annotation>, hasLanes: Boolean): List<String> =
    if (hasLanes) annotations.map { it.source }.distinct().take(MAX_LANES) else emptyList()

private const val MAX_LANES = 6

/** The stretches of time annotations are about, behind everything. [x] says where a time is in the [plot]. */
internal fun DrawScope.drawRegions(marks: List<Mark>, plot: Rect, opacity: Float, x: (Double) -> Float) {
    if (opacity > 0) for (mark in marks) if (mark.isRegion) {
        val left = x(mark.annotation.time.toDouble()).coerceIn(plot.left, plot.right)
        val right = x(mark.annotation.timeEnd.toDouble()).coerceIn(plot.left, plot.right)
        drawRect(mark.color.copy(alpha = opacity), Offset(left, plot.top), Size(maxOf(right - left, 1f), plot.height))
    }
}

/** A dashed line where each one happened, with a small arrow under the axis that says there's more to read. */
internal fun DrawScope.drawMarks(marks: List<Mark>, plot: Rect, hasLines: Boolean = true, x: (Double) -> Float) {
    val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
    val height = 5.dp.toPx()
    // Hundreds of lines would hide the data.
    val alpha = if (marks.size > 30) 0.35f else 0.75f
    val last = FloatArray(MAX_LANES) { Float.NEGATIVE_INFINITY }
    for (mark in marks) {
        val start = x(mark.annotation.time.toDouble())
        val end = x(mark.annotation.timeEnd.toDouble())
        if (hasLines) for (at in if (mark.isRegion) listOf(start, end) else listOf(start)) if (at in plot.left - 1..plot.right + 1) {
            drawLine(mark.color.copy(alpha = alpha), Offset(at, plot.top), Offset(at, plot.bottom), 1.dp.toPx(), pathEffect = dash)
        }
        val y = plot.bottom + 2.dp.toPx() + LANE_HEIGHT.toPx() * mark.lane
        if (mark.isRegion) {
            val from = start.coerceIn(plot.left, plot.right)
            drawRoundRect(
                mark.color, Offset(from, y), Size((end.coerceIn(plot.left, plot.right) - from).coerceAtLeast(3.dp.toPx()), 4.dp.toPx()),
                CornerRadius(2.dp.toPx()),
            )
        } else if (start in plot.left - 1..plot.right + 1 && start - last[mark.lane] >= 2.dp.toPx()) {
            val arrow = Path().apply {
                moveTo(start, y - 1.dp.toPx())
                lineTo(start + height, y + height)
                lineTo(start - height, y + height)
                close()
            }
            drawPath(arrow, mark.color)
            last[mark.lane] = start
        }
    }
}

/** The annotations a tap near the bottom of the [plot] means: the closest one and those too close to tell apart. */
internal fun marksAt(at: Offset, marks: List<Mark>, plot: Rect, reach: Float, x: (Double) -> Float): List<Mark> {
    if (at.y < plot.bottom - reach * 0.6f) return emptyList()
    fun distance(m: Mark): Float {
        val from = x(m.annotation.time.toDouble())
        val to = x(m.annotation.timeEnd.toDouble())
        return if (m.isRegion && at.x in from..to) 0f else minOf(abs(at.x - from), if (m.isRegion) abs(at.x - to) else Float.MAX_VALUE)
    }
    val nearest = marks.minOfOrNull(::distance)?.takeIf { it <= reach } ?: return emptyList()
    return marks.filter { distance(it) <= nearest + reach / 4 }
}

/** The annotations or the exemplar someone tapped, for charts that only have to say where theirs are. */
@Stable
internal class OpenMarks {
    private class Open(val x: Float, val plot: Rect, val marks: List<Mark>, val diamond: Diamond?)

    private var now: Open? by mutableStateOf(null)
    private var closedAt = -10_000L

    /** Whether a tap is about one of them, and nothing else. [x] says where a time is in the [plot]. */
    fun tap(at: Offset, marks: List<Mark>, plot: Rect, reach: Float, diamonds: List<Diamond> = emptyList(), x: (Double) -> Float): Boolean {
        val diamond = diamonds.at(at, reach * 0.75f)
        val found = if (diamond != null) emptyList() else marksAt(at, marks, plot, reach, x)
        val isFound = diamond != null || found.isNotEmpty()
        // The same tap already closed the window that was open.
        val wasOpen = SystemClock.uptimeMillis() - closedAt < 600
        now = if (!isFound || wasOpen) null else Open(diamond?.at?.x ?: x(found.first().annotation.time.toDouble()), plot, found, diamond)
        return isFound
    }

    fun close() {
        if (now != null) closedAt = SystemClock.uptimeMillis()
        now = null
    }

    /** Has to be in the same place as the chart. [format] writes the value of an exemplar. */
    @Composable
    fun Card(
        zone: ZoneId, host: PanelHost, direction: LayoutDirection = LocalLayoutDirection.current, format: (Double) -> String = { it.toString() },
    ) {
        val open = now ?: return
        val value = open.diamond?.let { format(it.exemplar.exemplar!!.value) }.orEmpty()
        ChartPopup(open.x.coerceIn(open.plot.left, maxOf(open.plot.left, open.plot.right)), open.plot.top, open.plot.bottom, ::close, direction) {
            if (open.diamond != null) ExemplarCard(open.diamond.exemplar, value, zone) { host.openLinks(value, it) } else MarkCard(open.marks, zone, host::openUrl)
        }
    }
}

@Composable
private fun MarkCard(marks: List<Mark>, zone: ZoneId, onLink: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        Modifier.widthIn(max = 296.dp), shape = MaterialTheme.shapes.medium, color = scheme.surfaceContainerHighest, contentColor = scheme.onSurface,
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            marks.take(MAX_SHOWN).forEachIndexed { i, mark ->
                if (i > 0) HorizontalDivider(color = scheme.outlineVariant)
                Entry(mark, zone, onLink)
            }
            if (marks.size > MAX_SHOWN) {
                val more = marks.size - MAX_SHOWN
                Text(
                    pluralStringResource(R.plurals.dash_timeseries_more, more, more), style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

private const val MAX_SHOWN = 10

@Composable
private fun Entry(mark: Mark, zone: ZoneId, onLink: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val a = mark.annotation
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Swatch(mark.color)
            val time = remember(a, zone) { preciseTime(a.time, 1000, zone) + if (mark.isRegion) " – " + preciseTime(a.timeEnd, 1000, zone) else "" }
            Text(time, style = MaterialTheme.typography.labelMedium.tabular, color = scheme.onSurfaceVariant)
        }
        a.title?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
        a.newState?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold) }
        if (a.text.isNotBlank()) {
            val link = TextLinkStyles(SpanStyle(color = scheme.primary, textDecoration = TextDecoration.Underline))
            val text = remember(a.text, link) {
                // Written as HTML, often with links.
                if ('<' !in a.text && '&' !in a.text) AnnotatedString(a.text.trim())
                else AnnotatedString.fromHtml(a.text.trim(), link) { clicked -> (clicked as? LinkAnnotation.Url)?.let { onLink(it.url) } }
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 12, overflow = TextOverflow.Ellipsis)
        }
        if (a.tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            a.tags.take(12).forEach { tag ->
                Box(Modifier.background(scheme.surfaceContainerLow, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp)) {
                    Text(
                        tag, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
