package io.github.yogevm15.grafana.dashboard.panels.timeseries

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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.Swatch
import io.github.yogevm15.grafana.dashboard.chart.preciseTime
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.query.Annotation
import java.time.ZoneId
import kotlin.math.abs

/** An annotation with its color worked out. */
internal class Mark(val annotation: Annotation, val color: Color) {
    val isRegion: Boolean get() = annotation.timeEnd > annotation.time
}

/** The color Grafana gives annotations that have none. */
private val DEFAULT = Color(0xFF00D3FF)

internal fun marksOf(annotations: List<Annotation>, layout: ChartLayout, isDark: Boolean): List<Mark> =
    annotations.filter { maxOf(it.timeEnd, it.time) >= layout.from && it.time <= layout.to }.map { a ->
        Mark(a, a.color?.let { namedColor(it, isDark) }?.takeIf { it.isSpecified } ?: DEFAULT)
    }

/** The stretches of time annotations are about, behind everything. */
internal fun DrawScope.drawRegions(marks: List<Mark>, layout: ChartLayout, shift: Shift, opacity: Float) {
    val plot = layout.plot
    for (mark in marks) if (mark.isRegion) {
        val left = shift.x(layout.x(mark.annotation.time.toDouble())).coerceIn(plot.left, plot.right)
        val right = shift.x(layout.x(mark.annotation.timeEnd.toDouble())).coerceIn(plot.left, plot.right)
        drawRect(mark.color.copy(alpha = opacity), Offset(left, plot.top), Size(maxOf(right - left, 1f), plot.height))
    }
}

/** A dashed line where each one happened, with a small arrow under the axis that says there's more to read. */
internal fun DrawScope.drawMarks(marks: List<Mark>, layout: ChartLayout, shift: Shift) {
    val plot = layout.plot
    val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
    val height = 5.dp.toPx()
    // Hundreds of lines would hide the data.
    val alpha = if (marks.size > 30) 0.35f else 0.75f
    var last = Float.NEGATIVE_INFINITY
    for (mark in marks) {
        val x = shift.x(layout.x(mark.annotation.time.toDouble()))
        val end = shift.x(layout.x(mark.annotation.timeEnd.toDouble()))
        for (at in if (mark.isRegion) listOf(x, end) else listOf(x)) if (at in plot.left - 1..plot.right + 1) {
            drawLine(mark.color.copy(alpha = alpha), Offset(at, plot.top), Offset(at, plot.bottom), 1.dp.toPx(), pathEffect = dash)
        }
        val y = plot.bottom + 2.dp.toPx()
        if (mark.isRegion) {
            val from = x.coerceIn(plot.left, plot.right)
            drawRoundRect(
                mark.color, Offset(from, y), Size((end.coerceIn(plot.left, plot.right) - from).coerceAtLeast(3.dp.toPx()), 4.dp.toPx()),
                CornerRadius(2.dp.toPx()),
            )
        } else if (x in plot.left - 1..plot.right + 1 && x - last >= 2.dp.toPx()) {
            drawPath(Path().apply { moveTo(x, y - 1.dp.toPx()); lineTo(x + height, y + height); lineTo(x - height, y + height); close() }, mark.color)
            last = x
        }
    }
}

/** The annotations a tap near the bottom of the chart means: the closest one and those too close to tell apart. */
internal fun marksAt(at: Offset, marks: List<Mark>, layout: ChartLayout, reach: Float): List<Mark> {
    if (at.y < layout.plot.bottom - reach * 0.6f) return emptyList()
    fun distance(m: Mark): Float {
        val from = layout.x(m.annotation.time.toDouble())
        val to = layout.x(m.annotation.timeEnd.toDouble())
        return if (m.isRegion && at.x in from..to) 0f else minOf(abs(at.x - from), if (m.isRegion) abs(at.x - to) else Float.MAX_VALUE)
    }
    val nearest = marks.minOfOrNull(::distance)?.takeIf { it <= reach } ?: return emptyList()
    return marks.filter { distance(it) <= nearest + reach / 4 }
}

@Composable
internal fun MarkCard(marks: List<Mark>, zone: ZoneId, onLink: (String) -> Unit) {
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
