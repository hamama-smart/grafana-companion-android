package io.github.yogevm15.grafana.alerts.data

import io.github.yogevm15.grafana.alerts.RuleInstance
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.FieldColor
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.model.ThresholdStep
import io.github.yogevm15.grafana.dashboard.model.Thresholds
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.query.with
import kotlin.math.abs
import org.json.JSONObject

/** What to ask for to see why a rule fires. */
internal class ChartPlan(
    val queries: List<PanelQuery>, val limit: Limit?, /** The longest time that the rule itself looks at. */ val rangeMs: Long,
    /** Makes one value of a line, as the rule does, when that is all it does. */ val reducer: String? = null,
    /** What to call the lines of a query when their labels are the same as those of another, by refId. */ val names: Map<String, String> = emptyMap(),
)

private const val DATA = "D"
private const val MATH = "M"

/** Languages in which a query can hold the comparison itself. */
private val COMPARING = setOf("prometheus", "loki", "grafana-amazonprometheus-datasource", "grafana-azureprometheus-datasource")

/** The rule of a data source: its query without the comparison. */
internal fun planOf(query: String, source: DataSourceInfo): ChartPlan {
    val compared = comparisonIn(query)
    val ref = DataSourceRef(source.type, source.uid)
    val model = { expr: String -> JSONObject().put("expr", expr) }
    val shown = when {
        compared == null -> listOf(query)
        compared.limit != null -> listOf(compared.left)
        else -> listOf(compared.left, compared.right)
    }
    val queries = shown.mapIndexed { i, expr -> PanelQuery("$DATA$i", false, ref, asSeries(model(expr), source.type)) }
    return ChartPlan(queries, compared?.limit, 0, names = shown.withIndex().associate { (i, expr) -> "$DATA$i" to expr })
}

/** A rule of Grafana: goes back from its condition to what is compared, and asks for that over time. Null when there's nothing to draw. */
internal fun planOf(nodes: List<RuleNode>, condition: String?, typeOf: (uid: String) -> String?): ChartPlan? = Tracing(nodes, typeOf).plan(condition)

private class Tracing(nodes: List<RuleNode>, private val typeOf: (String) -> String?) {
    private val byId = nodes.associateBy { it.refId }
    private val all = nodes.filter { !it.isExpression }

    /** Something to draw: a query itself, or a calculation with [refs] to others. */
    private class Line(val refs: Map<String, RuleNode>, /** Null for a query itself. */ val math: String?, val reducer: String? = null)

    fun plan(condition: String?): ChartPlan? {
        if (all.isEmpty()) return null
        val (lines, limit) = look(condition, 0)
        val node = lines.singleOrNull()?.takeIf { it.math == null || "is_number(" in it.math }?.refs?.values?.singleOrNull()
        val type = node?.let { typeOf(it.dataSource) }
        // Rules taken over from Prometheus compare in the query, and the condition only asks whether something came back.
        val inner = if (type in COMPARING) node?.model?.text("expr")?.let(::comparisonIn) else null
        if (node != null && inner != null) {
            val sides = listOfNotNull(inner.left, inner.right.takeIf { inner.limit == null })
            val queries = sides.mapIndexed { i, expr -> PanelQuery("$DATA$i", false, node.ref(), asSeries(node.model.with("expr" to expr), type)) }
            return ChartPlan(queries, inner.limit, node.rangeMs,
                names = sides.withIndex().associate { (i, expr) -> "$DATA$i" to expr })
        }
        val shown = lines.ifEmpty { all.map { Line(mapOf(it.refId to it), null) } }
        val drawn = shown.filter { it.math == null }.flatMapTo(LinkedHashSet()) { it.refs.values }
        val needed = shown.flatMapTo(LinkedHashSet()) { it.refs.values }
        val math = shown.mapNotNull { it.math }.distinct().withIndex().associate { (i, math) -> freeId(i) to math }
        val queries = needed.map { PanelQuery(it.refId, it !in drawn, it.ref(), asSeries(it.model, typeOf(it.dataSource))) } +
            math.map { (id, text) -> PanelQuery(id, false, DataSourceRef("__expr__", "__expr__"), JSONObject().put("type", "math").put("expression", text)) }
        return ChartPlan(queries, limit, needed.maxOf { it.rangeMs }, shown.singleOrNull()?.takeIf { it.math == null }?.reducer, math.mapValues { it.value.replace(Regex("""\$\{(\w+)\}"""), "$1") })
    }

