package io.github.yogevm15.grafana.dashboard.ui

import android.text.format.DateUtils
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.DashboardLink
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.DashboardController
import io.github.yogevm15.grafana.dashboard.state.DashboardState
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.ui.components.intervalLabel
import io.github.yogevm15.grafana.ui.components.timeRangeLabel
import io.github.yogevm15.grafana.util.TimeRange
import java.time.ZoneId
import java.util.Formatter
import kotlinx.coroutines.delay

/** The time range with a step back and forth, zooming out, and refresh. */
@Composable
internal fun RowScope.TimeControls(
    state: DashboardState, controller: DashboardController, hasZoomOut: Boolean, isOneLine: Boolean, onPick: () -> Unit,
) {
    if (state.dashboard?.hideTimePicker != true) {
        // On a line of their own, the buttons keep to its end, below the menu of the line above.
        Box(Modifier.weight(1f, fill = !isOneLine)) { TimePill(state, controller, onPick) }
        Spacer(Modifier.size(4.dp))
        if (hasZoomOut) {
            IconButton(onClick = controller::zoomOut) {
                Icon(Icons.Rounded.ZoomOut, stringResource(R.string.dash_shell_zoom_out), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else if (!isOneLine) {
        Spacer(Modifier.weight(1f))
    }
    RefreshButton(state.isLoading, state.refresh, controller::refresh)
}

@Composable
private fun TimePill(state: DashboardState, controller: DashboardController, onPick: () -> Unit) {
    val outer = CornerSize(20.dp)
    val inner = CornerSize(4.dp)
    val direction = LocalLayoutDirection.current
    // Earlier is to the left, as on the charts. The parts touch each other, so none may ask for more room than it's drawn with.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Row(Modifier.height(48.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
            Step(
                Icons.AutoMirrored.Rounded.KeyboardArrowLeft, R.string.dash_shell_earlier, RoundedCornerShape(outer, inner, inner, outer),
            ) { controller.shift(-1) }
            Surface(
                onClick = onPick, Modifier.weight(1f, fill = false), shape = RoundedCornerShape(inner),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) { TimeLabel(timeLabels(state.range, state.window, state.zone)) }
            }
            Step(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight, R.string.dash_shell_later, RoundedCornerShape(inner, outer, outer, inner),
            ) { controller.shift(1) }
        }
    }
}

@Composable
private fun TimeLabel(texts: List<String>) = Row(
    Modifier.height(40.dp).padding(start = 12.dp, end = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    Icon(Icons.Rounded.Schedule, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.weight(1f, fill = false)) {
        // Cut off, it would say too little: "Last 3…" could be minutes or days.
        val text = texts.firstOrNull { measurer.measure(it, style, maxLines = 1).size.width <= constraints.maxWidth } ?: texts.last()
        Text(text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The range in words, and shorter and shorter for where there's little room. Fixed times are those of the dashboard's time zone. */
@Composable
private fun timeLabels(range: TimeRange, window: TimeWindow, zone: ZoneId): List<String> {
    range.last?.let { (amount, unit) -> return listOf(timeRangeLabel(range), intervalLabel("$amount$unit")) }
    val name = timeRangeLabel(range)
    // "now-1M/M to now-1M/M" is no name, so it's shown by the times it stands for.
    val isNamed = name != stringResource(R.string.time_custom_range, range.from, range.to)
    val (from, to) = range.absolute ?: (window.from to window.to).takeIf { !isNamed && window.span > 0 } ?: return listOf(name)
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    return remember(context, from, to, zone, locale) {
        val date = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL
        val short = date or DateUtils.FORMAT_NO_YEAR
        val formats = listOf(
            date or DateUtils.FORMAT_SHOW_TIME, short or DateUtils.FORMAT_SHOW_TIME,
            short or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_NUMERIC_DATE,
        ) +
            // Days matter more than hours for a long range, and the other way round.
            if (to - from >= DateUtils.DAY_IN_MILLIS) listOf(short, short or DateUtils.FORMAT_NUMERIC_DATE) else listOf(
                DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
            )
        formats.map { DateUtils.formatDateRange(context, Formatter(StringBuilder(), locale), from, to, it, zone.id).toString() }
    }
}

/** Whether zooming out has a place next to the time range, or else in a menu. An interval or a date needs the room more. */
@Composable
internal fun fitsZoomOut(state: DashboardState): Boolean {
    val isCrowded = !state.refresh.isNullOrEmpty() || state.range.absolute != null
    return LocalWindowInfo.current.containerDpSize.width / LocalDensity.current.fontScale >= if (isCrowded) 480.dp else 400.dp
}

@Composable
private fun Step(icon: ImageVector, label: Int, shape: Shape, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Surface(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onClick()
        },
        shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(Modifier.size(width = 44.dp, height = 40.dp), Alignment.Center) {
            Icon(icon, stringResource(label), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Turns into a sign of life while data is loading, if that takes more than a moment. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RefreshButton(isLoading: Boolean, interval: String?, onRefresh: () -> Unit) {
    var isShown by remember { mutableStateOf(false) }
    LaunchedEffect(isLoading) {
        delay(if (isLoading) 300 else 200)
        isShown = isLoading
    }
    val every = interval?.takeIf { it.isNotEmpty() }?.let { intervalLabel(it) }
    val label = if (every == null) stringResource(R.string.action_refresh) else stringResource(R.string.time_refresh_every, every)
    val loading = stringResource(R.string.page_loading)
    val icon = @Composable {
        Crossfade(isShown, label = "refresh") {
            Box(Modifier.size(24.dp), Alignment.Center) {
                if (it) LoadingIndicator(Modifier.size(28.dp)) else Icon(Icons.Rounded.Refresh, null)
            }
        }
    }
    val spoken = Modifier.semantics {
        contentDescription = label
        if (isShown) stateDescription = loading
    }
    if (every == null) {
        IconButton(onClick = onRefresh, spoken) { icon() }
    } else {
        Surface(
            onClick = onRefresh, spoken.padding(start = 4.dp, end = 8.dp), shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(Modifier.height(40.dp).padding(start = 8.dp, end = 14.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                icon()
                Text(every, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

/** Whether the user sees and changes it. */
internal val Variable.isShown: Boolean get() = hide != Variable.Hide.YES && this !is Variable.Constant

/** Variables and links, in one line that scrolls sideways. */
@Composable
internal fun ControlChips(
    variables: List<VariableState>, links: List<DashboardLink>, controller: DashboardController, show: (Sheet) -> Unit,
    padding: PaddingValues, modifier: Modifier = Modifier, linkTitle: @Composable (DashboardLink) -> String = { it.title }, onLink: (DashboardLink) -> Unit = {},
) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        variables.filter { it.variable.isShown }.forEach { VariableChips(it, controller, show) }
        links.forEach { link ->
            AssistChip(
                onClick = { onLink(link) },
                label = { Text(linkTitle(link), Modifier.widthIn(max = 200.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = {
                    Icon(
                        if (link.type == "dashboards") Icons.Rounded.SpaceDashboard else Icons.AutoMirrored.Rounded.OpenInNew, null,
                        Modifier.size(AssistChipDefaults.IconSize),
                    )
                },
            )
        }
    }
}

@Composable
private fun VariableChips(state: VariableState, controller: DashboardController, show: (Sheet) -> Unit) {
    val variable = state.variable
    val haptics = LocalHapticFeedback.current
    when (variable) {
        is Variable.Constant -> Unit
        is Variable.Switch -> {
            val isOn = state.choice.values.firstOrNull() == variable.enabledValue
            FilterChip(
                isOn,
                onClick = {
                    haptics.performHapticFeedback(if (isOn) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                    controller.pick(state.name, Choice.of(if (isOn) variable.disabledValue else variable.enabledValue))
                },
                label = { Text(variable.shownName, Modifier.widthIn(max = 220.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = if (isOn) { { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) } } else null,
            )
        }
        is Variable.AdHoc -> {
            state.filters.forEachIndexed { i, filter ->
                InputChip(
                    false, onClick = { show(Sheet.Filter(state.name, i)) },
                    label = { FilterText(filter) },
                    trailingIcon = {
                        val label = stringResource(R.string.dash_shell_filter_remove, filter.key)
                        IconButton(
                            onClick = { controller.setFilters(state.name, state.filters.filterIndexed { n, _ -> n != i }) },
                            Modifier.size(24.dp),
                        ) {
                            Icon(Icons.Rounded.Close, label, Modifier.size(InputChipDefaults.IconSize))
                        }
                    },
                )
            }
            AssistChip(
                onClick = { show(Sheet.Filter(state.name, null)) },
                label = { Text(
                    variable.label?.takeIf {
                        state.filters.isEmpty() && variable.hide != Variable.Hide.LABEL
                    } ?: stringResource(R.string.dash_shell_filter_add),
                    maxLines = 1,
                ) },
                leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(AssistChipDefaults.IconSize)) },
            )
        }
        else -> {
            val colors = MaterialTheme.colorScheme
            val value = if (variable is Variable.Text) state.choice.values.firstOrNull()?.ifBlank { null } ?: "–" else choiceLabel(state.choice)
            AssistChip(
                onClick = { show(Sheet.VariableValue(state.name)) },
                label = {
                    val text = buildAnnotatedString {
                        if (variable.hide != Variable.Hide.LABEL) withStyle(
                            SpanStyle(color = colors.onSurfaceVariant, fontWeight = FontWeight.Normal),
                        ) { append("${variable.shownName}  ") }
                        append(value)
                    }
                    Text(text, Modifier.widthIn(max = 240.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                trailingIcon = {
                    when {
                        state.isLoading -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        state.problem != null -> Icon(
                            Icons.Rounded.ErrorOutline, stringResource(R.string.dash_shell_options_failed),
                            Modifier.size(AssistChipDefaults.IconSize), tint = colors.error,
                        )
                        else -> Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(AssistChipDefaults.IconSize), tint = colors.onSurfaceVariant)
                    }
                },
                colors = AssistChipDefaults.assistChipColors(labelColor = colors.onSurface),
            )
        }
    }
}

internal val Variable.shownName: String get() = label?.takeIf { it.isNotBlank() } ?: name

/** "All", "grafana" or "a, b +3". */
@Composable
internal fun choiceLabel(choice: Choice): String {
    if (choice.isAll) return stringResource(R.string.dash_shell_all)
    val texts = choice.options.map { it.text.ifBlank { it.value } }.filter { it.isNotBlank() }
    return when {
        texts.isEmpty() -> stringResource(R.string.dash_shell_none)
        texts.size <= 2 -> texts.joinToString(", ")
        else -> "${texts[0]}, ${texts[1]} +${texts.size - 2}"
    }
}

/** Reads from left to right in every language, like code. */
@Composable
internal fun FilterText(filter: AdHocFilter, modifier: Modifier = Modifier) {
    val operator = MaterialTheme.colorScheme.primary
    Text(
        buildAnnotatedString {
            append(filter.key)
            withStyle(SpanStyle(color = operator, fontWeight = FontWeight.Bold)) { append(" ${filter.operator} ") }
            append(filter.values.joinToString(", ").ifEmpty { filter.value })
        },
        modifier.widthIn(max = 260.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr),
    )
}
