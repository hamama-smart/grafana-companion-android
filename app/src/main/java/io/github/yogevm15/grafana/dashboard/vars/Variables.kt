package io.github.yogevm15.grafana.dashboard.vars

import android.content.res.Resources
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Layout
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.util.TimeRange
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.regex.PatternSyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A variable with what it stands for now. */
data class VariableState(
    val variable: Variable,
    /** What can be picked, with "All" first when the variable has it. */
    val options: List<Option> = emptyList(),
    val choice: Choice = Choice(),
    val isLoading: Boolean = false,
    /** Why [options] could not be loaded, in the data source's words. For the user, better [problemText]. */
    val problem: String? = null,
    /** For ad hoc filters. */
    val filters: List<AdHocFilter> = emptyList(),
    /** Set with [problem] when the app has words of its own for it. */
    val cause: VariableProblem? = null,
    /** Only shown in its row or tab. It works everywhere, though. */
    val isLocal: Boolean = false,
) {
    val name: String get() = variable.name
}

sealed interface VariableProblem {
    data object Offline : VariableProblem
    data object NotAllowed : VariableProblem
    data class DataSourceMissing(val name: String) : VariableProblem

    /** This kind of data source only gives values to Grafana's web page. */
    data class NotSupported(val dataSource: String) : VariableProblem
}

/** Why there are no options, in the user's language where possible. */
fun VariableState.problemText(resources: Resources): String? = when (val c = cause) {
    null -> problem
    VariableProblem.Offline -> resources.getString(R.string.dash_vars_offline)
    VariableProblem.NotAllowed -> resources.getString(R.string.dash_vars_not_allowed)
    is VariableProblem.DataSourceMissing -> if (c.name.isEmpty()) resources.getString(R.string.dash_vars_no_source) else resources.getString(R.string.dash_vars_source_missing, c.name)
    is VariableProblem.NotSupported -> resources.getString(R.string.dash_vars_not_supported, c.dataSource)
}

private class MissingSourceException(val name: String) : Exception("Data source $name was not found")

/**
 * Loads the dashboard's variables, in the order they depend on each other, and keeps what is picked.
 *
 * Several calls may run at once. Each takes over the variables it has to load from those before it, so an old
 * answer never replaces a newer one, and what a cancelled call left undone is done by the next.
 */
