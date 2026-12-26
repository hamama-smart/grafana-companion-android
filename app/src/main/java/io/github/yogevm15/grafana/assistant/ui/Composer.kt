package io.github.yogevm15.grafana.assistant.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.KeyEvent.FLAG_SOFT_KEYBOARD
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.AssistantMode
import io.github.yogevm15.grafana.assistant.engine.ContextInfo
import io.github.yogevm15.grafana.assistant.net.ModelOption
import io.github.yogevm15.grafana.assistant.state.ChatState
import io.github.yogevm15.grafana.assistant.ui.markdown.isRtl

class ComposerActions(
    val send: () -> Unit = {},
    val stop: () -> Unit = {},
    val cancelEdit: () -> Unit = {},
    val dismissContext: () -> Unit = {},
    val openOptions: () -> Unit = {},
    val openContext: () -> Unit = {},
)

@Composable
fun Composer(
    state: ChatState,
    input: TextFieldValue,
    onInput: (TextFieldValue) -> Unit,
    context: ContextInfo?,
    focus: FocusRequester,
    actions: ComposerActions,
    /** Fewer lines when there's little height, e.g. in landscape with the keyboard open. */
    maxLines: Int = 8,
    /** Only the text and its button, in one row: there's no height for more. */
    oneRow: Boolean = false,
    voice: Boolean = voiceAvailable(),
) {
    val haptics = LocalHapticFeedback.current
    val keyboard = LocalSoftwareKeyboardController.current
    val canSend = state.canAsk && input.text.isNotBlank()
    val send: () -> Unit = {
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        actions.send()
        // The answer needs the room. The field keeps the focus, for a real keyboard.
        keyboard?.hide()
    }
    val stop = {
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        actions.stop()
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(if (oneRow) 4.dp else 8.dp)) {
            AnimatedVisibility(state.editing && !oneRow, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Edit, null, Modifier.padding(end = 8.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.assistant_editing), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    TextButton(actions.cancelEdit) { Text(stringResource(R.string.assistant_cancel)) }
                }
            }
            // A message that is asked again keeps its own context.
            AnimatedVisibility(state.context != null && !state.editing && !oneRow, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                val ctx = remember { arrayOf(state.context) }.also { if (state.context != null) it[0] = state.context }[0]
                if (ctx != null) InputChip(
                    selected = false,
                    onClick = actions.dismissContext,
                    label = {
                        Text(contextLabel(ctx.dashboardTitle, state.panelTitle, ctx.panelId), Modifier.widthIn(max = 260.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    leadingIcon = { Icon(Icons.Outlined.Dashboard, null, Modifier.size(18.dp)) },
                    trailingIcon = { Icon(Icons.Outlined.Close, stringResource(R.string.assistant_remove_context), Modifier.size(18.dp)) },
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            val label = stringResource(R.string.assistant_message_label)
            val uiRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val rtl = remember(input.text, uiRtl) { isRtl(input.text) ?: uiRtl }
            // The field stays the same one in both layouts, so it keeps the keyboard.
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = input,
                    onValueChange = onInput,
                    modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = label }
                        .onPreviewKeyEvent { e ->
                            // On a real keyboard Enter sends and Shift+Enter starts a line; Escape cancels or stops.
                            val hardware = e.nativeKeyEvent.flags and FLAG_SOFT_KEYBOARD == 0
                            when {
                                !hardware || e.type != KeyEventType.KeyDown -> false
                                e.key == Key.Enter && !e.isShiftPressed && input.composition == null -> { if (canSend) send(); true }
                                e.key == Key.Escape && state.editing -> { actions.cancelEdit(); true }
                                e.key == Key.Escape && state.busy -> { actions.stop(); true }
                                else -> false
                            }
                        },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = LocalContentColor.current,
                        textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    maxLines = maxLines,
                    decorationBox = { field ->
                        Box(Modifier.padding(horizontal = 12.dp, vertical = 12.dp).heightIn(min = 24.dp)) {
                            if (input.text.isEmpty()) Text(
                                stringResource(if (state.lastExchange == null) R.string.assistant_placeholder else R.string.assistant_placeholder_more),
                                Modifier.clearAndSetSemantics {},
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            field()
                        }
                    },
                )
                if (oneRow) SendButton(state.busy, canSend, send, stop)
            }
            if (!oneRow) Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    OptionsButton(state, actions.openOptions, Modifier.weight(1f, fill = false))
                    if (context != null) ContextRing(context, actions.openContext)
                }
                if (voice) VoiceButton { spoken ->
                    val text = input.text.trimEnd().let { if (it.isEmpty()) spoken else "$it $spoken" }
                    onInput(TextFieldValue(text, TextRange(text.length)))
                }
                SendButton(state.busy, canSend, send, stop)
            }
        }
    }
}

