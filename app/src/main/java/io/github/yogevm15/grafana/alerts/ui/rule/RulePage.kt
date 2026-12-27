package io.github.yogevm15.grafana.alerts.ui.rule

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.AlertActions
import io.github.yogevm15.grafana.alerts.AlertsController
import io.github.yogevm15.grafana.alerts.AlertsProblem
import io.github.yogevm15.grafana.alerts.AlertsState
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleDetails
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.RuleInstance
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.Silence
import io.github.yogevm15.grafana.alerts.SilenceDone
import io.github.yogevm15.grafana.alerts.SilenceSheet
import io.github.yogevm15.grafana.alerts.ui.LocalAlertClock
import io.github.yogevm15.grafana.alerts.ui.OldDataBanner
import io.github.yogevm15.grafana.alerts.ui.lookOf
import io.github.yogevm15.grafana.alerts.ui.problemText
import io.github.yogevm15.grafana.alerts.ui.rememberNow
import io.github.yogevm15.grafana.assistant.ui.ContentActions
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.ui.ProvidePulse
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.isLowWindow
import io.github.yogevm15.grafana.ui.components.timeAgo
import io.github.yogevm15.grafana.ui.screens.RefreshBox
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The sheets of the page. Instances are known by their labels, as they change with each refresh. */
private sealed interface RuleSheet {
    data class Silencing(val instance: RuleInstance?, val existing: Silence?) : RuleSheet
    data class Instance(val instance: RuleInstance) : RuleSheet
}

/** What the page needs all over. A new one is made when any of it changes. */
internal class RuleEnv(
    val rule: Rule, val details: RuleDetails?, val isLoading: Boolean, val now: Long, val isDark: Boolean, val silences: List<Silence>,
    val canSilence: Boolean, val actions: AlertActions, val rest: GrafanaRest?,
    val onSilence: (RuleInstance?, Silence?) -> Unit, val onEndSilence: (Silence) -> Unit, /** The silence that is being ended. */ val ending: String?,
    val onOpenInstance: (RuleInstance) -> Unit, val copy: (String) -> Unit,
) {
    /** The unit of what the rule looks at, for values that come without one. */
    val unit: String? get() = details?.chart?.fieldConfig?.defaults?.unit
    val condition: String? get() = details?.condition ?: details?.queries?.firstOrNull { it.isCondition }?.refId
}

/** What is paused makes no noise. */
private fun AlertsState.canSilence(rule: Rule) =
    rule.canBeSilenced && (canSilence || !rule.source.isGrafana) && !rule.isRecording && rule.state != RuleState.PAUSED

