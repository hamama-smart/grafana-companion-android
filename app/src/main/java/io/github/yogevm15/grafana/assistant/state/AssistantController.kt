package io.github.yogevm15.grafana.assistant.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.yogevm15.grafana.assistant.AssistantLaunch
import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.assistant.data.Conversation
import io.github.yogevm15.grafana.assistant.data.ConversationStore
import io.github.yogevm15.grafana.assistant.data.ConversationSummary
import io.github.yogevm15.grafana.assistant.data.Exchange
import io.github.yogevm15.grafana.assistant.data.Failure
import io.github.yogevm15.grafana.assistant.data.FailureKind
import io.github.yogevm15.grafana.assistant.data.MAX_VERSIONS
import io.github.yogevm15.grafana.assistant.data.Version
import io.github.yogevm15.grafana.assistant.data.bare
import io.github.yogevm15.grafana.assistant.data.titleFrom
import io.github.yogevm15.grafana.assistant.engine.AgentDeps
import io.github.yogevm15.grafana.assistant.engine.AgentOutcome
import io.github.yogevm15.grafana.assistant.engine.AssistantMode
import io.github.yogevm15.grafana.assistant.engine.COMPACT_AT
import io.github.yogevm15.grafana.assistant.engine.COMPACT_STEP
import io.github.yogevm15.grafana.assistant.engine.CONTEXT_MARKER
import io.github.yogevm15.grafana.assistant.engine.ChartData
import io.github.yogevm15.grafana.assistant.engine.ChartSpec
import io.github.yogevm15.grafana.assistant.engine.ChatMessage
import io.github.yogevm15.grafana.assistant.engine.Compaction
import io.github.yogevm15.grafana.assistant.engine.ContextInfo
import io.github.yogevm15.grafana.assistant.engine.EmptyAnswerException
import io.github.yogevm15.grafana.assistant.engine.INTERRUPTED_NOTE
import io.github.yogevm15.grafana.assistant.engine.KEEP_RECENT
import io.github.yogevm15.grafana.assistant.engine.McpTool
import io.github.yogevm15.grafana.assistant.engine.PromptInput
import io.github.yogevm15.grafana.assistant.engine.Rule
import io.github.yogevm15.grafana.assistant.engine.STOPPED_NOTE
import io.github.yogevm15.grafana.assistant.engine.SUMMARIZER_PROMPT
import io.github.yogevm15.grafana.assistant.engine.Step
import io.github.yogevm15.grafana.assistant.engine.TokenEstimator
import io.github.yogevm15.grafana.assistant.engine.ToolResult
import io.github.yogevm15.grafana.assistant.engine.ToolSet
import io.github.yogevm15.grafana.assistant.engine.ToolStatus
import io.github.yogevm15.grafana.assistant.engine.Usage
import io.github.yogevm15.grafana.assistant.engine.breakdown
import io.github.yogevm15.grafana.assistant.engine.cleanRules
import io.github.yogevm15.grafana.assistant.engine.closeAnswer
import io.github.yogevm15.grafana.assistant.engine.compactionCut
import io.github.yogevm15.grafana.assistant.engine.contextForPrompt
import io.github.yogevm15.grafana.assistant.engine.contextOptions
import io.github.yogevm15.grafana.assistant.engine.definition
import io.github.yogevm15.grafana.assistant.engine.int
import io.github.yogevm15.grafana.assistant.engine.isAvailable
import io.github.yogevm15.grafana.assistant.engine.isReadOnlyTool
import io.github.yogevm15.grafana.assistant.engine.mergeChanges
import io.github.yogevm15.grafana.assistant.engine.mergeRules
import io.github.yogevm15.grafana.assistant.engine.modelHistory
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.outputReserve
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.assistant.engine.parseRules
import io.github.yogevm15.grafana.assistant.engine.rulesForPrompt
import io.github.yogevm15.grafana.assistant.engine.rulesToJson
import io.github.yogevm15.grafana.assistant.engine.runAgent
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.systemPrompt
import io.github.yogevm15.grafana.assistant.engine.transcript
import io.github.yogevm15.grafana.assistant.net.AssistantBackend
import io.github.yogevm15.grafana.assistant.net.CompletionRequest
import io.github.yogevm15.grafana.assistant.net.GrafanaInfo
import io.github.yogevm15.grafana.assistant.net.LostConnectionException
import io.github.yogevm15.grafana.assistant.net.McpAvailability
import io.github.yogevm15.grafana.assistant.net.McpClient
import io.github.yogevm15.grafana.assistant.net.ModelCatalog
import io.github.yogevm15.grafana.assistant.net.OfflineException
import io.github.yogevm15.grafana.assistant.net.PluginMissingException
import io.github.yogevm15.grafana.assistant.net.ProviderException
import io.github.yogevm15.grafana.assistant.net.UNKNOWN_COST
import io.github.yogevm15.grafana.assistant.net.USAGE_BUSY
import io.github.yogevm15.grafana.assistant.net.USAGE_LIMIT
import io.github.yogevm15.grafana.assistant.net.UserStorage
import io.github.yogevm15.grafana.assistant.net.get
import io.github.yogevm15.grafana.assistant.tools.AppTools
import io.github.yogevm15.grafana.assistant.tools.CHART_TOOL
import io.github.yogevm15.grafana.assistant.tools.ToolEnv
import io.github.yogevm15.grafana.assistant.tools.findPanel
import io.github.yogevm15.grafana.assistant.tools.runChart
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.UnauthorizedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId

