package io.github.yogevm15.grafana.assistant.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.Step
import io.github.yogevm15.grafana.assistant.engine.ToolStatus
import io.github.yogevm15.grafana.assistant.ui.markdown.CopyButton
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What the assistant did between two pieces of its answer, as one line: what it
 * is doing now, or a count when it's done. It opens to the single steps.
 */
@Composable
fun ActivityRow(steps: List<Step>, live: Boolean, initiallyOpen: Boolean = false) {
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    var details by remember { mutableStateOf<Step?>(null) }
    val failed = failedCount(steps)
    val tools = steps.filterIsInstance<Step.Tool>()
    val seconds = steps.filterIsInstance<Step.Thinking>().sumOf { it.durationMs } / 1000
    val thought = if (seconds >= 1) stringResource(R.string.assistant_thought_seconds, seconds) else stringResource(R.string.assistant_thought)
    val current = steps.lastOrNull()
    val running = tools.lastOrNull { it.status == ToolStatus.Running }
    val title = when {
        live && running != null -> toolLabel(running)
        live && current is Step.Thinking -> stringResource(R.string.assistant_thinking)
        live -> stringResource(R.string.assistant_working)
        tools.isEmpty() -> thought
        tools.size == 1 -> toolLabel(tools[0])
        else -> pluralStringResource(R.plurals.assistant_steps, tools.size, tools.size)
    }
    val subtitle = when {
        live && running != null -> toolHint(running)
        live -> ""
        failed > 0 && tools.size > 1 -> pluralStringResource(R.plurals.assistant_steps_failed, failed, failed)
        tools.size == 1 -> toolHint(tools[0])
        tools.isNotEmpty() && seconds >= 1 -> thought
        else -> ""
    }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    val expanded = stringResource(if (open) R.string.assistant_expanded else R.string.assistant_collapsed)

    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.semantics { stateDescription = expanded }
                    .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                Arrangement.spacedBy(12.dp),
                Alignment.CenterVertically,
            ) {
                StepIcon(
                    when {
                        live -> ToolStatus.Running
                        failed > 0 -> ToolStatus.Error
                        else -> ToolStatus.Done
                    },
                    thinking = tools.isEmpty(),
                )
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelLarge)
                    if (subtitle.isNotEmpty()) Hint(subtitle, code = (if (live) running else tools.singleOrNull())?.let(::isCodeHint) == true)
                }
                Icon(Icons.Outlined.ExpandMore, null, Modifier.rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Column(Modifier.padding(bottom = 8.dp)) {
                    steps.forEach { step ->
                        when (step) {
                            is Step.Thinking -> StepRow(
                                { StepIcon(ToolStatus.Done, thinking = true) },
                                stringResource(R.string.assistant_thought).takeIf { step.durationMs < 1000 }
                                    ?: stringResource(R.string.assistant_thought_seconds, step.durationMs / 1000),
                                step.text, code = false, lines = 4,
                            ) { details = step }
                            is Step.Tool -> StepRow(
                                { StepIcon(step.status) }, toolLabel(step),
                                if (step.status == ToolStatus.Error) step.result?.lineSequence()?.firstOrNull().orEmpty() else toolHint(step),
                                code = step.status != ToolStatus.Error && isCodeHint(step), lines = 2,
                            ) { details = step }
                            is Step.Text -> Unit
                        }
                    }
                }
            }
        }
    }
    details?.let { StepDetails(it) { details = null } }
}

@Composable
private fun StepRow(icon: @Composable () -> Unit, title: String, hint: String, code: Boolean, lines: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(R.string.assistant_show_details), onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.padding(top = 2.dp)) { icon() }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (hint.isNotEmpty()) Hint(hint, code, lines)
        }
    }
}

@Composable
private fun Hint(text: String, code: Boolean, lines: Int = 1) = Text(
    text,
    style = MaterialTheme.typography.bodySmall.let {
        if (code) it.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Content) else it.copy(textDirection = TextDirection.Content)
    },
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = lines,
    overflow = TextOverflow.Ellipsis,
)

@Composable
private fun StepIcon(status: ToolStatus, thinking: Boolean = false) {
    val size = Modifier.size(20.dp)
    when {
        status == ToolStatus.Running -> CircularProgressIndicator(size.padding(1.dp), strokeWidth = 2.dp)
        status == ToolStatus.Error -> Icon(Icons.Outlined.ErrorOutline, null, size, tint = MaterialTheme.colorScheme.error)
        thinking -> Icon(Icons.Outlined.Psychology, null, size, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> Icon(Icons.Outlined.Check, null, size, tint = MaterialTheme.colorScheme.primary)
    }
}

/** The whole request and result of a tool call, or the whole thought. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StepDetails(step: Step, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss) { StepDetailsContent(step) }
}

@Composable
internal fun StepDetailsContent(step: Step) {
    val actions = LocalContentActions.current
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp).navigationBarsPadding(),
        Arrangement.spacedBy(8.dp),
    ) {
        when (step) {
            is Step.Thinking -> {
                SheetTitle(stringResource(R.string.assistant_thought))
                SelectionContainer {
                    Text(step.text, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
                }
            }
            is Step.Tool -> {
                SheetTitle(toolLabel(step))
                Text(step.name, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant)
                val request = remember(step.args) { pretty(step.args) }
                if (request.length > 2) Pane(stringResource(R.string.assistant_request), request, actions.copy)
                step.result?.let { r -> Pane(stringResource(R.string.assistant_result), remember(r) { pretty(r) }, actions.copy) }
            }
            is Step.Text -> Unit
        }
    }
}

@Composable
fun SheetTitle(text: String, modifier: Modifier = Modifier) = Text(
    text,
    modifier.semantics { heading() },
    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
)

private const val MAX_SHOWN = 20_000

@Composable
private fun Pane(label: String, text: String, copy: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        CopyButton(stringResource(R.string.assistant_copy)) { copy(text) }
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        SelectionContainer {
            Text(
                if (text.length > MAX_SHOWN) text.take(MAX_SHOWN) + "…" else text,
                Modifier.horizontalScroll(rememberScrollState()).padding(16.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                softWrap = false,
            )
        }
    }
}

private fun pretty(raw: String): String = try {
    when {
        raw.trimStart().startsWith("{") -> JSONObject(raw).toString(2)
        raw.trimStart().startsWith("[") -> JSONArray(raw).toString(2)
        else -> raw
    }.replace("\\/", "/")
} catch (_: JSONException) {
    raw
}
