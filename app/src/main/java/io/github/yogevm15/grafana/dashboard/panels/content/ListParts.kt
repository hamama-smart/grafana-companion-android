package io.github.yogevm15.grafana.dashboard.panels.content

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.ui.components.SkeletonRows
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

// What the panels that ask Grafana for a list of their own have in common.

/** What a panel loaded itself. The last [value] stays while it loads again and when that fails. */
internal data class Loadable<T>(val value: T? = null, val problem: Exception? = null)

internal class Loader<T>(val state: State<Loadable<T>>, val retry: () -> Unit)

/** Runs [load] now, whenever the time of the dashboard moves on, and when one of [keys] changes. */
@Composable
internal fun <T : Any> rememberLoader(props: PanelProps, vararg keys: Any?, load: suspend () -> T): Loader<T> {
    val state = remember { mutableStateOf(Loadable<T>()) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(props.window, attempt, *keys) {
        state.value = try {
            Loadable(load())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.value.copy(problem = e)
        }
    }
    return remember { Loader(state) { state.value = state.value.copy(problem = null); attempt++ } }
}

/** A list with grey rows until it's there, and a word when it's empty or can't be loaded. */
@Composable
internal fun <T : Any> ListPanel(
    loader: Loader<List<T>>, emptyIcon: ImageVector, emptyText: String, modifier: Modifier = Modifier,
    content: LazyListScope.(List<T>) -> Unit,
) {
    val state by loader.state
    val items = state.value
    val problem = state.problem
    val scroll = rememberLazyListState()
    Column(modifier.finiteHeight().fillMaxSize()) {
        when {
            items == null && problem == null -> Box(Modifier.weight(1f)) { SkeletonRows(
                4, Modifier.padding(horizontal = 12.dp, vertical = 4.dp).verticalScroll(rememberScrollState(), enabled = false),
            ) }
            items == null -> ProblemHint(problem!!, loader.retry, Modifier.weight(1f))
            items.isEmpty() -> ListHint(emptyIcon, emptyText, Modifier.weight(1f))
            else -> LazyColumn(
                Modifier.weight(1f).fadingEdge { scroll.canScrollForward }, scroll, contentPadding = PaddingValues(
                    start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) { content(items) }
        }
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
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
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
            else -> stringResource(R.string.problem_refused_by_grafana, problem.message ?: problem.javaClass.simpleName)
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
