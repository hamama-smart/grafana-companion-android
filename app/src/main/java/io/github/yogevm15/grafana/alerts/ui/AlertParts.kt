package io.github.yogevm15.grafana.alerts.ui

import android.text.BidiFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.AlertsProblem
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.dashboard.ui.okColor
import io.github.yogevm15.grafana.dashboard.ui.warningColor
import kotlinx.coroutines.delay

// What the list of alert rules and the page of one rule have in common.

/** What time it is. Tests hold it still. */
internal val LocalAlertClock = staticCompositionLocalOf<() -> Long> { System::currentTimeMillis }

/** The time, which goes on while the screen is seen, so that "for 12 min" stays true. */
@Composable
internal fun rememberNow(): Long {
    val clock = LocalAlertClock.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(clock(), clock, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = clock()
                delay(10_000)
            }
        }
    }
    return now
}

/** How a state looks everywhere: never by its color alone. */
@Immutable
internal class StateLook(
    val icon: ImageVector, val container: Color, val content: Color, /** For dots, lines and icons on a plain ground. */ val accent: Color, val label: Int,
)

@Composable
internal fun lookOf(state: RuleState): StateLook {
    val colors = MaterialTheme.colorScheme
    // No scheme has colors for warnings.
    val isDark = colors.surface.red < 0.5f
    val amber = if (isDark) Color(0xFF5A3F00) to Color(0xFFFFDEA6) else Color(0xFFFFE1A8) to Color(0xFF5B4000)
    // A third color made from the wallpaper can be anything, but fine is green everywhere.
    val green = if (isDark) Color(0xFF1F4D2C) to Color(0xFFB9F1C4) else Color(0xFFC8EFCF) to Color(0xFF0E5125)
    return when (state) {
        RuleState.FIRING -> StateLook(Icons.Rounded.NotificationsActive, colors.errorContainer, colors.onErrorContainer, colors.error, R.string.alert_rule_firing)
        RuleState.ERROR -> StateLook(Icons.Rounded.ErrorOutline, colors.errorContainer, colors.onErrorContainer, colors.error, R.string.alert_rule_error)
        RuleState.PENDING -> StateLook(Icons.Rounded.HourglassTop, amber.first, amber.second, warningColor(), R.string.alert_rule_pending)
        RuleState.NO_DATA -> StateLook(
            Icons.Rounded.HelpOutline, colors.surfaceContainerHighest, colors.onSurface, colors.onSurfaceVariant, R.string.alert_rule_no_data,
        )
        RuleState.RECOVERING -> StateLook(
            Icons.Rounded.Restore, colors.secondaryContainer, colors.onSecondaryContainer, colors.secondary, R.string.alert_rule_recovering,
        )
        RuleState.NORMAL -> StateLook(Icons.Rounded.CheckCircle, green.first, green.second, okColor(), R.string.alert_rule_normal)
        RuleState.PAUSED -> StateLook(
            Icons.Rounded.PauseCircle, colors.surfaceContainerHighest, colors.onSurfaceVariant, colors.outline, R.string.alert_rule_paused,
        )
    }
}

/** The one or two largest units of a length of time, such as 2 h and 5 min. */
internal fun spanParts(ms: Long, withSeconds: Boolean = false): List<Pair<Int, Char>> {
    val seconds = (ms / 1000).coerceAtLeast(0)
    val units = listOf(seconds / 86_400 to 'd', seconds % 86_400 / 3600 to 'h', seconds % 3600 / 60 to 'm', seconds % 60 to 's')
        .let { if (withSeconds) it else it.dropLast(1) }
    val first = units.indexOfFirst { it.first > 0 }
    if (first < 0) return listOf(0 to units.last().second)
    val isLong = units[first].second == 'd' && units[first].first >= 10
    return units.drop(first).take(if (isLong) 1 else 2).filter { it.first > 0 }.map { (amount, unit) -> amount.toInt() to unit }
}