/**
 * The assistant for one user on one server. It outlives the screen: answers go
 * on while the user is elsewhere. All work happens on one background thread at
 * a time ([dispatcher]); the UI reads [state] and calls the functions, which
 * return at once.
 */
class AssistantController(
    session: GrafanaSession,
    private val store: ConversationStore,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    /** Scales the waits between attempts; tests set it to 0. */
    backoff: Double = 1.0,
    private val clock: () -> Long = System::currentTimeMillis,
    /** A question waits for the list of Grafana's tools, but not longer than this. */
    private val toolsTimeoutMs: Long = 20_000,
) {
    @Volatile
    var session: GrafanaSession = session
        private set

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val backend = AssistantBackend({ this.session }, backoff)
    private val mcp = McpClient { this.session }
    private val userStorage = UserStorage({ this.session })
    private val estimator = TokenEstimator()

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state
    private val _events = MutableSharedFlow<AssistantEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<AssistantEvent> = _events

    /** The composer's text; it survives leaving the screen. */
    var input by mutableStateOf(TextFieldValue())

    /** The chat is on screen, so the assistant may open pages itself. */
    @Volatile
    var visible: Boolean = false

    @Volatile
    private var info: GrafanaInfo? = null

    /** The time zone the user reads Grafana in. */
    val zone: ZoneId get() = info?.zone ?: ZoneId.systemDefault()

    /** What the server calls itself in links. */
    val ownUrl: String get() = info?.ownUrl.orEmpty()
    private var infoAt = 0L
    private var mcpTools: List<McpTool>? = null
    private var mcpToolsAt = 0L
    private var configAt = 0L
    private var catalog: ModelCatalog? = null
    private var catalogAt = 0L
    private var catalogJob: Job? = null
    private var preferences = JSONObject()

    /** The preferences and rules as last seen in Grafana; what differs from them was changed here and isn't saved there yet. */
    private var savedPreferences = JSONObject()
    private var savedRules = emptyList<Rule>()
    private val syncing = Mutex()
    private var loading: Job? = null

    /** The answer or summary being worked on. */
    private var work: Job? = null

    /** The conversation being answered, as last saved. */
    private var running: Conversation? = null
    private var draftBeforeEdit = TextFieldValue()
    private var handledLaunch: Long? = null
    private var replacedModel: String? = null
    private val charts = object : LinkedHashMap<ChartSpec, ChartData>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<ChartSpec, ChartData>) = size > 24
    }

    init {
        scope.launch {
            val saved = store.settings()
            val rules = parseRules(saved.opt("rules"))
            preferences = saved.obj("preferences") ?: JSONObject()
            savedPreferences = saved.obj("savedPreferences") ?: preferences
            savedRules = saved.opt("savedRules")?.let(::parseRules) ?: rules
            val list = store.list()
            // The conversation that was on screen continues, if it was used recently.
            val active = saved.str("active")?.let(store::load)
                ?.takeIf { System.currentTimeMillis() - it.updatedAt < RESUME_WITHIN_MS }
            set { copy(conversations = list, current = active ?: current, userRules = rules, mode = AssistantMode.of(saved.str("mode"))) }
            saved.str("draft")?.takeIf { it.isNotEmpty() && input.text.isEmpty() }?.let(::type)
        }
        refresh()
    }

    private inline fun set(change: ChatState.() -> ChatState) = _state.update { it.change() }
    private val now: ChatState get() = _state.value
    private fun type(text: String) {
        input = TextFieldValue(text, TextRange(text.length))
    }

    private inline fun keep(write: () -> Unit) = try {
        write()
    } catch (_: IOException) {
        _events.tryEmit(AssistantEvent.StorageFailed)
        Unit
    }

    /** Uses a new session of the same user, e.g. after they signed in again. */
    fun useSession(next: GrafanaSession) {
        if (next === session) return
        session = next
        val health = now.health
        if (health != Health.Ready && health != Health.Loading) refresh()
    }

    /** Ends everything; the conversations stay on the phone. Nothing is written once the returned job has ended. */
    fun close(): Job {
        scope.cancel()
        return scope.coroutineContext.job
    }

    // --- loading ---------------------------------------------------------------

    /** Reads the configuration, tools, rules and preferences again. */
    fun refresh() {
        scope.launch { startLoading() }
    }

    /** Until questions can be sent, or loading has ended without that. */
    private suspend fun awaitReady() = coroutineScope {
        val ready = launch { state.first { it.health == Health.Ready } }
        while (true) {
            val load = loading?.takeIf { it.isActive && ready.isActive } ?: break
            select {
                ready.onJoin {}
                load.onJoin {}
            }
        }
        ready.cancel()
    }

    private fun startLoading() {
        loading?.cancel()
        if (now.config == null) set { copy(health = Health.Loading) }
        loading = scope.launch { load() }
    }

    /** The chat came on screen: picks up what an admin changed in the meantime. */
    fun onShown() {
        visible = true
        scope.launch {
            val stale = clock() - configAt > CONFIG_TTL_MS
            if (loading?.isActive != true && (stale || now.health != Health.Ready)) refresh() else readUsage()
        }
    }

    fun onHidden() {
        visible = false
        val draft = if (now.editing) draftBeforeEdit.text else input.text
        scope.launch { keep { store.setSetting("draft", draft) } }
    }

    private suspend fun load() = coroutineScope {
        launch {
            val health = try {
                val config = backend.config()
                configAt = clock()
                set { copy(config = config.with(catalog)) }
                applyPreferences()
                if (config.configured) Health.Ready else Health.NotConfigured(config.isAdmin)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                when (e) {
                    is PluginMissingException -> Health.PluginMissing
                    is UnauthorizedException -> Health.SessionEnded
                    // With a configuration from before, sending says what is wrong.
                    is IOException -> if (now.config != null) now.health else Health.Offline
                    else -> if (now.config != null) now.health else Health.Failed(e.message.orEmpty())
                }
            }
            set { copy(health = health) }
        }
        launch {
            syncSettings()
            toolSet(now.model)
        }
        launch { readUsage() }
        Unit
    }

    /** What Grafana says about itself; the last answer when it can't be reached. */
    private suspend fun grafanaInfo(): GrafanaInfo? {
        if (info == null || System.currentTimeMillis() - infoAt > INFO_TTL_MS) {
            try {
                info = GrafanaInfo.load(session)
                infoAt = System.currentTimeMillis()
                set { copy(datasources = info!!.datasources) }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
            }
        }
        return info
    }

    /**
     * Brings the rules and preferences together with those in Grafana, which
     * the web version changes too. Nothing is written there without having read
     * it just before: a record is always replaced as a whole. False when Grafana
     * couldn't be read or written; changes are kept for the next time.
     */
    private suspend fun syncSettings(): Boolean = syncing.withLock {
        try {
            val info = grafanaInfo() ?: return false
            val stored = userStorage.read(info).orEmpty()
            val theirRules = parseRules(stored["rules"])
            val theirPreferences = stored["preferences"]?.let(::parseObject) ?: JSONObject()
            // Up to the write nothing else runs, so no change of the user is missed.
            val rules = mergeRules(savedRules, now.userRules, theirRules)
            val merged = mergeChanges(savedPreferences, preferences, theirPreferences)
            savedRules = theirRules
            savedPreferences = theirPreferences
            preferences = merged
            set { copy(userRules = rules) }
            applyPreferences()
            keepSettings()
            if (rules != theirRules) {
                userStorage.write(info, "rules", rulesToJson(rules))
                savedRules = rules
            }
            if (merged.toString() != theirPreferences.toString()) {
                userStorage.write(info, "preferences", merged.toString())
                savedPreferences = merged
            }
            keepSettings()
            true
        } catch (_: Exception) {
            // The rules and preferences last seen on this phone are used.
            currentCoroutineContext().ensureActive()
            false
        }
    }

    private fun keepSettings() = keep {
        store.setSettings(
            mapOf(
                "rules" to rulesToJson(now.userRules), "savedRules" to rulesToJson(savedRules),
                "preferences" to preferences, "savedPreferences" to savedPreferences,
            ),
        )
    }

    /** Uses the user's saved choices, as far as the admin still offers them. */
    private fun applyPreferences() {
        val config = now.config ?: return
        val wanted = preferences.str("model")
        if (wanted != null && config.model(wanted)?.recommended != true) loadModels()
        val effort = preferences.str("effort")?.takeIf { it in config.efforts } ?: config.defaultEffort
        if (wanted != null && config.model(wanted) == null && (catalog == null || catalog?.error != null)) {
            // It may well be offered: only the whole list can tell.
            set { copy(model = wanted, effort = effort, contextSize = chosenSize(wanted)) }
            return
        }
        val model = config.model(wanted) ?: config.model(config.defaultModel) ?: config.models.firstOrNull()
        set { copy(model = model?.id, effort = effort, contextSize = chosenSize(model?.id)) }
        if (wanted != null && model != null && model.id != wanted && replacedModel != wanted) {
            replacedModel = wanted
            _events.tryEmit(AssistantEvent.ModelReplaced(model.label))
        }
    }

    /** Reads the models beyond the recommended ones, unless they were just read. */
    fun loadModels() = scope.launch {
        val fresh = catalog?.error == null && clock() - catalogAt < CONFIG_TTL_MS
        if (fresh || catalogJob?.isActive == true) return@launch
        set { copy(modelsLoading = true, modelsError = null) }
        catalogJob = scope.launch {
            var error: String? = null
            try {
                val read = backend.models()
                error = read.error
                // A partial list doesn't replace a complete one.
                if (read.error == null || catalog == null) catalog = read
                if (read.error == null) catalogAt = clock()
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                error = ""
            }
            set { copy(modelsLoading = false, modelsError = error, config = config?.with(catalog)) }
            if (error == null) applyPreferences()
        }
    }

    private var usageRead = 0

    /** Reads this month's usage; what is known stays when that fails, since the backend enforces the limit itself. */
    private suspend fun readUsage() {
        val turn = ++usageRead
        try {
            val usage = backend.usage()
            if (turn == usageRead) set { copy(usage = usage) }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
        }
    }

    /** Looks whether an admin has raised the limit. */
    fun checkUsage() = scope.launch { readUsage() }

    private fun readUsageSoon() = scope.launch {
        // The backend counts an answer just after its last word.
        delay(USAGE_DELAY_MS)
        readUsage()
    }

    private fun chosenSize(model: String?): Int? = model?.let { preferences.obj("contextSizes")?.int(it) }

    private fun savePreferences(change: JSONObject.() -> Unit) = scope.launch {
        preferences = JSONObject(preferences.toString()).apply(change)
        applyPreferences()
        keepSettings()
        if (!syncSettings()) _events.tryEmit(AssistantEvent.SettingsNotSaved)
    }

    fun setModel(id: String) = savePreferences { put("model", id) }
    fun setEffort(id: String) = savePreferences { put("effort", id) }

    fun setContextSize(size: Int) = savePreferences {
        val model = now.model ?: return@savePreferences
        put("contextSizes", (obj("contextSizes") ?: JSONObject()).put(model, size))
    }

    fun setMode(mode: AssistantMode) = scope.launch {
        set { copy(mode = mode) }
        keep { store.setSetting("mode", mode.id) }
    }

    fun saveRules(rules: List<Rule>) = scope.launch {
        val clean = cleanRules(rules)
        set { copy(userRules = clean) }
        keepSettings()
        if (!syncSettings()) _events.tryEmit(AssistantEvent.SettingsNotSaved)
    }

    // --- tools -------------------------------------------------------------------

    /** The tools offered for this model: the app's own, and Grafana's that only read and fit its data sources. */
    private suspend fun toolSet(model: String?): ToolSet {
        val grafana = grafanaTools()
        val vision = now.config?.model(model)?.vision == true
        val known = info
        val types = known?.datasources?.mapTo(HashSet()) { it.type }
        val offered = grafana.filter { t ->
            isReadOnlyTool(t) &&
                t.name !in AppTools.names &&
                (t.name != "get_panel_image" || (vision && known?.rendererAvailable == true)) &&
                (types == null || isAvailable(t.name, types, known.apps))
        }
        val definitions = JSONArray(AppTools.definitions + offered.map { it.definition() })
        return ToolSet(definitions, AppTools.names + offered.map { it.name }).also { set { copy(toolChars = it.chars) } }
    }

    private suspend fun grafanaTools(): List<McpTool> {
        mcpTools?.takeIf { System.currentTimeMillis() - mcpToolsAt < TOOLS_TTL_MS }?.let { return it }
        val state = try {
            withTimeout(toolsTimeoutMs) {
                when (mcp.availability()) {
                    McpAvailability.NotInstalled -> GrafanaTools.NotInstalled
                    McpAvailability.Off -> GrafanaTools.Off
                    McpAvailability.Ready -> {
                        mcpTools = mcp.listTools()
                        mcpToolsAt = System.currentTimeMillis()
                        GrafanaTools.Ready
                    }
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            GrafanaTools.Failed(e.message.orEmpty())
        }
        if (state != GrafanaTools.Ready) mcpTools = null
        set { copy(tools = state) }
        return mcpTools.orEmpty()
    }

    /** A chart's data: from when it was made, or by running its queries again. */
    suspend fun chartData(spec: ChartSpec, fresh: Boolean = false): ChartData {
        if (!fresh) synchronized(charts) { charts[spec] }?.let { return it }
        return runChart(session, spec).also { synchronized(charts) { charts[spec] = it } }
    }

    // --- conversations -------------------------------------------------------------

    fun newChat() = scope.launch {
        endEdit()
        show(Conversation.new())
    }

    fun select(id: String) = scope.launch { open(id) }

    private fun open(id: String) {
        if (id == now.current.id) return
        val c = running?.takeIf { it.id == id } ?: store.load(id)
        if (c == null) {
            // Deleted meanwhile, or its file is damaged and it's still in the list.
            if (now.conversations.none { it.id == id }) return
            set { copy(conversations = store.list()) }
            _events.tryEmit(AssistantEvent.Damaged)
            return
        }
        endEdit()
        show(c)
    }

    private fun show(c: Conversation) {
        set { copy(current = c) }
        keep { store.setSetting("active", c.id.takeIf { c.exchanges.isNotEmpty() }) }
    }

    /** Deletes a conversation and hands it to [removed], for undo. The one being answered can't be deleted. */
    fun delete(id: String, removed: (Conversation) -> Unit) = scope.launch {
        if (running?.id == id) return@launch
        val c = store.load(id)
        val left = store.delete(id)
        set { copy(conversations = left) }
        if (now.current.id == id) {
            endEdit()
            show(Conversation.new())
        }
        c?.let(removed)
    }

    fun restore(c: Conversation) = scope.launch { save(c) }

    fun rename(id: String, title: String) = scope.launch {
        val name = title.replace(Regex("\\s+"), " ").trim()
        if (name.isEmpty()) return@launch
        // The one being answered is saved again soon, with this title.
        running?.takeIf { it.id == id }?.let { running = it.copy(title = name) }
        val c = store.load(id) ?: return@launch
        save(c.copy(title = name))
        if (now.current.id == id) set { copy(current = current.copy(title = name)) }
    }

    suspend fun search(query: String): List<ConversationSummary> =
        withContext(scope.coroutineContext.minusKey(Job)) { store.search(query) }

    private fun save(c: Conversation) = keep {
        val list = store.save(c)
        set { copy(conversations = list) }
    }

    /** Puts the last message in the composer to change it and ask again. */
    fun startEdit() {
        val last = now.lastExchange ?: return
        if (now.busy) return
        if (!now.editing) draftBeforeEdit = input
        set { copy(editing = true) }
        type(last.user)
    }

    fun cancelEdit() = endEdit()

    private fun endEdit() {
        if (!now.editing) return
        set { copy(editing = false) }
        input = draftBeforeEdit
    }

    /** Shows another answer to the last message. */
    fun showVersion(index: Int) = scope.launch {
        val c = now.current
        val last = c.exchanges.lastOrNull() ?: return@launch
        val v = last.versions.getOrNull(index)
        if (v == null || now.busy) return@launch
        val next = c.copy(
            exchanges = c.exchanges.dropLast(1) + v.exchange.copy(versions = last.versions, version = index),
            messages = c.messages.take(last.messagesBefore) + v.messages,
        )
        save(next)
        set { copy(current = next) }
    }

    fun dismissContext() = scope.launch { set { copy(context = null, panelTitle = null) } }

    private fun attach(context: AssistantPageContext) {
        // The name goes its own way, so that the same place is the same context, whoever says what it's called.
        val place = context.copy(panelTitle = null)
        set { copy(context = place, panelTitle = context.panelTitle) }
        val panel = context.panelId?.takeIf { context.panelTitle == null } ?: return
        scope.launch {
            val title = runCatching { panelTitle(context.dashboardUid, panel) }.getOrNull() ?: return@launch
            set { if (this.context == place) copy(panelTitle = title) else this }
        }
    }

    private suspend fun panelTitle(uid: String, panelId: String): String? {
        val res = session.get("api/dashboards/uid/${URLEncoder.encode(uid, "UTF-8")}")
        return parseObject(res.body)?.obj("dashboard")?.let { findPanel(it, panelId) }?.str("title")?.ifEmpty { null }
    }

    /** Handles a request to open the assistant; each id once. */
    fun handle(launch: AssistantLaunch) = scope.launch {
        if (handledLaunch == launch.id) return@launch
        handledLaunch = launch.id
        launch.conversationId?.let { return@launch open(it) }
        if (launch.newConversation && now.current.exchanges.isNotEmpty()) {
            endEdit()
            show(Conversation.new())
        }
        // Without a page of its own, the question isn't about the page of an earlier one.
        if (launch.context != null) attach(launch.context) else set { copy(context = null, panelTitle = null) }
        val prompt = launch.prompt?.trim().orEmpty()
        if (prompt.isEmpty()) return@launch
        endEdit()
        if (launch.autoSend) {
            withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                if (now.health != Health.Ready && now.health != Health.Loading) {
                    // What was wrong the last time may have passed since. A load that
                    // still runs may have come to its verdict before that.
                    startLoading()
                    awaitReady()
                }
                state.first { it.health != Health.Loading }
            }
            if (now.canAsk) {
                answer(prompt, retry = false)
                return@launch
            }
        }
        // It joins what the user was writing.
        val draft = input.text.trimEnd()
        type(if (draft.isEmpty()) prompt else if (draft.endsWith(prompt)) draft else "$draft\n\n$prompt")
    }

    // --- answering -------------------------------------------------------------------

    /** Sends what is in the composer. */
    fun sendInput() {
        val text = input.text.trim()
        val s = now
        if (text.isEmpty() || !s.canAsk) return
        val retry = s.editing
        input = if (retry) draftBeforeEdit else TextFieldValue()
        set { copy(editing = false) }
        scope.launch { answer(text, retry) }
    }

    /** Sends a suggestion; the composer keeps its draft. */
    fun send(text: String) = scope.launch { if (now.canAsk) answer(text, retry = false) }

    /** Asks the last message again; the answers so far stay available. */
    fun retry() = scope.launch {
        if (now.busy || now.usage?.reached == true) return@launch
        endEdit()
        now.lastExchange?.let { answer(it.user, retry = true) }
    }

    fun stop() = scope.launch { work?.cancel() }

    private suspend fun answer(text: String, retry: Boolean) {
        val content = text.trim()
        if (content.isEmpty() || now.busy) return
        val s = now
        val last = if (retry) s.current.exchanges.lastOrNull() else null
        var base = s.current
        var versions = emptyList<Version>()
        // Asking again uses the first attempt's context, whatever is attached now.
        var context = s.context?.let { contextForPrompt(it, s.panelTitle) }
        if (last != null) {
            val before = last.messagesBefore.coerceAtMost(base.messages.size)
            context = (base.messages.getOrNull(before) as? ChatMessage.User)?.content
                ?.substringAfter(CONTEXT_MARKER, "")?.ifEmpty { null }
            versions = last.versions.ifEmpty { listOf(Version(last.bare(), base.messages.drop(before))) }
                .filter { it.exchange.steps.isNotEmpty() }
            base = base.copy(
                messages = base.messages.take(before),
                exchanges = base.exchanges.dropLast(1),
                compaction = base.compaction?.takeIf { it.upTo <= before },
            )
        }
        val question = ChatMessage.User(if (context == null) content else content + CONTEXT_MARKER + context)
        val run = AnswerRun(
            base = base,
            question = question,
            versions = versions,
            exchange = Exchange(
                user = content,
                context = if (last != null) last.context else s.context,
                panelTitle = if (last != null) last.panelTitle else s.panelTitle,
                messagesBefore = base.messages.size,
                model = s.model,
                pending = true,
            ),
        )
        running = base.copy(title = base.title.ifEmpty { titleFrom(content) })
        // Saved at once and after every round, so a crash doesn't lose the question or the work.
        run.checkpoint(emptyList())
        set { copy(live = LiveAnswer(base.id, emptyList())) }
        _events.tryEmit(AssistantEvent.ConversationSent)
        var outcome: AgentOutcome? = null
        val job = scope.launch { outcome = run.run() }
        work = job
        // Also when the assistant is closed: what is written so far is kept.
        withContext(NonCancellable) { job.join() }
        if (scope.isActive) run.finish(outcome) else run.interrupt(outcome)
    }

    /** One answer from the question to the saved result. */
    private inner class AnswerRun(
        private val base: Conversation,
        private val question: ChatMessage.User,
        private val versions: List<Version>,
        private var exchange: Exchange,
    ) {
        private var steps = emptyList<Step>()
        private var compaction = base.compaction
        private var draw: Job? = null

        /** Tokens arrive faster than the screen needs them: draw at most every [DRAW_MS]. */
        private fun show(next: List<Step>) {
            steps = next
            if (draw?.isActive != true) {
                draw = scope.launch {
                    delay(DRAW_MS)
                    set { copy(live = live?.copy(steps = steps)) }
                }
            }
        }

        fun checkpoint(added: List<ChatMessage>) {
            val kept = closeAnswer(added, "", INTERRUPTED_NOTE, "Not run: interrupted.")
            store(
                exchange.copy(steps = steps.filterNot { it is Step.Tool && it.status == ToolStatus.Running }),
                listOf(question) + kept,
                pending = true,
            )
        }

        /** Saves an answer that ended because the assistant was closed; the user can continue it. */
        fun interrupt(outcome: AgentOutcome?) {
            val added = outcome?.added.orEmpty().map { m ->
                if (m is ChatMessage.Assistant && m.content.endsWith(STOPPED_NOTE)) m.copy(content = m.content.removeSuffix(STOPPED_NOTE) + INTERRUPTED_NOTE) else m
            }.ifEmpty { closeAnswer(emptyList(), "", INTERRUPTED_NOTE, "") }
            store(exchange.copy(steps = steps.filterNot { it is Step.Tool && it.status == ToolStatus.Running }), listOf(question) + added, pending = true)
        }

        private fun store(e: Exchange, messages: List<ChatMessage>, pending: Boolean) {
            val shown = if (versions.isEmpty()) e else {
                val all = (versions + Version(e.bare(), messages)).takeLast(MAX_VERSIONS)
                // While it runs, only the finished answers are versions.
                if (pending) e.copy(versions = versions, version = versions.size) else e.copy(versions = all, version = all.lastIndex)
            }
            val next = (running ?: base).copy(
                updatedAt = System.currentTimeMillis(),
                messages = base.messages + messages,
                exchanges = base.exchanges + shown,
                compaction = compaction,
            )
            running = next
            save(next)
            if (now.current.id == next.id) {
                set { copy(current = next) }
                keep { store.setSetting("active", next.id) }
            }
        }

        suspend fun run(): AgentOutcome {
            // The remembered model may only be in the full list, which says how large its context is and what it can do.
            if (now.config?.model(now.model) == null) {
                loadModels().join()
                catalogJob?.join()
            }
            val compacted = compactIfNeeded()
            val s = now
            val tools = toolSet(s.model)
            val size = s.config?.model(s.model).let { it?.contextSize(s.contextSize) ?: 65536 }
            val prompt = prompt(s, info)
            val orgRules = rulesForPrompt(s.config?.orgRules.orEmpty())
            val env = ToolEnv(session, info, exchange.context ?: base.exchanges.lastOrNull { it.context != null }?.context, ::openPage) { spec, data ->
                synchronized(charts) { charts[spec] = data }
            }
            val deps = AgentDeps(
                complete = { messages, noTools, onUpdate ->
                    // With what the last round taught about the model's tokens.
                    val fixed = estimator.of(prompt) + (if (noTools) 0 else estimator.ofLength(tools.chars)) + estimator.of(orgRules)
                    val fit = estimator.fit(messages, maxOf(1000, size - fixed - outputReserve(size)))
                    val estimated = fixed + estimator.of(fit.messages)
                    val turn = backend.complete(
                        CompletionRequest(
                            s.model,
                            s.effort,
                            listOf(ChatMessage.System(prompt)) + fit.messages,
                            if (noTools) null else tools.definitions,
                        ),
                        onUpdate,
                    ) { retry -> set { copy(retry = retry?.let { RetryNotice(it.status, System.currentTimeMillis() + it.delayMs, it.code == USAGE_BUSY) }) } }
                    val usage = turn.usage
                    if (usage != null) estimator.calibrate(estimated, usage.promptTokens)
                    turn.copy(usage = usage?.copy(contextSize = size, dropped = fit.dropped, shortened = fit.shortened))
                },
                // Grafana's own tools only read; the app's act on the screen, one after another.
                canRunTogether = { it in tools.names && (it !in AppTools.names || it == CHART_TOOL) },
                callTool = { name, args ->
                    when (name) {
                        !in tools.names -> ToolResult(
                            "There is no tool \"$name\" here. Use the tools you were given; anything that saves is done by the user in Grafana.",
                            isError = true,
                        )
                        in AppTools.names -> AppTools.run(name, args, env)
                        else -> mcp.callTool(name, args)
                    }
                },
            )
            return runAgent(
                modelHistory(base.messages, compaction) + question,
                deps,
                onSteps = { show(compacted + it) },
                onRound = ::checkpoint,
            )
        }

        /** Summarizes older messages when the context is getting full. A failure isn't fatal: requests are still trimmed. */
        private suspend fun compactIfNeeded(): List<Step> {
            val step = Step.Tool("compact", COMPACT_STEP, "{}", ToolStatus.Running)
            return try {
                val next = compact(base, force = false, next = question) { show(listOf(step)) } ?: return emptyList()
                compaction = next
                val done = listOf(step.copy(status = ToolStatus.Done, result = next.summary))
                show(done)
                checkpoint(emptyList())
                done
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                emptyList<Step>().also(::show)
            }
        }

        fun finish(outcome: AgentOutcome?) {
            draw?.cancel()
            work = null
            // Cancelled before the model was asked.
            val end = outcome ?: AgentOutcome(closeAnswer(emptyList(), "", STOPPED_NOTE, ""), Usage(), stopped = true)
            // Nothing is running any more, whatever the steps said when it ended.
            steps = steps.map { if (it is Step.Tool && it.status == ToolStatus.Running) it.copy(status = ToolStatus.Error) else it }
            exchange = exchange.copy(
                steps = steps,
                pending = false,
                usage = end.usage.takeUnless { it.isEmpty },
                limitReached = end.limitReached,
                cutOff = end.cutOff,
                failure = if (end.stopped) Failure(FailureKind.Stopped) else end.failure?.let(::failureOf),
            )
            store(exchange, listOf(question) + end.added, pending = false)
            val finished = running!!
            running = null
            val ended = end.failure is UnauthorizedException
            set { copy(live = null, retry = null, health = if (ended) Health.SessionEnded else health) }
            _events.tryEmit(AssistantEvent.Finished(finished.id, finished.title, finished.exchanges.last()))
            // The model may have been removed since the configuration was read.
            if ((end.failure as? ProviderException)?.let { it.status == 400 && it.code != UNKNOWN_COST } == true) {
                catalogAt = 0
                refresh()
            }
            readUsageSoon()
        }
    }

    private fun failureOf(e: Throwable): Failure = when (e) {
        is UnauthorizedException -> Failure(FailureKind.SessionEnded)
        is EmptyAnswerException -> Failure(FailureKind.Empty)
        is LostConnectionException -> Failure(FailureKind.Lost)
        is OfflineException, is IOException -> Failure(FailureKind.Offline)
        is ProviderException -> Failure(
            when {
                e.code == USAGE_LIMIT -> FailureKind.UsageLimit
                e.code == UNKNOWN_COST -> FailureKind.UnknownCost
                e.code == USAGE_BUSY -> FailureKind.OwnAnswers
                e.status == 429 -> FailureKind.RateLimited
                else -> FailureKind.Provider
            },
            e.message.orEmpty(),
        )
        else -> Failure(FailureKind.Provider, e.message ?: e.javaClass.simpleName)
    }

    private suspend fun openPage(path: String): Boolean {
        if (!visible) return false
        _events.emit(AssistantEvent.OpenPage(path))
        return true
    }

    private fun prompt(s: ChatState, info: GrafanaInfo?): String {
        val user = session.user
        return systemPrompt(
            PromptInput(
                userName = user.displayName,
                userRole = user.role,
                timezone = zone.id,
                now = Instant.now(),
                mode = s.mode,
                userRules = rulesForPrompt(s.userRules),
                grafanaTools = s.tools == GrafanaTools.Ready || s.tools == GrafanaTools.Loading,
            ),
        )
    }

    // --- context ---------------------------------------------------------------------

    /**
     * Summarizes the older messages when the conversation (plus [next]) gets
     * close to the context size, or always with [force]. Null: nothing to do.
     */
    private suspend fun compact(c: Conversation, force: Boolean, next: ChatMessage?, onStart: () -> Unit = {}): Compaction? {
        val s = now
        val size = s.config?.model(s.model)?.contextSize(s.contextSize) ?: return null
        val budget = size - outputReserve(size)
        val fixed = estimator.ofLength(s.toolChars) + estimator.of(prompt(s, info)) + estimator.of(rulesForPrompt(s.config.orgRules))
        val history = modelHistory(c.messages, c.compaction)
        val total = fixed + estimator.of(history) + (next?.let(estimator::of) ?: 0)
        if (!force && total <= COMPACT_AT * budget) return null
        val from = c.compaction?.upTo ?: 0
        val cut = compactionCut(estimator, c.messages, from, if (force) 0 else maxOf(2000, (KEEP_RECENT * budget - fixed).toInt()))
        if (cut <= from) return null
        onStart()
        val input = listOfNotNull(
            c.compaction?.let { "Earlier summary:\n${it.summary}" },
            transcript(c.messages.subList(from, cut)),
        ).joinToString("\n\n---\n\n")
        val turn = backend.complete(
            CompletionRequest(s.model, "none", listOf(ChatMessage.System(SUMMARIZER_PROMPT), ChatMessage.User(input))),
            onUpdate = {},
        )
        val summary = turn.content.trim().ifEmpty { return null }
        return Compaction(summary, cut, System.currentTimeMillis(), estimator.of(c.messages.subList(0, cut)))
    }

    /** Summarizes the older messages now, because the user asked for it. */
    fun compactNow() = scope.launch {
        if (!now.canAsk) return@launch
        val c = now.current
        set { copy(compacting = true) }
        var event: AssistantEvent? = null
        val job = scope.launch {
            event = try {
                val done = compact(c, force = true, next = null)
                // It may have been renamed or deleted meanwhile.
                val latest = store.load(c.id)
                when {
                    latest == null -> null
                    done == null -> AssistantEvent.CompactFailed
                    else -> {
                        val next = c.copy(title = latest.title, compaction = done, updatedAt = System.currentTimeMillis())
                        save(next)
                        set { if (current.id == next.id) copy(current = next) else this }
                        AssistantEvent.Compacted
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                AssistantEvent.CompactFailed
            }
        }
        work = job
        job.join()
        work = null
        set { copy(compacting = false, retry = null) }
        readUsageSoon()
        event?.let(_events::tryEmit)
    }

    /** What the next request's context holds. Some work, so not for the main thread. */
    fun contextInfo(s: ChatState, draft: String): ContextInfo? {
        val model = s.config?.model(s.model) ?: return null
        val size = model.contextSize(s.contextSize)
        val c = s.current
        val last = c.exchanges.lastOrNull { it.usage?.contextTokens != null }?.usage
        val from = c.compaction?.upTo ?: 0
        return ContextInfo(
            parts = breakdown(
                estimator,
                instructions = prompt(s.copy(userRules = emptyList()), info),
                orgRules = rulesForPrompt(s.config.orgRules),
                userRules = rulesForPrompt(s.userRules),
                toolChars = s.toolChars,
                messages = modelHistory(c.messages, c.compaction),
                pageContext = s.context?.let { contextForPrompt(it, s.panelTitle) }.orEmpty(),
                draft = draft,
            ),
            size = size,
            contextLength = model.contextLength ?: size,
            options = contextOptions(model.contextLength ?: size, size),
            lastActual = last?.contextTokens,
            lastTrimmed = last != null && last.dropped + last.shortened > 0,
            compactedTokens = c.compaction?.tokensBefore,
            canCompact = compactionCut(estimator, c.messages, from, 0) > from,
        )
    }

    private companion object {
        const val DRAW_MS = 40L
        const val CONFIG_TTL_MS = 5 * 60_000L
        const val USAGE_DELAY_MS = 500L
        const val INFO_TTL_MS = 60_000L
        const val TOOLS_TTL_MS = 60_000L
        const val LOAD_TIMEOUT_MS = 20_000L
        const val RESUME_WITHIN_MS = 6 * 3600_000L
    }
}
