package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.field.DatePattern
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.parseTime
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.field.toFixed
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.matrix.orElse
import io.github.yogevm15.grafana.dashboard.panels.stat.content
import io.github.yogevm15.grafana.dashboard.panels.stat.readableOn
import java.time.ZoneId
import org.json.JSONObject

internal enum class Health(val colorKey: String, val label: Int, val icon: ImageVector) {
    DISABLED("disable", R.string.dash_community_status_disabled, Icons.Rounded.PauseCircle),
    CRITICAL("crit", R.string.dash_community_status_critical, Icons.Rounded.Error),
    WARNING("warn", R.string.dash_community_status_warning, Icons.Rounded.Warning),
    OK("ok", R.string.dash_community_status_ok, Icons.Rounded.CheckCircle),
    NO_DATA("disable", R.string.dash_community_status_no_data, Icons.Rounded.HelpOutline),
}

internal class StatusLine(
    val name: String, val value: String?, val health: Health, /** Stands apart from the alerts. */ val isNote: Boolean, val isBold: Boolean, val isItalic: Boolean, val links: List<ResolvedLink>,
) {
    val text: String get() = if (value.isNullOrEmpty()) name else "$name – $value"
}

/** What a status panel shows: the worst first. Those that are fine only when they're set to always be there. */
internal fun statusLines(frames: List<DisplayFrame>, zone: ZoneId): List<StatusLine> = frames.mapNotNull { frame ->
    val field = frame.fields.firstOrNull { it.field.name.lowercase() != "time" } ?: return@mapNotNull null
    val custom = field.config.custom
    val value = reduce(field.field, custom.text("aggregation") ?: "last")
    val thresholds = custom.obj("thresholds")
    val always = custom.text("displayAliasType") == "Always"
    val (health, text) = judged(field, value, thresholds, custom, zone)
    if (health == null && !always) return@mapNotNull null
    val shows = when (custom.text("displayValueWithAlias") ?: "When Alias Displayed") {
        "When Alias Displayed" -> true
        "Warning / Critical" -> health == Health.WARNING || health == Health.CRITICAL
        "Critical Only" -> health == Health.CRITICAL
        else -> false
    }
    val cut = custom.text("valueDisplayRegex")?.let { runCatching { Regex(it) }.getOrNull() }
    val row = field.field.values.lastIndex
    StatusLine(
        field.config.displayName?.let { field.name } ?: frame.name ?: field.name, if (shows) text?.let { cut?.replaceFirst(it, "") ?: it } else null, health ?: Health.OK,
        isNote = health == null && custom.text("displayType") == "Annotation",
        isBold = health != null && custom.text("fontFormat") == "Bold", isItalic = health != null && custom.text("fontFormat") == "Italic", links = field.links(row),
    )
}.sortedBy { it.health }

/** How a value is, null when there's nothing to say about it, and how it's written. */
private fun judged(field: DisplayField, value: Any?, thresholds: JSONObject?, custom: JSONObject, zone: ZoneId): Pair<Health?, String?> {
    val crit = thresholds?.text("crit")
    val warn = thresholds?.text("warn")
    fun bySameText(text: String) = if (text == crit) Health.CRITICAL else if (text == warn) Health.WARNING else null
    return when (thresholds?.text("valueHandler") ?: "Number Threshold") {
        "Number Threshold" -> {
            val v = numberOf(value)
            // Without any it's the settings a new panel starts with; one that is left empty counts as zero in JavaScript.
            fun limit(key: String, otherwise: Double) = if (thresholds == null) otherwise else if (thresholds.has(key)) thresholds.text(key)?.toDoubleOrNull() ?: 0.0 else null
            val c = limit("crit", 90.0)
            val w = limit("warn", 70.0)
            val health = when {
                v.isNaN() -> null
                // Old panels may have only one of them, or none.
                c == null || w == null -> if (c != null && v >= c) Health.CRITICAL else if (w != null && v >= w) Health.WARNING else null
                w <= c && c <= v || w >= c && c >= v -> Health.CRITICAL
                w <= v && v <= c || w >= v && v >= c -> Health.WARNING
                else -> null
            }
            health to if (!v.isFinite()) "–" else field.config.unit?.let { formatNumber(v, it, field.config.decimals, zone).full } ?: toFixed(v, field.config.decimals)
        }
        "String Threshold" -> textOf(value).let { bySameText(it) to it.ifEmpty { "–" } }
        "Date Threshold" -> {
            val ms = if (value is String) parseTime(value) else numberOf(value)
            bySameText(textOf(value)) to DatePattern(custom.text("dateFormat") ?: DatePattern.FULL).format(ms, zone)
        }
        "Disable Criteria" -> (if (textOf(value) == custom.text("disabledValue").orEmpty()) Health.DISABLED else null) to null
        else -> null to null
    }
}

