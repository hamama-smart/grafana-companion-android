package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.QueryAnswers
import io.github.yogevm15.grafana.dashboard.frame.QueryNotice
import io.github.yogevm15.grafana.dashboard.frame.earlier
import io.github.yogevm15.grafana.dashboard.model.AnnotationQuery
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.PrometheusDialect.isOf
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.Moment
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.intervalMs
import io.github.yogevm15.grafana.dashboard.vars.intervalText
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A start and an end in epoch ms. */
data class TimeWindow(val from: Long, val to: Long) {
    val span: Long get() = to - from
}

/** What a query depends on, besides the panel. */
class QueryContext(
    val dashboard: Dashboard,
    /** As picked, such as "now-6h" to "now". */
    val range: TimeRange,
    val now: Instant,
    val zone: ZoneId,
    /** Knows the dashboard's variables, and those of a repeated panel. */
    val interpolator: Interpolator,
    /** Filters to add to queries, by the UID of their data source. */
    val adHocFilters: Map<String, List<io.github.yogevm15.grafana.dashboard.model.AdHocFilter>> = emptyMap(),
    /** How wide the panel is, for the number of points to ask for. */
    val widthPx: Int = 800,
    /** The data of another panel, for those that reuse it. */
    val otherPanel: suspend (panelId: Int, transformed: Boolean) -> List<Frame>? = { _, _ -> null },
) {
    internal fun withoutFilters() = QueryContext(dashboard, range, now, zone, interpolator, emptyMap(), widthPx, otherPanel)
}

/** What the queries of a panel gave, before transformations. */
class QueryResult(
    val frames: List<Frame>,
    /** After the panel's own time settings. */
    val window: TimeWindow,
    /** Why some or all of it is missing. */
    val error: QueryProblem? = null,
    val notices: List<QueryNotice> = emptyList(),
    val intervalMs: Long = 0,
    /** Annotations that came with the data, only for this panel. */
    val annotations: List<Annotation> = emptyList(),
    /**
     * Newer results for as long as it's collected, when the data keeps coming in; null when it's complete. Nothing is
     * asked of the server before that. Fails when the session has ended.
     */
    val updates: Flow<QueryResult>? = null,
)

sealed interface QueryProblem {
    /** The data source's own words. */
    data class Failed(val message: String, val refId: String? = null) : QueryProblem
    data class DataSourceMissing(val name: String) : QueryProblem

    /** It only runs inside Grafana's web page. */
    data class NeedsBrowser(val dataSource: String) : QueryProblem
    data class NotAllowed(val message: String) : QueryProblem
    data object Offline : QueryProblem
}

/** Something that happened at a time, shown on charts. */
class Annotation(
    val time: Long, /** Different from [time] for a period. */ val timeEnd: Long, val title: String?, val text: String, val tags: List<String>,
    /** As in the settings, for [io.github.yogevm15.grafana.dashboard.field.namedColor]. */
    val color: String?, val source: String, /** Alert states: "Alerting", "Normal"… */ val newState: String? = null, val panelId: Int? = null,
    /** Set when it isn't an event but one request behind the numbers of a chart. */
    val exemplar: Exemplar? = null,
)