private fun AlertsState.canPause(rule: Rule, details: RuleDetails?) =
    rule.canBePaused && canPause && rule.source.isGrafana && rule.id.uid != null && details?.isProvisioned != true

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun RulePage(controller: AlertsController, id: RuleId, actions: AlertActions, isDark: Boolean, rest: GrafanaRest?, modifier: Modifier) {
    val state by controller.state.collectAsStateWithLifecycle()
    val own by remember(controller, id) { controller.rule(id) }.collectAsStateWithLifecycle()
    // The list knows most of it already.
    val rule = own.rule ?: state.rules?.firstOrNull { it.id == id }
    val now = rememberNow()
    val clock = LocalAlertClock.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboard.current
    val snackbar = remember { SnackbarHostState() }
    val list = rememberLazyListState()
    val side = rememberLazyListState()
    var sheet by remember { mutableStateOf<RuleSheet?>(null) }
    var isAsking by rememberSaveable { mutableStateOf(false) }
    var isPausing by remember { mutableStateOf(false) }
    var ending by remember { mutableStateOf<String?>(null) }

    val undo = stringResource(R.string.alert_rule_undo)
    val ended = stringResource(R.string.alert_rule_silence_ended)
    val resumed = stringResource(R.string.alert_rule_resumed)
    val paused = stringResource(R.string.alert_rule_paused_done)
    val notAllowed = problemText(AlertsProblem.NotAllowed)
    val offline = problemText(AlertsProblem.Offline)
    fun words(problem: AlertsProblem) = when (problem) {
        AlertsProblem.NotAllowed -> notAllowed
        AlertsProblem.Offline -> offline
        is AlertsProblem.Failed -> problem.message
    }
    fun confirm(done: SilenceDone) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val answer = snackbar.showSnackbar(
                done.message, undo.takeIf { done.undo != null }, duration = if (done.undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (answer == SnackbarResult.ActionPerformed) done.undo?.invoke()?.let { snackbar.showSnackbar(words(it)) }
        }
    }
    fun end(silence: Silence) {
        if (ending != null) return
        ending = silence.id
        scope.launch {
            val (problem, back) = withContext(NonCancellable) { controller.end(silence, clock) }
            ending = null
            haptics.performHapticFeedback(if (problem == null) HapticFeedbackType.Confirm else HapticFeedbackType.Reject)
            confirm(SilenceDone(problem?.let(::words) ?: ended, back))
        }
    }
    fun setPaused(isPaused: Boolean) {
        if (isPausing) return
        isPausing = true
        scope.launch {
            val problem = withContext(NonCancellable) { controller.setPaused(id, isPaused) }
            isPausing = false
            isAsking = false
            haptics.performHapticFeedback(if (problem == null) HapticFeedbackType.Confirm else HapticFeedbackType.Reject)
            confirm(SilenceDone(problem?.let(::words) ?: if (isPaused) paused else resumed))
        }
    }

    val copy: (String) -> Unit = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, it))) } }
    val content = remember(actions, clipboard) { ContentActions(openUrl = actions.onOpenUrl, openPath = actions.onOpenUrl, copy = copy) }
    val env = rule?.let {
        RuleEnv(
            it, own.details, own.isLoading || own.details == null && own.problem == null, now, isDark,
            remember(it, state.silences, now) { silencesOf(it, state.silences, now) }, state.canSilence(it), actions, rest,
            { instance, existing -> sheet = RuleSheet.Silencing(instance, existing) }, ::end, ending, { i -> sheet = RuleSheet.Instance(i) }, copy,
        )
    }
    val buttons = env?.let { buttonsOf(it, state, onResume = { setPaused(false) }, isPausing) }
    // The state and the name move into the bar once they are out of sight. They are in the first list when there are two.
    val isScrolled by remember {
        derivedStateOf { (if (side.layoutInfo.totalItemsCount > 0) side else list).let { it.firstVisibleItemIndex > 0 || it.firstVisibleItemScrollOffset > 220 } }
    }
    val behavior = TopAppBarDefaults.pinnedScrollBehavior()
    val title = rule?.let { "${stringResource(lookOf(it.state).label)}: ${it.name}" }

    CompositionLocalProvider(LocalContentActions provides content) {
        BoxWithConstraints(modifier.fillMaxSize().semantics { if (title != null) paneTitle = title }) {
            val isWide = maxWidth >= 720.dp
            val width = maxWidth
            Scaffold(
                Modifier.nestedScroll(behavior.nestedScrollConnection), contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    TopAppBar(
                        title = {
                            AnimatedVisibility(isScrolled && rule != null, enter = fadeIn(), exit = fadeOut()) {
                                if (rule != null) TitleLine(rule)
                            }
                        },
                        navigationIcon = { IconButton(actions.onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back)) } },
                        actions = {
                            if (rule != null) MoreMenu(
                                rule, state.canPause(rule, own.details) && !isPausing, actions, controller::refresh, { isAsking = true }, { setPaused(false) },
                            )
                        },
                        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal), scrollBehavior = behavior,
                    )
                },
                bottomBar = {
                    // While typing, the instances need the room.
                    if (!isWide && !WindowInsets.isImeVisible && !buttons.isNullOrEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                        RuleButtons(
                            buttons, Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                },
            ) { inner ->
                RefreshBox(state.isRefreshing, controller::refresh, Modifier.fillMaxSize().padding(top = inner.calculateTopPadding())) {
                    when {
                        env != null -> ProvidePulse {
                            Parts(env, own.problem ?: state.problem, state.loadedAt, buttons.orEmpty(), isWide, width, inner, list, side, controller::refresh)
                        }
                        own.isLoading || state.rules == null && state.problem == null && own.problem == null -> ProvidePulse { RuleSkeleton(Modifier.padding(horizontal = 16.dp)) }
                        else -> Missing(own.problem ?: state.problem.takeIf { state.rules == null }, actions, controller::refresh, inner)
                    }
                }
            }
        }
        when (val shown = sheet) {
            is RuleSheet.Silencing -> if (rule != null) SilenceSheet(controller, rule, shown.instance, shown.existing, { sheet = null }, ::confirm)
            is RuleSheet.Instance -> if (env != null) InstanceSheet(
                env, env.rule.instances.firstOrNull { it.labels == shown.instance.labels } ?: shown.instance, { if (sheet == shown) sheet = null },
            )
            null -> Unit
        }
        if (isAsking && rule != null) PauseDialog(rule, isPausing, { isAsking = false }) { setPaused(true) }
    }
}