/** How a whole system is, as one color, with the names of what isn't fine. */
@Composable
fun StatusPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val all = remember(props.frames, props.zone) { statusLines(props.frames, props.zone) }
    val hasDisabled = all.any { it.health == Health.DISABLED }
    val whole = when {
        all.isNotEmpty() -> all.minOf { it.health }
        props.frames.isEmpty() && options.optBoolean("isGrayOnNoData") -> Health.NO_DATA
        else -> Health.OK
    }
    val shown = if (hasDisabled && options.optBoolean("isHideAlertsOnDisable")) all.filter { it.health == Health.DISABLED } else all
    val mode = options.text("colorMode") ?: "Panel"
    val isQuiet = whole == Health.OK && options.optBoolean("isIgnoreOKColors")
    fun color(health: Health): Color {
        val otherwise = when (health) {
            Health.CRITICAL -> "red"
            Health.WARNING -> "orange"
            Health.OK -> "green"
            else -> "gray"
        }
        return namedColor(options.obj("colors")?.text(health.colorKey) ?: otherwise, props.isDark).orElse(namedColor(otherwise, props.isDark)).orElse(Color.Gray)
    }
    val card = MaterialTheme.colorScheme.surfaceContainerLow
    val isFilled = mode == "Panel" && !isQuiet
    val ground by animateColorAsState(if (isFilled) color(whole).compositeOver(card) else card, label = "status")
    val ink = if (isFilled) ground.content() else MaterialTheme.colorScheme.onSurface
    fun inkOf(health: Health) = if (mode == "Metric" && !(health == Health.OK && options.optBoolean("isIgnoreOKColors"))) color(health).compositeOver(card).readableOn(card) else ink
    val url = options.text("clusterUrl")?.let { props.interpolator.replace(it) }
    val name = options.text("clusterName")?.let { props.interpolator.replace(it) }

    BoxWithConstraints(modifier.fillMaxSize().then(if (isFilled) Modifier.background(ground) else Modifier)) {
        val density = LocalDensity.current
        val lineStyle = if (maxHeight < 130.dp) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium
        val line = with(density) { lineStyle.lineHeight.toDp() } + 4.dp
        // On a third of a phone, words would be cut off after a few letters.
        val isNarrow = maxWidth < 160.dp
        val titleStyle = if (isNarrow) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge
        // Only between words, never within one.
        val titleLines = if (isNarrow && name != null && ' ' in name) 2 else 1
        val title = with(density) { titleStyle.lineHeight.toDp() } * if (name == null) 1f else titleLines + 0.8f
        val room = if (props.isExpanded) Int.MAX_VALUE else ((maxHeight - 30.dp - title) / line).toInt().coerceAtLeast(0)
        val most = options.opt("maxAlertNumber").asDouble()?.toInt()?.takeIf { it >= 0 } ?: Int.MAX_VALUE
        val alerts = shown.filterNot { it.isNote }
        val notes = shown.filter { it.isNote }
        // The line that says how many are left out needs room as well.
        val fits = minOf(most, if (alerts.size + notes.size > room) (room - 1).coerceAtLeast(0) else room)
        Column(
            Modifier.fillMaxSize().then(if (props.isExpanded) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(horizontal = if (isNarrow) 8.dp else 16.dp, vertical = 12.dp),
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            Row(
                if (url.isNullOrBlank()) Modifier else Modifier.clickable { props.host.openUrl(url) }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
            ) {
                Icon(whole.icon, null, Modifier.size(if (isNarrow) 20.dp else 24.dp), tint = inkOf(whole))
                Text(
                    name ?: stringResource(whole.label), color = inkOf(whole), style = titleStyle, fontWeight = FontWeight.SemiBold,
                    maxLines = titleLines, overflow = TextOverflow.Ellipsis,
                )
            }
            if (name != null) Text(stringResource(whole.label), color = inkOf(whole).copy(alpha = 0.85f), style = MaterialTheme.typography.labelLarge)
            if (fits > 0 && alerts.isNotEmpty()) Spacer(Modifier.size(6.dp))
            alerts.take(fits).forEach { Line(it, inkOf(it.health), lineStyle, props) }
            val left = alerts.size - minOf(fits, alerts.size) + if (fits - alerts.size >= notes.size) 0 else notes.size - (fits - alerts.size).coerceAtLeast(0)
            notes.take((fits - alerts.size).coerceAtLeast(0)).forEach { Line(it, inkOf(it.health).copy(alpha = 0.8f), lineStyle, props) }
            if (left > 0) Text(pluralStringResource(R.plurals.dash_community_more, left, left), color = ink.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun Line(line: StatusLine, color: Color, style: TextStyle, props: PanelProps) = Text(
    line.text, Modifier.fillMaxWidth().then(if (line.links.isEmpty()) Modifier else Modifier.clickable { props.open(line.name, line.links) }).padding(vertical = 2.dp),
    color = color, style = style.tabular, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
    fontWeight = if (line.isBold) FontWeight.Bold else FontWeight.Medium, fontStyle = if (line.isItalic) FontStyle.Italic else FontStyle.Normal,
)
