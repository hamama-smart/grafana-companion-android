package io.github.yogevm15.grafana.alerts.ui.list

import android.text.BidiFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SpaceDashboard
import androidx.compose.material.icons.rounded.DataThresholding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.AlertActions
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.ui.SeverityTag
import io.github.yogevm15.grafana.alerts.ui.Tag
import io.github.yogevm15.grafana.alerts.ui.stateSentence
import io.github.yogevm15.grafana.ui.components.RowIcon
import io.github.yogevm15.grafana.ui.components.joinDetails
import io.github.yogevm15.grafana.ui.components.rowColors
import io.github.yogevm15.grafana.ui.components.rowShapes

private const val MAX_TAGS = 3

@Composable
internal fun RuleRow(
    item: RuleItem, index: Int, count: Int, columns: Int, now: State<Long>,
    /** Not where the folder is written above. */
    showsFolder: Boolean,
    /** The rule is open next to the list. */
    isSelected: Boolean, canSilence: Boolean, actions: AlertActions, onSilence: (Rule) -> Unit, modifier: Modifier = Modifier,
) {
    val rule = item.rule
    val status = item.status
    val look = statusLook(status)
    val hasLargeText = LocalDensity.current.fontScale >= 1.3f
    var isMenuOpen by remember { mutableStateOf(false) }
    val offersSilence = canSilence && rule.canBeSilenced && !rule.isRecording && status != RuleStatus.SILENCED
    Box(modifier) {
        SegmentedListItem(
            onClick = { actions.onOpenRule(rule.id) },
            shapes = rowShapes(index, count, columns),
            colors = if (isSelected) rowColors().copy(containerColor = MaterialTheme.colorScheme.secondaryContainer) else rowColors(),
            modifier = Modifier.heightIn(min = 72.dp).semantics { if (isSelected) selected = true },
            // Beside a text of many lines the icon belongs to the name.
            verticalAlignment = if (status.isProblem || status == RuleStatus.SILENCED) Alignment.Top else Alignment.CenterVertically,
            onLongClick = { isMenuOpen = true },
            onLongClickLabel = stringResource(R.string.action_more),
            leadingContent = {
                val icon = if (rule.isRecording && !status.isProblem) Icons.Rounded.DataThresholding else look.icon
                RowIcon(icon, container = look.container, content = look.content)
            },
            supportingContent = { Details(item, now, showsFolder, hasLargeText) },
            trailingContent = if (offersSilence && status.isProblem) {
                {
                    IconButton(onClick = { onSilence(rule) }) {
                        Icon(
                            Icons.Outlined.NotificationsOff, stringResource(R.string.alerts_list_silence_named, rule.name),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                null
            },
        ) {
            Text(ownDirection(rule.name), maxLines = if (hasLargeText) 3 else 2, overflow = TextOverflow.Ellipsis)
        }
        RuleMenu(item, isMenuOpen, offersSilence, actions, onSilence) { isMenuOpen = false }
    }
}

@Composable
private fun Details(item: RuleItem, now: State<Long>, showsFolder: Boolean, hasLargeText: Boolean) {
    val rule = item.rule
    val status = item.status
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val isLoud = status == RuleStatus.FIRING || status == RuleStatus.ERROR
        val sentence = if (rule.isRecording && status == RuleStatus.NORMAL) stringResource(R.string.alerts_list_recording)
        else stateSentence(if (status == RuleStatus.ERROR) RuleState.ERROR else rule.state, rule.since, rule.pendingMs, now.value)
        Text(
            joinDetails(
                stringResource(R.string.alerts_list_state_silenced).takeIf { status == RuleStatus.SILENCED },
                sentence,
                if (rule.instances.size > 1 && item.firing > 0) stringResource(R.string.alerts_list_some_firing, item.firing, rule.instances.size) else null,
                stringResource(R.string.alerts_list_recording).takeIf { rule.isRecording && status != RuleStatus.NORMAL },
                rule.folder.takeIf { showsFolder && it.isNotEmpty() },
            ).let { line -> if (isLoud) line.colored(sentence, MaterialTheme.colorScheme.error) else AnnotatedString(line) },
            maxLines = if (hasLargeText) 3 else 2, overflow = TextOverflow.Ellipsis,
        )
        val text = rule.error?.takeIf { status == RuleStatus.ERROR } ?: item.summary.takeIf { status.isProblem || status == RuleStatus.SILENCED }
        if (text != null) Text(ownDirection(text), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Tags(item)
    }
}

/** Someone else's text keeps its own writing direction, so that a full stop stays at its end. */
private fun ownDirection(text: String): String = BidiFormatter.getInstance().unicodeWrap(text)

private fun String.colored(part: String, color: Color): AnnotatedString = buildAnnotatedString {
    append(this@colored)
    val start = this@colored.indexOf(part)
    if (start >= 0) addStyle(SpanStyle(color = color), start, start + part.length)
}

/** The severity and a few more, or a long list would be all tags. */
@Composable
private fun Tags(item: RuleItem) {
    val severity = item.rule.severity
    if (severity == null && item.tags.isEmpty()) return
    val shown = item.tags.take(MAX_TAGS)
    FlowRow(
        Modifier.padding(top = 2.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp), maxLines = 2,
    ) {
        if (severity != null) {
            SeverityTag(severity, item.status.state)
        }
        // They read left to right in every language.
        shown.forEach { (name, value) -> PlainTag("\u2066$name=$value\u2069") }
        if (item.tags.size > shown.size) PlainTag(stringResource(R.string.alerts_list_more_tags, item.tags.size - shown.size))
    }
}

@Composable
private fun PlainTag(text: String) =
    Tag(text, MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.widthIn(max = 200.dp))

@Composable
private fun RuleMenu(
    item: RuleItem, isOpen: Boolean, offersSilence: Boolean, actions: AlertActions, onSilence: (Rule) -> Unit, onDismiss: () -> Unit,
) {
    val rule = item.rule
    DropdownMenu(expanded = isOpen, onDismissRequest = onDismiss) {
        @Composable
        fun entry(icon: ImageVector, label: String, run: () -> Unit) = DropdownMenuItem(
            text = { Text(label) }, leadingIcon = { Icon(icon, contentDescription = null) },
            onClick = {
                onDismiss()
                run()
            },
        )
        if (offersSilence) entry(Icons.Outlined.NotificationsOff, stringResource(R.string.alerts_list_silence)) { onSilence(rule) }
        actions.onAskAssistant?.let { ask ->
            entry(Icons.Outlined.AutoAwesome, stringResource(if (item.firing > 0) R.string.alerts_list_ask_why else R.string.page_ask)) { ask(rule) }
        }
        item.dashboard?.let { (uid, panel) ->
            entry(Icons.Outlined.SpaceDashboard, stringResource(R.string.alerts_list_dashboard)) { actions.onOpenDashboard(uid, panel) }
        }
        rule.annotations["runbook_url"]?.ifBlank { null }?.let { url ->
            entry(Icons.AutoMirrored.Outlined.MenuBook, stringResource(R.string.alerts_list_runbook)) { actions.onOpenUrl(url) }
        }
        entry(Icons.Outlined.Share, stringResource(R.string.page_share)) { actions.onShare(rule) }
        actions.onCopyLink?.let { copy -> entry(Icons.Outlined.ContentCopy, stringResource(R.string.page_copy_link)) { copy(rule) } }
        entry(Icons.Outlined.Language, stringResource(R.string.dash_shell_open_web)) { actions.onOpenWebPage(rule.id) }
    }
}