/** Everything about the rule: below each other on a phone; what it is next to what it does when there's room. */
@Composable
private fun Parts(
    env: RuleEnv, problem: AlertsProblem?, loadedAt: Long, buttons: List<RuleButton>, isWide: Boolean, width: Dp, inner: PaddingValues, list: LazyListState, side: LazyListState,
    onRetry: () -> Unit,
) {
    val instances = rememberInstances(env)
    val history = rememberHistory(env)
    val direction = LocalLayoutDirection.current
    fun padding(start: Boolean, end: Boolean) = PaddingValues(
        if (start) inner.calculateStartPadding(direction) else 0.dp, 4.dp, if (end) inner.calculateEndPadding(direction) else 0.dp, 24.dp + inner.calculateBottomPadding(),
    )
    val head: LazyListScope.(Boolean) -> Unit = { hasButtons ->
        if (problem != null) part("old") {
            val age = loadedAt.takeIf { it > 0 }?.let { stringResource(R.string.alert_rule_loaded, timeAgo(it, LocalAlertClock.current)) }
            OldDataBanner(problem, onRetry, details = age)
        }
        part("state") { Hero(env) }
        if (hasButtons && buttons.isNotEmpty()) part("buttons") { RuleButtons(buttons, Modifier.fillMaxWidth()) }
        env.silences.take(3).forEach { s -> part("silence-${s.id}") { SilenceBanner(s, env) } }
        env.rule.error?.let { error -> part("error") { ErrorCard(error, env.copy) } }
    }
    val chart: LazyListScope.() -> Unit = { part("chart") { RuleChart(env, if (isWide) 300.dp else 240.dp) } }
    val words: LazyListScope.() -> Unit = { annotationOf(env.rule, "description")?.let { part("description") { Description(it) } } }
    if (!isWide) {
        LazyColumn(Modifier.fillMaxSize(), list, padding(start = true, end = true)) {
            head(false)
            chart()
            words()
            instances(instances, env)
            history(history, env)
            details(env)
        }
    } else {
        Row(Modifier.fillMaxSize()) {
            val left = if (width < 1000.dp) 0.46f else 0.4f
            val isLow = isLowWindow()
            Column(Modifier.weight(left)) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), side, padding(start = true, end = false)) {
                    head(!isLow)
                    words()
                    details(env)
                }
                // Held sideways, they would be out of sight below the state.
                if (isLow && buttons.isNotEmpty()) RuleButtons(
                    buttons, Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp + inner.calculateBottomPadding()),
                )
            }
            LazyColumn(Modifier.weight(1 - left), list, padding(start = false, end = true)) {
                chart()
                instances(instances, env)
                history(history, env)
            }
        }
    }
}

