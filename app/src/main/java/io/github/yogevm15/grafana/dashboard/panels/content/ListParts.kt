package io.github.yogevm15.grafana.dashboard.panels.content

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.ui.components.SkeletonRows
import java.io.IOException
import java.util.WeakHashMap
import kotlin.coroutines.cancellation.CancellationException

// What the panels that ask Grafana for a list of their own have in common.

/** What a panel loaded itself. The last [value] stays while it loads again and when that fails. */
internal data class Loadable<T>(val value: T? = null, val problem: Exception? = null)

internal class Loader<T>(val state: State<Loadable<T>>, val retry: () -> Unit)

/** What each panel loaded last, for when it comes back into view or fills the screen. Ends with the dashboard. */
private val kept = WeakHashMap<Panel, MutableMap<String, Kept>>()

private class Kept(val value: Any, /** Numbers and not the things themselves, which lead back to the panel. */ val reasons: List<Int>, val at: Long)

private const val FRESH_MS = 60_000L

/** Runs [load] when the panel appears for the first time, when the dashboard is loaded again, and when one of [keys] changes. */
@Composable
internal fun <T : Any> rememberLoader(props: PanelProps, vararg keys: Any?, load: suspend () -> List<T>): Loader<List<T>> {
    @Suppress("UNCHECKED_CAST")
    val state = remember { mutableStateOf(Loadable(kept[props.panel]?.get(props.id)?.value as List<T>?)) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt, *keys) {
        val reasons = keys.map { it.hashCode() }
        val last = kept[props.panel]?.get(props.id)
        if (attempt == 0 && last != null && last.reasons == reasons && SystemClock.elapsedRealtime() - last.at < FRESH_MS) return@LaunchedEffect
        state.value = try {
            val value = load()
            kept.getOrPut(props.panel) { mutableMapOf() }[props.id] = Kept(value, reasons, SystemClock.elapsedRealtime())
            Loadable(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.value.copy(problem = e)
        }
    }
    // What is there stays marked as old until something new has come.
    return remember { Loader(state) { if (state.value.value == null) state.value = Loadable(); attempt++ } }
}

/** The dashboard's time and variables. There's a new interpolator after every refresh, also when the time stays the same. */
internal fun PanelProps.moment(): Any = window to interpolator

/** How tall a list gets when it's up to it. */
private val MAX_LIST = 440.dp

/** A list with grey rows until it's there, and a word when it's empty or can't be loaded. Only as tall as it needs, if it may choose. */
@Composable
internal fun <T : Any> ListPanel(
    loader: Loader<List<T>>, emptyIcon: ImageVector, emptyText: String, modifier: Modifier = Modifier,
    content: LazyListScope.(List<T>) -> Unit,
) {
    val state by loader.state
    val items = state.value
    val problem = state.problem
    val scroll = rememberLazyListState()
    Box(modifier.finiteHeight(MAX_LIST), propagateMinConstraints = true) {
        when {
            items == null && problem == null -> SkeletonRows(
                3, Modifier.verticalScroll(rememberScrollState(), enabled = false).padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
            )
            // That there was nothing before doesn't mean there's nothing now.
            problem != null && items.isNullOrEmpty() -> ProblemHint(problem, loader.retry)
            items!!.isEmpty() -> ListHint(emptyIcon, emptyText)
            else -> Column {
                if (problem != null) StaleNote(loader.retry)
                LazyColumn(
                    Modifier.fadingEdge { scroll.canScrollForward }, scroll, PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) { content(items) }
            }
        }
    }
}

/** Says that what's below is from before, and tries again when tapped. */
@Composable
internal fun StaleNote(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.error
    Row(
        modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.action_retry), role = Role.Button, onClick = onRetry)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.CloudOff, null, Modifier.size(18.dp), tint = color)
        Text(stringResource(R.string.dash_shell_not_updated), Modifier.weight(1f), color = color, style = MaterialTheme.typography.labelLarge)
        Text(stringResource(R.string.action_retry), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    }
}

/** A small note in the middle of the card. */
@Composable
internal fun ListHint(
    icon: ImageVector, text: String, modifier: Modifier = Modifier, isError: Boolean = false, action: String? = null,
    onAction: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(48.dp).background(if (isError) colors.errorContainer else colors.secondaryContainer, CircleShape),
            Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (isError) colors.onErrorContainer else colors.onSecondaryContainer)
        }
        Text(
            text, Modifier.padding(top = 12.dp).widthIn(max = 320.dp), color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (action != null) TextButton(onAction) { Text(action) }
    }
}

@Composable
internal fun ProblemHint(problem: Exception, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val isForbidden = problem is HttpStatusException && problem.code == 403
    ListHint(
        if (isForbidden) Icons.Rounded.Lock else Icons.Rounded.CloudOff,
        when {
            isForbidden -> stringResource(R.string.dash_content_forbidden)
            problem is UnauthorizedException -> stringResource(R.string.assistant_error_session)
            problem is FeedException -> stringResource(R.string.dash_content_news_failed)
            problem is IOException -> stringResource(R.string.offline_title)
            else -> stringResource(R.string.problem_refused_by_grafana, (problem.message ?: problem.javaClass.simpleName).isolated())
        },
        modifier, isError = !isForbidden, action = stringResource(R.string.action_retry).takeIf { !isForbidden }, onAction = onRetry,
    )
}

@Composable
internal fun ListHeading(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.padding(start = 4.dp, top = 10.dp, bottom = 6.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** A tag, a label or a state in a few letters. */
@Composable
internal fun SmallTag(
    text: String, modifier: Modifier = Modifier, container: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    content: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) =
    Surface(modifier, MaterialTheme.shapes.extraSmall, container, content) {
        Text(
            text, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