    private fun freeId(i: Int) = generateSequence("$MATH$i") { it + "_" }.first { it !in byId }

    private fun RuleNode.ref() = DataSourceRef(typeOf(dataSource), dataSource)

    /** What [refId] compares with what. */
    private fun look(refId: String?, depth: Int): Pair<List<Line>, Limit?> {
        val node = byId[refId] ?: return emptyList<Line>() to null
        if (node.isExpression && depth < byId.size) when (node.model.text("type")) {
            "threshold" -> {
                val lines = listOfNotNull(line(node.model.text("expression"), depth + 1))
                val limit = limitOf(evaluatorOf(node.model))
                // "More than 0" of a comparison only repeats what that one says.
                val inner = if (lines.singleOrNull()?.math?.let(::comparisonIn) != null) look(node.model.text("expression")?.trimStart('$'), depth + 1) else null
                return inner ?: (lines to limit)
            }
            "math" -> comparisonIn(node.model.text("expression").orEmpty())?.let { compared ->
                val sides = listOfNotNull(compared.left, compared.right.takeIf { compared.limit == null })
                return sides.mapNotNull { mathLine(it, depth + 1) } to compared.limit
            }
            "classic_conditions" -> return classic(node.model)
        }
        return listOfNotNull(line(refId, depth)) to null
    }

    private fun classic(model: JSONObject): Pair<List<Line>, Limit?> {
        val conditions = model.arr("conditions")?.objects().orEmpty()
        val limits = conditions.map { limitOf(it.obj("evaluator")) }
        val lines = conditions.mapNotNull { c ->
            val name = c.obj("query")?.arr("params")?.strings()?.firstOrNull()
            byId[name]?.takeIf { !it.isExpression }?.let { Line(mapOf(it.refId to it), null, reducerOf(c.obj("reducer")?.text("type"))) }
        }.distinctBy { it.refs.keys }
        return lines to limits.singleOrNull()
    }

    /** The same thing over time that an expression makes one value of. */
    private fun line(refId: String?, depth: Int): Line? {
        val node = byId[refId?.trimStart('$')] ?: return null
        if (!node.isExpression) return Line(mapOf(node.refId to node), null)
        if (depth > byId.size) return null
        val model = node.model
        return when (model.text("type")) {
            "reduce" -> line(model.text("expression"), depth + 1)?.let { Line(it.refs, it.math, reducerOf(model.text("reducer")).takeIf { _ -> it.reducer == null }) }
            "resample", "threshold" -> line(model.text("expression"), depth + 1)
            "math" -> mathLine(model.text("expression").orEmpty(), depth + 1)
            else -> null
        }
    }

    private fun mathLine(text: String, depth: Int): Line? {
        val refs = LinkedHashMap<String, RuleNode>()
        var reducer: String? = null
        var isMissing = false
        val math = REFERENCE.replace(text) { m ->
            val line = line(m.groupValues[1].ifEmpty { m.groupValues[2] }, depth)
            if (line == null) isMissing = true
            line?.refs?.let(refs::putAll)
            reducer = line?.reducer
            val name = line?.refs?.keys?.singleOrNull()
            when {
                line == null -> m.value
                line.math != null -> "(${line.math})"
                else -> "\${$name}"
            }
        }.trim()
        if (isMissing || refs.isEmpty()) return null
        return if (math == "\${${refs.keys.singleOrNull()}}") Line(refs, null, reducer) else Line(refs, math)
    }