@Composable
private fun SendButton(busy: Boolean, canSend: Boolean, send: () -> Unit, stop: () -> Unit) = AnimatedContent(
    busy,
    transitionSpec = { (scaleIn(initialScale = 0.7f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.7f) + fadeOut()) },
    label = "send",
) { running ->
    if (running) FilledIconButton(
        stop, Modifier.size(48.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) { Icon(Icons.Rounded.Stop, stringResource(R.string.assistant_stop)) }
    else FilledIconButton(send, Modifier.size(48.dp), enabled = canSend) {
        Icon(Icons.Outlined.ArrowUpward, stringResource(R.string.assistant_send))
    }
}

/** The model, reasoning effort and mode in use; opens the sheet to change them. */
@Composable
private fun OptionsButton(state: ChatState, onClick: () -> Unit, modifier: Modifier) {
    val id = state.model
    if (state.config == null || id == null) return Box(modifier.heightIn(min = 48.dp))
    val model = state.config.model(id) ?: ModelOption(id, id.substringAfterLast('/'), reasoning = false, vision = false)
    val parts = listOfNotNull(
        model.label,
        state.effort?.takeIf { model.reasoning }?.let { effortLabel(it) },
        stringResource(R.string.assistant_mode_investigation).takeIf { state.mode == AssistantMode.Investigation },
    )
    val description = stringResource(R.string.assistant_options_description, parts.joinToString(", "))
    TextButton(onClick, modifier.heightIn(min = 48.dp)) {
        Text(
            inOneLine(parts.mapIndexed { i, p -> if (i == 0) isolated(p) else p }), Modifier.weight(1f, fill = false).clearAndSetSemantics { contentDescription = description },
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** How full the model's context is. */
@Composable
private fun ContextRing(info: ContextInfo, onClick: () -> Unit) {
    val description = stringResource(R.string.assistant_context_used, info.percent)
    IconButton(onClick) {
        CircularProgressIndicator(
            progress = { info.percent / 100f },
            modifier = Modifier.size(20.dp).clearAndSetSemantics { contentDescription = description },
            color = if (info.percent >= 90) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            strokeWidth = 3.dp,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
            gapSize = 0.dp,
        )
    }
}

private fun voiceIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)

@Composable
private fun voiceAvailable(): Boolean {
    val context = LocalContext.current
    return remember { voiceIntent().resolveActivity(context.packageManager) != null }
}

@Composable
private fun VoiceButton(onText: (String) -> Unit) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onText)
    }
    IconButton({
        try {
            launcher.launch(voiceIntent())
        } catch (_: ActivityNotFoundException) {
            // Removed since the button was shown.
        }
    }) { Icon(Icons.Outlined.Mic, stringResource(R.string.assistant_voice), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
fun effortLabel(effort: String): String = when (effort) {
    "none" -> stringResource(R.string.assistant_effort_none)
    "minimal" -> stringResource(R.string.assistant_effort_minimal)
    "low" -> stringResource(R.string.assistant_effort_low)
    "medium" -> stringResource(R.string.assistant_effort_medium)
    "high" -> stringResource(R.string.assistant_effort_high)
    else -> effort.replaceFirstChar { it.uppercase() }
}
