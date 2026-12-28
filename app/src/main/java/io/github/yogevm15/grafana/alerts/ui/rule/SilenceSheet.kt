package io.github.yogevm15.grafana.alerts.ui.rule

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.AlertsController
import io.github.yogevm15.grafana.alerts.AlertsProblem
import io.github.yogevm15.grafana.alerts.LabelMatcher
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleInstance
import io.github.yogevm15.grafana.alerts.Silence
import io.github.yogevm15.grafana.alerts.SilenceDone
import io.github.yogevm15.grafana.alerts.ui.LocalAlertClock
import io.github.yogevm15.grafana.alerts.ui.problemText
import io.github.yogevm15.grafana.alerts.ui.rememberNow
import io.github.yogevm15.grafana.alerts.ui.spanLabel
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.dashboard.ui.warningColor
import io.github.yogevm15.grafana.ui.components.isLowWindow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One change at a time. It's marked before anything is drawn again, so the second of two quick taps finds it. */
@Stable
internal class Work {
    var isRunning by mutableStateOf(false)
        private set

    fun begin(): Boolean = !isRunning.also { isRunning = true }

    /** Closing the sheet doesn't stop halfway what was sent already. */
    suspend fun <T> finish(task: suspend () -> T): T = try {
        withContext(NonCancellable) { task() }
    } finally {
        isRunning = false
    }
}

/** What someone is choosing: how long, what, and why. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SilenceModal(
    controller: AlertsController, rule: Rule, instance: RuleInstance?, existing: Silence?, onDismiss: () -> Unit, onDone: ((SilenceDone) -> Unit)?,
) {
    val work = remember { Work() }
    var done by remember { mutableStateOf<SilenceDone?>(null) }
    val sheet = rememberBottomSheetState(
        SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded),
        // Whoever asked for silence should learn whether they got it.
        confirmValueChange = { it != SheetValue.Hidden || !work.isRunning },
    )
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    fun close(then: () -> Unit = {}) = scope.launch { sheet.hide() }.invokeOnCompletion {
        onDismiss()
        then()
    }
    ModalBottomSheet(
        onDismissRequest = { if (!work.isRunning) onDismiss() }, sheetState = sheet, properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !work.isRunning),
    ) {
        AnimatedContent(done, label = "done") { result ->
            if (result == null) {
                SilenceForm(controller, rule, instance, existing, work) {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    if (onDone != null) close { onDone(it) } else done = it
                }
            } else {
                Confirmation(result, work) { close() }
            }
        }
    }
}

/** For screens that have no place of their own to say that it worked. */
@Composable
private fun Confirmation(result: SilenceDone, work: Work, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<AlertsProblem?>(null) }
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.CheckCircle, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            result.message, Modifier.padding(top = 16.dp, bottom = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center,
        )
        problem?.let { ErrorNote(it, Modifier.padding(bottom = 16.dp)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            result.undo?.let { undo ->
                TextButton(enabled = !work.isRunning, onClick = {
                    if (work.begin()) scope.launch {
                        problem = work.finish { undo() }
                        if (problem == null) onClose()
                    }
                }) { Text(stringResource(R.string.alert_rule_undo)) }
            }
            Button(onClose, enabled = !work.isRunning) { Text(stringResource(R.string.alert_rule_done)) }
        }
    }
}

private val DEFAULT_END = SilenceEnd.After(2, ChronoUnit.HOURS)

