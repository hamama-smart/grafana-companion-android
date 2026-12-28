package io.github.yogevm15.grafana.dashboard.state

import io.github.yogevm15.grafana.assistant.engine.explorePath
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.QueryNotice
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.UnreadableDashboard
import io.github.yogevm15.grafana.dashboard.load.allPanels
import io.github.yogevm15.grafana.dashboard.load.findPanel
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Transformation
import io.github.yogevm15.grafana.dashboard.query.Annotation
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.QueryContext
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.query.QueryResult
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.transform.TransformEnv
import io.github.yogevm15.grafana.dashboard.transform.applyTransformationsSafely
import io.github.yogevm15.grafana.dashboard.transform.gazetteersFor
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.Moment as MomentOfRange
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.dashboard.vars.intervalMs
import io.github.yogevm15.grafana.dashboard.vars.with
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.data.GrafanaApiException
import io.github.yogevm15.grafana.data.ServerProbe
import io.github.yogevm15.grafana.data.TOO_MUCH_DATA
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.io.IOException
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * An open dashboard. It lives as long as its page in the back stack, apart from any screen, and only asks Grafana for
 * what is on the screen. All of it runs on the main thread of [parent], except for the work on the data.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveDashboard(
    val uid: String,
    /** Where it starts, see [DashboardAddress]. */
    path: String,
    parent: CoroutineScope,
    private val source: DashboardSource,
    /** Whether the app is in front. Nothing is loaded while it isn't. */
    private val isInFront: StateFlow<Boolean> = MutableStateFlow(true),
    /** What is shown changed, and so did its address. */
    private val onMoved: (path: String, title: String?) -> Unit = { _, _ -> },
    private val onSessionExpired: () -> Unit = {},
    private val transform: (List<Frame>, List<Transformation>, TransformEnv) -> Pair<List<Frame>, List<String>> = ::applyTransformationsSafely,
    private val background: CoroutineContext = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
) : DashboardController {
    override val live get() = source.live

    /** The time that "now" stands for in all panels, until the next refresh. Each refresh makes a new one. */
    private class Moment(val now: Instant)

    /** Everything that queries depend on. */
    private class Env(
        val version: Int,
        val dashboard: Dashboard,
        val references: References,
        val range: TimeRange,
        val moment: Moment,
        val window: TimeWindow,
        val zone: ZoneId,
        val variables: List<VariableState>,
        val interpolator: Interpolator,
        val adHocFilters: Map<String, List<AdHocFilter>>,
        val panels: Map<String, PlacedPanel>,
        /** False while only what is remembered shows, or it isn't known yet which panels there are. */
        val isReady: Boolean,
        /** Variables that are still loading. */
        val busy: Set<String>,
    )

    /** What a panel's data answers. As long as it stays the same there's nothing to load. */
    private data class Request(
        val version: Int, val moment: Moment, val range: TimeRange, val zone: ZoneId,
        val scoped: Map<String, ScopedVar>, val queries: List<String>, val values: List<Any?>, val width: Int, val attempt: Int,
    ) {
        fun isSameExceptForTime(other: Request) = copy(moment = other.moment, attempt = other.attempt, width = other.width) == other
    }

    private class Ask(val placed: PlacedPanel, val env: Env, val request: Request, val isWaiting: Boolean)

    private class Loaded(
        val request: Request, val raw: List<Frame>, val frames: List<Frame>, val window: TimeWindow,
        val problem: QueryProblem?, val at: Long,
        val missing: List<String> = emptyList(), val notices: List<QueryNotice> = emptyList(), val annotations: List<Annotation> = emptyList(),
        /** What makes the next one, when newer data comes in by itself. */
        val updates: Flow<suspend () -> Loaded>? = null,
    )

    private class VariableWork(val key: String, val affects: Set<String>, val run: suspend (VariableValues) -> Unit) {
        var job: Job? = null
    }

    private val job = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + job)
    private val mainThread = parent.coroutineContext[ContinuationInterceptor]!!

    private var address = DashboardAddress.of(path) ?: DashboardAddress(uid)
    private var lastMove: Pair<String, String?> = path to null

    private var dashboard: Dashboard? = null
    private var references: References? = null
    private var version = 0
    private var isFresh = false
    private var moment = newMoment()
    private var variables: VariableValues? = null
    private var watchingVariables: Job? = null

    /** The variables that are loading, and those that wait for the user to sign in again. */
    private val work = mutableListOf<VariableWork>()

    /** What the user picked; null while it's what the dashboard says. */
    private var pickedRange: TimeRange? = address.range
    private var pickedRefresh: String? = address.refresh

    /** The panel and tab of the address, until the layout is known. */
    private var wantedPanel: String? = address.panel
    private var wantedTab: String? = address.tab

    /** The variables the user has changed. */
    private val picked = mutableSetOf<String>()

    /** The time the variables were loaded for. A range such as the last hour is another one after each refresh. */
    private var timedFor: TimeWindow? = null

    private class Step(val range: TimeRange?, val moment: Moment)

    private val zooms = ArrayDeque<Step>()

    private val _state = MutableStateFlow(DashboardState(range = address.range ?: DEFAULT_RANGE))
    override val state: StateFlow<DashboardState> = _state.asStateFlow()

    private val env = MutableStateFlow<Env?>(null)
    private val panels = mutableMapOf<String, LivePanel>()
    private var alerts: Map<Int, String> = emptyMap()

    private var loading: Job? = null
    private var isLoadingDashboard = false
    private val loadingPanels = mutableSetOf<String>()

    /** When the last panel was done; null while one is loading. */
    private val finishedAt = MutableStateFlow<Long?>(null)
    private val switches = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val refreshEvery = MutableStateFlow<Long?>(null)
    private var isExpired = false

    private var arrangedFor: List<Any?>? = null
    private var arrangeProblem: DashboardProblem? = null
    private var placed: Map<String, PlacedPanel> = emptyMap()

    private val history = ArrayDeque<String>()
    private val _canGoBack = MutableStateFlow(false)

    /** Whether a link inside of the dashboard was followed to another view of it. */
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

    init {
        val isShown = whileUsed(_state.subscriptionCount.map { it > 0 })
        scope.launch {
            combine(isShown, refreshEvery, finishedAt) { shown, every, at -> if (shown && every != null && at != null) at to every else null }
                .distinctUntilChanged()
                .collectLatest { next ->
                    val (at, every) = next ?: return@collectLatest
                    // Not longer, should the phone's clock have been set back since.
                    delay((at + every - clock()).coerceAtMost(every))
                    refresh()
                }
        }
        scope.launch {
            var leftAt: Long? = null
            isShown.collect { shown ->
                if (!shown) leftAt = clock() else leftAt?.let(::catchUp)
            }
        }
        scope.launch { watchAnnotations(isShown) }
        source.remembered(uid)?.let(::show)
        load()
    }

    /** True while [isUsed] and the app is in front. A short absence doesn't count, such as a turn of the phone. */
    private fun whileUsed(isUsed: Flow<Boolean>, grace: () -> Long = { GRACE_MS }): Flow<Boolean> = combine(isUsed, isInFront) { a, b -> a && b }
        .distinctUntilChanged()
        .transformLatest {
            if (!it) delay(grace())
            emit(it)
        }
        .distinctUntilChanged()

    /** Lets go of the data of all panels that nobody looks at. It's loaded again when someone does. */
    fun release() = panels.values.forEach(LivePanel::release)

    /** Ends everything that runs. The last state stays, for the screen on its way out. */
    fun close() = scope.cancel()

    // The dashboard itself

    override fun reload() = load()

    private fun load() {
        loading?.cancel()
        if (dashboard == null) _state.update { it.copy(problem = null) }
        isLoadingDashboard = true
        updateLoading()
        loading = scope.launch {
            val problem = try {
                val loaded = source.load(uid)
                isFresh = true
                show(loaded)
                arrangeProblem
            } catch (_: UnauthorizedException) {
                expire()
                state.value.problem
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                problemOf(e)
            }
            _state.update { it.copy(problem = problem) }
            isLoadingDashboard = false
            updateLoading()
            if (problem != null && !isFresh && dashboard != null) {
                // The panels can say for themselves what they can't load.
                isFresh = true
                startAgain()
                publish()
            }
        }
    }

    private fun problemOf(e: Exception): DashboardProblem {
        val status = (e as? HttpStatusException)?.code ?: (e as? GrafanaApiException)?.statusCode ?: 0
        return when {
            e is IOException -> DashboardProblem.Offline(ServerProbe.problemOf(e, source.host))
            status == 404 -> DashboardProblem.NotFound
            status == 401 || status == 403 -> DashboardProblem.NoPermission
            status in 502..504 -> DashboardProblem.Offline(ConnectProblem.ServerError(source.host, status))
            e is UnreadableDashboard -> DashboardProblem.Unreadable(e.message.orEmpty())
            else -> DashboardProblem.Unreadable(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun show(loaded: Dashboard) {
        val parameters = parameters()
        dashboard = loaded
        version++
        moment = newMoment()
        switches.update { set -> loaded.annotations.associate { it.name to (set[it.name] ?: it.isEnabled) } }
        useVariables(loaded, parameters)
        if (loadingPanels.isEmpty()) finishedAt.value = clock()
    }

    private fun useVariables(dashboard: Dashboard, parameters: Map<String, List<String>>) {
        val values = source.variables(dashboard, parameters)
        variables = values
        val list = values.state.value.map { it.variable }
        references = References(dashboard, list, values::dependentOn)
        work.forEach { it.job?.cancel() }
        work.clear()
        val all = list.map { it.name }.toSet()
        timedFor = window()
        if (all.isNotEmpty()) startWork(VariableWork(ALL, all) { it.load(range, moment.now, zone, onlyTimeDependent = false) }, isLater = !isFresh) else publish()
        watchingVariables?.cancel()
        watchingVariables = scope.launch { values.state.collect { publish() } }
    }

    private fun parameters(): Map<String, List<String>> {
        val now = variables?.toParameters().orEmpty().groupBy({ it.first.removePrefix("var-") }, { it.second })
        // Until they were loaded once, the saved values are only a guess that mustn't stick.
        return if (variables == null || work.any { it.key == ALL }) address.variables + now.filterKeys { it in picked } else now
    }

    private val range: TimeRange get() = pickedRange ?: dashboard?.time ?: DEFAULT_RANGE

    private val zone: ZoneId
        get() = when (val name = address.timezone ?: dashboard?.timezone ?: source.timezone) {
            null, "", "browser" -> ZoneId.systemDefault()
            "utc" -> ZoneId.of("UTC")
            else -> try {
                ZoneId.of(name)
            } catch (_: DateTimeException) {
                ZoneId.systemDefault()
            }
        }

    private val refreshInterval: String? get() = (pickedRefresh ?: dashboard?.refresh)?.takeIf { millisOf(it) != null }

    private fun window(): TimeWindow {
        val (from, to) = MomentOfRange(range, moment.now, zone, dashboard?.weekStart ?: DayOfWeek.SUNDAY).window
        return TimeWindow(minOf(from, to), maxOf(from, to))
    }

    /** Works out the state again after anything changed. Only panels that depend on the change load. */
    private fun publish() {
        val dashboard = dashboard ?: return
        val references = references ?: return
        val variables = variables ?: return
        val values = variables.state.value
        val window = window()
        val busy = work.flatMap { it.affects }.toSet()
        val arrangement = listOf(version, window.span) + values.map { Triple(it.name, it.choice, it.options) }
        val interpolator = variables.interpolator(range, moment.now, zone)
        if (references.layout.none { it in busy }) {
            if (arrangedFor != arrangement) {
                val before = arrangeProblem
                arrangeProblem = try {
                    place(source.arrange(dashboard, values, window.span))
                    null
                } catch (e: Exception) {
                    DashboardProblem.Unreadable(e.message ?: e.javaClass.simpleName)
                }
                arrangedFor = arrangement
                if (arrangeProblem != before) _state.update { it.copy(problem = arrangeProblem) }
            }
            openWanted(interpolator)
        }
        refreshEvery.value = refreshInterval?.let(::millisOf)
        _state.update {
            it.copy(
                dashboard = dashboard, variables = values, range = range, window = window, zone = zone, refresh = refreshInterval,
                canZoomBack = zooms.isNotEmpty(), interpolator = interpolator, annotationSwitches = switches.value,
            )
        }
        env.value = Env(
            version, dashboard, references, range, moment, window, zone, values, interpolator, variables.adHocFilters(), placed,
            isReady = isFresh && arrangedFor?.first() == version, busy = busy,
        )
        announce()
    }

    private fun place(layout: Placed) {
        val list = layout.allPanels()
        placed = list.associateBy { it.id }
        _state.update { it.copy(layout = layout, openPanel = it.openPanel?.takeIf { open -> open in placed }) }
        // Those of values that aren't picked any more.
        (panels.keys - placed.keys).filter { dashboard?.panels?.containsKey(it) != true }.forEach { panels.remove(it)?.close() }
    }

    /** Goes to the tab and panel that the address names. */
    private fun openWanted(interpolator: Interpolator) {
        val tab = wantedTab
        val panel = wantedPanel
        wantedTab = null
        wantedPanel = null
        if (panel != null) _state.update { it.copy(openPanel = it.layout?.findPanel(panel)?.id) }
        if (tab != null) {
            val tabs = (state.value.layout as? Placed.Tabs)?.tabs.orEmpty()
            val index = DashboardAddress.tabIndex(tabs.map { interpolator.replace(it.title, it.scoped) }, tab)
            if (index >= 0) _state.update { it.copy(selectedTabs = it.selectedTabs + (tabs.first().id to tabs[index].id)) }
        }
    }

    // The address

    fun placedPanel(id: String): PlacedPanel? = placed[id]

    /** Where the dashboard is now, for [panel] alone if it's given. */
    fun path(panel: PlacedPanel? = null): String {
        val state = state.value
        val dashboard = dashboard
        val tabs = (state.layout as? Placed.Tabs)?.tabs
        return address.copy(
            slug = dashboard?.let { DashboardAddress.slugOf(it.title) } ?: address.slug,
            range = if (dashboard == null) pickedRange else range,
            // Switched off has to be said when the dashboard would refresh by itself.
            refresh = if (dashboard == null) pickedRefresh else refreshInterval ?: "".takeIf { dashboard.refresh?.let(::millisOf) != null },
            variables = parameters(),
            panel = (panel ?: state.openPanel?.let(placed::get))?.path ?: wantedPanel,
            tab = wantedTab ?: tabs?.firstOrNull()?.let { first ->
                val selected = tabs.indexOfFirst { it.id == state.selectedTabs[first.id] }
                if (selected <= 0) null else DashboardAddress.tabName(tabs.map { state.interpolator.replace(it.title, it.scoped) }, selected)
            },
        ).toPath()
    }

    private fun announce() {
        val now = path() to dashboard?.title
        if (now == lastMove || dashboard == null) return
        lastMove = now
        onMoved(now.first, now.second)
    }

    /** Follows a link to this same dashboard with another time, other values or another panel. [goBack] returns from it. */
    fun go(path: String) {
        val target = DashboardAddress.of(path) ?: return
        history += path()
        _canGoBack.value = true
        apply(target)
    }

    fun goBack() {
        val target = history.removeLastOrNull()?.let(DashboardAddress::of) ?: return
        _canGoBack.value = history.isNotEmpty()
        // A link only says what it changes, but this is all there was. Variables that it doesn't name weren't known yet.
        address = address.copy(timezone = target.timezone)
        pickedRefresh = target.refresh
        val tabs = (state.value.layout as? Placed.Tabs)?.tabs.orEmpty()
        if (tabs.isNotEmpty()) _state.update { it.copy(selectedTabs = it.selectedTabs - tabs.first().id) }
        picked.retainAll(target.variables.keys)
        apply(target, target.variables)
    }

    private fun apply(target: DashboardAddress, wanted: Map<String, List<String>> = parameters() + target.variables) {
        val current = parameters()
        address = address.copy(timezone = target.timezone ?: address.timezone, variables = wanted)
        if (target.refresh != null) pickedRefresh = target.refresh
        wantedPanel = target.panel
        wantedTab = target.tab
        _state.update { it.copy(openPanel = null) }
        val isOtherTime = target.range != null && target.range != range
        if (isOtherTime) {
            zooms.clear()
            pickedRange = target.range
        }
        val dashboard = dashboard ?: return
        if (wanted != current) {
            if (isOtherTime) moment = newMoment()
            useVariables(dashboard, wanted)
        } else {
            if (isOtherTime) refresh() else publish()
        }
    }

    // Variables

    /** Loads variables next to those that are loading already, but instead of an earlier load for the same reason. */
    private fun startWork(new: VariableWork, isLater: Boolean = false) {
        val values = variables ?: return
        work.removeAll { old -> (old.key == new.key).also { if (it) old.job?.cancel() } }
        work += new
        // What is only remembered will be another dashboard in a moment.
        if (!isLater) new.job = scope.launch {
            try {
                new.run(values)
            } catch (_: UnauthorizedException) {
                return@launch expire()
            } catch (_: Exception) {
                // Why is in the variable's own state.
                currentCoroutineContext().ensureActive()
            }
            work -= new
            publish()
        }
        publish()
    }

    override fun pick(variable: String, choice: Choice) {
        picked += variable
        startWork(VariableWork(variable, dependentsOf(variable)) { it.pick(variable, choice, range, moment.now, zone) })
    }

    override fun setFilters(variable: String, filters: List<AdHocFilter>) {
        picked += variable
        startWork(VariableWork(variable, dependentsOf(variable)) { it.setFilters(variable, filters, range, moment.now, zone) })
    }

    private fun dependentsOf(name: String) = variables?.dependentOn(name).orEmpty() - name

    override suspend fun filterKeys(variable: String): List<Option> = offered { filterKeys(variable) }

    override suspend fun filterValues(variable: String, key: String): List<Option> = offered { filterValues(variable, key) }

    /** Without an answer there's nothing to offer, but a filter can still be typed. */
    private suspend fun offered(ask: suspend VariableValues.() -> List<Option>): List<Option> = try {
        variables?.ask().orEmpty()
    } catch (_: UnauthorizedException) {
        expire()
        emptyList()
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        emptyList()
    }

    // Time

    private fun newMoment() = Moment(Instant.ofEpochMilli(clock()))

    override fun refresh() = moveTo(newMoment())

    /** What was "now" at [leftAt] would look like now. A dashboard that refreshes by itself knows when it's due, and what's over stays as it is. */
    private fun catchUp(leftAt: Long) {
        // The phone's clock may have been set back since.
        val isLongAgo = clock() - leftAt !in 0..<LONG_ABSENCE_MS
        if (isLongAgo && dashboard != null && !isExpired && refreshEvery.value == null && range.isRelative) refresh()
    }

    /** Loads the panels for the current [range] as of [target]. */
    private fun moveTo(target: Moment) {
        moment = target
        if (loadingPanels.isEmpty()) finishedAt.value = clock()
        val timed = references?.timed.orEmpty()
        val window = window()
        val isOther = window != timedFor
        timedFor = window
        if (isOther && timed.isNotEmpty() && work.none { it.key == ALL }) {
            startWork(VariableWork(TIMED, timed) { it.load(range, moment.now, zone, onlyTimeDependent = true) })
        } else {
            if (isOther) work.firstOrNull { it.key == ALL }?.let { return startWork(VariableWork(ALL, it.affects, it.run)) }
            publish()
        }
    }

    override fun refreshPanel(id: String) {
        livePanel(id).loadAgain()
        // Without data of its own, it's the other panel that has to load.
        val panel = placed[id]?.panel ?: return
        references?.reusedBy(panel)?.forEach { other -> placed.values.firstOrNull { it.panel.id == other.id }?.let { livePanel(it.id).loadAgain() } }
    }

    override fun setRange(range: TimeRange) {
        zooms.clear()
        pickedRange = range
        refresh()
    }

    override fun zoom(from: Long, to: Long) {
        if (from >= to) return
        zooms += Step(pickedRange, moment)
        if (zooms.size > MAX_ZOOMS) zooms.removeFirst()
        pickedRange = TimeRange("$from", "$to")
        refresh()
    }

    override fun zoomBack() {
        val step = zooms.removeLastOrNull() ?: return
        pickedRange = step.range
        // Right after the zoom, the data from before it is still there.
        moveTo(if (clock() - step.moment.now.toEpochMilli() < KEPT_MS) step.moment else newMoment())
    }

    override fun zoomOut() {
        val last = range.last
        if (last != null && last.first in 1..MAX_AMOUNT) {
            pickedRange = TimeRange.last(last.first * 2, last.second)
            return refresh()
        }
        val window = window()
        val half = maxOf(window.span, 1000) / 2
        goTo(window.from - half, window.to + half)
    }

    override fun shift(direction: Int) {
        val window = window()
        val by = window.span / 2 * direction
        goTo(window.from + by, window.to + by)
    }

    /** To a fixed range of this length, but not further into the future than it was. */
    private fun goTo(from: Long, to: Long) {
        val over = (to - maxOf(clock(), window().to)).coerceAtLeast(0)
        pickedRange = TimeRange("${from - over}", "${to - over}")
        refresh()
    }

    override fun setRefresh(interval: String?) {
        pickedRefresh = interval.orEmpty()
        publish()
    }

    // What is open

    override fun setAnnotations(name: String, isOn: Boolean) {
        switches.update { it + (name to isOn) }
        publish()
    }

    override fun setCollapsed(row: String, isCollapsed: Boolean) = _state.update { it.copy(collapsed = it.collapsed + (row to isCollapsed)) }

    override fun setAllCollapsed(isCollapsed: Boolean) = _state.update { state ->
        state.copy(collapsed = state.collapsed + state.layout?.rowIds().orEmpty().associateWith { isCollapsed })
    }

    private fun Placed.rowIds(): List<String> = when (this) {
        is Placed.Rows -> rows.flatMap { listOf(it.id) + it.content.rowIds() }
        is Placed.Tabs -> tabs.flatMap { it.content.rowIds() }
        else -> emptyList()
    }

    override fun selectTab(group: String, tab: String) {
        _state.update { it.copy(selectedTabs = it.selectedTabs + (group to tab)) }
        announce()
    }

    override fun openPanel(id: String?) {
        wantedPanel = null
        _state.update { it.copy(openPanel = id) }
        announce()
    }

    // Panels

    override fun panel(id: String): StateFlow<PanelState> = livePanel(id).state

    override fun setPanelWidth(id: String, widthPx: Int) = livePanel(id).setWidth(widthPx)

    private fun livePanel(id: String) = panels.getOrPut(id) { LivePanel(id) }

    private inner class LivePanel(private val id: String) {
        val state = MutableStateFlow(PanelState(alertState = alertOf(id)))
        private val width = MutableStateFlow<Int?>(null)
        private val attempt = MutableStateFlow(0)

        /** The width of the last query, and so the number of points in the data. */
        private var askedWidth: Int? = null
        private var shown: Loaded? = null

        /** The data on show and the one before it, so that going back is instant. */
        private val kept = ArrayDeque<Loaded>()
        private var isUsed = false

        private val job = scope.launch {
            combine(whileUsed(state.subscriptionCount.map { it > 0 }) { if (state.value.isLoading) PASSING_MS else GRACE_MS }, env, width, attempt) { isUsed, env, _, _ -> if (isUsed) ask(env) else null }
                .distinctUntilChanged { a, b -> a?.request == b?.request && a?.isWaiting == b?.isWaiting }
                .collectLatest(::answer)
        }

        fun close() {
            job.cancel()
            setLoading(false)
        }

        fun setWidth(px: Int) {
            if (px > 0) width.value = px
        }

        fun loadAgain() = attempt.update { it + 1 }

        private fun ask(env: Env?): Ask? {
            env ?: return null
            val placed = env.panels[id] ?: env.dashboard.panels[id]?.let { PlacedPanel(id, it) } ?: return null
            // The value a panel is repeated for is its own.
            val used = env.references.of(placed.panel) - placed.scoped.keys
            val values = env.variables.filter { it.name in used }.map { listOf(it.name, it.choice, it.options.takeIf { _ -> it.choice.isAll }, it.filters) }
            // Some queries only run for certain values.
            val queries = placed.panel.queries.map { it.refId }
            val request = Request(env.version, env.moment, env.range, env.zone, placed.scoped, queries, values, queryWidth(placed), attempt.value)
            return Ask(placed, env, request, !env.isReady || used.any { it in env.busy })
        }

        /** Stays as it was asked for until the number of points would be a very different one. */
        private fun queryWidth(placed: PlacedPanel): Int {
            if (placed.panel.queryOptions.maxDataPoints != null) return 0
            val asked = askedWidth
            val now = width.value ?: return asked ?: USUAL_WIDTH
            if (asked == null) return now
            return if (maxOf(now, asked) > 1.5 * minOf(now, asked)) now else asked
        }

        private suspend fun answer(ask: Ask?) {
            isUsed = ask != null
            when {
                ask == null -> {
                    kept.retainAll { it === shown }
                    setLoading(false)
                }
                ask.isWaiting -> setLoading(true)
                else -> (kept.firstOrNull { it.request == ask.request }?.also(::show) ?: load(ask))?.let { follow(it) }
            }
        }

        /** Shows newer data as it comes in, until the panel is asked for something else or nobody looks at it. */
        private suspend fun follow(first: Loaded) = try {
            first.updates?.collect { next -> show(next()) }
            Unit
        } catch (_: UnauthorizedException) {
            expire()
        } catch (_: Exception) {
            // What came in so far stays.
            currentCoroutineContext().ensureActive()
        }

        private suspend fun load(ask: Ask): Loaded? {
            // One that has just left the screen may not come back.
            if (state.subscriptionCount.value == 0) {
                setLoading(false)
                state.subscriptionCount.first { it > 0 }
            }
            setLoading(true)
            // The screen says how wide a panel is right after it was first drawn.
            if (width.value == null && ask.request.width == USUAL_WIDTH) delay(WIDTH_WAIT_MS)
            if (ask.request.width > 0) askedWidth = ask.request.width
            var loaded = try {
                query(ask)
            } catch (_: UnauthorizedException) {
                setLoading(false)
                expire()
                return null
            }
            // A stream that is silent for a moment isn't empty yet.
            val updates = loaded.updates?.takeIf { loaded.isEmpty && shown == null }
            if (updates != null) loaded = withTimeoutOrNull(FIRST_ROWS_MS) { updates.map { it() }.first { !it.isEmpty } } ?: loaded
            show(loaded)
            return loaded
        }

        private val Loaded.isEmpty get() = problem == null && frames.all { it.rows == 0 }

        private suspend fun query(ask: Ask): Loaded {
            val panel = ask.placed.panel
            val env = ask.env
            val interpolator = env.interpolator.with(ask.placed.scoped)
            var reused: Pair<LivePanel, Loaded>? = null
            var updates: Flow<suspend () -> Loaded>? = null
            val context = QueryContext(
                env.dashboard, env.range, env.moment.now, env.zone, interpolator, env.adHocFilters, width.value ?: USUAL_WIDTH,
            ) { panelId, transformed ->
                withContext(mainThread) { other(ask, panelId)?.let { panel -> panel.current()?.let { panel to it } } }?.let {
                    reused = it
                    if (transformed) it.second.frames else it.second.raw
                }
            }
            suspend fun prepare(result: QueryResult): Loaded = withContext(background) {
                val wanted = panel.transformations.filter { !it.isDisabled && it.topic == null }
                val gazetteers = gazetteersFor(wanted).mapNotNull { path -> source.gazetteer(path)?.let { path to it } }.toMap()
                val (frames, missing) = transform(
                    result.frames, wanted, TransformEnv(interpolator, env.zone, result.window.from, result.window.to, gazetteers),
                )
                Loaded(
                    ask.request, result.frames, frames, result.window, result.error ?: reused?.second?.problem, clock(),
                    missing, result.notices, result.annotations, updates,
                )
            }
            return try {
                if (panel.queries.isEmpty() || panel.type in WITHOUT_DATA) return Loaded(ask.request, emptyList(), emptyList(), env.window, null, clock())
                val result = withContext(background) { source.query(panel, context) }
                val streaming = reused?.takeIf { it.second.updates != null }?.first
                updates = when {
                    result.updates != null -> result.updates.map { newer -> suspend { prepare(newer) } }
                    // The data of a panel that streams goes on here too. Collecting its state counts as looking at it.
                    streaming != null -> streaming.state.map { it.loadedAt }.distinctUntilChanged().drop(1).conflate().map { suspend { query(ask) } }
                    else -> null
                }
                prepare(result)
            } catch (e: UnauthorizedException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val problem = if (e is IOException) QueryProblem.Offline else QueryProblem.Failed(e.message ?: e.javaClass.simpleName)
                Loaded(ask.request, emptyList(), emptyList(), env.window, problem, clock())
            } catch (_: OutOfMemoryError) {
                // Transformations can make much more of the data than there was.
                Loaded(ask.request, emptyList(), emptyList(), env.window, QueryProblem.Failed(TOO_MUCH_DATA), clock())
            }
        }

        private fun show(loaded: Loaded) {
            kept.removeAll { it.request == loaded.request }
            if (loaded.problem == null) kept += loaded
            while (kept.size > 2) kept.removeFirst()
            val before = shown
            shown = loaded
            // Old data with a warning says more than none, as long as it's an answer to the same question.
            val isLost = loaded.problem != null && loaded.frames.isEmpty() && before != null && loaded.request.isSameExceptForTime(before.request)
            state.update {
                if (isLost) it.copy(problem = loaded.problem, isLoading = false)
                else it.copy(
                    loaded.frames, loaded.window, false, loaded.problem, loaded.missing, loaded.notices,
                    loadedAt = loaded.at, annotations = loaded.annotations, isStreaming = loaded.updates != null,
                )
            }
            loadingDone()
        }

        private fun setLoading(isLoading: Boolean) {
            state.update { it.copy(isLoading = isLoading) }
            if (isLoading) {
                if (loadingPanels.add(id)) updateLoading()
            } else {
                loadingDone()
            }
        }

        private fun loadingDone() {
            if (loadingPanels.remove(id)) updateLoading()
        }

        fun release() {
            if (isUsed || state.subscriptionCount.value > 0) return
            shown = null
            kept.clear()
            state.update { PanelState(alertState = it.alertState) }
        }

        fun setAlert() = state.update { it.copy(alertState = alertOf(id)) }

        val isOffline: Boolean get() = state.value.problem == QueryProblem.Offline

        /** The data for how things are now. Asking for it counts as looking at the panel. */
        suspend fun current(): Loaded? {
            state.first { !it.isLoading && shown != null && shown?.request == ask(env.value)?.request }
            return shown
        }
    }

    private fun alertOf(id: String) = alerts[(placed[id]?.panel ?: dashboard?.panels?.get(id))?.id]

    /** The panel whose data [ask] reuses. */
    private fun other(ask: Ask, panelId: Int): LivePanel? {
        val same = ask.env.panels.values.filter { it.panel.id == panelId }
        val target = same.firstOrNull { it.scoped == ask.placed.scoped } ?: same.firstOrNull()
        val panel = target?.panel ?: ask.env.dashboard.panels.values.firstOrNull { it.id == panelId } ?: return null
        // Two panels that wait for each other would do so forever.
        if (ask.env.references.leadsTo(panel, ask.placed.panel)) return null
        return livePanel(target?.id ?: panel.key)
    }

    private fun updateLoading() {
        _state.update { it.copy(isLoading = isLoadingDashboard || loadingPanels.isNotEmpty()) }
        finishedAt.value = if (loadingPanels.isEmpty()) clock() else null
    }

    // Annotations and alerts

    private suspend fun watchAnnotations(isShown: Flow<Boolean>) {
        var lastMoment: Moment? = null
        var last: List<Any?>? = null
        combine(isShown, env, switches) { shown, env, switches ->
            if (!shown || env == null || !env.isReady || env.busy.isNotEmpty()) return@combine null
            Triple(listOf(env.version, env.moment, env.range, env.zone, env.variables.map { it.choice }, switches), env, switches)
        }.distinctUntilChangedBy { it?.first }.collectLatest { now ->
            val (key, env, switches) = now ?: return@collectLatest
            if (last == key) return@collectLatest
            if (lastMoment != env.moment) {
                quietly { source.alertStates(uid) }?.let {
                    alerts = it
                    panels.values.forEach(LivePanel::setAlert)
                }
                lastMoment = env.moment
            }
            val context = QueryContext(env.dashboard, env.range, env.moment.now, env.zone, env.interpolator, env.adHocFilters)
            quietly { source.annotations(context, switches) }?.let { found -> _state.update { it.copy(annotations = found) } }
            last = key
        }
    }

    /** For what the dashboard can do without. */
    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        withContext(background) { block() }
    } catch (_: UnauthorizedException) {
        expire()
        null
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    // Session and network

    private fun expire() {
        if (isExpired) return
        isExpired = true
        onSessionExpired()
    }

    /** The user is signed in again. */
    fun resume() {
        if (!isExpired) return
        isExpired = false
        if (!isFresh) return load()
        refresh()
        startAgain()
    }

    private fun startAgain() = work.toList().forEach { startWork(VariableWork(it.key, it.affects, it.run)) }

    /** The phone has a connection again. */
    fun retryOffline() {
        when {
            state.value.problem is DashboardProblem.Offline -> load()
            panels.values.any { it.isOffline } -> refresh()
        }
    }

    /** The queries of a panel in Explore; null when it has none. */
    suspend fun explorePath(target: PlacedPanel, orgId: Long): String? {
        val env = env.value ?: return null
        val panel = generateSequence(target.panel) { env.references.reusedBy(it).firstOrNull() }.take(5).last()
        val interpolator = env.interpolator.with(target.scoped)
        val sources = quietly { source.dataSources() } ?: DataSources(emptyList())
        val queries = panel.queries.filter { !it.isHidden && panel.sourceOf(it)?.uid != DataSources.DASHBOARD }.map { query ->
            val ref = panel.sourceOf(query)
            val found = sources.resolve(ref, interpolator)
            val from = JSONObject().put("type", found?.type ?: ref?.type).put("uid", found?.uid ?: ref?.uid?.let { interpolator.replace(it) })
            source.filledIn(query, panel.queries, found, interpolator, env.adHocFilters[found?.uid].orEmpty()).put("refId", query.refId).put("datasource", from)
        }
        val used = queries.map { it.getJSONObject("datasource").optString("uid") }.filter { it != DataSources.EXPRESSION }.distinct()
        if (queries.isEmpty()) return null
        return explorePath(orgId, used.singleOrNull() ?: DataSources.MIXED, JSONArray(queries), range.from, range.to)
    }

    private companion object {
        val DEFAULT_RANGE = TimeRange("now-6h", "now")
        const val ALL = "*"

        /** These don't show data. Queries that were left in them aren't run. */
        val WITHOUT_DATA = setOf("text", "dashlist", "alertlist", "annolist", "news")
        const val TIMED = "*time"

        /** How long a panel off the screen, or the app in the background, still counts as in use. */
        const val GRACE_MS = 5_000L

        /** The same for a panel that is still loading. Those that only fly by would keep the ones on the screen waiting. */
        const val PASSING_MS = 1_500L
        const val WIDTH_WAIT_MS = 100L
        const val USUAL_WIDTH = 800
        const val KEPT_MS = 5 * 60_000L

        /** After being out of sight for this long, a dashboard loads again. */
        const val LONG_ABSENCE_MS = 5 * 60_000L

        /** How long the first rows of a stream may take before the panel says that there are none. */
        const val FIRST_ROWS_MS = 3_000L
        const val MAX_ZOOMS = 20
        const val MAX_AMOUNT = 100_000

        /** "30s" in ms. Null for "", "auto", "live" and anything else that isn't a time. */
        fun millisOf(interval: String): Long? = intervalMs(interval)?.takeIf { it > 0 }?.coerceAtLeast(1000)
    }
}