    private companion object { val REFERENCE = Regex("""\$(?:\{([^}]+)\}|(\w+))""") }
}

/** Calculations of Grafana's alerting, under the names dashboards use. */
private fun reducerOf(name: String?): String? = when (name) {
    "last" -> "lastNotNull"
    "avg", "mean" -> "mean"
    "min", "max", "sum", "median", "diff" -> name
    "count" -> "count"
    else -> null
}

/** A query for all points of a stretch of time, not only for the last one. */
private fun asSeries(model: JSONObject, type: String?): JSONObject = when (type) {
    "loki" -> model.with("queryType" to "range", "instant" to null, "range" to null, "legendFormat" to null)
    in COMPARING -> model.with("instant" to false, "range" to true, "exemplar" to false, "format" to "time_series", "legendFormat" to null)
    else -> model
}.with("datasource" to null, "refId" to null, "intervalMs" to null, "maxDataPoints" to null)

private const val HOUR = 3600_000L

/** How much time to show: enough to see how it was before, and for how long it has been like this. */
internal fun chartSpan(ruleRangeMs: Long, pendingMs: Long, since: Long?, now: Long): Long {
    val usual = maxOf((ruleRangeMs * 6).coerceIn(HOUR, 6 * HOUR), pendingMs * 3)
    val lasting = since?.let { (now - it) / 4 * 5 }?.takeIf { it in 0..24 * HOUR } ?: 0
    return maxOf(ruleRangeMs, usual, lasting)
}

private const val RED = "red"
private const val CLEAR = "transparent"

private fun step(value: Double, color: String) = ThresholdStep(value, color)

/** Where the red area ends going up. A step's line has the color above it, so the red goes on for next to nothing, or there'd be no line. */
private fun endAt(value: Double) = listOf(step(value, RED), step(Math.nextUp(value), CLEAR))

internal fun panelOf(plan: ChartPlan, title: String, hasLegend: Boolean = true): Panel {
    val limit = plan.limit
    val steps = if (limit == null) null else when (limit.comparison) {
        Comparison.ABOVE, Comparison.AT_LEAST, Comparison.EQUAL, Comparison.NOT_EQUAL -> listOf(step(limit.from, RED))
        Comparison.BELOW, Comparison.AT_MOST -> endAt(limit.from)
        Comparison.WITHIN -> listOf(step(limit.from, RED)) + endAt(limit.to)
        Comparison.OUTSIDE -> endAt(limit.from) + step(limit.to, RED)
    }.let { listOf(step(Double.NEGATIVE_INFINITY, if (limit.comparison in setOf(Comparison.BELOW, Comparison.AT_MOST, Comparison.OUTSIDE)) RED else CLEAR)) + it }
    val isLine = limit?.comparison == Comparison.EQUAL || limit?.comparison == Comparison.NOT_EQUAL
    val custom = JSONObject().put("lineWidth", 2).put("fillOpacity", 0).put("showPoints", "auto").put("spanNulls", false)
        .put("thresholdsStyle", JSONObject().put("mode", if (limit == null) "off" else if (isLine) "line" else "line+area"))
    if (limit != null) {
        // The limit has to be on the chart, with a little room on the side where it fires.
        val room = (abs(limit.to - limit.from).takeIf { it > 0 } ?: abs(limit.from)) * 0.1
        val firesAbove = limit.comparison in setOf(Comparison.ABOVE, Comparison.AT_LEAST, Comparison.OUTSIDE)
        val firesBelow = limit.comparison in setOf(Comparison.BELOW, Comparison.AT_MOST, Comparison.OUTSIDE)
        custom.put("axisSoftMin", limit.from - if (firesBelow && limit.from != 0.0) room else 0.0).put("axisSoftMax", limit.to + if (firesAbove) room else 0.0)
    }
    return Panel(
        key = "rule", id = 1, type = "timeseries", title = title,
        options = JSONObject().put("legend", JSONObject().put("showLegend", hasLegend).put("displayMode", "list").put("placement", "bottom"))
            .put("tooltip", JSONObject().put("mode", "multi").put("sort", "desc")),
        fieldConfig = FieldConfigSource(FieldConfig(color = FieldColor("palette-classic"), thresholds = steps?.let { Thresholds(false, it) }, custom = custom)),
        queries = plan.queries, queryOptions = QueryOptions(maxDataPoints = 400),
    )
}

