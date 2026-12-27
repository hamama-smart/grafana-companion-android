package io.github.yogevm15.grafana.assistant.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.text.SpannableStringBuilder
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.nativeClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.Usage
import io.github.yogevm15.grafana.assistant.ui.chart.ChartDialog
import io.github.yogevm15.grafana.assistant.ui.markdown.Markdown
import io.github.yogevm15.grafana.assistant.ui.markdown.SelectableAnswer

/** What a row of the chat can open in a window of its own. */
enum class Detail { Chart, Step, Text, Usage, Summary }

/**
 * An opened detail of the row with [key]. It belongs to the chat, not to the
 * row: a row that scrolls out of the list would take its window with it.
 */
data class OpenDetail(val key: String, val what: Detail, val index: Int = 0)

@Composable
fun rememberOpenDetail(): MutableState<OpenDetail?> = rememberSaveable(
    stateSaver = Saver<OpenDetail?, List<Any>>(
        { d -> if (d == null) emptyList() else listOf(d.key, d.what.name, d.index) },
        { if (it.isEmpty()) null else OpenDetail(it[0] as String, Detail.valueOf(it[1] as String), it[2] as Int) },
    ),
) { mutableStateOf(null) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailWindow(open: OpenDetail, items: List<ChatItem>, modelLabel: (String?) -> String?, onSignIn: () -> Unit, onDismiss: () -> Unit) {
    val item = items.firstOrNull { it.key == open.key }
    val step = (item as? ChatItem.Activity)?.steps?.getOrNull(open.index)
    when {
        item is ChatItem.Chart && open.what == Detail.Chart -> ChartDialog(item.spec, onSignIn, onDismiss)
        step != null -> ModalBottomSheet(onDismiss) { StepDetailsContent(step) }
        item is ChatItem.Footer && open.what == Detail.Text -> ModalBottomSheet(onDismiss) { TextSheet { SelectableAnswer(item.exchange.answer) } }
        item is ChatItem.Footer && open.what == Detail.Usage ->
            ModalBottomSheet(onDismiss) { UsageDetails(item.exchange.usage ?: Usage(), modelLabel(item.exchange.model)) }
        item is ChatItem.Summary -> ModalBottomSheet(onDismiss) {
            TextSheet {
                SheetTitle(stringResource(R.string.assistant_summary), Modifier.padding(bottom = 12.dp))
                Markdown(item.summary)
            }
        }
        // The answer was replaced meanwhile.
        else -> LaunchedEffect(open) { onDismiss() }
    }
}

@Composable
private fun TextSheet(content: @Composable () -> Unit) = Column(
    Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp).navigationBarsPadding(),
) { content() }

/** Keeps a name in its own direction inside a line of another one. */
fun isolated(name: String): String = "\u2068$name\u2069"

/**
 * Short facts in one line. A mark of the screen's direction around each keeps
 * them in order, whatever digits and scripts they are made of.
 */
@Composable
fun inOneLine(parts: List<String>): String {
    val mark = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "\u200F" else "\u200E"
    return parts.joinToString(" · ") { "$mark$it$mark" }
}

/** Leaves the marks that keep code in order out of copied text: a query with them doesn't run. */
class CleanClipboard(private val clipboard: Clipboard) : AndroidClipboard {
    /** Text fields ask it whether there is something to paste, and end the app when a clipboard doesn't have it. */
    override val clipboardManager: ClipboardManager get() = clipboard.nativeClipboardManager
    override suspend fun getClipEntry(): ClipEntry? = clipboard.getClipEntry()
    override suspend fun setClipEntry(clipEntry: ClipEntry?) = clipboard.setClipEntry(clipEntry?.let(::clean))

    private fun clean(entry: ClipEntry): ClipEntry {
        val data = entry.clipData
        val text = (if (data.itemCount == 1) data.getItemAt(0).text else null) ?: return entry
        if (text.none(::isIsolate)) return entry
        val kept = SpannableStringBuilder(text)
        for (i in kept.indices.reversed()) if (isIsolate(kept[i])) kept.delete(i, i + 1)
        return ClipEntry(ClipData.newPlainText(data.description.label, kept))
    }

    private fun isIsolate(c: Char) = c in '\u2066'..'\u2069'
}
