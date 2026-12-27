package io.github.yogevm15.grafana.alerts.ui.rule

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.ui.lookOf
import io.github.yogevm15.grafana.alerts.ui.spanLabel
import io.github.yogevm15.grafana.ui.components.SectionHeader
import io.github.yogevm15.grafana.ui.components.joinDetails
import java.time.ZoneId

private const val FIRST = 6
private const val STEP = 20
private const val DAY = 24 * 3_600_000L

private sealed interface HistoryLine {
    /** [ago] is 0 for today. */
    data class Day(val time: Long, val ago: Long) : HistoryLine
    class Change(val turn: Turn, val isFirst: Boolean, val isLast: Boolean) : HistoryLine
}

@Stable
internal class HistoryList(val turns: List<Turn>, private val lastDay: List<Stretch>, private val names: List<String>, count: MutableIntState) {
    var count by count
    val hasHistory get() = turns.isNotEmpty()

    fun LazyListScope.lines(env: RuleEnv) {
        val zone = ZoneId.systemDefault()
        val shown = turns.take(count)
        val lines = ArrayList<HistoryLine>()
        shown.forEachIndexed { i, turn ->
            val ago = daysBetween(turn.time, env.now, zone)
            val isNew = i == 0 || daysBetween(shown[i - 1].time, env.now, zone) != ago
            if (isNew) lines += HistoryLine.Day(turn.time, ago)
            val endsDay = i == shown.lastIndex || daysBetween(shown[i + 1].time, env.now, zone) != ago
            lines += HistoryLine.Change(turn, isNew, endsDay)
        }
        items(lines, contentType = { it is HistoryLine.Day }) { line ->
            when (line) {
                is HistoryLine.Day -> DayName(line, env.now)
                is HistoryLine.Change -> ChangeRow(line, names, env)
            }
        }
        if (count < turns.size) item("history-more", "more") { MoreButton(stringResource(R.string.alert_rule_show_more)) { count += STEP } }
    }

    fun LazyListScope.bar() {
        if (lastDay.isNotEmpty()) part("last-day") { LastDay(lastDay) }
    }
}

@Composable
internal fun rememberHistory(env: RuleEnv): HistoryList {
    val history = env.details?.history.orEmpty()
    val count = rememberSaveable { mutableIntStateOf(FIRST) }
    // Once a minute is often enough for a bar as long as a day.
    val minute = env.now / 60_000
    return remember(env.rule, history, minute) {
        HistoryList(
            turnsOf(history), if (history.isEmpty()) emptyList() else stretches(env.rule, history, env.now - DAY, env.now), distinctLabels(env.rule), count,
        )
    }
}