/** Asks Grafana for the data of panels. Safe to use from many coroutines at once. */
class PanelQueryRunner internal constructor(
    private val rest: GrafanaRest, private val dataSources: suspend () -> DataSources, private val feeds: LiveFeeds,
    private val clock: () -> Long = System::currentTimeMillis, private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    /** With a connection to Grafana Live, data that keeps coming in is shown as it does. */
    constructor(rest: GrafanaRest, live: LiveClient? = null, dataSources: suspend () -> DataSources) : this(rest, dataSources, LiveFeeds(live))

    private val requests = Requests(rest)

    /** Ends all connections. */
    fun close() = feeds.close()

    /** Never throws for a failed query, but does when the session has ended ([io.github.yogevm15.grafana.data.UnauthorizedException]). */
    suspend fun run(panel: Panel, asked: QueryContext): QueryResult = withContext(work) {
        val options = panel.queryOptions
        val window = panelWindow(options, asked.range, asked.now, asked.zone, asked.interpolator, asked.dashboard.weekStart)
        if (panel.queries.isEmpty()) return@withContext QueryResult(emptyList(), window)
        val sources = try {
            dataSources()
        } catch (e: Exception) {
            return@withContext QueryResult(emptyList(), window, problemOf(e, ""))
        }
        val targets = targetsOf(panel, sources, asked.interpolator)

        val points = (options.maxDataPoints ?: asked.widthPx).coerceIn(1, 100_000)
        // Hidden queries count too: expressions work on them.
        val used = targets.filter { !it.isExpression }.map { it.source }.distinctBy { it?.name }
        // Filters are for panels of their own data source. A mixed one is another, even with queries for it.
        val context = if (used.size > 1) asked.withoutFilters() else asked
        val min = options.minInterval?.let { context.interpolator.replace(it) }?.takeIf { intervalMs(it) != null }
            ?: used.singleOrNull()?.let { Dialect.of(it).minInterval(it) }
        val interval = calculateInterval(window, points, min)
        // Grafana keeps as many rows as there are pixels, which is less than a minute of a quick stream on a phone.
        val step = Step(window, interval, points, options.maxDataPoints ?: (points * 4).coerceIn(1000, 5000))

        val shift = earlierBy(options, window, context.interpolator)
        val (parts, earlier) = coroutineScope {
            val now = async { runAll(targets, panel, context, step, isOwnTime = options.timeFrom != null || options.timeShift != null) }
            val before = if (shift == 0L) null else async {
                val compared = targets.filter { it.query.model.optBoolean("timeRangeCompare", true) && it.source?.name != DataSources.DASHBOARD }
                runAll(compared, panel, context, Step(TimeWindow(window.from - shift, window.to - shift), interval, points), isOwnTime = true)
            }
            now.await() to before?.await().orEmpty()
        }
        val before = earlier.flatMap { it.frames }.sortedBy { it.first }.map { it.second }
            .filter { it.meta.topic != ANNOTATIONS && !it.isExemplars }.map { it.earlier(shift) }
        fun result(window: TimeWindow, updates: Flow<QueryResult>? = null): QueryResult {
            // In the order of the queries, whichever answered first.
            val all = parts.flatMap { p -> p.frames + p.live.mapNotNull { (i, live) -> live.frame()?.let { i to it } } }
            val (exemplars, frames) = all.sortedBy { it.first }.map { it.second }.partition { it.isExemplars }
            val stopped = parts.flatMap { p -> p.live.mapNotNull { (i, live) -> live.feed.problem?.let { i to it } } }
            return QueryResult(
                frames = frames.filter { it.meta.topic != ANNOTATIONS } + before,
                window = window,
                error = ((parts + earlier).mapNotNull { it.problem } + stopped).minByOrNull { it.first }?.second,
                notices = frames.flatMap { it.meta.notices }.distinctBy { it.severity to it.text },
                intervalMs = interval,
                // Each table has a name of its own, for charts that mark them on separate lines.
                annotations = frames.filter { it.meta.topic == ANNOTATIONS }.flatMapIndexed { i, f -> eventsOf(f, null, null, f.name ?: "${panel.title} ${i + 1}") } +
                    exemplars.flatMap { exemplarsOf(it, targets.firstOrNull { t -> t.query.refId == it.refId }?.source, sources, window) },
                updates = updates,
            )
        }

        val feeds = parts.flatMap { p -> p.live.map { it.second.feed } }.distinct()
        // A range that ended stays as it is.
        val isOpen = feeds.isNotEmpty() && context.range.to.startsWith("now")
        result(window, if (!isOpen) null else updatesOf(feeds, window.span) {
            result(panelWindow(options, context.range, Instant.ofEpochMilli(clock()), context.zone, context.interpolator, context.dashboard.weekStart))
        })
    }

    private suspend fun runAll(targets: List<Target>, panel: Panel, context: QueryContext, step: Step, isOwnTime: Boolean): List<Part> = coroutineScope {
        val scoped = scopedOf(step, isOwnTime)
        groupsOf(targets).map { group -> async { runGroup(group, panel, context, step, scoped) } }.awaitAll()
    }

    /** Of all the dashboard's annotation queries that are on. [enabled] overrides what was saved, by name. */
    suspend fun annotations(context: QueryContext, enabled: Map<String, Boolean> = emptyMap()): List<Annotation> = withContext(work) {
        val on = context.dashboard.annotations.filter { enabled[it.name] ?: it.isEnabled }
        if (on.isEmpty()) return@withContext emptyList()
        coroutineScope {
            on.map { query ->
                async {
                    try {
                        annotationsOf(query, context).sortedByDescending { it.time }.take(MAX_ANNOTATIONS)
                    } catch (e: Exception) {
                        // The charts are what matters. Only what ends the session gets through.
                        problemOf(e, query.name)
                        emptyList()
                    }
                }
            }.awaitAll()
        }.flatten().sortedBy { it.time }
    }

    /** A query with its data source; null when there's no such data source. */
    private class Target(
        val query: SourceQuery, val source: DataSourceInfo?, val name: String, val isExpression: Boolean,
        val scoped: Map<String, ScopedVar> = emptyMap(),
    )

    /** Queries that are sent together. */
    private class Group(val targets: List<Target>, val hasExpression: Boolean)

    private class Step(val window: TimeWindow, val intervalMs: Long, val points: Int, /** Of what keeps coming in. */ val liveRows: Int = 0)

    /** Frames and problems with the place of their query in the panel. */
    private class Part(
        val frames: List<Pair<Int, Frame>> = emptyList(), val problem: Pair<Int, QueryProblem>? = null,
        val live: List<Pair<Int, LiveQuery>> = emptyList(),
    )

    private fun targetsOf(panel: Panel, sources: DataSources, interpolator: Interpolator): List<Target> {
        // The panel's own choice counts, unless it leaves it to the queries.
        val shared = panel.dataSource?.takeIf { ref -> ref.uid.let { it != null && it != DataSources.MIXED && it != DataSources.EXPRESSION } }
        return panel.queries.flatMapIndexed { i, q ->
            val query = SourceQuery(q.refId, i, q.isHidden, q.model)
            val own = q.dataSource
            if (own?.type == DataSources.EXPRESSION || own?.uid == DataSources.EXPRESSION || own?.uid == OLD_EXPRESSION) {
                return@flatMapIndexed listOf(Target(query, null, DataSources.EXPRESSION, isExpression = true))
            }
            val ref = shared ?: own ?: panel.dataSource?.takeIf { it.uid != DataSources.EXPRESSION }
            if (ref?.uid == DataSources.MIXED || ref?.type == "mixed") return@flatMapIndexed emptyList()
            val variable = ref?.uid?.let(::variableIn)
            val several = if (variable == null) emptyList() else interpolator.valuesOf(ref.uid)
            if (several.size > 1) {
                several.map { uid ->
                    val source = sources.resolve(DataSourceRef(ref!!.type, uid))
                    Target(query, source, uid, false, mapOf(variable!! to ScopedVar(uid, source?.name ?: uid)))
                }
            } else {
                val source = sources.resolve(ref, interpolator)
                listOf(Target(query, source, ref?.uid?.let { interpolator.replace(it) } ?: ref?.type.orEmpty(), false))
            }
        }
    }

    /** One group for each data source, and one for all expressions with what they work on. */
    private fun groupsOf(targets: List<Target>): List<Group> {
        val expressions = targets.filter { it.isExpression }
        val groups = ArrayList<Group>()
        val together = HashSet<Target>()
        if (expressions.any { !it.query.isHidden }) {
            val texts = expressions.map { it.query.model.toString() }
            together += expressions
            targets.filterTo(together) { target ->
                val name = Regex("(?<!\\w)${Regex.escape(target.query.refId)}(?!\\w)", RegexOption.IGNORE_CASE)
                texts.any(name::containsMatchIn)
            }
            groups += Group(targets.filter { it in together }, hasExpression = true)
        }
        targets.filter { !it.isExpression && it !in together }.groupBy { (it.source?.uid ?: it.name) to it.scoped }.values.forEach { same ->
            // Each of these is the data of another panel.
            if (same[0].source?.name == DataSources.DASHBOARD) same.filter { !it.query.isHidden }.mapTo(groups) { Group(listOf(it), false) }
            else if (same.any { !it.query.isHidden }) groups += Group(same, false)
        }
        return groups
    }

    private suspend fun runGroup(group: Group, panel: Panel, context: QueryContext, step: Step, scoped: Map<String, ScopedVar>): Part {
        val first = group.targets.first()
        val lost = group.targets.firstOrNull { !it.isExpression && it.source == null }
        if (lost != null) return Part(problem = lost.query.index to QueryProblem.DataSourceMissing(lost.name))
        return try {
            when {
                group.hasExpression -> runExpressions(group.targets, panel, context, step, scoped)
                first.source!!.name == DataSources.DASHBOARD -> reuse(first, panel, context)
                else -> runSource(first.source, group.targets.map { it.query }, panel, context, step, scoped + first.scoped)
            }
        } catch (e: Exception) {
            Part(problem = first.query.index to problemOf(e, first.source?.name ?: first.name))
        }
    }

    /** Of the end of the range, as in Grafana: a fixed range in the time of the browser counts as UTC. */
    private fun utcOffset(context: QueryContext, window: TimeWindow): Int {
        val isLocal = context.dashboard.timezone.let { it == "browser" || it.isNullOrEmpty() && context.zone == ZoneId.systemDefault() }
        return if (isLocal && !context.range.isRelative) 0 else context.zone.rules.getOffset(Instant.ofEpochMilli(window.to)).totalSeconds
    }

    private suspend fun runSource(
        source: DataSourceInfo, queries: List<SourceQuery>, panel: Panel, context: QueryContext, step: Step, scoped: Map<String, ScopedVar>,
    ): Part {
        val env = QueryEnv(source, context.interpolator, scoped, context.adHocFilters[source.uid].orEmpty(), utcOffset(context, step.window))
        val span = step.window.span.takeIf { context.range.to.startsWith("now") }
        val local = LocalEnv(
            rest, step.window, context.now.toEpochMilli(), step.intervalMs, step.points, feeds, step.liveRows, span, clock,
            find = { uid -> dataSources().all.firstOrNull { it.uid == uid } },
            ask = { other, models ->
                requests.query(other.type, models.map { sendable(it, it.text("refId")!!, other, step) }, step.window, headers(listOf(other), panel, context))
            },
        )
        val live = ArrayList<Pair<Int, LiveQuery>>()
        val frames = ArrayList<Pair<Int, Frame>>()
        val problems = ArrayList<Pair<Int, QueryProblem>>()
        val send = ArrayList<Pair<SourceQuery, JSONObject>>()
        for (query in queries) {
            if (query.isHidden) continue
            val answer = answerLocally(query, env, local)
            if (answer == null) {
                Dialect.of(source, query.model).prepare(query, queries, env)?.let { send += query to sendable(it, query.refId, source, step) }
                continue
            }
            answer.frames.mapTo(frames) { query.index to it.from(source) }
            answer.live?.let { live += query.index to it }
            answer.problem?.let { problems += query.index to it }
        }
        if (send.isNotEmpty()) {
            val sent = send.map { it.first }
            val dialect = Dialect.of(source, sent[0].model)
            try {
                val headers = dialect.headers + headers(listOf(source), panel, context)
                val answers = requests.query(source.type, send.map { it.second }, step.window, headers)
                val found = framesOf(answers, sent)
                for (frame in dialect.finish(found.frames.map { it.second }, sent)) {
                    val index = indexOf(frame, sent)
                    val feed = frame.meta.channel?.let(feeds::channel)
                    feed?.buffer?.begin(frame)
                    if (feed == null) frames += index to frame.from(source)
                    else live += index to LiveQuery(feed, frame.refId ?: sent[0].refId, step.liveRows, span, null, source.type)
                }
                found.problem?.let { problems += it }
            } catch (e: Exception) {
                problems += sent[0].index to problemOf(e, source.name)
            }
        }
        return Part(frames, problems.minByOrNull { it.first }, live)
    }

    /** The server works expressions out, so it gets the queries they use too, also hidden ones. */
    private suspend fun runExpressions(targets: List<Target>, panel: Panel, context: QueryContext, step: Step, scoped: Map<String, ScopedVar>): Part {
        val send = targets.map { t ->
            if (t.isExpression) {
                val filled = t.query.model.with(
                    "expression" to t.query.model.text("expression")?.let { context.interpolator.replace(it, scoped) },
                    "window" to t.query.model.text("window")?.let { context.interpolator.replace(it, scoped) },
                )
                filled.put("refId", t.query.refId).put("hide", t.query.isHidden)
                    .put("datasource", JSONObject().put("type", DataSources.EXPRESSION).put("uid", DataSources.EXPRESSION))
            } else {
                val env = QueryEnv(t.source!!, context.interpolator, scoped + t.scoped, context.adHocFilters[t.source.uid].orEmpty(), utcOffset(context, step.window))
                val same = targets.filter { it.source === t.source }.map { it.query }
                val model = Dialect.of(t.source, t.query.model).prepare(t.query, same, env) ?: t.query.model
                sendable(model, t.query.refId, t.source, step).put("hide", t.query.isHidden)
            }
        }
        val sources = targets.mapNotNull { it.source }.distinct()
        val headers = headers(sources, panel, context) + ("X-Grafana-From-Expr" to "true")
        val answers = requests.query(sources.firstOrNull()?.type ?: DataSources.EXPRESSION, send, step.window, headers)
        val shown = targets.map { it.query }
        // What an expression says about its input is less useful than what is wrong with the input.
        val inputs = framesOf(answers, targets.filter { !it.isExpression }.map { it.query })
        val outputs = framesOf(answers, targets.filter { it.isExpression }.map { it.query })
        val hidden = shown.filter { it.isHidden }.mapTo(HashSet()) { it.index }
        return Part(
            (inputs.frames + outputs.frames).filter { it.first !in hidden }.map { (i, frame) ->
                val target = targets.first { it.query.index == i }
                i to frame.copy(meta = frame.meta.with(dataSource = target.source?.type ?: target.name))
            },
            inputs.problem ?: outputs.problem,
        )
    }

    private suspend fun reuse(target: Target, panel: Panel, context: QueryContext): Part {
        val model = target.query.model
        val index = target.query.index
        val id = model.text("panelId")?.toIntOrNull() ?: return Part()
        if (id == panel.id) return Part()
        if (model.text("topic") == ANNOTATIONS) {
            val there = context.dashboard.annotations.filter { a -> a.panelIds == null || (id in a.panelIds) != a.excludePanels }
            val names = there.mapTo(HashSet()) { it.name }
            return Part(listOf(index to annotationFrame(annotations(context).filter { it.source in names && (it.panelId == null || it.panelId == id) })))
        }
        val frames = context.otherPanel(id, model.optBoolean("withTransforms"))
            ?: return Part(problem = index to QueryProblem.Failed("Could not find source panel", target.query.refId))
        val filters = if (model.optBoolean("adHocFiltersEnabled")) context.adHocFilters[DataSources.DASHBOARD].orEmpty() else emptyList()
        return Part(frames.filteredBy(filters).map { index to it })
    }

    private fun sendable(model: JSONObject, refId: String, source: DataSourceInfo, step: Step): JSONObject = model.with("hide" to null)
        .put("refId", refId).put("datasource", JSONObject().put("type", source.type).put("uid", source.uid))
        .put("intervalMs", step.intervalMs).put("maxDataPoints", step.points)

    /** What Grafana notes down about a query, and what its cache goes by. */
    private fun headers(sources: List<DataSourceInfo>, panel: Panel?, context: QueryContext): Map<String, String> = listOfNotNull(
        "X-Datasource-Uid" to sources.joinToString(", ") { it.uid },
        "X-Plugin-Id" to sources.map { it.type }.distinct().joinToString(", "),
        "X-Dashboard-Uid" to context.dashboard.uid,
        panel?.let { "X-Panel-Id" to it.id.toString() },
    ).filter { (_, value) -> value.isNotEmpty() && value.all { it in ' '..'~' } }.toMap()

    private fun framesOf(answers: QueryAnswers, queries: List<SourceQuery>): Part {
        var problem: Pair<Int, QueryProblem>? = null
        val frames = queries.flatMap { q ->
            val answer = answers.byRefId[q.refId] ?: return@flatMap emptyList()
            if (answer.error != null && problem == null) {
                problem = q.index to if (answer.status == 403) QueryProblem.NotAllowed(answer.error) else QueryProblem.Failed(answer.error, q.refId)
            }
            answer.frames.map { q.index to it }
        }
        return Part(frames, problem)
    }

    private fun indexOf(frame: Frame, queries: List<SourceQuery>): Int = (queries.firstOrNull { frame.isOf(it) } ?: queries.last()).index

    private fun Frame.from(source: DataSourceInfo) = copy(meta = meta.with(dataSource = source.type, uid = source.uid))

    private fun scopedOf(step: Step, isOwnTime: Boolean): Map<String, ScopedVar> {
        val interval = mapOf("__interval" to ScopedVar(intervalText(step.intervalMs)), "__interval_ms" to ScopedVar(step.intervalMs))
        if (!isOwnTime) return interval
        val seconds = Math.round(step.window.span / 1000.0)
        return interval + mapOf(
            "__from" to ScopedVar(step.window.from), "__to" to ScopedVar(step.window.to),
            "__range" to ScopedVar("${seconds}s"), "__range_s" to ScopedVar(seconds), "__range_ms" to ScopedVar(step.window.span),
        )
    }

    private suspend fun annotationsOf(query: AnnotationQuery, context: QueryContext): List<Annotation> {
        val window = Moment(context.range, context.now, context.zone, context.dashboard.weekStart).window
        val sources = dataSources()
        val source = if (query.isBuiltIn) null else sources.resolve(query.dataSource, context.interpolator) ?: return emptyList()
        val target = query.query.obj("target") ?: query.query
        val points = context.widthPx.coerceIn(1, 100_000)
        val dialect = source?.let { Dialect.of(it, target) }
        val step = Step(window, calculateInterval(window, points, source?.let { dialect?.minInterval(it) }), points)
        val grafana = source ?: sources.all.firstOrNull { it.name == DataSources.GRAFANA }
            ?: DataSourceInfo("grafana", DataSources.GRAFANA, "datasource", isDefault = false, hasBackend = true, JSONObject())
        val env = QueryEnv(grafana, context.interpolator, scopedOf(step, false), emptyList())
        if (env.source.name == DataSources.GRAFANA) {
            if (target.text("queryType") == "timeRegions") {
                val region = target.obj("timeRegion") ?: return emptyList()
                return timeRegions(region, window, regionZone(region))
                    .map { Annotation(it.from, it.to, title = null, query.name, emptyList(), query.color, query.name) }
            }
            return grafanaAnnotations(rest, env, target, context.dashboard.uid, window, query.name, query.color)
        }
        if (!env.source.hasBackend) return emptyList()
        val sent = SourceQuery("Anno", 0, false, annotationModel(env.source, query.query, target))
        val local = LocalEnv(rest, window, context.now.toEpochMilli(), step.intervalMs, points, feeds, 0, null, clock)
        val frames = answerLocally(sent, env, local)?.frames ?: run {
            val model = dialect!!.prepare(sent, listOf(sent), env) ?: return emptyList()
            val headers = dialect.headers + headers(listOf(env.source), null, context)
            val answers = requests.query(env.source.type, listOf(sendable(model, sent.refId, env.source, step)), window, headers)
            framesOf(answers, listOf(sent)).frames.map { it.second }
        }
        return readAnnotations(env.source, query, frames)
    }

    private companion object {
        const val ANNOTATIONS = "annotations"
        /** How expressions were written before Grafana 8. */
        const val OLD_EXPRESSION = "-100"
        const val MAX_ANNOTATIONS = 1000
    }
}
