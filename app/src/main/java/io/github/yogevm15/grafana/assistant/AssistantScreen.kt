package io.github.yogevm15.grafana.assistant

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.background.AnswerNotifications
import io.github.yogevm15.grafana.assistant.data.Exchange
import io.github.yogevm15.grafana.assistant.engine.ContextInfo
import io.github.yogevm15.grafana.assistant.engine.explorePath
import io.github.yogevm15.grafana.assistant.net.PLUGIN_ID
import io.github.yogevm15.grafana.assistant.state.AssistantController
import io.github.yogevm15.grafana.assistant.state.AssistantEvent
import io.github.yogevm15.grafana.assistant.state.ChatState
import io.github.yogevm15.grafana.assistant.state.Health
import io.github.yogevm15.grafana.assistant.ui.ChatItemBuilder
import io.github.yogevm15.grafana.assistant.ui.ChatRows
import io.github.yogevm15.grafana.assistant.ui.Composer
import io.github.yogevm15.grafana.assistant.ui.CleanClipboard
import io.github.yogevm15.grafana.assistant.ui.ComposerActions
import io.github.yogevm15.grafana.assistant.ui.ContentActions
import io.github.yogevm15.grafana.assistant.ui.ContextSheetContent
import io.github.yogevm15.grafana.assistant.ui.EmptyChat
import io.github.yogevm15.grafana.assistant.ui.HealthBanner
import io.github.yogevm15.grafana.assistant.ui.History
import io.github.yogevm15.grafana.assistant.ui.HistoryActions
import io.github.yogevm15.grafana.assistant.ui.LinkTarget
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.assistant.ui.MenuItem
import io.github.yogevm15.grafana.assistant.ui.MessageActions
import io.github.yogevm15.grafana.assistant.ui.Messages
import io.github.yogevm15.grafana.assistant.ui.ModelPicker
import io.github.yogevm15.grafana.assistant.ui.NoticeActions
import io.github.yogevm15.grafana.assistant.ui.NotifyBanner
import io.github.yogevm15.grafana.assistant.ui.OptionsSheetContent
import io.github.yogevm15.grafana.assistant.ui.Settings
import io.github.yogevm15.grafana.assistant.ui.ToolsBanner
import io.github.yogevm15.grafana.assistant.ui.UsageBanner
import io.github.yogevm15.grafana.assistant.ui.WaitingRow
import io.github.yogevm15.grafana.assistant.ui.exploreQuery
import io.github.yogevm15.grafana.assistant.ui.failureText
import io.github.yogevm15.grafana.assistant.ui.linkTarget
import io.github.yogevm15.grafana.assistant.ui.markdown.isRtl
import io.github.yogevm15.grafana.assistant.ui.rememberFollowState
import io.github.yogevm15.grafana.data.GrafanaSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Page { Chat, History, Settings }

private const val CONFIGURATION_PATH = "/plugins/$PLUGIN_ID?page=configuration"
private const val LLM_CONFIGURATION_PATH = "/plugins/grafana-llm-app"

/**
 * The assistant. Its state lives in [AssistantSessions], not here: an answer
 * goes on while this isn't shown, and is still there when it is again.
 *
 * The screen draws behind the system bars and has its own app bar;
 * [contentPadding] is what the host's bars and the system's cover.
 */
@Composable
fun AssistantScreen(
    session: GrafanaSession,
    launch: AssistantLaunch?,
    onLaunchHandled: () -> Unit,
    onOpenInGrafana: (path: String) -> Unit,
    onOpenWebAssistant: () -> Unit,
    onSessionEnded: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val controller = remember(session) { AssistantSessions.get(context, session) }
    val launchHandled by rememberUpdatedState(onLaunchHandled)
    var page by rememberSaveable { mutableStateOf(Page.Chat) }
    LaunchedEffect(launch?.id) {
        if (launch != null) {
            page = Page.Chat
            controller.handle(launch)
            launchHandled()
        }
    }
    LifecycleResumeEffect(controller) {
        controller.onShown()
        AnswerNotifications.clearFinished(context)
        onPauseOrDispose { controller.onHidden() }
    }
    val content = rememberContentActions(controller, onOpenInGrafana, onOpenWebAssistant)
    val clipboard = LocalClipboard.current
    CompositionLocalProvider(LocalContentActions provides content, LocalClipboard provides remember(clipboard) { CleanClipboard(clipboard) }) {
        Assistant(controller, page, { page = it }, onOpenInGrafana, onOpenWebAssistant, onSessionEnded, contentPadding, modifier)
    }
}

