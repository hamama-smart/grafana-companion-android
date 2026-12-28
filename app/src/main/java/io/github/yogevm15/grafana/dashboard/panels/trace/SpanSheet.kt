package io.github.yogevm15.grafana.dashboard.panels.trace

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.SubdirectoryArrowLeft
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.panels.content.Facts
import io.github.yogevm15.grafana.dashboard.panels.content.ListHeading
import io.github.yogevm15.grafana.dashboard.panels.content.SmallTag

/** Everything about one span. [onGo] leads to another one of the trace, [onTrace] to another trace, when it can be loaded. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpanSheet(
    style: RowStyle, index: Int, host: PanelHost, onDismiss: () -> Unit, onPrevious: (() -> Unit)?, onNext: (() -> Unit)?, onGo: (Int) -> Unit,
    onTrace: ((String) -> Unit)?,
) = ModalBottomSheet(onDismiss) { SpanDetails(style, index, host, onPrevious, onNext, onGo, onTrace) }

@Composable
internal fun SpanDetails(
    style: RowStyle, index: Int, host: PanelHost, onPrevious: (() -> Unit)?, onNext: (() -> Unit)?, onGo: (Int) -> Unit, onTrace: ((String) -> Unit)?,
) = key(index) {
    val trace = style.trace
    val span = trace.spans[index]
    val colors = MaterialTheme.colorScheme
    val copy = LocalContentActions.current.copy
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Spacer(Modifier.size(10.dp).background(style.color(span), CircleShape))
                Text(span.service, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton({ onPrevious?.invoke() }, enabled = onPrevious != null) { Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.dash_trace_previous)) }
            IconButton({ onNext?.invoke() }, enabled = onNext != null) { Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.dash_trace_next)) }
        }
        SelectionContainer {
            Text(
                span.operation.ifEmpty { "–" }, style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.ContentOrLtr),
                fontWeight = FontWeight.SemiBold,
            )
        }
        val kind = trace.cell("kind", span.row).ifEmpty { trace.tags(span).firstOrNull { it.first == "kind" || it.first == "span.kind" }?.second.orEmpty() }.lowercase()
        val status = statusName(trace.cell("statusCode", span.row))
        FlowRow(Modifier.padding(top = 10.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
            SmallTag(lengthText(span.duration), container = colors.secondaryContainer, content = colors.onSecondaryContainer)
            SmallTag(stringResource(R.string.dash_trace_after, lengthText(span.start - trace.start)))
            if (kind.isNotEmpty() && kind != "unspecified") SmallTag(kind)
            if (status == "ok") SmallTag("ok")
            if (span.isError) SmallTag(stringResource(R.string.dash_trace_error), container = colors.errorContainer, content = colors.onErrorContainer)
        }
        val message = trace.cell("statusMessage", span.row)
        if (message.isNotEmpty()) Note(message, isError = span.isError)
        val caller = trace.spans.getOrNull(span.parent)
        val notes = trace.texts("warnings", span) + listOfNotNull(
            stringResource(R.string.dash_trace_lost).takeIf { trace.isLost(span) },
            stringResource(R.string.dash_trace_clocks).takeIf { caller != null && span.start < caller.start },
        )
        notes.forEach { Note(it, isError = false) }
        FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
            trace.links(span).forEach { link ->
                AssistChip(
                    { host.openLinks(link.title.ifEmpty { span.operation }, listOf(link)) },
                    { Text(link.title.ifEmpty { link.url }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Outlined.Link, null, Modifier.size(18.dp)) },
                )
            }
            if (caller != null) AssistChip(
                { onGo(span.parent) }, { Text(stringResource(R.string.dash_trace_caller, caller.operation), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Rounded.SubdirectoryArrowLeft, null, Modifier.size(18.dp)) },
            )
            AssistChip(
                { copy(span.id) }, { Text(stringResource(R.string.dash_trace_copy_span)) },
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)) },
            )
        }
        Facts(stringResource(R.string.dash_trace_tags), remember(trace, index) { trace.tags(span).toMap() }, copy)
        val events = remember(trace, index) { trace.events(span) }
        events.forEachIndexed { i, event ->
            val after = stringResource(R.string.dash_trace_after, lengthText((event.time - span.start).coerceAtLeast(0.0)))
            val title = if (events.size == 1) stringResource(R.string.dash_trace_event, after) else stringResource(R.string.dash_trace_event_of, i + 1, after)
            Facts(title, event.fields.toMap(), copy)
        }
        val references = remember(trace, index) { trace.references(span) }
        if (references.isNotEmpty()) ListHeading(stringResource(R.string.dash_trace_references), Modifier.padding(top = 8.dp))
        references.forEach { reference ->
            val here = trace.spans.indexOfFirst { it.id == reference.spanId }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val other = reference.traceId?.takeIf { here < 0 && it != trace.id }
                val open: (() -> Unit)? = if (here >= 0) ({ onGo(here) }) else if (other != null && onTrace != null) ({ onTrace(other) }) else null
                val id = other ?: reference.spanId
                AssistChip(
                    open ?: { copy(id) },
                    { Text(if (here >= 0) trace.spans[here].operation else stringResource(R.string.dash_trace_other, id.take(12) + "…"), maxLines = 1) },
                    leadingIcon = { Icon(if (open != null) Icons.Outlined.Link else Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)) },
                )
            }
            if (reference.tags.isNotEmpty()) Facts(null, reference.tags.toMap(), copy)
        }
        val stacks = trace.texts("stackTraces", span)
        if (stacks.isNotEmpty()) ListHeading(stringResource(R.string.dash_trace_stack), Modifier.padding(top = 8.dp))
        stacks.forEach { stack ->
            Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), MaterialTheme.shapes.large, colors.surfaceContainerHigh) {
                SelectionContainer {
                    Text(
                        stack.take(20_000), Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                    )
                }
            }
        }
        val about = remember(trace, index) {
            val library = listOf("instrumentationLibraryName", "instrumentationLibraryVersion").joinToString(" ") { trace.cell(it, span.row) }.trim()
            trace.process(span).toMap() + listOf("library" to library, "trace state" to trace.cell("traceState", span.row)).filter { it.second.isNotEmpty() }
        }
        Facts(stringResource(R.string.dash_trace_process), about, copy)
    }
}

@Composable
private fun Note(text: String, isError: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(top = 10.dp), MaterialTheme.shapes.large, if (isError) colors.errorContainer else colors.surfaceContainerHighest,
        if (isError) colors.onErrorContainer else colors.onSurface,
    ) {
        SelectionContainer {
            Text(
                text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium.tabular.copy(textDirection = TextDirection.ContentOrLtr),
            )
        }
    }
}
