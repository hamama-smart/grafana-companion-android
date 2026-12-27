package io.github.yogevm15.grafana.alerts.ui.rule

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.Silence
import io.github.yogevm15.grafana.alerts.ui.SeverityTag
import io.github.yogevm15.grafana.alerts.ui.Tag
import io.github.yogevm15.grafana.alerts.ui.lookOf
import io.github.yogevm15.grafana.alerts.ui.stateSentence
import io.github.yogevm15.grafana.assistant.ui.markdown.CopyButton
import io.github.yogevm15.grafana.assistant.ui.markdown.Markdown
import io.github.yogevm15.grafana.dashboard.ui.LocalPulse
import io.github.yogevm15.grafana.dashboard.ui.PanelSkeleton
import io.github.yogevm15.grafana.dashboard.ui.isolated
import kotlinx.coroutines.delay

/** What someone who was just woken up needs to know: is it on, since when, what is it, how bad. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Hero(env: RuleEnv) {
    val rule = env.rule
    val look = lookOf(rule.state)
    val colors = MaterialTheme.colorScheme
    // Once it's silenced nobody has to be alarmed any more.
    val isQuiet = rule.isSilenced
    val container by animateColorAsState(if (isQuiet) colors.surfaceContainer else look.container, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "state")
    val content = if (isQuiet) colors.onSurface else look.content
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = container, contentColor = content) {
        Announcement(stringResource(if (isQuiet) R.string.alert_rule_silenced else look.label))
        Column(Modifier.semantics(mergeDescendants = true) {}.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(
                    Modifier.size(56.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(if (isQuiet) look.container else look.content), contentAlignment = Alignment.Center,
                ) { Icon(look.icon, null, Modifier.size(30.dp), tint = if (isQuiet) look.content else look.container) }
                Text(
                    stateSentence(rule.state, rule.since, rule.pendingMs, env.now), Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineMediumEmphasized,
                )
            }
            Text(
                rule.name.isolated(), Modifier.padding(top = 16.dp).semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized,
                maxLines = 4, overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOf(rule.folder, rule.group).filter { it.isNotBlank() }.joinToString(" › ") { it.isolated() }, Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            // Written for the bad times: on other days it says what would be wrong.
            val isTrue = rule.state == RuleState.FIRING || rule.state == RuleState.PENDING || rule.state == RuleState.RECOVERING
            annotationOf(rule, "summary")?.let {
                Text(
                    if (isTrue) it else stringResource(R.string.alert_rule_when_fires, it.isolated()), Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content), maxLines = 8, overflow = TextOverflow.Ellipsis,
                )
            }
            Facts(env, isQuiet)
        }
    }
}

/** Tells TalkBack users when the state changes. The header itself would be read from start to end with every minute that it counts. */
@Composable
private fun Announcement(state: String) {
    var told by remember { mutableStateOf(state) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(state) {
        if (state == told) return@LaunchedEffect
        told = state
        text = state
        // Gone again before someone comes across it.
        delay(5_000)
        text = ""
    }
    if (text.isNotEmpty()) Box(Modifier.size(1.dp).semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = text
    })
}