@Composable
private fun rememberContentActions(
    controller: AssistantController, onOpenInGrafana: (String) -> Unit, onOpenWebAssistant: () -> Unit,
): ContentActions {
    val context = LocalContext.current
    val open by rememberUpdatedState(onOpenInGrafana)
    val openWeb by rememberUpdatedState(onOpenWebAssistant)
    return remember(controller, context) {
        ContentActions(
            openUrl = { url ->
                when (val target = linkTarget(url, controller.session.baseUrl.toString(), controller.ownUrl)) {
                    is LinkTarget.Grafana -> open(target.path)
                    is LinkTarget.External -> context.start(Intent(Intent.ACTION_VIEW, Uri.parse(target.url)))
                    null -> Unit
                }
            },
            copy = { text ->
                try {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, text))
                } catch (_: RuntimeException) {
                    // Too long for the clipboard.
                }
            },
            explorePath = { language, code -> exploreQuery(language, code, controller.state.value.datasources, controller.session.user.orgId) },
            exploreChart = { spec -> open(explorePath(controller.session.user.orgId, spec)) },
            openPath = { open(it) },
            openWebAssistant = { openWeb() },
            zone = controller::zone,
            chartData = controller::chartData,
        )
    }
}

private fun Context.start(intent: Intent) = try {
    startActivity(intent)
} catch (_: RuntimeException) {
    // Nothing on this phone opens it, or a chat is too long to pass on.
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Assistant(
    controller: AssistantController,
    page: Page,
    setPage: (Page) -> Unit,
    onOpenInGrafana: (String) -> Unit,
    onOpenWebAssistant: () -> Unit,
    onSessionEnded: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val haptics = LocalHapticFeedback.current
    val openPage by rememberUpdatedState(onOpenInGrafana)
    var finished by remember { mutableStateOf<AssistantEvent.Finished?>(null) }

    LaunchedEffect(controller) {
        // A full phone fails to save again and again; one word about it at a time is enough.
        val waiting = HashSet<String>()
        fun say(text: String) {
            if (waiting.add(text)) launch { try { snackbar.showSnackbar(text) } finally { waiting -= text } }
        }
        controller.events.collect { e ->
            when (e) {
                is AssistantEvent.OpenPage -> openPage(e.path)
                is AssistantEvent.Finished -> {
                    finished = e
                    if (controller.visible) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                }
                AssistantEvent.ConversationSent -> finished = null
                AssistantEvent.Compacted -> say(resources.getString(R.string.assistant_compact_done))
                AssistantEvent.CompactFailed -> say(resources.getString(R.string.assistant_compact_failed))
                is AssistantEvent.ModelReplaced -> say(resources.getString(R.string.assistant_model_replaced, e.label))
                AssistantEvent.SettingsNotSaved -> say(resources.getString(R.string.assistant_not_saved))
                AssistantEvent.StorageFailed -> say(resources.getString(R.string.assistant_storage_failed))
                AssistantEvent.Damaged -> say(resources.getString(R.string.assistant_damaged))
            }
        }
    }

    val history = HistoryActions(
        select = { controller.select(it); setPage(Page.Chat) },
        rename = { id, title -> controller.rename(id, title) },
        delete = { id ->
            controller.delete(id) { removed ->
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val result = snackbar.showSnackbar(
                        resources.getString(R.string.assistant_deleted), resources.getString(R.string.assistant_undo), duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) controller.restore(removed)
                }
            }
        },
        search = controller::search,
    )
    val newChat = {
        controller.newChat()
        setPage(Page.Chat)
    }

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(contentPadding).consumeWindowInsets(contentPadding).imePadding()) {
            val wide = maxWidth >= 720.dp
            val listWidth = if (maxWidth >= 1000.dp) 340.dp else 280.dp
            val low = maxHeight < 420.dp
            // A phone on its side with the keyboard open: only what is needed to write.
            val tiny = maxHeight < 240.dp
            val shown = if (wide && page == Page.History) Page.Chat else page
            BackHandler(shown != Page.Chat) { setPage(Page.Chat) }
            // What a page looked like is kept while another one is shown.
            val pages = rememberSaveableStateHolder()
            Row(Modifier.fillMaxSize()) {
                if (wide) Surface(
                    Modifier.width(listWidth).fillMaxHeight(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column {
                        if (!tiny) FilledTonalButton(newChat, Modifier.padding(16.dp).fillMaxWidth()) {
                            Icon(Icons.Outlined.AddComment, null, Modifier.padding(end = 8.dp).size(18.dp))
                            Text(stringResource(R.string.assistant_new_chat))
                        }
                        History(state.conversations, state.current.id, state.live?.conversationId, history, Modifier.weight(1f), PaddingValues(bottom = 16.dp))
                    }
                }
                AnimatedContent(
                    shown,
                    Modifier.weight(1f).fillMaxHeight(),
                    transitionSpec = {
                        val forward = targetState != Page.Chat
                        (fadeIn() + slideInHorizontally { if (forward) it / 10 else -it / 10 }) togetherWith
                            (fadeOut() + slideOutHorizontally { if (forward) -it / 10 else it / 10 })
                    },
                    label = "page",
                ) { p -> pages.SaveableStateProvider(p.name) {
                    Column(Modifier.fillMaxSize()) {
                        when (p) {
                            Page.Chat -> ChatPage(controller, state, finished, wide, low, tiny, setPage, newChat, onOpenWebAssistant, onSessionEnded, onOpenInGrafana)
                            Page.History -> {
                                if (!tiny) Bar(stringResource(R.string.assistant_history), { setPage(Page.Chat) })
                                History(state.conversations, state.current.id, state.live?.conversationId, history, contentPadding = PaddingValues(bottom = 16.dp))
                            }
                            Page.Settings -> {
                                LaunchedEffect(Unit) { controller.checkUsage() }
                                Bar(stringResource(R.string.assistant_settings), { setPage(Page.Chat) })
                                Settings(
                                    state.usage, state.userRules, state.config?.orgRules.orEmpty(), { controller.saveRules(it) },
                                    Modifier.align(Alignment.CenterHorizontally).widthIn(max = 720.dp),
                                    PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                )
                            }
                        }
                    }
                } }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (shown == Page.Chat && !tiny) 140.dp else 0.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bar(title: String, onBack: (() -> Unit)?, small: Boolean = false, actions: @Composable () -> Unit = {}) = TopAppBar(
    title = {
        Text(
            title, Modifier.semantics { heading() }, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = (if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge).copy(textDirection = TextDirection.Content),
        )
    },
    navigationIcon = {
        if (onBack != null) IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.assistant_back)) }
    },
    actions = { actions() },
    windowInsets = WindowInsets(0),
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatPage(
    controller: AssistantController,
    state: ChatState,
    finished: AssistantEvent.Finished?,
    wide: Boolean,
    low: Boolean,
    tiny: Boolean,
    setPage: (Page) -> Unit,
    newChat: () -> Unit,
    onOpenWebAssistant: () -> Unit,
    onSessionEnded: () -> Unit,
    onOpenInGrafana: (String) -> Unit,
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val rows by rememberRows(controller)
    val scroll = rememberFollowState(rows)
    val info by rememberContextInfo(controller)
    var options by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var nearClosed by rememberSaveable { mutableStateOf(false) }
    var contextOpen by rememberSaveable { mutableStateOf(false) }
    var toolsNoticeClosed by rememberSaveable { mutableStateOf(false) }

    val keyboard = LocalSoftwareKeyboardController.current
    val notices = NoticeActions(
        retry = { controller.refresh() },
        signIn = onSessionEnded,
        openConfiguration = { onOpenInGrafana(CONFIGURATION_PATH) },
        openLlmConfiguration = { onOpenInGrafana(LLM_CONFIGURATION_PATH) },
        checkUsage = { controller.checkUsage() },
    )
    val messages = MessageActions(
        retry = { controller.retry() },
        proceed = { state.lastExchange?.let { controller.send(continueText(it)) } },
        edit = {
            controller.startEdit()
            focus.requestFocus()
            // Sending closes the keyboard but keeps the focus, so the focus alone doesn't bring it back.
            keyboard?.show()
        },
        showVersion = { controller.showVersion(it) },
        share = { text -> context.start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) },
        signIn = onSessionEnded,
        openConfiguration = notices.openConfiguration,
        chooseModel = { picking = true },
    )

    val empty = state.current.exchanges.isEmpty()
    if (!tiny) Bar(state.current.title.ifEmpty { stringResource(R.string.assistant_title) }, null, small = state.current.title.isNotEmpty()) {
        var menu by remember { mutableStateOf(false) }
        if (!wide) {
            IconButton({ focusManager.clearFocus(); setPage(Page.History) }) { Icon(Icons.Outlined.History, stringResource(R.string.assistant_history)) }
            IconButton(newChat, enabled = !empty) { Icon(Icons.Outlined.AddComment, stringResource(R.string.assistant_new_chat)) }
        }
        Box {
            IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.assistant_more)) }
            DropdownMenu(menu, { menu = false }) {
                MenuItem(R.string.assistant_settings, Icons.Outlined.Settings) { menu = false; focusManager.clearFocus(); setPage(Page.Settings) }
                MenuItem(R.string.assistant_open_web, Icons.Outlined.Language) { menu = false; onOpenWebAssistant() }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (empty) EmptyChat(state, notices, { controller.send(it) }, Modifier.weight(1f))
        // Opened steps and windows belong to one conversation.
        else key(rows.conversationId) { Messages(rows, state, scroll, messages, Modifier.weight(1f).fillMaxWidth()) }
        Column(
            Modifier.align(Alignment.CenterHorizontally).widthIn(max = 744.dp).padding(horizontal = 12.dp).padding(top = if (tiny) 4.dp else 8.dp, bottom = if (tiny) 4.dp else 12.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            val slow = rememberAskToNotify(state.liveSteps != null)
            AnimatedVisibility(state.compacting, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                WaitingRow(state.retry, stringResource(R.string.assistant_compacting))
            }
            if (!tiny) AnimatedVisibility(slow.ask, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                NotifyBanner(slow.allow, slow.dismiss)
            }
            if (!empty && !tiny) HealthBanner(state.health, notices)
            if (state.health == Health.Ready && !toolsNoticeClosed && !tiny) ToolsBanner(state, notices) { toolsNoticeClosed = true }
            state.usage?.takeIf { !tiny && state.health == Health.Ready && it.near && (it.reached || !nearClosed) }?.let { usage ->
                UsageBanner(usage, notices.checkUsage) { nearClosed = true }
            }
            // Nothing can be sent until an admin or signing in has fixed it.
            val usable = state.health == Health.Loading || state.health == Health.Ready || state.health == Health.Offline
            if (usable) Composer(
                state, controller.input, { controller.input = it }, info, focus,
                ComposerActions(
                    send = {
                        controller.sendInput()
                        scroll.jump(rows.items.size)
                    },
                    stop = { controller.stop() },
                    cancelEdit = { controller.cancelEdit(); focusManager.clearFocus() },
                    dismissContext = { controller.dismissContext() },
                    openOptions = { options = true },
                    openContext = { contextOpen = true },
                ),
                maxLines = if (low) 2 else 8,
                oneRow = tiny,
            )
        }
    }
    // Anything the user asks for brings the end of the conversation into view.
    val busyHere = state.liveSteps != null
    // But not again when coming back to an answer that is still being written.
    var wasBusy by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(busyHere) {
        if (busyHere && !wasBusy) scroll.jump(rows.items.size)
        wasBusy = busyHere
    }

    Announcement(finished)
    if (options) ModalBottomSheet({ options = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        OptionsSheetContent(state, { picking = true }, { controller.setEffort(it) }, { controller.setMode(it) })
    }
    if (picking) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        LaunchedEffect(Unit) { controller.loadModels() }
        ModalBottomSheet({ picking = false }, sheetState = sheet) {
            ModelPicker(state) { id ->
                controller.setModel(id)
                scope.launch { sheet.hide() }.invokeOnCompletion { picking = false }
            }
        }
    }
    val details = info
    if (contextOpen && details != null) ModalBottomSheet({ contextOpen = false }) {
        ContextSheetContent(details, !state.canAsk, { controller.setContextSize(it) }, { controller.compactNow(); scope.launch { contextOpen = false } })
    }
}