/** Lines beyond this many can't be told apart. */
private const val MAX_LINES = 24
private const val MAX_WITH_ALERTS = 12

/**
 * The lines to show, called by the labels in which they differ, those that fire first. Null when there's nothing to draw over time.
 */
internal fun linesOf(frames: List<Frame>, instances: List<RuleInstance>, names: Map<String, String> = emptyMap()): List<Frame>? {
    class Line(val frame: Frame, val time: Field, val field: Field, val state: RuleState)
    val bad = instances.filter { it.state != RuleState.NORMAL }
    val lines = frames.flatMap { frame ->
        val time = frame.time ?: return@flatMap emptyList()
        frame.fields.filter { it.type == FieldType.NUMBER }.map { field ->
            Line(frame, time, field, bad.filter { field.isOf(it) }.minOfOrNull { it.state } ?: RuleState.NORMAL)
        }
    }
    if (lines.isEmpty() || lines.all { it.field.size == 0 }) return null
    val all = lines.sortedBy { it.state }
    val shown = all.take(if (all.any { it.state != RuleState.NORMAL }) MAX_WITH_ALERTS else MAX_LINES)
    val keys = tellingLabels(shown.map { it.field.labels })
    val areSame = shown.groupBy { line -> keys.map { line.field.labels[it] } }.any { it.value.size > 1 }
    return shown.map { line ->
        val values = keys.mapNotNull { line.field.labels[it]?.ifEmpty { null } }
        val name = (listOfNotNull(line.frame.refId?.takeIf { areSame }?.let { names[it] ?: it }) + values).joinToString(", ").ifEmpty { null }
        val field = if (name == null) line.field else line.field.copy(config = line.field.config.copy(displayName = null, displayNameFromDS = name))
        line.frame.copy(name = null, fields = listOf(line.time, field))
    }
}

/** The few labels that are enough to tell the lines apart, or what a single one is about. */
private fun tellingLabels(all: List<Map<String, String>>): List<String> {
    val candidates = all.flatMapTo(LinkedHashSet()) { it.keys }.filter { it != "__name__" }
    if (all.size == 1) return candidates.take(2)
    val chosen = ArrayList<String>()
    var told = 1
    while (told < all.size) {
        val (key, count) = candidates.map { key -> key to all.distinctBy { labels -> (chosen + key).map { labels[it] } }.size }.maxByOrNull { it.second } ?: break
        if (count <= told) break
        chosen += key
        told = count
    }
    return chosen
}

/** Whether this line is what an instance is about. */
private fun Field.isOf(instance: RuleInstance): Boolean =
    labels.all { (name, value) -> name == "__name__" || instance.labels[name].let { it == null || it == value } } &&
        instance.labels.any { (name, value) -> labels[name] == value }

/** The last reading of an instance, worked out as the rule does. */
internal fun readingOf(instance: RuleInstance, lines: List<Frame>, reducer: String, from: Long): String? {
    val field = (if (lines.size == 1) lines else lines.filter { it.fields[1].isOf(instance) }).singleOrNull() ?: return null
    val start = field.fields[0].times.indexOfFirst { it >= from }.takeIf { it >= 0 } ?: return null
    val part = field.fields[1].let { it.copy(values = it.values.subList(start, it.size)) }
    return (reduce(part, reducer) as? Double)?.takeIf { !it.isNaN() }?.let(::numberText)
}
