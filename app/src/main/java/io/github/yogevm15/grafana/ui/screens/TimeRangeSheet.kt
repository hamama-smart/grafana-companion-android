package io.github.yogevm15.grafana.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.ui.components.intervalLabel
import io.github.yogevm15.grafana.ui.components.timeRangeLabel
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeRangeSheet(
    current: TimeRange?,
    autoRefresh: String?,
    onSelect: (TimeRange) -> Unit,
    onSetAutoRefresh: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    var isPickingDates by remember { mutableStateOf(false) }
    fun close() = scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        TimeRangeOptions(
            current, autoRefresh,
            onSelect = {
                onSelect(it)
                close()
            },
            onSetAutoRefresh = {
                onSetAutoRefresh(it)
                close()
            },
            onPickDates = { isPickingDates = true },
        )
    }
    if (isPickingDates) {
        DateRangeDialog(current?.absolute, onDismiss = { isPickingDates = false }) {
            isPickingDates = false
            onSelect(it)
            close()
        }
    }
}

@Composable
internal fun TimeRangeOptions(
    current: TimeRange?,
    autoRefresh: String?,
    onSelect: (TimeRange) -> Unit,
    onSetAutoRefresh: (String?) -> Unit,
    onPickDates: () -> Unit,
) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        Text(
            stringResource(R.string.time_title), style = MaterialTheme.typography.titleLargeEmphasized,
            modifier = Modifier.semantics { heading() },
        )
        Group(R.string.time_last) {
            TimeRange.RECENT.forEach { range ->
                val (amount, unit) = range.last!!
                Choice(intervalLabel("$amount$unit"), range == current) { onSelect(range) }
            }
        }
        Group(R.string.time_calendar) {
            TimeRange.CALENDAR.forEach { range -> Choice(timeRangeLabel(range), range == current) { onSelect(range) } }
        }
        Spacer(Modifier.height(12.dp))
        val isCustom = current?.absolute != null
        FilledTonalButton(onClick = onPickDates, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.DateRange, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(8.dp))
            Text(if (isCustom) timeRangeLabel(current) else stringResource(R.string.time_custom))
        }
        Group(R.string.time_auto_refresh) {
            Choice(stringResource(R.string.time_auto_refresh_off), autoRefresh.isNullOrEmpty()) { onSetAutoRefresh(null) }
            val intervals = TimeRange.REFRESH + listOfNotNull(autoRefresh?.takeIf { it.isNotEmpty() && it !in TimeRange.REFRESH })
            intervals.forEach { interval ->
                Choice(intervalLabel(interval), interval == autoRefresh) { onSetAutoRefresh(interval) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Group(title: Int, content: @Composable () -> Unit) {
    Spacer(Modifier.height(16.dp))
    Text(
        stringResource(title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { heading() },
    )
    Spacer(Modifier.height(4.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun Choice(label: String, isSelected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = if (isSelected) {
            { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
        } else {
            null
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateRangeDialog(current: Pair<Long, Long>?, onDismiss: () -> Unit, onSelect: (TimeRange) -> Unit) {
    // The picker works with days at midnight UTC, whatever the time zone.
    val zone = ZoneId.systemDefault()
    fun toPicker(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun dayStart(day: Long) = Instant.ofEpochMilli(day).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone)
    val isShort = LocalWindowInfo.current.containerDpSize.height < 600.dp
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = current?.let { toPicker(it.first) },
        initialSelectedEndDateMillis = current?.let { toPicker(it.second) },
        initialDisplayedMonthMillis = toPicker(current?.first ?: System.currentTimeMillis()),
        initialDisplayMode = if (isShort) DisplayMode.Input else DisplayMode.Picker,
    )
    val start = state.selectedStartDateMillis
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = start != null,
                onClick = {
                    val from = dayStart(start!!).toInstant().toEpochMilli()
                    val to = dayStart(state.selectedEndDateMillis ?: start).plusDays(1).toInstant().toEpochMilli() - 1
                    onSelect(TimeRange("$from", "$to"))
                },
            ) { Text(stringResource(R.string.time_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) {
        DateRangePicker(state, Modifier.weight(1f, fill = false).widthIn(max = 420.dp), title = null, showModeToggle = !isShort)
    }
}
