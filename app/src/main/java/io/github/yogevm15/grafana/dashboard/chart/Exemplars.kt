package io.github.yogevm15.grafana.dashboard.chart

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.query.Annotation
import java.time.ZoneId

/** An exemplar and where it's drawn. */
internal class Diamond(val exemplar: Annotation, val at: Offset, val color: Color)

/** Small diamonds, with a rim in the color of the card so that they stand out from the lines. */
internal fun DrawScope.drawDiamonds(diamonds: List<Diamond>, card: Color) {
    val half = 3.5f.dp.toPx()
    val rim = Stroke(1.5f.dp.toPx())
    for (d in diamonds) {
        val path = Path().apply {
            moveTo(d.at.x, d.at.y - half)
            lineTo(d.at.x + half, d.at.y)
            lineTo(d.at.x, d.at.y + half)
            lineTo(d.at.x - half, d.at.y)
            close()
        }
        drawPath(path, card, style = rim)
        drawPath(path, d.color)
    }
}

/** The one a tap means, when it's within [reach]. */
internal fun List<Diamond>.at(place: Offset, reach: Float): Diamond? = minByOrNull { (it.at - place).getDistance() }?.takeIf { (it.at - place).getDistance() <= reach }

/** The value of an exemplar, what is known about the request, and the way to its trace. */
@Composable
internal fun ExemplarCard(exemplar: Annotation, value: String, zone: ZoneId, onLinks: (List<ResolvedLink>) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val details = exemplar.exemplar ?: return
    Surface(
        Modifier.widthIn(max = 296.dp), shape = MaterialTheme.shapes.medium, color = scheme.surfaceContainerHighest, contentColor = scheme.onSurface,
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            Text(preciseTime(exemplar.time, 1000, zone), style = MaterialTheme.typography.labelMedium.tabular, color = scheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium.tabular.copy(textDirection = TextDirection.Ltr))
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    details.labels.forEach { (name, text) ->
                        Column {
                            Text(name, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                            Text(
                                text, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.ContentOrLtr), fontWeight = FontWeight.Medium,
                                maxLines = 4, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            details.links.forEach { link ->
                FilledTonalButton({ onLinks(listOf(link)) }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.padding(end = 8.dp).size(16.dp))
                    Text(link.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