/** Tells TalkBack users how an answer ended, without moving their focus. */
@Composable
private fun Announcement(finished: AssistantEvent.Finished?) {
    val text = finished?.exchange?.let { e -> e.failure?.let { failureText(it) } ?: stringResource(R.string.assistant_answer_ready) }.orEmpty()
    Box(Modifier.size(1.dp).semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = text
    })
}

/** The rows, built off the main thread; the first ones at once, so the list opens at its end. */
@Composable
private fun rememberRows(controller: AssistantController) = remember(controller) { ChatItemBuilder() }.let { builder ->
    fun rows(s: ChatState) = ChatRows(s.current.id, builder.build(s.current, s.liveSteps))
    produceState(remember(controller) { rows(controller.state.value) }, controller) {
        controller.state.map { it.current to it.live }.distinctUntilChanged()
            .map { rows(controller.state.value) }.flowOn(Dispatchers.Default).collect { value = it }
    }
}

@Composable
private fun rememberContextInfo(controller: AssistantController) = produceState<ContextInfo?>(null, controller) {
    val inputs = controller.state.distinctUntilChanged { a, b ->
        a.current === b.current && a.config === b.config && a.model == b.model && a.contextSize == b.contextSize && a.context == b.context &&
            a.panelTitle == b.panelTitle && a.userRules == b.userRules && a.mode == b.mode && a.toolChars == b.toolChars
    }
    combine(inputs, snapshotFlow { controller.input.text }) { s, draft -> s to draft }.collectLatest { (s, draft) ->
        if (value != null) delay(250)
        value = withContext(Dispatchers.Default) { controller.contextInfo(s, draft) }
    }
}

