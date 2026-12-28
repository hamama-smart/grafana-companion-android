package io.github.yogevm15.grafana.assistant.ui

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.data.ConversationSummary
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

class HistoryActions(
    val select: (String) -> Unit = {},
    val rename: (String, String) -> Unit = { _, _ -> },
    val delete: (String) -> Unit = {},
    val search: suspend (String) -> List<ConversationSummary> = { emptyList() },
)

@Composable
fun History(
    conversations: List<ConversationSummary>,
    currentId: String,
    /** The conversation being answered; it can be read but not deleted. */
    runningId: String?,
    actions: HistoryActions,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    var query by rememberSaveable { mutableStateOf("") }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    val found by produceState(conversations, conversations, query) {
        if (query.isNotBlank()) delay(150)
        value = if (query.isBlank()) conversations else actions.search(query)
    }
    val now = remember(conversations) { LocalDate.now() }
    Column(modifier.fillMaxSize()) {
        if (conversations.isNotEmpty()) SearchField(query, stringResource(R.string.assistant_history_search)) { query = it }
        if (found.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                Text(
                    stringResource(if (query.isBlank()) R.string.assistant_history_empty else R.string.assistant_history_no_match),
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) {
            found.groupBy { group(it.updatedAt, now) }.forEach { (group, list) ->
                item(key = "g-$group", contentType = "group") {
                    Text(
                        groupLabel(group),
                        Modifier.animateItem().padding(start = 28.dp, end = 28.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                    )
                }
                list.forEach { c ->
                    item(key = c.id, contentType = "row") {
                        HistoryRow(c, c.id == currentId, c.id == runningId, now, { actions.select(c.id) }, { renaming = c.id }, { actions.delete(c.id) }, Modifier.animateItem())
                    }
                }
            }
        }
    }
    conversations.firstOrNull { it.id == renaming }?.let { c -> RenameDialog(c.title, { renaming = null }) { actions.rename(c.id, it); renaming = null } }
}

@Composable
internal fun SearchField(query: String, label: String, onQuery: (String) -> Unit) {
    TextField(
        query, onQuery,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).semantics { contentDescription = label },
        placeholder = { Text(label) },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton({ onQuery("") }) { Icon(Icons.Outlined.Close, stringResource(R.string.assistant_clear)) } }
        },
        singleLine = true,
        shape = MaterialTheme.shapes.extraLarge,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    )
}

@Composable
private fun HistoryRow(
    c: ConversationSummary, selected: Boolean, running: Boolean, today: LocalDate,
    onClick: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit, modifier: Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        modifier.padding(horizontal = 12.dp).fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            Modifier.clip(MaterialTheme.shapes.large).selectable(selected, onClick = onClick).heightIn(min = 56.dp).padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(
                    c.title.ifEmpty { stringResource(R.string.assistant_untitled) },
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (running) stringResource(R.string.assistant_answering) else whenLabel(LocalContext.current, c.updatedAt, today),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (running) CircularProgressIndicator(Modifier.padding(horizontal = 14.dp).size(20.dp), strokeWidth = 2.dp)
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.assistant_conversation_options, c.title), Modifier.size(20.dp)) }
                DropdownMenu(menu, { menu = false }) {
                    MenuItem(R.string.assistant_rename, Icons.Outlined.DriveFileRenameOutline) { menu = false; onRename() }
                    MenuItem(R.string.assistant_delete, Icons.Outlined.Delete, enabled = !running) { menu = false; onDelete() }
                }
            }
        }
    }
}

@Composable
fun RenameDialog(title: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(title) }
    AlertDialog(
        onDismiss,
        confirmButton = { TextButton({ onRename(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.assistant_save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.assistant_cancel)) } },
        title = { Text(stringResource(R.string.assistant_rename_title)) },
        text = {
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.assistant_name)) },
                singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions { if (text.isNotBlank()) onRename(text) },
            )
        },
    )
}

/** Days are single groups; older conversations are grouped by month (its first day). */
private sealed interface Group {
    data object Today : Group
    data object Yesterday : Group
    data object Week : Group
    data class Month(val first: LocalDate) : Group
}

private fun dateOf(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()

private fun group(at: Long, today: LocalDate): Group {
    val date = dateOf(at)
    return when (ChronoUnit.DAYS.between(date, today)) {
        in Long.MIN_VALUE..0 -> Group.Today
        1L -> Group.Yesterday
        in 2..7 -> Group.Week
        else -> Group.Month(date.withDayOfMonth(1))
    }
}

@Composable
private fun groupLabel(g: Group): String = when (g) {
    Group.Today -> stringResource(R.string.assistant_today)
    Group.Yesterday -> stringResource(R.string.assistant_yesterday)
    Group.Week -> stringResource(R.string.assistant_week)
    is Group.Month -> DateTimeFormatter.ofPattern(if (g.first.year == LocalDate.now().year) "LLLL" else "LLLL yyyy").format(g.first)
}

private fun whenLabel(context: Context, at: Long, today: LocalDate): String {
    val date = dateOf(at)
    // The time as the phone's settings have it, with 12 or 24 hours.
    return if (ChronoUnit.DAYS.between(date, today) <= 1) DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME)
    else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)
}