@Composable
internal fun SilenceForm(
    controller: AlertsController, rule: Rule, instance: RuleInstance?, existing: Silence?, work: Work, onDone: (SilenceDone) -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val isBusy = work.isRunning
    val now = rememberNow()
    val clock = LocalAlertClock.current
    val zone = ZoneId.systemDefault()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    // Instances and states change while the sheet is open.
    val current = state.rules?.firstOrNull { it.id == rule.id } ?: rule

    val defaultComment = stringResource(R.string.alert_rule_comment_default)
    var end by rememberSaveable(stateSaver = SilenceEnd.Saved) { mutableStateOf(existing?.let { SilenceEnd.At(it.endsAt) } ?: DEFAULT_END) }
    var isWhole by rememberSaveable { mutableStateOf(instance == null) }
    var removed by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var comment by rememberSaveable { mutableStateOf(existing?.comment ?: defaultComment) }
    var problem by remember { mutableStateOf<AlertsProblem?>(null) }
    var isEnding by remember { mutableStateOf(false) }

    val base = remember(existing, instance, isWhole, rule.id) {
        existing?.matchers ?: if (isWhole || instance == null) matchersOf(rule) else matchersOf(rule, instance)
    }
    val matchers = remember(base, removed) { base.filter { it.toString() !in removed } }
    val quiet = remember(matchers, current, state.rules) { quietBy(matchers, current, state.rules.orEmpty()) }
    val endsAt = end.time(now, zone)
    val isPast = endsAt <= now

    fun run(ending: Boolean, task: suspend () -> SilenceDone?) {
        if (!work.begin()) return
        isEnding = ending
        problem = null
        scope.launch {
            val result = work.finish(task)
            if (result != null) onDone(result) else haptics.performHapticFeedback(HapticFeedbackType.Reject)
        }
    }

    val until = momentLabel(endsAt, now)
    val silenced = stringResource(R.string.alert_rule_silenced_until, until)
    val ended = stringResource(R.string.alert_rule_silence_ended)
    Column {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            Text(
                stringResource(if (existing == null) R.string.alert_rule_silence else R.string.alert_rule_silence_change), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLargeEmphasized,
            )
            Text(
                rule.name.isolated(), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (existing == null && instance != null && rule.instances.size > 1) {
                ScopeChoice(isWhole, Modifier.padding(top = 16.dp)) {
                    isWhole = it
                    removed = emptyList()
                }
            }
            Heading(R.string.alert_rule_how_long)
            Durations(end, now, zone, isEnabled = !isBusy) { end = it }

            Heading(R.string.alert_rule_what)
            Targets(rule, matchers, base.size > 1 && !isBusy) { removed = removed + it.toString() }
            Preview(quiet, Modifier.padding(top = 8.dp))

            OutlinedTextField(
                comment, { comment = it }, Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), enabled = !isBusy,
                label = { Text(stringResource(R.string.alert_rule_comment)) },
                isError = comment.isBlank(), supportingText = if (comment.isBlank()) { { Text(stringResource(R.string.alert_rule_comment_missing)) } } else null,
                textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), maxLines = 4, shape = MaterialTheme.shapes.large,
            )
        }
        Column(Modifier.padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 16.dp)) {
            problem?.let { ErrorNote(it, Modifier.padding(bottom = 12.dp)) }
            val times = @Composable { modifier: Modifier -> Row(modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (isPast) stringResource(R.string.alert_rule_past) else stringResource(R.string.alert_rule_until, until), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                    color = if (isPast) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                if (!isPast) Text(
                    spanLabel(endsAt - now + 59_999), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } }
            val save = @Composable { modifier: Modifier -> Button(
                onClick = {
                    run(ending = false) {
                        val before = controller.state.value.silences.mapTo(HashSet()) { it.id }
                        val text = comment.trim()
                        val start = clock()
                        problem = controller.silence(
                            matchers, end.time(start, zone) - start, text, rule.id.takeIf { existing == null || existing.ruleUid != null }, existing?.id,
                        )
                        if (problem != null) null else {
                            val made = controller.state.value.silences.filter { it.id !in before && it.comment == text }.maxByOrNull { it.startsAt }
                            SilenceDone(silenced, made?.takeIf { existing == null }?.let { { controller.endSilence(it.id) } })
                        }
                    }
                },
                enabled = !isBusy && !isPast && comment.isNotBlank() && matchers.isNotEmpty(), modifier = modifier.heightIn(min = 56.dp),
                contentPadding = ButtonDefaults.ContentPadding,
            ) {
                if (isBusy && !isEnding) {
                    Progress()
                } else {
                    Icon(Icons.Rounded.NotificationsOff, null, Modifier.size(20.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(if (existing == null) R.string.alert_rule_silence else R.string.alert_rule_save), style = MaterialTheme.typography.titleMedium)
                }
            } }
            // Held sideways, the choices need the height.
            if (isLowWindow()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                times(Modifier.weight(1f))
                save(Modifier.weight(1f))
            } else {
                times(Modifier.padding(bottom = 12.dp))
                save(Modifier.fillMaxWidth())
            }
            if (existing != null) TextButton(
                onClick = { run(ending = true) { controller.end(existing, clock).let { (failed, undo) -> problem = failed; if (failed == null) SilenceDone(ended, undo) else null } } },
                enabled = !isBusy, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { if (isBusy && isEnding) Progress() else Text(stringResource(R.string.alert_rule_end_now)) }
        }
    }
}

/** Ends a silence, and says how to take that back: with a new one like it. */
internal suspend fun AlertsController.end(silence: Silence, clock: () -> Long): Pair<AlertsProblem?, (suspend () -> AlertsProblem?)?> {
    val rule = silence.ruleUid?.let { uid -> state.value.rules?.firstOrNull { it.id.uid == uid }?.id }
    val problem = endSilence(silence.id)
    return problem to if (problem != null) null else { {
        silence(silence.matchers, (silence.endsAt - clock()).coerceAtLeast(60_000), silence.comment, rule, startsAt = silence.startsAt.takeIf { silence.isPending })
    } }
}

@Composable
internal fun Progress() = CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)