private class AskToNotify(val ask: Boolean, val allow: () -> Unit, val dismiss: () -> Unit)

/** Offers a notification when an answer takes long, until the user has answered once. */
@Composable
private fun rememberAskToNotify(answering: Boolean): AskToNotify {
    val context = LocalContext.current
    val asked = remember { context.getSharedPreferences("assistant", Context.MODE_PRIVATE) }
    var ask by remember { mutableStateOf(false) }
    val dismiss = {
        asked.edit().putBoolean("notify_asked", true).apply()
        ask = false
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { dismiss() }
    LaunchedEffect(answering) {
        ask = false
        if (answering && !AnswerNotifications.allowed(context) && !asked.getBoolean("notify_asked", false)) {
            delay(10_000)
            ask = true
        }
    }
    return AskToNotify(ask, { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }, dismiss)
}

/** "Continue" in the conversation's language, since the model answers in the language it is asked in. */
internal fun continueText(e: Exchange): String {
    // A few Hebrew words in an English question don't make it Hebrew.
    val rtl = isRtl(e.user) ?: isRtl(e.answer)
    return when {
        rtl != true -> "Continue"
        (e.user + e.answer).count { it in '\u0620'..'\u064A' } > (e.user + e.answer).count { it in '\u05D0'..'\u05EA' } -> "تابع"
        else -> "המשך"
    }
}