/** "12 min", "2 h 5 min", "3 d 4 h", which stay on one line. */
@Composable
internal fun spanLabel(ms: Long, withSeconds: Boolean = false): String = spanParts(ms, withSeconds).map { (amount, unit) ->
    if (unit == 'd') pluralStringResource(R.plurals.unit_days, amount, amount) else stringResource(
        when (unit) {
            'h' -> R.string.unit_hours
            'm' -> R.string.unit_minutes
            else -> R.string.unit_seconds
        }, amount,
    )
}.joinToString(" ").replace(' ', '\u00A0')

private const val MINUTE = 60_000L

/** The state in a few words: "Firing for 12 min", "Pending: fires in 3 min". */
@Composable
internal fun stateSentence(state: RuleState, since: Long?, pendingMs: Long, now: Long): String {
    val label = stringResource(lookOf(state).label)
    if (since == null || state == RuleState.NORMAL || state == RuleState.PAUSED) return label
    val span = now - since
    return when {
        state == RuleState.PENDING -> {
            val left = since + pendingMs - now
            when {
                pendingMs <= 0 -> label
                left <= 0 -> stringResource(R.string.alert_rule_pending_now)
                left < MINUTE -> stringResource(R.string.alert_rule_pending_soon)
                // Rounded up: it doesn't fire before that.
                else -> stringResource(R.string.alert_rule_pending_in, spanLabel(left + MINUTE - 1))
            }
        }
        span < MINUTE -> stringResource(R.string.alert_rule_state_new, label)
        else -> stringResource(R.string.alert_rule_state_for, label, spanLabel(span))
    }
}

/** A word on a small colored ground. */
@Composable
internal fun Tag(text: String, container: Color, content: Color, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier.background(container, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 3.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(14.dp), tint = content)
        Text(text, style = MaterialTheme.typography.labelMedium, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** How bad it is, as the author of the rule said. Nothing is critical about a rule that is fine. */
@Composable
internal fun SeverityTag(severity: String, state: RuleState, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val isCalm = state == RuleState.NORMAL || state == RuleState.PAUSED
    val (container, content) = when (if (isCalm) "" else severity.lowercase()) {
        "critical", "page", "emergency", "disaster", "p1", "sev1" -> colors.error to colors.onError
        "warning", "high", "major", "error", "p2", "sev2" -> lookOf(RuleState.PENDING).let { it.container to it.content }
        else -> colors.surfaceContainerHighest to colors.onSurfaceVariant
    }
    Tag(severity, container, content, modifier.widthIn(max = 160.dp))
}

/** Labels as small tags, the name quieter than the value. They read left to right in every language. */
@Composable
internal fun LabelTags(labels: Map<String, String>, modifier: Modifier = Modifier, container: Color = MaterialTheme.colorScheme.surfaceContainerHighest) {
    val quiet = SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(modifier, Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
        labels.forEach { (name, value) ->
            Text(
                buildAnnotatedString {
                    append('\u2066')
                    withStyle(quiet) { append("$name ") }
                    withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(value) }
                    append('\u2069')
                },
                Modifier.background(container, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
internal fun problemText(problem: AlertsProblem): String = when (problem) {
    AlertsProblem.NotAllowed -> stringResource(R.string.alert_rule_not_allowed)
    AlertsProblem.Offline -> stringResource(R.string.offline_title)
    is AlertsProblem.Failed -> stringResource(R.string.problem_refused_by_grafana, BidiFormatter.getInstance().unicodeWrap(problem.message))
}

/** Says that what is shown is from before. */
@Composable
internal fun OldDataBanner(problem: AlertsProblem, onRetry: () -> Unit, modifier: Modifier = Modifier, /** Such as "Updated 5 min ago". */ details: String? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, shape = MaterialTheme.shapes.large,
        color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(Icons.Rounded.CloudOff, null, Modifier.size(20.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(problemText(problem), style = MaterialTheme.typography.titleSmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                if (details != null) Text(details, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onRetry) { Text(stringResource(R.string.action_retry), color = colors.onSecondaryContainer) }
        }
    }
}

/** A dot in the color of a state, next to words that say the same. */
@Composable
internal fun StateDot(state: RuleState, modifier: Modifier = Modifier) = Box(modifier.size(8.dp).background(lookOf(state).accent, CircleShape))