internal fun LazyListScope.part(key: String, content: @Composable () -> Unit) = item(key, key) {
    Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { content() }
}

@Composable
private fun TitleLine(rule: Rule) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    val look = lookOf(rule.state)
    val label = stringResource(look.label)
    Icon(look.icon, null, Modifier.size(20.dp).semantics { contentDescription = label }, tint = look.accent)
    Text(rule.name.isolated(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun MoreMenu(rule: Rule, canPause: Boolean, actions: AlertActions, onRefresh: () -> Unit, onPause: () -> Unit, onResume: () -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    @Composable
    fun Entry(icon: ImageVector, label: Int, run: () -> Unit) = DropdownMenuItem(
        text = { Text(stringResource(label)) }, leadingIcon = { Icon(icon, null) },
        onClick = {
            isOpen = false
            run()
        },
    )
    Box {
        IconButton({ isOpen = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.action_more)) }
        DropdownMenu(isOpen, { isOpen = false }) {
            if (canPause) {
                if (rule.state == RuleState.PAUSED) Entry(Icons.Rounded.PlayArrow, R.string.alert_rule_resume, onResume)
                else Entry(Icons.Rounded.Pause, R.string.alert_rule_pause, onPause)
                HorizontalDivider()
            }
            Entry(Icons.Rounded.Refresh, R.string.action_refresh, onRefresh)
            Entry(Icons.Rounded.Share, R.string.page_share) { actions.onShare(rule) }
            actions.onCopyLink?.let { copy -> Entry(Icons.Rounded.ContentCopy, R.string.page_copy_link) { copy(rule) } }
            if (rule.source.isGrafana && rule.id.uid != null) Entry(Icons.Rounded.Edit, R.string.alert_rule_edit) { actions.onOpenWebPage(rule.id) }
        }
    }
}

@Composable
private fun PauseDialog(rule: Rule, isBusy: Boolean, onDismiss: () -> Unit, onPause: () -> Unit) = AlertDialog(
    onDismissRequest = { if (!isBusy) onDismiss() },
    icon = { Icon(Icons.Rounded.Pause, null) },
    title = { Text(stringResource(R.string.alert_rule_pause_title)) },
    text = { Text(stringResource(R.string.alert_rule_pause_text, rule.name.isolated())) },
    confirmButton = {
        TextButton(onPause, enabled = !isBusy) { if (isBusy) Progress() else Text(stringResource(R.string.alert_rule_pause_yes)) }
    },
    dismissButton = { TextButton(onDismiss, enabled = !isBusy) { Text(stringResource(R.string.action_cancel)) } },
)

/** Nothing is known about the rule, and this is why. */
@Composable
private fun Missing(problem: AlertsProblem?, actions: AlertActions, onRetry: () -> Unit, inner: PaddingValues) {
    val retry = StateAction(stringResource(R.string.action_retry), onRetry)
    val back = StateAction(stringResource(R.string.action_back), actions.onClose)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 40.dp, bottom = inner.calculateBottomPadding()), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (problem) {
            null -> StateMessage(
                Icons.Rounded.SearchOff, stringResource(R.string.alert_rule_gone_title), text = stringResource(R.string.alert_rule_gone_text), action = back, secondAction = retry,
            )
            AlertsProblem.NotAllowed -> StateMessage(
                Icons.Rounded.Lock, stringResource(R.string.alert_rule_no_access_title), text = stringResource(R.string.alert_rule_no_access_text), action = back, secondAction = retry,
            )
            AlertsProblem.Offline -> StateMessage(Icons.Rounded.CloudOff, stringResource(R.string.offline_title), action = retry, isError = true)
            is AlertsProblem.Failed -> StateMessage(Icons.Rounded.CloudOff, stringResource(R.string.alert_rule_failed_title), text = problemText(problem), action = retry, isError = true)
        }
    }
}

