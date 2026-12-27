package io.github.yogevm15.grafana.assistant.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Toll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.data.Exchange
import io.github.yogevm15.grafana.assistant.data.Failure
import io.github.yogevm15.grafana.assistant.data.FailureKind
import io.github.yogevm15.grafana.assistant.engine.StepLink
import io.github.yogevm15.grafana.assistant.engine.Usage
import io.github.yogevm15.grafana.assistant.state.RetryNotice
import io.github.yogevm15.grafana.assistant.ui.markdown.CopyButton
import io.github.yogevm15.grafana.assistant.ui.markdown.isRtl
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Locale

/** What the buttons around a message do. */
class MessageActions(
    val retry: () -> Unit = {},
    val proceed: () -> Unit = {},
    val edit: () -> Unit = {},
    val showVersion: (Int) -> Unit = {},
    val share: (String) -> Unit = {},
    val signIn: () -> Unit = {},
    val openConfiguration: () -> Unit = {},
    val chooseModel: () -> Unit = {},
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserMessage(exchange: Exchange, showContext: Boolean, canEdit: Boolean, actions: MessageActions) {
    val content = LocalContentActions.current
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    var whole by rememberSaveable { mutableStateOf(false) }
    var long by remember { mutableStateOf(false) }
    val rtl = remember(exchange.user) { isRtl(exchange.user) } ?: (LocalLayoutDirection.current == LayoutDirection.Rtl)
    val shape = MaterialTheme.shapes.extraLarge
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showContext && exchange.context != null) {
            Row(Modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Icon(Icons.Outlined.Dashboard, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    contextLabel(exchange.context.dashboardTitle, exchange.panelTitle, exchange.context.panelId),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (canEdit) IconButton(actions.edit) {
                Icon(Icons.Outlined.Edit, stringResource(R.string.assistant_edit_message), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(Modifier.weight(1f, fill = false).widthIn(max = 560.dp)) {
                Surface(
                    shape = shape.copy(bottomEnd = CornerSize(8.dp)),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.clip(shape.copy(bottomEnd = CornerSize(8.dp))).combinedClickable(
                        onLongClickLabel = stringResource(R.string.assistant_message_options),
                        onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                        onClick = { if (long || whole) whole = !whole },
                    ),
                ) {
                    Text(
                        exchange.user,
                        Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyLarge.copy(textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr),
                        maxLines = if (whole) Int.MAX_VALUE else 12,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { long = it.hasVisualOverflow },
                    )
                }
                DropdownMenu(menu, { menu = false }) {
                    MenuItem(R.string.assistant_copy, Icons.Outlined.ContentCopy) { menu = false; content.copy(exchange.user) }
                    if (canEdit) MenuItem(R.string.assistant_edit_message, Icons.Outlined.Edit) { menu = false; actions.edit() }
                }
            }
        }
    }
}

@Composable
fun MenuItem(label: Int, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) =
    DropdownMenuItem({ Text(stringResource(label)) }, onClick, leadingIcon = { Icon(icon, null) }, enabled = enabled)

@Composable
fun contextLabel(dashboard: String, panelTitle: String?, panelId: String?): String = when {
    panelTitle != null -> "$panelTitle · $dashboard"
    panelId != null -> stringResource(R.string.assistant_context_panel, dashboard)
    else -> dashboard
}

/** The wait for another try, until it's over: then the request is sent, and it's the model that takes its time. */
@Composable
fun stillWaiting(retry: RetryNotice?): RetryNotice? {
    var over by remember(retry) { mutableStateOf(retry != null && retry.until <= System.currentTimeMillis()) }
    if (retry != null && !over) LaunchedEffect(retry) {
        delay(retry.until - System.currentTimeMillis())
        over = true
    }
    return retry.takeUnless { over }
}

/** The assistant is waiting for the model, or for the provider to have time. */
@Composable
fun WaitingRow(notice: RetryNotice?, text: String = stringResource(R.string.assistant_thinking)) {
    val retry = stillWaiting(notice)
    Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp).padding(1.dp), strokeWidth = 2.dp)
        Text(
            if (retry == null) text else retryText(retry),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun retryText(retry: RetryNotice): String {
    var left by remember(retry) { mutableLongStateOf(retry.until - System.currentTimeMillis()) }
    LaunchedEffect(retry) {
        while (left > 0) {
            delay(500)
            left = retry.until - System.currentTimeMillis()
        }
    }
    val seconds = ((left + 999) / 1000).coerceAtLeast(1)
    return stringResource(
        if (retry.ownAnswers) R.string.assistant_retry_own else when (retry.status) {
            0 -> R.string.assistant_retry_offline
            429 -> R.string.assistant_retry_busy
            else -> R.string.assistant_retry_down
        },
        seconds,
    )
}

/** Errors only an admin can do something about, on the plugin's configuration page. */
private val NEEDS_ADMIN = Regex("API key|out of credit|provider URL|know this model")

@Composable
fun failureText(f: Failure): String = when (f.kind) {
    FailureKind.Stopped -> stringResource(R.string.assistant_stopped)
    FailureKind.Offline -> stringResource(R.string.assistant_error_offline)
    FailureKind.Lost -> stringResource(R.string.assistant_error_lost)
    FailureKind.SessionEnded -> stringResource(R.string.assistant_error_session)
    FailureKind.Empty -> stringResource(R.string.assistant_error_empty)
    FailureKind.RateLimited -> stringResource(R.string.assistant_error_rate_limited)
    FailureKind.UsageLimit -> stringResource(R.string.assistant_error_usage_limit)
    FailureKind.UnknownCost -> stringResource(R.string.assistant_error_unknown_cost)
    FailureKind.OwnAnswers -> stringResource(R.string.assistant_error_own_answers)
    FailureKind.Provider -> f.message.ifEmpty { stringResource(R.string.assistant_error_unknown) }
}

/** How an answer ended when it isn't simply finished, and what to do about it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OutcomeCard(e: Exchange, last: Boolean, busy: Boolean, blocked: Boolean, isAdmin: Boolean, actions: MessageActions) {
    val failure = e.failure
    // The notice above the message field already says what to do about the limit.
    val limited = failure?.kind == FailureKind.UsageLimit
    val calm = failure == null || limited || failure.kind == FailureKind.Stopped
    val text = when {
        e.pending -> stringResource(R.string.assistant_interrupted)
        failure != null -> failureText(failure)
        e.cutOff -> stringResource(R.string.assistant_cut_off)
        else -> stringResource(R.string.assistant_limit_reached)
    }
    val colors = MaterialTheme.colorScheme
    val plain = ButtonDefaults.textButtonColors(contentColor = if (calm) colors.primary else colors.onErrorContainer)
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (calm) colors.surfaceContainerHigh else colors.errorContainer,
        contentColor = if (calm) colors.onSurface else colors.onErrorContainer,
    ) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
            if (last && !(limited && blocked && !busy)) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val again = failure != null || e.pending
                val configure = failure?.kind == FailureKind.Provider && isAdmin && NEEDS_ADMIN.containsMatchIn(failure.message)
                val choose = failure?.kind == FailureKind.UnknownCost
                val proceed = e.steps.isNotEmpty() && failure?.kind != FailureKind.SessionEnded && !configure && !choose
                if (failure?.kind == FailureKind.SessionEnded) Button(actions.signIn) { Text(stringResource(R.string.assistant_sign_in)) }
                if (choose) FilledTonalButton(actions.chooseModel) { Text(stringResource(R.string.assistant_choose_model)) }
                if (configure) {
                    Button(actions.openConfiguration) { Text(stringResource(R.string.assistant_open_configuration)) }
                }
                if (proceed) FilledTonalButton(actions.proceed, enabled = !blocked) { Text(stringResource(R.string.assistant_continue)) }
                if (again) {
                    if (proceed || configure || choose) TextButton(actions.retry, enabled = !blocked, colors = plain) { Text(stringResource(R.string.assistant_try_again)) }
                    else FilledTonalButton(actions.retry, enabled = !blocked) { Text(stringResource(R.string.assistant_try_again)) }
                }
                // A failed second attempt doesn't take the first answer away.
                if (e.versions.size > 1 && e.version > 0 && !calm) {
                    TextButton({ actions.showVersion(e.version - 1) }, enabled = !busy, colors = plain) { Text(stringResource(R.string.assistant_previous_answer)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnswerFooter(e: Exchange, last: Boolean, busy: Boolean, blocked: Boolean, modelLabel: String?, actions: MessageActions, onOpen: (Detail) -> Unit = {}) {
    val content = LocalContentActions.current
    var menu by remember { mutableStateOf(false) }
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Column {
        // The icons, not their touch targets, line up with the text above.
        FlowRow(Modifier.offset(x = (-14).dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (e.answer.isNotEmpty()) {
                CopyButton(stringResource(R.string.assistant_copy_answer)) { content.copy(e.answer) }
                IconButton({ actions.share(e.answer) }) { Icon(Icons.Outlined.Share, stringResource(R.string.assistant_share), Modifier.size(20.dp), tint) }
            }
            if (last && e.failure == null && !e.pending) IconButton(actions.retry, enabled = !blocked) {
                Icon(Icons.Outlined.Refresh, stringResource(R.string.assistant_answer_again), Modifier.size(22.dp), tint)
            }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.assistant_more), Modifier.size(20.dp), tint) }
                DropdownMenu(menu, { menu = false }) {
                    if (e.answer.isNotEmpty()) MenuItem(R.string.assistant_select_text, Icons.Outlined.SelectAll) { menu = false; onOpen(Detail.Text) }
                    if (e.usage != null) MenuItem(R.string.assistant_usage, Icons.Outlined.Toll) { menu = false; onOpen(Detail.Usage) }
                }
            }
            // Moves to a line of its own when it doesn't fit.
            if (last && e.versions.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ actions.showVersion(e.version - 1) }, enabled = !busy && e.version > 0) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, stringResource(R.string.assistant_previous_answer))
                }
                Text(
                    stringResource(R.string.assistant_version, e.version + 1, e.versions.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = tint,
                )
                IconButton({ actions.showVersion(e.version + 1) }, enabled = !busy && e.version < e.versions.lastIndex) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, stringResource(R.string.assistant_next_answer))
                }
            }
        }
        usageLine(e.usage, modelLabel)?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = tint)
        }
    }
}

private fun number(n: Long): String = NumberFormat.getIntegerInstance().format(n)

fun costText(cost: Double, exact: Boolean = false): String =
    "$" + String.format(Locale.US, if (exact) "%.5f" else if (cost < 0.01) "%.4f" else "%.2f", cost)

@Composable
private fun usageLine(u: Usage?, modelLabel: String?): String? {
    if (u == null) return null
    val tokens = u.promptTokens + u.completionTokens
    return inOneLine(listOfNotNull(
        modelLabel?.let(::isolated),
        if (tokens > 0) stringResource(R.string.assistant_tokens, number(tokens)) else null,
        u.cost?.let { costText(it) },
    )).ifEmpty { null }
}

@Composable
internal fun UsageDetails(u: Usage, modelLabel: String?) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp).navigationBarsPadding(),
        Arrangement.spacedBy(4.dp),
    ) {
        SheetTitle(stringResource(R.string.assistant_usage))
        if (modelLabel != null) DetailRow(stringResource(R.string.assistant_model), modelLabel)
        DetailRow(stringResource(R.string.assistant_usage_input), number(u.promptTokens))
        DetailRow(stringResource(R.string.assistant_usage_output), number(u.completionTokens))
        if (u.reasoningTokens > 0) DetailRow(stringResource(R.string.assistant_usage_reasoning), number(u.reasoningTokens))
        u.contextTokens?.let { DetailRow(stringResource(R.string.assistant_usage_context), number(it)) }
        u.cost?.let { DetailRow(stringResource(R.string.assistant_usage_cost), costText(it, exact = true)) }
        val ms = u.generationMs ?: 0
        // A few tokens arrive in one piece, so their speed means nothing.
        if (ms >= 500 && u.completionTokens >= 20) {
            DetailRow(stringResource(R.string.assistant_usage_speed), stringResource(R.string.assistant_usage_per_second, u.completionTokens * 1000 / ms))
        }
        u.firstTokenMs?.let {
            DetailRow(stringResource(R.string.assistant_usage_first), stringResource(R.string.assistant_seconds, String.format(Locale.US, "%.1f", it / 1000.0)))
        }
        if (u.dropped + u.shortened > 0) {
            Text(stringResource(R.string.assistant_usage_trimmed), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DetailRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 36.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        // A long value, such as a model's name, leaves the label its half.
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
    }
}

/** Something a tool offers to open. */
@Composable
fun LinkCard(link: StepLink) {
    val actions = LocalContentActions.current
    if (link.kind == StepLink.Kind.WebAssistant) {
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.assistant_web_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    link.title,
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(actions.openWebAssistant) { Text(stringResource(R.string.assistant_open_web)) }
                    TextButton({ actions.copy(link.title) }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSecondaryContainer)) { Text(stringResource(R.string.assistant_copy_request)) }
                }
            }
        }
        return
    }
    val explore = link.kind == StepLink.Kind.Explore
    Card(
        { actions.openPath(link.path) },
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Icon(if (explore) Icons.Outlined.Explore else Icons.Outlined.Dashboard, null)
            Column(Modifier.weight(1f)) {
                Text(if (explore) stringResource(R.string.assistant_explore) else link.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (explore) link.title else stringResource(R.string.assistant_dashboard),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
        }
    }
}

/** An image a tool returned, such as a rendered panel. */
@Composable
fun ToolImage(dataUrl: String) {
    val image = remember(dataUrl) {
        runCatching {
            val bytes = Base64.decode(dataUrl.substringAfter(','), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    } ?: return
    Image(image, stringResource(R.string.assistant_rendered_panel), Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large), contentScale = ContentScale.FillWidth)
}

@Composable
fun SummaryDivider(onOpen: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f))
        TextButton(onOpen, Modifier.weight(3f, fill = false)) {
            Icon(Icons.Outlined.AutoAwesome, null, Modifier.padding(end = 8.dp).size(16.dp))
            Text(stringResource(R.string.assistant_summarized), textAlign = TextAlign.Center)
        }
        HorizontalDivider(Modifier.weight(1f))
    }
}