class Variables(
    private val dashboard: Dashboard,
    private val rest: GrafanaRest,
    private val dataSources: suspend () -> DataSources,
    /** Values from the address, by name without "var-". They win over what was saved. */
    initial: Map<String, List<String>> = emptyMap(),
) {
    /** One attempt to load a variable. */
    private class Attempt {
        val done = CompletableDeferred<Unit>()
        var job: Job? = null
    }

    private val queries = VariableQueries(rest)
    private val variables: Map<String, Variable>
    private val dependencies: Map<String, Set<String>>
    private val _state: MutableStateFlow<List<VariableState>>

    /** Guards what follows. */
    private val lock = Any()
    private val attempts = HashMap<String, Attempt>()

    /** Those to look at again, also after a call that was cancelled. */
    private val unsettled = HashSet<String>()

    /** Of these, the ones to load whether or not what they depend on has changed. */
    private val due = HashSet<String>()

    /** The values of its dependencies each was last loaded with. */
    private val loadedWith = HashMap<String, List<Any?>>()

    /** With a value from the address, which counts even when it's not one of the options. */
    private val fromAddress = HashSet<String>()
    private var sources: DataSources? = null
    private val sourcesTurn = Mutex()
    private var isSourcesOld = true
    private var moment = momentOf(dashboard.time, Instant.now(), ZoneId.systemDefault())

    init {
        val shared = dashboard.variables.mapTo(HashSet()) { it.name }
        val all = (dashboard.variables + dashboard.layout.localVariables()).distinctBy { it.name }
        variables = all.associateBy { it.name }
        dependencies = withoutCircles(all.associate { it.name to it.references().intersect(variables.keys) })
        _state = MutableStateFlow(
            all.map { v ->
                val picked = initial[v.name]?.let { v.fromAddress(it) }
                if (picked != null) fromAddress += v.name
                VariableState(
                    v, options = v.savedOptions(), choice = picked ?: v.startingChoice(), isLocal = v.name !in shared,
                    filters = (v as? Variable.AdHoc)?.let { a -> initial[v.name]?.mapNotNull(::parseFilter) ?: a.filters }.orEmpty(),
                )
            },
        )
    }

    /** In the dashboard's order, also those that are hidden, and then those of single rows and tabs. */
    val state: StateFlow<List<VariableState>> = _state.asStateFlow()

    /** Loads the options, all of them or only those that depend on the time ([onlyTimeDependent]). A failure is kept in the variable's state. */
    suspend fun load(range: TimeRange, now: Instant, zone: ZoneId, onlyTimeDependent: Boolean = false) {
        val at = momentOf(range, now, zone)
        if (!onlyTimeDependent) synchronized(lock) { isSourcesOld = true }
        val stale = variables.values.filter { !onlyTimeDependent || it is Variable.Query && it.refresh == Variable.Refresh.ON_TIME_CHANGE }.map { it.name }
        // An automatic interval is only worked out when it's used, but then others may depend on it.
        val intervals = if (onlyTimeDependent) variables.values.filter { it is Variable.Interval && it.auto }.map { it.name } else emptyList()
        run(stale, (stale + intervals).flatMapTo(LinkedHashSet()) { dependentOn(it) }, at)
    }

    /** Picks a value and loads the variables that depend on it. */
    suspend fun pick(name: String, choice: Choice, range: TimeRange, now: Instant, zone: ZoneId) {
        val variable = variables[name] ?: return
        synchronized(lock) {
            fromAddress -= name
            change(name) { s ->
                val named = Choice(choice.options.map { o -> s.options.firstOrNull { it.value == o.value } ?: o }, choice.isAll)
                val tidy = variable.tidy(named)
                s.copy(choice = if (variable is Variable.Listed && tidy.options.isEmpty()) variable.settle(tidy, s.options) else tidy)
            }
        }
        run(emptyList(), dependentOn(name) - name, momentOf(range, now, zone))
    }

    suspend fun setFilters(name: String, filters: List<AdHocFilter>, range: TimeRange, now: Instant, zone: ZoneId) {
        change(name) { it.copy(filters = filters) }
        run(emptyList(), dependentOn(name) - name, momentOf(range, now, zone))
    }

    /** Names and values to offer for a filter of an ad hoc variable. */
    suspend fun filterKeys(name: String): List<Option> {
        val used = _state.value.firstOrNull { it.name == name }?.filters.orEmpty().filter { it.isComplete }
        return suggest(name) { ds, vars, at -> queries.keys(ds, vars.fill(used + baseFilters(name)), at) }.filter { o -> used.none { it.key == o.value } }
    }

    suspend fun filterValues(name: String, key: String): List<Option> {
        val others = _state.value.firstOrNull { it.name == name }?.filters.orEmpty().filter { it.isComplete && it.key != key }
        return suggest(name) { ds, vars, at -> queries.values(ds, key, vars.fill(others + baseFilters(name)), at) }
    }

    /** Knows the variables as they are now, and Grafana's own such as `__from`, `__range` and `__dashboard`. */
    fun interpolator(range: TimeRange, now: Instant, zone: ZoneId): Interpolator = interpolator(momentOf(range, now, zone))

    private fun momentOf(range: TimeRange, now: Instant, zone: ZoneId) = Moment(range, now, zone, dashboard.weekStart)

    /** The filters of ad hoc variables, by the UID of their data source. Known once [load] has run. */
    fun adHocFilters(): Map<String, List<AdHocFilter>> {
        val (known, at) = synchronized(lock) { sources to moment }
        val vars = interpolator(at)
        val all = _state.value.mapNotNull { s ->
            val variable = s.variable as? Variable.AdHoc ?: return@mapNotNull null
            val uid = known?.resolve(variable.dataSource, vars)?.uid ?: return@mapNotNull null
            uid to vars.fill((variable.baseFilters + s.filters).filter { it.isComplete })
        }
        return all.groupBy({ it.first }, { it.second }).mapValues { (_, lists) -> lists.flatten().distinct() }.filterValues { it.isNotEmpty() }
    }

    /** What is picked, as in the address: "var-name" to its values. */
    fun toParameters(): List<Pair<String, String>> = _state.value.flatMap(::parametersOf)

    /** [name] and all variables that depend on it, directly or not: what may change when it does. */
    fun dependentOn(name: String): Set<String> {
        val found = linkedSetOf(name)
        do {
            val more = dependencies.filter { (other, needs) -> other !in found && needs.any { it in found } }.keys
        } while (found.addAll(more))
        return found
    }

    private fun interpolator(at: Moment) = VariableInterpolator(_state.value, dashboard, rest.session.user, rest.namespace, at)

    private fun change(name: String, how: (VariableState) -> VariableState) = _state.update { all -> all.map { if (it.name == name) how(it) else it } }

    /** Loads [names]. Those that aren't [stale] only if what they depend on has changed by then. */
    private suspend fun run(stale: Collection<String>, names: Set<String>, at: Moment) {
        val mine = LinkedHashMap<String, Attempt>()
        synchronized(lock) {
            moment = at
            due += stale
            unsettled += names
            for (name in variables.keys) {
                if (name !in names && (name !in unsettled || name in attempts)) continue
                attempts.remove(name)?.let { it.job?.cancel(); it.done.complete(Unit) }
                mine[name] = Attempt().also { attempts[name] = it }
            }
        }
        if (mine.isEmpty()) return
        _state.update { all -> all.map { if (it.name in mine && it.variable.asksForValues()) it.copy(isLoading = true) else it } }
        try {
            coroutineScope {
                for ((name, attempt) in mine) {
                    val job = launch(start = CoroutineStart.LAZY) { loadOne(name, attempt, at) }
                    val isCurrent = synchronized(lock) { (attempts[name] === attempt).also { if (it) attempt.job = job } }
                    if (isCurrent) job.start() else job.cancel()
                }
            }
        } finally {
            mine.forEach { (name, attempt) -> end(name, attempt) }
        }
        // Another call may have taken some over. The caller wants them all.
        settled(mine.keys)
    }

    private fun end(name: String, attempt: Attempt) {
        synchronized(lock) {
            if (attempts[name] === attempt) {
                attempts -= name
                if (_state.value.any { it.name == name && it.isLoading }) change(name) { it.copy(isLoading = false) }
            }
        }
        attempt.done.complete(Unit)
    }

    /** Waits until none of [names] is being loaded. */
    private suspend fun settled(names: Collection<String>) {
        while (true) (synchronized(lock) { names.firstNotNullOfOrNull { attempts[it] } } ?: return).done.await()
    }

    private suspend fun loadOne(name: String, attempt: Attempt, at: Moment) {
        try {
            val variable = variables.getValue(name)
            val needs = dependencies.getValue(name)
            settled(needs)
            val vars = interpolator(at)
            val used = needs.map(vars::valueOf)
            synchronized(lock) {
                if (name !in due && loadedWith[name] == used) {
                    if (attempts[name] === attempt) unsettled -= name
                    return
                }
            }
            val change = withContext(Dispatchers.Default) { loaded(variable, vars, at) }
            synchronized(lock) {
                if (attempts[name] !== attempt) return
                due -= name
                unsettled -= name
                if (change.isAnswer) loadedWith[name] = used else loadedWith -= name
                val keep = change.isAnswer && fromAddress.remove(name)
                change(name) { change.on(it, keep) }
            }
        } finally {
            end(name, attempt)
        }
    }

    /** What came out of loading a variable: options or a problem, or neither when it has none. */
    private class Loaded(val options: List<Option>? = null, val problem: String? = null, val cause: VariableProblem? = null) {
        val isAnswer get() = problem == null

        fun on(state: VariableState, keepUnknown: Boolean): VariableState {
            val variable = state.variable
            val done = state.copy(isLoading = false, problem = problem, cause = cause)
            return when {
                // "All" needs no list. With nothing picked, queries would ask for things without a name.
                problem != null && variable is Variable.Listed && variable.includeAll && state.choice.options.isEmpty() ->
                    done.copy(choice = Choice(listOf(ALL_OPTION), true))
                options == null -> done
                variable is Variable.Listed -> done.copy(options = variable.withAll(options), choice = variable.settle(state.choice, options, keepUnknown))
                else -> done.copy(options = options)
            }
        }
    }

    private suspend fun loaded(variable: Variable, vars: VariableInterpolator, at: Moment): Loaded = try {
        when (variable) {
            is Variable.Query -> {
                val saved = variable.options.filter { it.value != Choice.ALL }
                if (variable.refresh == Variable.Refresh.NEVER && saved.isNotEmpty()) Loaded(saved) else Loaded(query(variable, vars, at))
            }
            is Variable.Custom -> if (variable.isJson) {
                parseCustomJson(variable.query)?.let { Loaded(it) } ?: Loaded(problem = "The values must be a JSON array of objects")
            } else {
                Loaded(parseCustom(vars.replace(variable.query)))
            }
            is Variable.DataSource -> {
                val regex = variable.regex?.takeIf { it.isNotEmpty() }?.let { JsRegex.parse(vars.replace(it, format = "regex")) }
                val type = RENAMED_PLUGINS[variable.pluginId] ?: variable.pluginId
                // Whichever is the default, for dashboards that were saved with it.
                val takesDefault = variable.current.values.singleOrNull() == DEFAULT.value && regex?.matches(DEFAULT.value) != false
                Loaded(
                    sources().all.filter { it.uid.isNotEmpty() && (RENAMED_PLUGINS[it.type] ?: it.type) == type && regex?.matches(it.name) != false }
                        .sortedBy { it.name.lowercase() }.flatMap { listOfNotNull(Option(it.name, it.uid), DEFAULT.takeIf { _ -> takesDefault && it.isDefault }) },
                )
            }
            is Variable.GroupBy -> {
                val ds = sources().resolve(variable.dataSource, vars) ?: throw MissingSourceException(variable.dataSource?.uid.orEmpty())
                Loaded(queries.keys(ds, emptyList(), at).ifEmpty { variable.options })
            }
            is Variable.AdHoc -> Loaded().also { sources() }
            else -> Loaded()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: UnauthorizedException) {
        throw e
    } catch (e: Exception) {
        val cause = when {
            e is IOException -> VariableProblem.Offline
            e is MissingSourceException -> VariableProblem.DataSourceMissing(e.name)
            e is NotSupportedException -> VariableProblem.NotSupported(e.dataSource)
            e is HttpStatusException && e.code == 403 -> VariableProblem.NotAllowed
            else -> null
        }
        val text = if (e is PatternSyntaxException) "Not a valid regular expression: ${e.pattern}" else e.message
        Loaded(problem = text ?: "The values can't be loaded", cause = cause)
    }

    private suspend fun query(variable: Variable.Query, vars: VariableInterpolator, at: Moment): List<Option> {
        val regex = variable.regex?.takeIf { it.isNotEmpty() }?.let { JsRegex.parse(vars.replace(it, format = "regex")) }
        if (variable.query.length() == 0) return optionsOf(emptyList(), variable, regex)
        val all = sources()
        var failure: Exception? = null
        val answers = severalSources(variable.dataSource, vars).mapNotNull { ref ->
            try {
                val ds = all.resolve(ref, vars) ?: throw MissingSourceException(ref?.uid?.let { vars.replace(it) } ?: ref?.type.orEmpty())
                queries.find(variable.name, variable.query, ds, vars, at)
            } catch (e: UnauthorizedException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
                null
            }
        }
        // Of several data sources, those that work are enough.
        if (answers.isEmpty()) failure?.let { throw it }
        return optionsOf(answers.flatten(), variable, regex)
    }

    /** A data source variable may stand for several at once. */
    private fun severalSources(ref: DataSourceRef?, vars: VariableInterpolator): List<DataSourceRef?> {
        val name = ref?.uid?.let { VARIABLE.matchEntire(it) }?.variableName() ?: return listOf(ref)
        val picked = vars.valueOf(name) as? List<*> ?: return listOf(ref)
        return if (picked.size < 2) listOf(ref) else picked.map { DataSourceRef(ref.type, it.toString()) }
    }

    /** Asked for once by each full [load]. */
    private suspend fun sources(): DataSources = sourcesTurn.withLock {
        synchronized(lock) { sources.takeIf { !isSourcesOld } } ?: dataSources().also { synchronized(lock) { sources = it; isSourcesOld = false } }
    }

    private suspend fun suggest(name: String, ask: suspend (DataSourceInfo, Interpolator, Moment) -> List<Option>): List<Option> {
        val ref = when (val v = variables[name]) {
            is Variable.AdHoc -> v.dataSource
            is Variable.GroupBy -> v.dataSource
            else -> return emptyList()
        }
        val at = synchronized(lock) { moment }
        val vars = interpolator(at)
        return try {
            val ds = sources().resolve(ref, vars) ?: throw MissingSourceException(ref?.uid.orEmpty())
            withContext(Dispatchers.Default) { ask(ds, vars, at) }.also { change(name) { it.copy(problem = null, cause = null) } }
        } catch (e: UnauthorizedException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Names and values can still be typed in, so this must not end anything.
            change(name) { it.copy(problem = e.message, cause = if (e is IOException) VariableProblem.Offline else null) }
            emptyList()
        }
    }

    private fun baseFilters(name: String) = (variables[name] as? Variable.AdHoc)?.baseFilters.orEmpty().filter { it.isComplete }

    private companion object {
        val DEFAULT = Option("default", "default")
        val RENAMED_PLUGINS = mapOf(
            "postgres" to "grafana-postgresql-datasource", "testdata" to "grafana-testdata-datasource",
            "pyroscope" to "grafana-pyroscope-datasource", "phlare" to "grafana-pyroscope-datasource",
        )
    }
}

private val AdHocFilter.isComplete get() = key.isNotEmpty() && operator.isNotEmpty() && (value.isNotEmpty() || values.any { it.isNotEmpty() })

private fun Interpolator.fill(filters: List<AdHocFilter>) = filters.map { f -> f.copy(value = replace(f.value), values = f.values.map { replace(it) }) }

private fun Variable.asksForValues() = this is Variable.Query || this is Variable.GroupBy

private fun Variable.Listed.withAll(options: List<Option>) = options.filter { it.value != Choice.ALL }.let { if (includeAll) listOf(ALL_OPTION) + it else it }

private fun Variable.savedOptions(): List<Option> = when (this) {
    is Variable.Listed -> if (options.isEmpty()) emptyList() else withAll(options)
    is Variable.Interval -> (if (auto) listOf(Option("Auto", AUTO)) else emptyList()) + parseIntervals(query).map { Option(it, it) }
    is Variable.GroupBy -> options
    is Variable.Switch -> listOf(Option(enabledValue, enabledValue), Option(disabledValue, disabledValue))
    else -> emptyList()
}

private fun Variable.startingChoice(): Choice = when (this) {
    is Variable.Interval -> interval(current.values.firstOrNull()?.takeIf { it.startsWith(AUTO) || it in parseIntervals(query) }.orEmpty())
    is Variable.Switch -> if (current.options.isEmpty()) Choice.of(disabledValue) else current
    else -> tidy(current)
}

private fun Variable.Interval.interval(value: String): Choice = when {
    value.startsWith(AUTO) -> if (auto) Choice(listOf(Option("Auto", AUTO))) else Choice.of(parseIntervals(query).first())
    value.isEmpty() -> Choice.of(parseIntervals(query).first())
    else -> Choice.of(value)
}

/** Reads the values of an address; null when they say nothing. */
private fun Variable.fromAddress(values: List<String>): Choice? = when (this) {
    is Variable.Listed -> when {
        values.isEmpty() -> null
        includeAll && (values[0] == "All" || values[0] == allValue) || Choice.ALL in values -> tidy(Choice(listOf(ALL_OPTION), true))
        else -> tidy(Choice(values.map { v -> options.firstOrNull { it.value == v } ?: Option(v, v) }))
    }
    is Variable.Interval -> values.firstOrNull()?.takeIf { it.isNotEmpty() }?.let(::interval)
    is Variable.Switch -> values.firstOrNull()?.takeIf { it == enabledValue || it == disabledValue }?.let { Choice.of(it) }
    is Variable.Text -> values.firstOrNull()?.let { Choice.of(it) }
    is Variable.GroupBy -> Choice(
        values.filter { it.isNotEmpty() }.map { v ->
            val (value, text) = v.split(',').let { it[0] to (it.getOrNull(1) ?: it[0]) }
            Option(text.replace("__gfc__", ","), value.replace("__gfc__", ","))
        },
    )
    is Variable.Constant, is Variable.AdHoc -> null
}

private fun Variable.references(): Set<String> = when (this) {
    is Variable.Query -> referencedVariables(query) + referencedVariables(listOf(regex, dataSource?.uid, allValue))
    is Variable.Custom -> referencedVariables(listOf(query, allValue))
    is Variable.DataSource -> referencedVariables(listOf(regex, allValue))
    is Variable.AdHoc -> referencedVariables(dataSource?.uid.orEmpty())
    is Variable.GroupBy -> referencedVariables(dataSource?.uid.orEmpty())
    else -> emptySet()
}

/** Leaves out what would make variables wait for each other forever. */
private fun withoutCircles(needs: Map<String, Set<String>>): Map<String, Set<String>> {
    val kept = LinkedHashMap<String, Set<String>>()
    val open = HashSet<String>()
    fun visit(name: String) {
        if (name in kept) return
        open += name
        kept[name] = needs.getValue(name).filterTo(LinkedHashSet()) { if (it in open) false else { visit(it); true } }
        open -= name
    }
    needs.keys.forEach(::visit)
    return kept
}

private fun Layout.localVariables(): List<Variable> = when (this) {
    is Layout.Rows -> rows.flatMap { it.variables + it.layout.localVariables() }
    is Layout.Tabs -> tabs.flatMap { it.variables + it.layout.localVariables() }
    else -> emptyList()
}
