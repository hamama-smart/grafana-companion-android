package io.github.yogevm15.grafana.assistant.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.state.ChatState
import io.github.yogevm15.grafana.assistant.state.Health
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** The rows of one conversation, worked out off the main thread. */
class ChatRows(val conversationId: String, val items: List<ChatItem>)

/** Text wider than this is hard to read. */
private val MAX_WIDTH = 720.dp

/** Stays at the end of the conversation while an answer grows, until the user scrolls up. */
@Stable
class FollowState(val list: LazyListState, follow: Boolean) {
    var following by mutableStateOf(follow)
        private set
    private var ours = false

    /** Every scroll by the user decides anew: at the end means follow. */
    suspend fun watch() = snapshotFlow { list.isScrollInProgress }.drop(1).collect { moving ->
        if (!ours) following = if (moving) false else !list.canScrollForward
    }

    fun keepUp(end: Int) {
        if (following && !list.isScrollInProgress) list.requestScrollToItem(end)
    }

    /** The row with [key] became [grown] pixels taller by itself. What the user reads stays where it is. */
    fun stay(key: String, grown: Int, end: Int) {
        if (following) keepUp(end)
        else if (list.layoutInfo.visibleItemsInfo.firstOrNull()?.key == key && list.firstVisibleItemScrollOffset > 0) list.dispatchRawDelta(grown.toFloat())
    }

    fun jump(end: Int) {
        following = true
        list.requestScrollToItem(end)
    }

    suspend fun toEnd(end: Int) {
        ours = true
        following = true
        try {
            list.animateScrollToItem(end)
        } finally {
            ours = false
        }
    }

    companion object {
        fun saver(): Saver<FollowState, *> = listSaver(
            { listOf<Any>(it.list.firstVisibleItemIndex, it.list.firstVisibleItemScrollOffset, it.following) },
            { FollowState(LazyListState(it[0] as Int, it[1] as Int), it[2] as Boolean) },
        )
    }
}

@Composable
fun rememberFollowState(rows: ChatRows): FollowState =
    rememberSaveable(rows.conversationId, saver = FollowState.saver()) { FollowState(LazyListState(rows.items.size), true) }

@Composable
fun Messages(
    rows: ChatRows,
    state: ChatState,
    scroll: FollowState,
    actions: MessageActions,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val end = rows.items.size
    var open by rememberOpenDetail()
    LaunchedEffect(scroll) { scroll.watch() }
    LaunchedEffect(rows, scroll) { scroll.keepUp(end) }
    Box(modifier) {
        LazyColumn(
            Modifier.fillMaxSize(),
            scroll.list,
            PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(rows.items, { it.key }, { it::class }) { item ->
                // New rows fade in; nothing slides while text streams.
                Box(Modifier.widthIn(max = MAX_WIDTH).fillMaxWidth().animateItem(placementSpec = null, fadeOutSpec = null)) {
                    Row(item, state, actions, { what, i -> open = OpenDetail(item.key, what, i) }) { grown -> scope.launch { scroll.stay(item.key, grown, end) } }
                }
            }
            item("end") { Spacer(Modifier.size(1.dp)) }
        }
        // The keyboard or a longer composer makes the list shorter.
        val height by remember(scroll) { derivedStateOf { scroll.list.layoutInfo.viewportSize.height } }
        LaunchedEffect(height) { scroll.keepUp(end) }
        // Not for the last few lines: the button would cover them, and there is little to go to.
        val near = with(LocalDensity.current) { NEAR_END.roundToPx() }
        val isFar by remember(scroll, end, near) {
            derivedStateOf {
                val last = scroll.list.layoutInfo.visibleItemsInfo.lastOrNull()
                last != null && (last.index < end - 1 || last.offset + last.size - scroll.list.layoutInfo.viewportEndOffset > near)
            }
        }
        AnimatedVisibility(
            !scroll.following && isFar,
            Modifier.align(Alignment.BottomCenter).padding(8.dp),
            enter = fadeIn() + scaleIn(initialScale = 0.8f),
            exit = fadeOut() + scaleOut(targetScale = 0.8f),
        ) {
            SmallFloatingActionButton(
                { scope.launch { scroll.toEnd(end) } },
                Modifier.size(48.dp),
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            ) { Icon(Icons.Outlined.ArrowDownward, stringResource(R.string.assistant_to_latest)) }
        }
    }
    open?.let { DetailWindow(it, rows.items, state::modelLabel, actions.signIn) { open = null } }
}

/** How much can be hidden below without a button that goes there. */
private val NEAR_END = 56.dp

@Composable
private fun Row(item: ChatItem, state: ChatState, actions: MessageActions, open: (Detail, Int) -> Unit, onLoaded: (Int) -> Unit) {
    when (item) {
        is ChatItem.User -> UserMessage(item.exchange, item.showContext, item.last && state.canAsk, actions)
        is ChatItem.Activity -> ActivityRow(item.steps, item.live, state.retry) { open(Detail.Step, it) }
        is ChatItem.Text -> MarkdownRow(item)
        is ChatItem.Chart -> io.github.yogevm15.grafana.assistant.ui.chart.ChartCard(item.spec, Modifier, { open(Detail.Chart, 0) }, actions.signIn, onLoaded)
        is ChatItem.Link -> LinkCard(item.link)
        is ChatItem.Image -> ToolImage(item.dataUrl)
        is ChatItem.Waiting -> WaitingRow(state.retry)
        is ChatItem.Outcome -> OutcomeCard(item.exchange, item.last, state.busy, state.blocked, state.config?.isAdmin == true, actions)
        is ChatItem.Footer -> AnswerFooter(item.exchange, item.last, state.busy, state.blocked, state.modelLabel(item.exchange.model), actions) { open(it, 0) }
        is ChatItem.Summary -> SummaryDivider { open(Detail.Summary, 0) }
    }
}

@Composable
private fun MarkdownRow(item: ChatItem.Text) =
    io.github.yogevm15.grafana.assistant.ui.markdown.MarkdownBlock(item.block, item.rtl, item.open)

private fun ChatState.modelLabel(id: String?): String? = id?.let { config?.model(it)?.label ?: it.substringAfterLast('/') }

/** A conversation without messages: suggestions, or why the assistant can't be used. */
@Composable
fun EmptyChat(state: ChatState, notices: NoticeActions, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 16.dp, vertical = 8.dp),
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            when (state.health) {
                Health.Loading, Health.Ready -> Welcome(state, onPick, Modifier.widthIn(max = 560.dp))
                else -> HealthPage(state.health, notices)
            }
        }
    }
}
