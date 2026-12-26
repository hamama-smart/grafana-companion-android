package io.github.yogevm15.grafana.assistant.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Toll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.formatTokens
import io.github.yogevm15.grafana.assistant.net.MonthlyUsage
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

fun formatDollars(v: Double): String = if (v > 0 && v < 0.01) "<$0.01" else "$" + String.format(Locale.US, "%.2f", v)

/** "January 1". Months start at midnight UTC. */
@Composable
private fun resetDay(at: Instant): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMMd"), locale).withZone(ZoneOffset.UTC).format(at)
}

/** Above the message field: the monthly limit is near, or reached. */
@Composable
fun UsageBanner(usage: MonthlyUsage, onCheck: () -> Unit, onDismiss: () -> Unit) {
    val limit = usage.limit ?: return
    val total = "\u2068${formatDollars(limit)}\u2069"
    val day = usage.resetsAt?.let { resetDay(it) }
    when {
        limit == 0.0 -> Banner(Icons.Outlined.ErrorOutline, stringResource(R.string.assistant_limit_none), stringResource(R.string.assistant_check_again), onCheck, error = true)
        usage.reached -> Banner(
            Icons.Outlined.ErrorOutline,
            stringResource(R.string.assistant_month_reached, total) + " " +
                if (day == null) stringResource(R.string.assistant_month_raise) else stringResource(R.string.assistant_month_resets_raise, day),
            stringResource(R.string.assistant_check_again), onCheck, error = true,
        )
        else -> Banner(
            Icons.Outlined.Toll,
            listOfNotNull(
                stringResource(R.string.assistant_month_near, usage.percent, total),
                day?.let { stringResource(R.string.assistant_month_resets, it) },
            ).joinToString(" "),
            null, {}, onDismiss,
        )
    }
}

/** In the settings: what was used this month. */
@Composable
fun UsageSummary(usage: MonthlyUsage, modifier: Modifier = Modifier) {
    val limit = usage.limit
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
            val used = formatDollars(usage.used)
            Column {
                Text(
                    if (limit == null || limit == 0.0) used else stringResource(R.string.assistant_month_of, used, formatDollars(limit)),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    stringResource(R.string.assistant_tokens, formatTokens(usage.tokens.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (limit != null && limit > 0) LinearProgressIndicator(
                { (usage.used / limit).toFloat().coerceIn(0f, 1f) },
                Modifier.fillMaxWidth().height(8.dp).clearAndSetSemantics {},
                color = if (usage.reached) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                drawStopIndicator = {},
            )
            val note = when {
                limit == null -> stringResource(R.string.assistant_month_no_limit)
                limit == 0.0 -> stringResource(R.string.assistant_limit_none)
                else -> usage.resetsAt?.let { stringResource(R.string.assistant_month_limit_resets, resetDay(it)) }
            }
            if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