@Composable
private fun Heading(text: Int) = Text(
    stringResource(text), Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScopeChoice(isWhole: Boolean, modifier: Modifier, onChoose: (Boolean) -> Unit) {
    val haptics = LocalHapticFeedback.current
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        listOf(false, true).forEach { whole ->
            ToggleButton(
                checked = whole == isWhole,
                onCheckedChange = {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    onChoose(whole)
                },
                shapes = if (whole) ButtonGroupDefaults.connectedTrailingButtonShapes() else ButtonGroupDefaults.connectedLeadingButtonShapes(),
                colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                modifier = Modifier.weight(1f).fillMaxHeight().semantics { role = Role.RadioButton },
            ) { Text(stringResource(if (whole) R.string.alert_rule_scope_rule else R.string.alert_rule_scope_instance), textAlign = TextAlign.Center) }
        }
    }
}

@Composable
private fun endLabel(end: SilenceEnd): String = when (end) {
    is SilenceEnd.After -> when (end.unit) {
        ChronoUnit.MINUTES -> pluralStringResource(R.plurals.alert_rule_minutes, end.amount, end.amount)
        ChronoUnit.HOURS -> pluralStringResource(R.plurals.alert_rule_hours, end.amount, end.amount)
        ChronoUnit.DAYS -> pluralStringResource(R.plurals.alert_rule_days, end.amount, end.amount)
        else -> pluralStringResource(R.plurals.alert_rule_weeks, end.amount, end.amount)
    }
    SilenceEnd.Morning, is SilenceEnd.At -> ""
}

private enum class Picking { DAY, TIME }