/** How bad, how many, and the one it is when it's only one. */
@Composable
private fun Facts(env: RuleEnv, isQuiet: Boolean) {
    val rule = env.rule
    val colors = MaterialTheme.colorScheme
    val ground = if (isQuiet) colors.surfaceContainerHighest else colors.surface.copy(alpha = 0.6f)
    val alike = rule.instances.filter { it.state == rule.state }
    val only = alike.singleOrNull()?.takeIf { rule.state != RuleState.NORMAL && rule.state != RuleState.PAUSED }
    val name = only?.let { nameOf(it, distinctLabels(rule)) }.orEmpty()
    val value = only?.let { valueText(it.value, env.unit) }.orEmpty()
    val count = when {
        rule.instances.size < 2 -> null
        rule.state == RuleState.NORMAL || rule.state == RuleState.PAUSED -> pluralStringResource(R.plurals.alert_instances, rule.instances.size, rule.instances.size)
        else -> stringResource(R.string.alert_rule_count_of, alike.size, rule.instances.size)
    }
    val hasSeverity = !rule.severity.isNullOrBlank()
    val isRecording = rule.isRecording
    if (!hasSeverity && count == null && name.isEmpty() && value.isEmpty() && !isRecording) return
    FlowRow(Modifier.padding(top = 14.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        if (isRecording) Tag(stringResource(R.string.alert_rule_recording), ground, colors.onSurface)
        if (hasSeverity) {
            if (isQuiet || rule.state == RuleState.NORMAL || rule.state == RuleState.PAUSED) Tag(rule.severity.orEmpty(), ground, colors.onSurface, Modifier.widthIn(max = 160.dp))
            else SeverityTag(rule.severity.orEmpty(), rule.state)
        }
        if (count != null) Tag(count, ground, colors.onSurface)
        if (name.isNotEmpty() || value.isNotEmpty()) Tag(
            listOf(value, name).filter { it.isNotEmpty() }.joinToString("  "), ground, colors.onSurface, Modifier.widthIn(max = 320.dp),
        )
    }
}

/** Who keeps it quiet, how long and why, and the way out of it. */
@Composable
internal fun SilenceBanner(silence: Silence, env: RuleEnv) {
    val colors = MaterialTheme.colorScheme
    val rule = env.rule
    val coverage = Coverage(silence.matchers)
    val firing = rule.instances.filter { it.state == RuleState.FIRING }
    val part = firing.count { silence.id in it.silencedBy || coverage.covers(rule, it) }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = if (env.canSilence) 4.dp else 16.dp)) {
            Row(Modifier.semantics(mergeDescendants = true) {}.padding(end = 12.dp), Arrangement.spacedBy(14.dp)) {
                Icon(if (silence.isPending) Icons.Rounded.Schedule else Icons.Rounded.NotificationsOff, null, Modifier.padding(top = 1.dp).size(22.dp))
                Column(Modifier.weight(1f)) {
                    val until = momentLabel(silence.endsAt, env.now)
                    Text(
                        when {
                            silence.isPending -> stringResource(R.string.alert_rule_silence_from, momentLabel(silence.startsAt, env.now), until)
                            part in 1..<firing.size -> stringResource(R.string.alert_rule_silenced_some, part, firing.size, until)
                            else -> stringResource(R.string.alert_rule_silenced_until, until)
                        }, style = MaterialTheme.typography.titleMedium,
                    )
                    // Names and words of people keep their own direction.
                    if (silence.createdBy.isNotBlank()) Text(
                        stringResource(R.string.alert_rule_by, silence.createdBy.isolated()), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium,
                    )
                    if (silence.comment.isNotBlank()) Text(
                        silence.comment, Modifier.fillMaxWidth().padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                        maxLines = 4, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (env.canSilence) Row(Modifier.align(Alignment.End), Arrangement.spacedBy(4.dp)) {
                val isEnding = env.ending == silence.id
                TextButton({ env.onEndSilence(silence) }, enabled = env.ending == null) {
                    if (isEnding) Progress() else Text(stringResource(R.string.alert_rule_end_now), color = colors.onSecondaryContainer)
                }
                TextButton({ env.onSilence(null, silence) }, enabled = !isEnding) { Text(stringResource(R.string.alert_rule_change), color = colors.onSecondaryContainer) }
            }
        }
    }
}

/** The whole error, to read and to copy. */
@Composable
internal fun ErrorCard(error: String, copy: (String) -> Unit) = Surface(
    Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer,
) {
    Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.alert_rule_error_title), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            CopyButton(stringResource(R.string.alert_rule_copy_error)) { copy(error) }
        }
        SelectionContainer {
            Text(error, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
        }
    }
}

@Composable
internal fun Description(text: String) = Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
    Markdown(text, Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
}

/** In place of a rule that nothing is known of yet. */
@Composable
internal fun RuleSkeleton(modifier: Modifier = Modifier) {
    val loading = stringResource(R.string.page_loading)
    val colors = MaterialTheme.colorScheme
    Column(modifier.padding(top = 10.dp).clearAndSetSemantics { contentDescription = loading }, Arrangement.spacedBy(12.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainer) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Bone(Modifier.size(56.dp))
                    Bone(Modifier.fillMaxWidth(0.7f).height(28.dp))
                }
                Bone(Modifier.padding(top = 20.dp).fillMaxWidth(0.8f).height(20.dp))
                Bone(Modifier.padding(top = 10.dp).fillMaxWidth(0.4f).height(12.dp))
                Bone(Modifier.padding(top = 20.dp).fillMaxWidth().height(12.dp))
                Spacer(Modifier.height(8.dp))
            }
        }
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow) {
            PanelSkeleton("timeseries", Modifier.fillMaxWidth().height(260.dp).padding(20.dp))
        }
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainer) {
            Column(Modifier.padding(20.dp), Arrangement.spacedBy(16.dp)) { listOf(0.7f, 0.5f, 0.6f).forEach { Bone(Modifier.fillMaxWidth(it).height(14.dp)) } }
        }
    }
}

@Composable
internal fun Bone(modifier: Modifier) {
    val pulse = LocalPulse.current
    Spacer(modifier.graphicsLayer { alpha = pulse?.value ?: 1f }.background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(50)))
}
