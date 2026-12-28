package io.github.yogevm15.grafana.dashboard.panels.nodegraph

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.isolated
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink

/** What there is to say about a node or an edge. */
internal class Detail(val title: String, val subtitle: String, val rows: List<TooltipRow>, val links: List<ResolvedLink>, val isInstrumented: Boolean = true)

internal fun detailOf(spot: Spot): Detail {
    val graph = spot.scene.graph
    if (spot.node != null) return graph.nodes[spot.node].let { Detail(it.title, it.subtitle, it.details(), it.links(), it.isInstrumented) }
    val edge = graph.edges[spot.edge!!]
    return Detail("${isolated(graph.nodes[edge.from].title)} \u2192 ${isolated(graph.nodes[edge.to].title)}", "", edge.details(), edge.links())
}

/** All about what's picked, at the bottom of the full screen. */
@Composable
internal fun DetailCard(detail: Detail, neighbours: Int, onNeighbours: (() -> Unit)?, onLinks: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val appear = remember { Animatable(0f) }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(Unit) { appear.animateTo(1f, spec) }
    Surface(
        modifier.padding(8.dp).widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 320.dp).graphicsLayer {
            alpha = appear.value.coerceIn(0f, 1f)
            translationY = (1 - appear.value) * 48.dp.toPx()
        },
        shape = MaterialTheme.shapes.extraLarge, color = scheme.surfaceContainerHighest, shadowElevation = 3.dp,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(
                        detail.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.ContentOrLtr), maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (detail.subtitle.isNotEmpty()) Text(
                        detail.subtitle, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.ContentOrLtr), color = scheme.onSurfaceVariant, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.dash_nodegraph_close)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 6.dp, end = 12.dp)) {
                if (!detail.isInstrumented) Text(
                    stringResource(R.string.dash_nodegraph_uninstrumented), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
                SelectionContainer { Column { detail.rows.forEach { DetailRow(it) } } }
            }
            if (onNeighbours != null || detail.links.isNotEmpty()) FlowRow(Modifier.padding(top = 8.dp, end = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (detail.links.isNotEmpty()) Button(onLinks) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
                    Text(
                        detail.links.singleOrNull()?.title?.ifBlank { null } ?: pluralStringResource(R.plurals.dash_matrix_links, detail.links.size, detail.links.size),
                        Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onNeighbours != null) Neighbours(neighbours, onNeighbours)
            }
        }
    }
}

@Composable
private fun DetailRow(row: TooltipRow) {
    val scheme = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (row.color != Color.Unspecified) Box(Modifier.padding(end = 8.dp).size(8.dp).background(row.color, CircleShape))
        Text(row.name, Modifier.weight(1f).padding(end = 16.dp), style = style.copy(textDirection = TextDirection.ContentOrLtr), color = scheme.onSurfaceVariant)
        Text(
            row.value, Modifier.weight(1f), style = style.tabular.copy(textDirection = TextDirection.ContentOrLtr, textAlign = TextAlign.End),
            fontWeight = if (row.isEmphasized) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}