// What can be done, within reach of the thumb

internal class RuleButton(val icon: ImageVector, val label: String, val isMain: Boolean = false, val isBusy: Boolean = false, val run: () -> Unit)

@Composable
private fun buttonsOf(env: RuleEnv, state: AlertsState, onResume: () -> Unit, isPausing: Boolean): List<RuleButton> {
    val rule = env.rule
    val details = env.details
    // One that keeps all of the rule quiet is what someone means who taps here again.
    val whole = env.silences.firstOrNull { rule.isSilenced && Coverage(it.matchers).let { c -> rule.instances.all { i -> i.state != RuleState.FIRING || c.covers(rule, i) } } }
    return listOfNotNull(
        if (rule.state == RuleState.PAUSED && state.canPause(rule, details)) RuleButton(
            Icons.Rounded.PlayArrow, stringResource(R.string.alert_rule_resume_yes), isMain = true, isBusy = isPausing, run = onResume,
        ) else null,
        if (env.canSilence) RuleButton(
            Icons.Rounded.NotificationsOff, stringResource(if (whole != null) R.string.alert_rule_silence_change else R.string.alert_rule_silence),
            isMain = rule.state == RuleState.FIRING && !rule.isSilenced,
        ) { env.onSilence(null, whole) } else null,
        details?.dashboard?.let { d ->
            RuleButton(Icons.Rounded.SpaceDashboard, stringResource(R.string.alert_rule_dashboard)) { env.actions.onOpenDashboard(d.uid, d.panelId) }
        },
        details?.runbookUrl?.let { url ->
            RuleButton(Icons.AutoMirrored.Rounded.MenuBook, stringResource(R.string.alert_rule_runbook)) { env.actions.onOpenUrl(url) }
        },
        env.actions.onAskAssistant?.let { ask -> RuleButton(Icons.Outlined.AutoAwesome, stringResource(R.string.alert_rule_ask)) { ask(rule) } },
    )
}

/** The first one is the largest. Words stay below the others as long as they fit. */
@Composable
internal fun RuleButtons(buttons: List<RuleButton>, modifier: Modifier = Modifier) = BoxWithConstraints(modifier) {
    val scale = LocalDensity.current.fontScale
    val hasWords = maxWidth / buttons.size >= 84.dp * scale
    // The word of the first one is what everybody looks for. Where the others would cut it, it gets a line of its own.
    val isTall = !hasWords && buttons.size > 1 && maxWidth - 66.dp * (buttons.size - 1) < 54.dp + 76.dp * scale
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (isTall) ButtonLine(buttons.take(1), true, false)
        ButtonLine(if (isTall) buttons.drop(1) else buttons, !isTall, hasWords, isEven = isTall)
    }
}

@Composable
private fun ButtonLine(buttons: List<RuleButton>, startsWithFirst: Boolean, hasWords: Boolean, isEven: Boolean = false) =
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
        buttons.forEachIndexed { i, button ->
            val isFirst = i == 0 && startsWithFirst
            Button(
                { if (!button.isBusy) button.run() },
                Modifier.then(if (isFirst || hasWords || isEven) Modifier.weight(if (isFirst) 1.7f else 1f) else Modifier).fillMaxHeight().heightIn(min = 60.dp),
                shape = MaterialTheme.shapes.largeIncreased,
                colors = if (button.isMain) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                contentPadding = PaddingValues(horizontal = if (isFirst) 12.dp else if (hasWords) 4.dp else 18.dp, vertical = 8.dp),
            ) {
                when {
                    button.isBusy -> Progress()
                    isFirst -> {
                        Icon(button.icon, null, Modifier.size(22.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(button.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(button.icon, if (hasWords) null else button.label, Modifier.size(22.dp))
                        if (hasWords) Text(
                            button.label, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
