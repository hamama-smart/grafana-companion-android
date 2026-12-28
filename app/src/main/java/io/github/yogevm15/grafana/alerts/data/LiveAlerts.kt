package io.github.yogevm15.grafana.alerts.data

import android.content.res.Resources
import io.github.yogevm15.grafana.alerts.AlertsController
import io.github.yogevm15.grafana.alerts.AlertsProblem
import io.github.yogevm15.grafana.alerts.AlertsState
import io.github.yogevm15.grafana.alerts.OutsideAlerts
import io.github.yogevm15.grafana.alerts.LabelMatcher
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleDetails
import io.github.yogevm15.grafana.alerts.RuleDetailsState
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.RuleInstance
import io.github.yogevm15.grafana.alerts.RuleQuery
import io.github.yogevm15.grafana.alerts.RuleSource
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.Silence
import io.github.yogevm15.grafana.alerts.data.AlertsApi.Companion.alertmanagerOf
import io.github.yogevm15.grafana.alerts.data.AlertsApi.Companion.withRules
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.PanelQueryRunner
import io.github.yogevm15.grafana.dashboard.query.QueryContext
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The alert rules of a Grafana server and of its data sources. Lives as long as the session. All of it runs on the main thread of
 * [parent], except for the work on the data, and nothing is asked of the server while nobody looks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveAlerts internal constructor(
    private val rest: GrafanaRest, parent: CoroutineScope, private val isInFront: Flow<Boolean>, private val onSessionExpired: () -> Unit,
    private val dataSources: suspend () -> DataSources, private val clock: () -> Long, private val work: CoroutineDispatcher,
    private val describe: (List<RuleNode>, String?, (String) -> String?) -> List<RuleQuery>,
) : AlertsController {
    constructor(
        rest: GrafanaRest, parent: CoroutineScope, /** Whether the app is in front. Nothing is loaded while it isn't. */ isInFront: Flow<Boolean>,
        /** For texts in the language in use now. */ resources: () -> Resources,
        /** Such as [io.github.yogevm15.grafana.dashboard.state.GrafanaDashboards.dataSources]. */ dataSources: suspend () -> DataSources,
        clock: () -> Long = System::currentTimeMillis, onSessionExpired: () -> Unit = {},
    ) : this(rest, parent, isInFront, onSessionExpired, dataSources, clock, Dispatchers.Default,
        { nodes, condition, nameOf -> wordsOf(nodes, condition, nameOf, resources()) })

    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val api = AlertsApi(rest, clock, work)
    private val runner = PanelQueryRunner(rest, null, dataSources)
    /** Data sources with many rules must not take all connections. */
    private val gate = Semaphore(MAX_AT_ONCE)

    /** The rules of a source as of [at]. */
    private class Loaded(val rules: List<LoadedRule>, val at: Long)

    // What was loaded. The states below are made of it.
    private val rules = LinkedHashMap<String, Loaded>()
    private val silences = HashMap<String, List<Silence>>()
    private val broken = LinkedHashMap<String, Pair<RuleSource, String>>()
    private var sources: List<DataSourceInfo> = emptyList()
    private var rights: AlertRights? = null
    /** Until then [rules] may only hold what the page of a rule needs. */
    private var hasList = false
    private var silencesAt = 0L
    /** When all was last asked for, also when Grafana's own rules couldn't be loaded. Not when the user left before the answer. */
    private var triedAt = 0L
    /** The same for each data source. */
    private val sourcesTriedAt = HashMap<String, Long>()
    /** Alertmanagers that were asked for their silences: before that, it isn't known what is quiet. */
    private val managersTried = HashSet<String>()
    private val inhibited = HashMap<String, List<Map<String, String>>>()
    /** Whether it is known which data sources there are; null until asked. */
    private var knowsSources: Boolean? = null

    /** What the user just did. It's shown until an answer comes in that was asked for after it was [done]. */
    private class Edit<T>(val value: T) { var done: Int? = null }

    private var step = 0
    private val pauses = HashMap<String, Edit<Boolean>>()
    /** Added or changed silences with their Alertmanager; null for an ended one. By id. */
    private val changedSilences = HashMap<String, Edit<Pair<String, Silence>?>>()

    private val _state = MutableStateFlow(AlertsState())
    override val state: StateFlow<AlertsState> = _state.asStateFlow()
    private val _outside = MutableStateFlow(OutsideAlerts())
    override val outside: StateFlow<OutsideAlerts> = _outside.asStateFlow()
    private val pages = HashMap<RuleId, Page>()

    /** Goes up when the user asks for newer data. */
    private val asked = MutableStateFlow(0)
    private val askedOutside = MutableStateFlow(0)
    private val publishing = Mutex()

    init {
        whileUsed(_state) { isAsked ->
            if (isAsked) _state.update { it.copy(isRefreshing = true) }
            // Coming back to it soon doesn't load everything again.
            else delay(untilDue(triedAt))
            loadAll(isAsked)
        }
        whileUsed(_outside, askedOutside, ::loadOutside)
    }

    /** The clock of the phone may have been set back since [last]. */
    private fun untilDue(last: Long) = (last + REFRESH_MS - clock()).coerceAtMost(REFRESH_MS)

    private fun isFresh(at: Long) = clock() - at in 0..<FRESH_MS

    /** Runs [load] every now and then while someone collects [flow] and the app is in front. */
    private fun whileUsed(flow: MutableStateFlow<*>, asked: MutableStateFlow<Int> = this.asked, load: suspend (isAsked: Boolean) -> Unit): Job = scope.launch {
        var seen = asked.value
        combine(flow.subscriptionCount.map { it > 0 }, isInFront, asked) { isWatched, isInFront, asked -> (isWatched && isInFront) to asked }
            .distinctUntilChanged().collectLatest { (isUsed, asked) ->
                if (!isUsed) return@collectLatest
                while (true) {
                    val isAsked = asked != seen
                    seen = asked
                    try {
                        load(isAsked)
                    } catch (_: UnauthorizedException) {
                        onSessionExpired()
                        // Goes on when the user is back, or asks for it.
                        awaitCancellation()
                    }
                    delay(MIN_PAUSE_MS)
                }
            }
    }

    override fun refresh() {
        asked.value++
    }

    override fun refreshOutside() {
        askedOutside.value++
    }

    /** Ends everything that runs. */
    fun close() {
        scope.cancel()
        runner.close()
    }

    // The list

    private suspend fun loadAll(isAsked: Boolean) {
        _state.update { it.copy(isLoading = true) }
        try {
            loadSourceList()
            coroutineScope {
                launch { loadRights(isAsked) }
                launch { loadSilences() }
                val own = async { loadGrafana() }
                val all = sources.withRules().filter { isAsked || !isFresh(sourcesTriedAt[it.uid] ?: 0) }.map { source -> async { gate.withPermit { loadSource(source) } } }
                val problem = own.await()
                hasList = true
                _state.update { it.copy(problem = problem, isRefreshing = false) }
                publish()
                all.awaitAll()
            }
            triedAt = clock()
            // What is still there from before is as old as it was.
            _state.update { if (it.problem == null) it.copy(loadedAt = clock()) else it }
        } finally {
            _state.update { it.copy(isLoading = false, isRefreshing = false) }
        }
    }

    private suspend fun loadSourceList() {
        try {
            sources = dataSources().all
            knowsSources = true
        } catch (e: Exception) {
            messageOf(e)
            // Grafana's own rules don't need them. Someone who may not see any misses nothing.
            if (knowsSources != true) knowsSources = (e as? HttpStatusException)?.code == 403
        }
        val gone = rules.keys + broken.keys - sources.withRules().mapTo(HashSet()) { it.uid } - RuleSource.GRAFANA
        gone.forEach { rules.remove(it); broken.remove(it); sourcesTriedAt.remove(it) }
    }

    /** Only what data sources say themselves, and only those whose turn it is. Runs again and again while it's watched. */
    private suspend fun loadOutside(isAsked: Boolean) {
        loadSourceList()
        val due = sources.withRules().filter { isAsked || untilDue(it) <= 0 }
        coroutineScope {
            val managers = due.mapNotNull { sources.alertmanagerOf(it.uid) }.distinct()
            if (managers.isNotEmpty()) launch { loadSilences(managers) }
            due.forEach { source -> launch { gate.withPermit { loadSource(source) } } }
        }
        publish()
        delay(if (knowsSources == true) sources.withRules().minOfOrNull(::untilDue) ?: OUTSIDE_MS else FRESH_MS)
    }

    private fun untilDue(source: DataSourceInfo): Long = sourcesTriedAt[source.uid]?.let { (it + OUTSIDE_MS - clock()).coerceAtMost(OUTSIDE_MS) } ?: 0

    private suspend fun loadGrafana(): AlertsProblem? {
        val started = ++step
        return try {
            hold(RuleSource.GRAFANA, api.rules(AlertsApi.GRAFANA), started)
            null
        } catch (e: Exception) {
            val problem = problemOf(e)
            // Alerting is switched off there, but data sources can still have rules.
            if (e is HttpStatusException && e.code == 404) null.also { hold(RuleSource.GRAFANA, emptyList(), started) } else problem
        }
    }

    private suspend fun loadSource(source: DataSourceInfo) {
        val from = RuleSource(source.uid, source.name, source.type, source.number)
        val started = ++step
        try {
            val answer = withTimeoutOrNull(SOURCE_TIMEOUT_MS) { api.rules(from) }
            if (answer == null) broken[source.uid] = from to "Timeout"
            else {
                broken.remove(source.uid)
                hold(source.uid, answer, started)
            }
        } catch (e: Exception) {
            val message = messageOf(e)
            // Many simply have none, such as a Loki without a ruler, or keep them from this user.
            if ((e as? HttpStatusException)?.code in setOf(403, 404) || NO_RULER.containsMatchIn(message)) {
                broken.remove(source.uid)
                rules.remove(source.uid)
            } else broken[source.uid] = from to message
        }
        sourcesTriedAt[source.uid] = clock()
        publish()
    }

    private fun hold(source: String, loaded: List<LoadedRule>, started: Int) {
        rules[source] = Loaded(loaded, clock())
        if (source == RuleSource.GRAFANA) pauses.values.removeAll { (it.done ?: Int.MAX_VALUE) < started }
    }

    private suspend fun loadRights(isAsked: Boolean) {
        if (rights != null && !isAsked) return
        try {
            rights = api.rights()
            publish()
        } catch (e: Exception) {
            messageOf(e)
        }
    }

    /** Grafana's own, and those of the Alertmanagers that data sources send their alerts to. */
    private suspend fun loadSilences() {
        val managers = listOf(RuleSource.GRAFANA) + sources.withRules().mapNotNull { sources.alertmanagerOf(it.uid) }.distinct()
        silences.keys.retainAll(managers.toSet())
        loadSilences(managers)
    }

    private suspend fun loadSilences(managers: List<String>) {
        coroutineScope {
            managers.map { manager ->
                async {
                    val started = ++step
                    try {
                        val answer = gate.withPermit {
                            withTimeoutOrNull(SOURCE_TIMEOUT_MS) { api.silences(manager).also { inhibited[manager] = api.inhibited(manager) } }
                        } ?: return@async
                        silences[manager] = answer
                        changedSilences.values.removeAll { edit -> (edit.done ?: Int.MAX_VALUE) < started && (edit.value?.first ?: manager) == manager }
                        if (manager == RuleSource.GRAFANA) silencesAt = clock()
                    } catch (e: Exception) {
                        // Without them the rules are still worth showing.
                        messageOf(e)
                    } finally {
                        if (isActive) managersTried += manager
                    }
                }
            }.awaitAll()
        }
        publish()
    }

    /** Puts together what is known now. */
    private suspend fun publish() = publishing.withLock {
        val now = clock()
        val held = rules.mapValues { it.value.rules }
        val paused = pauses.mapValues { it.value.value }
        val changed = changedSilences.mapValues { it.value.value }
        val kept = silences.mapValues { (manager, list) ->
            list.filter { it.id !in changed && it.endsAt > now } + changed.values.filterNotNull().filter { it.first == manager }.map { it.second }
        }
        val rights = rights ?: AlertRights.NONE
        val sources = sources
        val inhibited = inhibited.toMap()
        // Others may answer in the meantime. What they say isn't in here, so they must not count as heard.
        val answered = sourcesTriedAt.keys.toSet()
        val managers = managersTried.toSet()
        val knows = knowsSources
        val isMissing = knows == false || broken.isNotEmpty()
        val shown = withContext(work) {
            val tests = kept.mapValues { (manager, list) -> Silencing(list, inhibited[manager].orEmpty()) }
            held.mapValues { (source, list) ->
                val manager = if (source == RuleSource.GRAFANA) source else sources.alertmanagerOf(source)
                val silencing = tests[manager]
                list.map { one ->
                    val rule = paused[one.rule.id.uid]?.let { if (it) one.rule.paused() else one.rule.resumed() } ?: one.rule
                    val isMine = rule.source.isGrafana && rule.id.uid != null
                    val own = rule.copy(
                        canBeSilenced = !rule.isRecording && if (isMine) rights.canSilence else manager != null && rights.canSilenceOutside,
                        canBePaused = isMine && one.provenance == null && rights.canPause(rule.folderUid),
                    )
                    silencing?.applyTo(own) ?: own
                }.sortedWith(ORDER)
            }
        }
        _state.update { s ->
            s.copy(
                // Grafana's own come first, the others in the order in which Grafana lists them.
                rules = if (!hasList || shown.isEmpty()) s.rules else (listOf(RuleSource.GRAFANA) + sources.map { it.uid }).distinct().flatMap { shown[it].orEmpty() },
                silences = kept.values.flatten().sortedBy { it.endsAt }, brokenSources = broken.values.toList(),
                canSilence = rights.canSilence, canPause = rights.canPause,
            )
        }
        if (knows != null) {
            // What is silenced must not flash up before that is known.
            val (ready, waiting) = sources.withRules().partition { s -> s.uid in answered && sources.alertmanagerOf(s.uid).let { it == null || it in managers } }
            _outside.value = OutsideAlerts(
                ready.flatMap { shown[it.uid].orEmpty() }.filter { it.state == RuleState.FIRING && !it.isSilenced }, isComplete = waiting.isEmpty(), isMissing = isMissing,
            )
        }
        pages.forEach { (id, page) -> page.show(find(id, shown)) }
    }

    private fun find(id: RuleId, all: Map<String, List<Rule>>): Rule? {
        val source = sourceOf(id)
        val list = all[source].orEmpty()
        if (id.uid != null) return list.firstOrNull { it.id.uid == id.uid }
        val there = list.filter { it.id.namespace == id.namespace && it.id.group == id.group && (id.name.isEmpty() || it.name == id.name) }
            // Links don't always say where it is.
            .ifEmpty { if (id.namespace.isEmpty() && id.group.isEmpty()) list.filter { it.name == id.name } else emptyList() }
        return there.firstOrNull { it.id.variant == id.variant } ?: there.firstOrNull()
    }

    /** Links name data sources, the app goes by their UID. */
    private fun sourceOf(id: RuleId): String =
        if (id.source == RuleSource.GRAFANA) id.source else (sources.firstOrNull { it.uid == id.source } ?: sources.firstOrNull { it.name == id.source })?.uid ?: id.source

    // One rule

    override fun rule(id: RuleId): StateFlow<RuleDetailsState> = pages.getOrPut(id) {
        // Pages nobody looks at any more are only worth keeping for a way back.
        if (pages.size >= MAX_PAGES) pages.entries.firstOrNull { it.value.state.subscriptionCount.value == 0 }?.let { pages.remove(it.key)?.job?.cancel() }
        Page(id)
    }.state

    private inner class Page(private val id: RuleId) {
        val state = MutableStateFlow(RuleDetailsState(
            rule = _state.value.rules?.let { list -> find(id, list.groupBy { it.source.uid }) }, isLoading = true,
        ))
        private var definition: Definition? = null
        private var link: RuleDetails.Link? = null
        private var readings: Map<Map<String, String>, String> = emptyMap()
        private var details: RuleDetails? = null

        private var loadedAt = 0L

        val job = whileUsed(state) { isAsked ->
            if (!isAsked) delay(untilDue(loadedAt))
            state.update { it.copy(isLoading = it.isLoading || isAsked || it.details == null) }
            try {
                load(isAsked)
                loadedAt = clock()
            } finally {
                state.update { it.copy(isLoading = false) }
            }
        }

        /** The rule changed, or what silences it. */
        fun show(rule: Rule?) {
            if (rule == null) return
            state.update { it.copy(rule = rule.withReadings()) }
        }

        private fun Rule.withReadings() = if (readings.isEmpty()) this else copy(instances = instances.map { i -> readings[i.labels]?.let { i.copy(value = it) } ?: i })

        private suspend fun load(isAsked: Boolean) {
            val problem = loadRule(isAsked)
            publish()
            val isThere = find(id, rules.mapValues { (_, loaded) -> loaded.rules.map { it.rule } }) != null
            state.update { it.copy(problem = problem ?: if (isThere) null else AlertsProblem.Failed("Alert rule not found")) }
            if (isThere) state.value.rule?.let { loadDetails(it, isAsked) }
        }

        /** Only this one, unless the list has just loaded it. */
        private suspend fun loadRule(isAsked: Boolean): AlertsProblem? {
            try {
                if (sources.isEmpty() || isAsked) sources = dataSources().all
            } catch (e: Exception) {
                messageOf(e)
            }
            return coroutineScope {
                launch { loadRights(isAsked) }
                if (isAsked || !isFresh(silencesAt)) launch { loadSilences() }
                val source = sourceOf(id)
                val before = rules[source]
                if (!isAsked && before != null && isFresh(before.at) &&
                    find(id, mapOf(source to before.rules.map { it.rule })) != null) return@coroutineScope null
                val started = ++step
                try {
                    if (source != RuleSource.GRAFANA) {
                        val info = sources.firstOrNull { it.uid == source } ?: return@coroutineScope null
                        hold(source, api.rules(RuleSource(info.uid, info.name, info.type, info.number)), started)
                    } else if (id.uid == null) {
                        hold(source, api.rules(AlertsApi.GRAFANA), started)
                    } else {
                        val found = api.rule(id.uid)
                        val now = rules[source]
                        // Other rules stay as they are when this is the only one that came.
                        if (found.size > 1 || now == null) hold(source, found, started)
                        else {
                            val others = now.rules.filter { it.rule.id.uid != id.uid }
                            rules[source] = Loaded(others + found, now.at)
                            pauses[id.uid]?.let { if ((it.done ?: Int.MAX_VALUE) < started) pauses.remove(id.uid) }
                        }
                    }
                    null
                } catch (e: Exception) {
                    problemOf(e)
                }
            }
        }

        private suspend fun loadDetails(rule: Rule, isAsked: Boolean) = coroutineScope {
            val uid = rule.id.uid
            val isGrafana = rule.source.isGrafana
            val loaded = rules[rule.source.uid]?.rules?.firstOrNull { it.rule.id == rule.id }
            if (isGrafana && uid != null && (definition == null || isAsked)) definition = quietly { api.definition(uid) } ?: definition
            val written = definition
            val source = sources.firstOrNull { it.uid == rule.source.uid }
            val board = rule.annotations["__dashboardUid__"]?.ifEmpty { null }
            val before = details
            fun show(change: (RuleDetails) -> RuleDetails) {
                val next = change(details ?: RuleDetails())
                details = next
                state.update { it.copy(details = next) }
            }
            val plan = when {
                rule.isRecording && !isGrafana -> loaded?.query?.let { ChartPlan(planOf(it, source ?: return@let null).queries.take(1), null, 0) }
                isGrafana -> written?.let { planOf(it.nodes, it.condition) { ds -> sources.firstOrNull { s -> s.uid == ds }?.type } }
                else -> loaded?.query?.let { query -> source?.let { planOf(query, it) } }
            }
            show { old ->
                RuleDetails(
                    chart = plan?.let { old.chart ?: panelOf(it, rule.name) }, chartState = plan?.let { old.chartState ?: PanelState(isLoading = true) },
                    queries = if (isGrafana) written?.let { describe(it.nodes, it.condition) { ds -> sources.firstOrNull { s -> s.uid == ds }?.name } }.orEmpty()
                    else listOfNotNull(loaded?.query?.let { RuleQuery("A", rule.source.name, it, isCondition = true) }),
                    condition = if (isGrafana) written?.condition else "A".takeIf { loaded?.query != null },
                    noDataState = written?.noDataState, errorState = written?.errorState, keepFiringMs = written?.keepFiringMs ?: loaded?.keepFiringMs ?: 0,
                    updatedAt = written?.updatedAt, updatedBy = written?.updatedBy, contactPoint = written?.contactPoint,
                    isProvisioned = (written?.provenance ?: loaded?.provenance) != null, history = old.history, dashboard = old.dashboard ?: link,
                    runbookUrl = rule.annotations["runbook_url"]?.ifBlank { null },
                )
            }
            if (board != null && (link == null || isAsked)) launch {
                link = quietly { api.dashboard(board, rule.annotations["__panelId__"]?.toIntOrNull()) }
                show { it.copy(dashboard = link) }
            }
            if (isGrafana && uid != null) launch {
                val history = quietly { api.history(uid) { written?.number } }
                // As with the instances, what all of them share isn't worth repeating.
                    ?.map { c -> c.copy(labels = c.labels.filter { (name, value) -> rule.labels[name] != value }) }
                if (history != null) show { it.copy(history = history) }
            }
            if (plan != null) launch {
                val (panel, data) = drawn(plan, rule, before)
                show { it.copy(chart = panel, chartState = data) }
                val reducer = plan.reducer
                val lines = data?.frames
                if (reducer != null && lines != null && isGrafana) {
                    readings = withContext(work) {
                        rule.instances.mapNotNull { i -> readingOf(i, lines, reducer, data.window.to - plan.rangeMs)?.let { i.labels to it } }.toMap()
                    }
                    publish()
                }
            }
        }

        /** The panel and its data; both null when there turns out to be nothing to draw. */
        private suspend fun drawn(plan: ChartPlan, rule: Rule, before: RuleDetails?): Pair<Panel?, PanelState?> {
            val now = clock()
            val panel = panelOf(plan, rule.name)
            val span = chartSpan(plan.rangeMs, rule.pendingMs, rule.since, now)
            val range = TimeRange("now-${span / 1000}s", "now")
            val result = runner.run(panel, QueryContext(NOWHERE, range, Instant.ofEpochMilli(now), ZoneId.systemDefault(), Interpolator.None))
            val lines = withContext(work) { linesOf(result.frames, rule.instances, plan.names) }
            if (lines == null && result.error == null && result.frames.any { it.rows > 0 }) return null to null
            // A failure keeps the old lines, as on a dashboard.
            val old = before?.chartState?.takeIf { result.error != null && lines == null }
            return panelOf(plan, rule.name, hasLegend = (lines ?: old?.frames).orEmpty().size > 1) to
                PanelState(lines ?: old?.frames ?: emptyList(), old?.window?.takeIf { it.span > 0 } ?: result.window, problem = result.error, notices = result.notices, loadedAt = now)
        }
    }

    // Changes

    override suspend fun silence(matchers: List<LabelMatcher>, durationMs: Long, comment: String, rule: RuleId?, replaces: String?, startsAt: Long?): AlertsProblem? = onOwnScope {
        val old = silences.entries.firstNotNullOfOrNull { (manager, list) -> list.firstOrNull { it.id == replaces }?.let { manager to it } }
            ?: changedSilences[replaces]?.value
        val manager = old?.first ?: when {
            rule == null || sourceOf(rule) == RuleSource.GRAFANA -> RuleSource.GRAFANA
            else -> sources.alertmanagerOf(sourceOf(rule)) ?: return@onOwnScope AlertsProblem.NotAllowed
        }
        // Grafana goes by this one to see whether the user may silence the rule.
        val uid = rule?.uid?.takeIf { manager == RuleSource.GRAFANA }
        val all = if (uid == null || matchers.any { it.name == RULE_UID }) matchers else listOf(LabelMatcher(RULE_UID, uid)) + matchers
        val now = clock()
        // It stays the same silence when only its end changes.
        val end = now + durationMs
        val start = (startsAt ?: old?.second?.startsAt)?.takeIf { it < end } ?: now
        val login = rest.session.user.login
        val id = api.silence(manager, silenceJson(all, start + api.ahead, end + api.ahead, login, comment, old?.second?.id))
        val made = Silence(id, all, start, end, login, comment, isActive = start <= now, isPending = start > now, ruleUid = ruleOf(all))
        if (old != null && old.second.id != id) changedSilences[old.second.id] = Edit<Pair<String, Silence>?>(null).also { it.done = ++step }
        changedSilences[id] = Edit<Pair<String, Silence>?>(manager to made).also { it.done = ++step }
        publish()
        null
    }

    override suspend fun endSilence(id: String): AlertsProblem? {
        val manager = silences.entries.firstOrNull { (_, list) -> list.any { it.id == id } }?.key ?: changedSilences[id]?.value?.first ?: RuleSource.GRAFANA
        val before = changedSilences[id]
        val edit = Edit<Pair<String, Silence>?>(null)
        return changing({ changedSilences[id] = edit }, { if (before == null) changedSilences.remove(id) else changedSilences[id] = before }) {
            api.endSilence(manager, id)
            edit.done = ++step
            null
        }
    }

    override suspend fun setPaused(rule: RuleId, isPaused: Boolean): AlertsProblem? {
        val uid = rule.uid?.takeIf { rule.source == RuleSource.GRAFANA } ?: return AlertsProblem.NotAllowed
        val edit = Edit(isPaused)
        return changing({ pauses[uid] = edit }, { if (pauses[uid] === edit) pauses.remove(uid) }) {
            when (api.setPaused(uid, isPaused)) {
                AlertsApi.Paused.DONE -> null.also { edit.done = ++step }
                AlertsApi.Paused.REFUSED -> AlertsProblem.NotAllowed
                AlertsApi.Paused.FAILED -> AlertsProblem.Failed("The server did not change the rule")
            }
        }
    }

    /** Shows a change at once, and takes it back when the server doesn't want it. */
    private suspend fun changing(show: () -> Unit, undo: () -> Unit, send: suspend () -> AlertsProblem?): AlertsProblem? = onOwnScope {
        show()
        var isDone = false
        try {
            publish()
            send().also { isDone = it == null }
        } finally {
            if (!isDone) undo()
            publish()
        }
    }

    /** Finishes what was begun, also when the sheet it was begun in is closed. */
    private suspend fun onOwnScope(change: suspend () -> AlertsProblem?): AlertsProblem? = scope.async {
        try {
            change()
        } catch (_: UnauthorizedException) {
            onSessionExpired()
            AlertsProblem.NotAllowed
        } catch (e: Exception) {
            problemOf(e)
        }
    }.await()

    // Problems

    /** Throws when it isn't one of alerting: the session has ended, or nobody waits any more. */
    private suspend fun problemOf(e: Exception): AlertsProblem {
        currentCoroutineContext().ensureActive()
        return when {
            e is UnauthorizedException -> throw e
            e is IOException -> AlertsProblem.Offline
            (e as? HttpStatusException)?.code == 403 -> AlertsProblem.NotAllowed
            else -> AlertsProblem.Failed(messageOf(e))
        }
    }

    private suspend fun messageOf(e: Exception): String {
        currentCoroutineContext().ensureActive()
        if (e is UnauthorizedException) throw e
        return e.message?.ifBlank { null } ?: e.javaClass.simpleName
    }

    private suspend fun <T> quietly(ask: suspend () -> T?): T? = try {
        ask()
    } catch (e: Exception) {
        messageOf(e)
        null
    }

    private companion object {
        const val REFRESH_MS = 30_000L
        /** How often data sources are asked for the sake of Home, as Grafana is for its own alerts. */
        const val OUTSIDE_MS = 60_000L
        const val MIN_PAUSE_MS = 1_000L
        /** What was loaded this shortly before isn't loaded again for another screen. */
        const val FRESH_MS = 10_000L
        const val SOURCE_TIMEOUT_MS = 20_000L
        const val MAX_AT_ONCE = 4
        const val MAX_PAGES = 8
        val NOWHERE = Dashboard(uid = "", title = "")
        /** How Mimir, Loki and others say that they have no rules. */
        val NO_RULER = Regex("not found|no rule groups|unsupported|not (?:enabled|configured|implemented|supported)", RegexOption.IGNORE_CASE)
        val ORDER = compareBy<Rule>({ it.folder.lowercase() }, { it.folder }, { it.state }, { it.name.lowercase() }, { it.group })
    }
}

private fun Rule.resumed(): Rule = if (state == RuleState.PAUSED) copy(state = RuleState.NORMAL) else this

internal fun Rule.paused(): Rule = copy(state = RuleState.PAUSED, instances = emptyList<RuleInstance>(), since = null)