/** Large buttons, for thumbs and tired eyes. */
@Composable
private fun ColumnScope.Durations(end: SilenceEnd, now: Long, zone: ZoneId, isEnabled: Boolean, onChoose: (SilenceEnd) -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var picking by rememberSaveable { mutableStateOf<Picking?>(null) }
    var day by rememberSaveable { mutableStateOf(0L) }
    val columns = if (LocalDensity.current.fontScale >= 1.3f) 2 else 3
    val morning = SilenceEnd.Morning.time(now, zone)
    Column(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
        (SilenceEnd.CHOICES + null).chunked(columns).forEach { line ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                line.forEach { choice ->
                    val isChosen = if (choice == null) end is SilenceEnd.At else end == choice
                    val label = when (choice) {
                        null -> stringResource(R.string.alert_rule_custom)
                        SilenceEnd.Morning -> stringResource(R.string.alert_rule_until, clockTime(context, morning))
                        else -> endLabel(choice)
                    }
                    val more = when {
                        choice == SilenceEnd.Morning -> stringResource(if (daysBetween(now, morning, zone) == 0L) R.string.alert_rule_today else R.string.alert_rule_tomorrow)
                        else -> null
                    }
                    DurationButton(label, more, Icons.Rounded.EventAvailable.takeIf { choice == null }, isChosen, isEnabled, Modifier.weight(1f).fillMaxHeight()) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        if (choice != null) onChoose(choice) else picking = Picking.DAY
                    }
                }
                repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    val start = if (end is SilenceEnd.At && end.time > now) end.time else now + 24 * 3_600_000L
    when (picking) {
        Picking.DAY -> DayDialog(start, now, zone, { picking = null }) {
            day = it
            picking = Picking.TIME
        }
        Picking.TIME -> TimeDialog(start, zone, { picking = null }) { hour, minute ->
            picking = null
            onChoose(SilenceEnd.At(timeOf(day, hour, minute, zone)))
        }
        null -> Unit
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DurationButton(label: String, more: String?, icon: ImageVector?, isChosen: Boolean, isEnabled: Boolean, modifier: Modifier, onClick: () -> Unit) = ToggleButton(
    checked = isChosen, onCheckedChange = { onClick() }, enabled = isEnabled,
    shapes = ToggleButtonShapes(MaterialTheme.shapes.large, MaterialTheme.shapes.medium, MaterialTheme.shapes.extraLarge),
    colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
    modifier = modifier.heightIn(min = 60.dp).semantics { role = Role.RadioButton },
) {
    if (icon != null) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (more != null) Text(more, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What the silence is about: the rule by its name, and labels that can be let go to catch more. */
@Composable
private fun Targets(rule: Rule, matchers: List<LabelMatcher>, canRemove: Boolean, onRemove: (LabelMatcher) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        matchers.forEach { matcher ->
            // Without the rule a label alone would quiet all the others that have it too.
            if (matcher.isOfRule(rule)) {
                InputChip(
                    selected = true, onClick = {}, label = { Text(rule.name.isolated(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Rounded.Notifications, null, Modifier.size(InputChipDefaults.IconSize)) }, modifier = Modifier.widthIn(max = 480.dp),
                )
            } else {
                val text = if (matcher.isEqual && !matcher.isRegex) "\u2066${matcher.name} = ${matcher.value}\u2069" else "\u2066$matcher\u2069"
                val description = stringResource(R.string.alert_rule_remove_label, text)
                InputChip(
                    selected = false, onClick = { onRemove(matcher) }, enabled = canRemove && matchers.size > 1,
                    label = { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) }, modifier = Modifier.widthIn(max = 480.dp).semantics { contentDescription = description },
                    trailingIcon = if (canRemove && matchers.size > 1) { { Icon(Icons.Rounded.Close, null, Modifier.size(InputChipDefaults.IconSize)) } } else null,
                )
            }
        }
    }
}

/** How much of what makes noise now would stop. */
@Composable
private fun Preview(quiet: Quiet, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(6.dp)) {
        val text = when {
            quiet.firing > 0 && quiet.firing < quiet.firingOf -> stringResource(R.string.alert_rule_quiet_some, quiet.firing, quiet.firingOf)
            quiet.firing > 0 -> pluralStringResource(R.plurals.alert_rule_quiet_all, quiet.firing, quiet.firing)
            quiet.total > 0 || quiet.firingOf == 0 -> stringResource(R.string.alert_rule_quiet_later)
            else -> stringResource(R.string.alert_rule_quiet_none)
        }
        Note(if (quiet.firing > 0) Icons.Rounded.NotificationsOff else Icons.Rounded.Info, text, colors.onSurfaceVariant)
        if (quiet.elsewhere > 0) Note(
            Icons.Rounded.WarningAmber, pluralStringResource(R.plurals.alert_rule_quiet_elsewhere, quiet.elsewhere, quiet.elsewhere), warningColor(),
        )
    }
}

@Composable
private fun Note(icon: ImageVector, text: String, color: Color) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Icon(icon, null, Modifier.padding(top = 1.dp).size(18.dp), tint = color)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
}

@Composable
internal fun ErrorNote(problem: AlertsProblem, modifier: Modifier = Modifier) = Surface(
    modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive }, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer,
    contentColor = MaterialTheme.colorScheme.onErrorContainer,
) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp))
        Text(problemText(problem), style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayDialog(start: Long, now: Long, zone: ZoneId, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val isShort = LocalWindowInfo.current.containerDpSize.height < 600.dp
    val today = pickerDay(now, zone)
    val dates = remember(today) { object : SelectableDates { override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today } }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = pickerDay(start, zone), selectableDates = dates, initialDisplayMode = if (isShort) DisplayMode.Input else DisplayMode.Picker,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ state.selectedDateMillis?.let(onPick) }, enabled = state.selectedDateMillis != null) { Text(stringResource(R.string.alert_rule_next)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) { DatePicker(state, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), showModeToggle = !isShort) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(start: Long, zone: ZoneId, onDismiss: () -> Unit, onPick: (hour: Int, minute: Int) -> Unit) {
    val isShort = LocalWindowInfo.current.containerDpSize.height < 600.dp
    val time = remember(start) { Instant.ofEpochMilli(start).atZone(zone) }
    val state = rememberTimePickerState(time.hour, time.minute, DateFormat.is24HourFormat(LocalContext.current))
    TimePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({ onPick(state.hour, state.minute) }) { Text(stringResource(R.string.time_apply)) } },
        title = { Text(stringResource(R.string.alert_rule_end_time), Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.labelLarge) },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) { if (isShort) TimeInput(state) else TimePicker(state) }
}
