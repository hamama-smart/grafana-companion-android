package io.github.yogevm15.grafana.dashboard.panels.content

import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.util.ExternalLinks
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LogDetailsSheet(row: LogRow, props: PanelProps, onDismiss: () -> Unit, onPrevious: (() -> Unit)?, onNext: (() -> Unit)?) {
    ModalBottomSheet(onDismiss) { LogDetails(row, props.zone, { props.host.openLinks(it.title, listOf(it)) }, onPrevious, onNext) }
}

/** The whole line, what it's made of, and where it leads. */
@Composable
internal fun LogDetails(row: LogRow, zone: ZoneId, onLink: (ResolvedLink) -> Unit, onPrevious: (() -> Unit)?, onNext: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val copy = { text: String -> scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, text))) }; Unit }
    val time = remember(row, zone) { row.time?.let { DateTimeFormatter.ofPattern(
        "EEE d MMM yyyy, HH:mm:ss.SSS", Locale.getDefault(),
    ).format(Instant.ofEpochMilli(it).atZone(zone)) } }
    val message = remember(row) { row.message }
    val fields = remember(row) { parseFields(message) }
    val labels = remember(row) { (row.labels + row.extras).toSortedMap() }
    val links = remember(row) { row.links }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                SmallTag(stringResource(row.level.label), container = row.level.color.copy(alpha = 0.22f), content = colors.onSurface)
                if (time != null) Text(time, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
            }
            IconButton(
                { onPrevious?.invoke() }, enabled = onPrevious != null,
            ) { Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.dash_content_logs_previous)) }
            IconButton(
                { onNext?.invoke() }, enabled = onNext != null,
            ) { Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.dash_content_logs_next)) }
        }
        val text = remember(row, colors) { logText(row, true, true, emptyList(), colors, limit = 100_000) }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Surface(Modifier.fillMaxWidth().padding(vertical = 12.dp), MaterialTheme.shapes.large, colors.surfaceContainerHighest) {
                SelectionContainer {
                    Text(
                        text, Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
                        ),
                    )
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton(Icons.Outlined.ContentCopy, stringResource(R.string.assistant_copy)) { copy(message) }
            SmallButton(Icons.Outlined.Share, stringResource(R.string.assistant_share)) { ExternalLinks.share(context, null, message) }
        }
        if (links.isNotEmpty()) FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
            links.forEach { link -> AssistChip(
                { onLink(link) }, { Text(link.title.ifEmpty { link.url }, maxLines = 1) },
                leadingIcon = { Icon(Icons.Outlined.Link, null, Modifier.size(18.dp)) },
            ) }
        }
        Facts(stringResource(R.string.dash_content_logs_labels), labels, copy)
        Facts(stringResource(R.string.dash_content_logs_fields), fields.filter { (name, value) -> labels[name] != value }, copy)
    }
}

@Composable
private fun SmallButton(icon: ImageVector, label: String, onClick: () -> Unit) =
    FilledTonalButton(onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
        Icon(icon, null, Modifier.padding(end = 8.dp).size(18.dp))
        Text(label)
    }

/** Names and values; a tap copies the value. */
@Composable
internal fun Facts(title: String?, facts: Map<String, String>, copy: (String) -> Unit) {
    if (facts.isEmpty()) return
    val copyLabel = stringResource(R.string.assistant_copy)
    if (title != null) ListHeading(title, Modifier.padding(top = 8.dp))
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            facts.entries.forEachIndexed { i, (name, value) ->
                if (i > 0) HorizontalDivider(
                    Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
                Column(
                    Modifier.fillMaxWidth().clickable(onClickLabel = copyLabel) { copy(value) }.heightIn(min = 48.dp).padding(
                        horizontal = 14.dp, vertical = 7.dp,
                    ),
                    Arrangement.Center,
                ) {
                    Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        value.ifEmpty { "–" },
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFeatureSettings = "tnum", textDirection = TextDirection.ContentOrLtr,
                        ),
                    )
                }
            }
        }
    }
}
