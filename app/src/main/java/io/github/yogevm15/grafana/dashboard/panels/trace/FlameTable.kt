package io.github.yogevm15.grafana.dashboard.panels.trace

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.tabular
import io.github.yogevm15.grafana.dashboard.panels.content.fadingEdge
import kotlin.math.abs
import kotlin.math.roundToInt

/** Two numbers for each function, and how to put them in order. */
private enum class Column { NAME, FIRST, SECOND }

/** The functions that take the most, whoever calls them. With two runs, the parts they take in each. */
@Composable
internal fun FlameTable(
    profile: Profile, colors: FlameColors, found: BooleanArray?, onPick: (label: Int) -> Unit, modifier: Modifier = Modifier,
) {
    val isDiff = profile.isDiff
    var by by rememberSaveable { mutableStateOf(Column.FIRST) }
    var isUp by rememberSaveable { mutableStateOf(false) }
    val rows = remember(profile, found, by, isUp) {
        val shown = if (found == null) profile.functions else profile.functions.filter { found[it.label] }
        val order: Comparator<Function> = when (by) {
            Column.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { profile.names[it.label] }
            Column.FIRST -> compareBy { if (isDiff) abs(difference(profile, it)) else it.self }
            Column.SECOND -> compareBy { it.total }
        }
        shown.sortedWith(if (isUp) order else order.reversed())
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(by, isUp, found) { scroll.scrollToItem(0) }
    // Numbers don't wrap, so their columns have to grow with the text.
    val width = 74.dp * LocalDensity.current.fontScale.coerceAtMost(1.6f)
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable
            fun Head(column: Column, label: Int, modifier: Modifier, isEnd: Boolean) {
                val isOn = by == column
                val state = stringResource(if (isUp) R.string.dash_trace_ascending else R.string.dash_trace_descending)
                Row(
                    modifier.heightIn(min = 48.dp).clickable {
                        isUp = if (isOn) !isUp else column == Column.NAME
                        by = column
                    }.semantics { if (isOn) stateDescription = state },
                    if (isEnd) Arrangement.End else Arrangement.Start, Alignment.CenterVertically,
                ) {
                    if (isOn) Icon(
                        if (isUp) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward, null, Modifier.padding(end = 2.dp).size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        stringResource(label), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Head(Column.NAME, R.string.dash_trace_symbol, Modifier.weight(1f), isEnd = false)
            Head(Column.FIRST, if (isDiff) R.string.dash_trace_difference else R.string.dash_trace_self, Modifier.width(width), isEnd = true)
            Head(Column.SECOND, R.string.dash_trace_total, Modifier.width(width), isEnd = true)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        LazyColumn(Modifier.weight(1f).fadingEdge { scroll.canScrollForward }, scroll, PaddingValues(bottom = 8.dp)) {
            items(rows, key = { it.label }, contentType = { 0 }) { function ->
                val name = profile.names[function.label]
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(function.label) }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(Modifier.size(4.dp, 24.dp).background(colors.ofFunction(function.label), RoundedCornerShape(2.dp)))
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        val short = shortName(name)
                        val ltr = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr)
                        Text(short, style = ltr, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        if (short.length < name.length) Text(
                            name.dropLast(short.length).trimEnd('/'), style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                        )
                    }
                    if (isDiff) {
                        val (before, after) = profile.share(function.total, function.totalRight)
                        Number(changeText(change(profile, function.total, function.totalRight)), null, 0.0, colors.ofChange(difference(profile, function)), width)
                        Number(percentText(after), percentText(before), after, MaterialTheme.colorScheme.primary, width)
                    } else {
                        val part = profile.share(function.self).first
                        val whole = profile.share(function.total).first
                        Number(profile.text(function.self), percentText(part), part, MaterialTheme.colorScheme.primary, width)
                        Number(profile.text(function.total), percentText(whole), whole, MaterialTheme.colorScheme.primary, width)
                    }
                }
            }
        }
    }
}

/** Zero when there's nothing to compare. */
private fun difference(profile: Profile, function: Function) = change(profile, function.total, function.totalRight).let { if (it.isNaN()) 0.0 else it.coerceAtMost(1e9) }

/** A number over a line that shows its [part] of everything. */
@Composable
private fun Number(text: String, below: String?, part: Double, color: Color, width: Dp) {
    val track = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    Column(Modifier.width(width).padding(start = 8.dp).drawBehind {
        val height = 2.dp.toPx()
        val top = size.height - height
        val round = CornerRadius(height / 2)
        drawRoundRect(if (below == null) color else track, Offset(0f, top), Size(size.width, height), round)
        val length = (size.width * (part / 100).coerceIn(0.0, 1.0)).toFloat()
        val left = if (layoutDirection == LayoutDirection.Rtl) size.width - length else 0f
        if (length > 0) drawRoundRect(color, Offset(left, top), Size(length, height), round)
    }.padding(bottom = 5.dp), horizontalAlignment = Alignment.End) {
        Text(
            text, style = MaterialTheme.typography.labelLarge.tabular.copy(textDirection = TextDirection.Ltr), fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (below != null) Text(
            below, style = MaterialTheme.typography.labelSmall.tabular.copy(textDirection = TextDirection.Ltr), maxLines = 1,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun percentText(value: Double): String = when {
    value == 0.0 -> "0%"
    value < 0.1 -> "<0.1%"
    value < 10 -> "${(value * 10).roundToInt() / 10.0}".removeSuffix(".0") + "%"
    else -> "${value.roundToInt()}%"
}

/** [change] is in percent. */
internal fun changeText(change: Double): String = when {
    change.isNaN() || change == 0.0 -> "0%"
    change == Double.POSITIVE_INFINITY -> "+∞"
    else -> "${if (change > 0) "+" else "−"}${percentText(abs(change))}"
}