internal fun LazyListScope.history(list: HistoryList, env: RuleEnv) {
    // Null when it isn't kept or can't be read, which is nobody's concern at night.
    if (env.details?.history == null) return
    item("history", "header") { SectionHeader(stringResource(R.string.alert_rule_history), Modifier.padding(horizontal = 16.dp).padding(top = 8.dp)) }
    if (!list.hasHistory) {
        item("history-none", "none") {
            Text(stringResource(R.string.alert_rule_history_none), Modifier.padding(horizontal = 20.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    with(list) {
        bar()
        lines(env)
    }
}

/** The last day in one line: when it wasn't fine, and how much of it. Time runs from left to right in every language. */
@Composable
private fun LastDay(day: List<Stretch>) {
    val firing = day.filter { it.state == RuleState.FIRING }
    val words = if (firing.isEmpty()) stringResource(R.string.alert_rule_day_quiet) else {
        val times = pluralStringResource(R.plurals.alert_rule_day_fired, firing.size, firing.size)
        stringResource(R.string.alert_rule_day_total, times, spanLabel(maxOf(firing.sumOf { it.length }, 60_000)))
    }
    val looks = RuleState.entries.associateWith { lookOf(it).accent }
    val from = day.first().from
    val span = (day.last().to - from).coerceAtLeast(1).toFloat()
    val calm = looks.getValue(RuleState.NORMAL).copy(alpha = 0.45f)
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.semantics(mergeDescendants = true) {}.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(words, style = MaterialTheme.typography.titleSmall)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Canvas(Modifier.padding(top = 12.dp).fillMaxWidth().height(20.dp).clip(MaterialTheme.shapes.small)) {
                    val gap = 1.dp.toPx()
                    // Calm times first, so that a minute of trouble keeps its width.
                    day.sortedBy { it.state != RuleState.NORMAL }.forEach { s ->
                        val left = (s.from - from) / span * size.width
                        val width = maxOf(s.length / span * size.width, if (s.state == RuleState.NORMAL) 0f else 3.dp.toPx())
                        val at = minOf(left, size.width - width).coerceAtLeast(0f)
                        drawRect(if (s.state == RuleState.NORMAL) calm else looks.getValue(s.state), Offset(at, 0f), Size((width - gap).coerceAtLeast(1f), size.height))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics {}, Arrangement.SpaceBetween) {
                    listOf(stringResource(R.string.alert_rule_day_ago), stringResource(R.string.alert_rule_now)).forEach {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun DayName(day: HistoryLine.Day, now: Long) = Text(
    when (day.ago) {
        0L -> stringResource(R.string.time_today)
        1L -> stringResource(R.string.time_yesterday)
        else -> dayName(LocalContext.current, day.time, now)
    },
    Modifier.padding(horizontal = 20.dp).padding(top = 14.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** One change on the line of time: from what to what, when, what it was about. */
@Composable
private fun ChangeRow(line: HistoryLine.Change, names: List<String>, env: RuleEnv) {
    val turn = line.turn
    val look = lookOf(turn.state)
    val colors = MaterialTheme.colorScheme
    val before = stringResource(lookOf(stateOf(turn.from)).label)
    val after = stringResource(look.label)
    val rail = colors.outlineVariant
    val dot = look.accent
    val spoken = stringResource(R.string.alert_rule_changed, before, after)
    val first = turn.changes.first()
    val name = nameOf(first.labels, names.ifEmpty { ownLabels(first.labels, env.rule).keys.sorted() })
    // Large letters need the whole width.
    val isNarrow = LocalDensity.current.fontScale >= 1.5f
    val time = clockTime(LocalContext.current, turn.time)
    val value = if (turn.changes.size == 1) measured(first, env.condition)?.let { numberText(it, env.unit) } else null
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = 52.dp).padding(horizontal = 20.dp).drawBehind {
            val x = 8.dp.toPx().let { if (layoutDirection == LayoutDirection.Rtl) size.width - it else it }
            val y = 18.dp.toPx()
            val width = 2.dp.toPx()
            if (!line.isFirst) drawLine(rail, Offset(x, 0f), Offset(x, y - 8.dp.toPx()), width)
            if (!line.isLast) drawLine(rail, Offset(x, y + 8.dp.toPx()), Offset(x, size.height), width)
            drawCircle(dot, 5.dp.toPx(), Offset(x, y))
        }.padding(start = 28.dp, top = 6.dp, bottom = 10.dp), Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(Modifier.clearAndSetSemantics { contentDescription = spoken }, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Text(before, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                Text(
                    after, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                    color = if (turn.state == RuleState.NORMAL) colors.onSurface else dot, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            val more = turn.changes.size - 1
            val details = joinDetails(
                name.ifEmpty { null }?.let { if (more > 0) stringResource(R.string.alert_rule_and_more, it, more) else it }
                    ?: if (more > 0) pluralStringResource(R.plurals.alert_instances, more + 1, more + 1) else null,
                reasonWords(reasonOf(turn.to), turn.state),
            )
            if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (isNarrow) Text(joinDetails(time, value), style = MaterialTheme.typography.bodyMedium)
        }
        if (!isNarrow) Column(horizontalAlignment = Alignment.End) {
            Text(time, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = colors.onSurfaceVariant)
            if (value != null) Text(value, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
        }
    }
}

/** Why it is in a state, in words, when the state alone doesn't say it. */
@Composable
private fun reasonWords(reason: String?, state: RuleState): String? = when (reason) {
    null -> null
    "MissingSeries" -> stringResource(R.string.alert_rule_reason_missing)
    "NoData" -> if (state == RuleState.NO_DATA) null else stringResource(R.string.alert_rule_no_data)
    "Error" -> if (state == RuleState.ERROR) null else stringResource(R.string.alert_rule_error)
    "Paused" -> stringResource(R.string.alert_rule_paused)
    "Updated" -> stringResource(R.string.alert_rule_reason_updated)
    "RuleDeleted" -> stringResource(R.string.alert_rule_reason_deleted)
    else -> reason
}
