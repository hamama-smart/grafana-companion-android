package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.dashboard.field.fieldName
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.frame.NumberColumn
import io.github.yogevm15.grafana.dashboard.frame.TimeColumn
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.text
import java.util.TreeSet
import org.json.JSONObject

internal object PrometheusDialect : Dialect() {
    override fun minInterval(source: DataSourceInfo) = super.minInterval(source) ?: "15s"

    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject? {
        val expr = query.model.text("expr")?.takeIf { it.isNotBlank() } ?: return null
        // The server knows the step of the query, and with it what these stand for.
        val own = env.leaving("__interval", "__interval_ms", "__rate_interval", "__rate_interval_ms")
        return query.model.with(
            "expr" to withFilters(own.fill(expr, "prometheus"), env.filters),
            "interval" to query.model.text("interval")?.let { own.fill(it) },
            "legendFormat" to query.model.text("legendFormat")?.let { own.fill(it) },
            // Only samples of a stretch of time have them.
            "exemplar" to (query.model.optBoolean("exemplar") && query.model.optBoolean("range", true)),
            // Steps of a day start at midnight there, and not in Greenwich.
            "utcOffsetSec" to env.utcOffset,
        )
    }

    override fun finish(frames: List<Frame>, queries: List<SourceQuery>): List<Frame> {
        fun formatOf(frame: Frame) = queries.firstOrNull { it.refId == frame.refId }?.model?.text("format")
        val automatic = queries.filter { it.model.text("legendFormat") == "__auto" }.mapTo(HashSet()) { it.refId }
        val common = automatic.associateWith { id -> commonLabels(frames.filter { it.refId == id }) }
        val split = momentsLast(frames, queries)
        val named = if (automatic.isEmpty()) split else split.map { f -> common[f.refId?.removeSuffix(MOMENT)]?.let { nameByLabels(f, split, it) } ?: f }

        val exemplars = named.filter { it.isExemplars }
        val tables = named.filter { formatOf(it) == "table" && !it.isExemplars }
        val heatmaps = named.filter { formatOf(it) == "heatmap" && it.meta.type != "heatmap-cells" && !it.isExemplars }
        val done = tables.toHashSet<Frame>().also { it += heatmaps; it += exemplars }
        return named.filter { it !in done }.map { it.copy(meta = it.meta.with(preferred = "graph")) } +
            exemplars + tablesOf(tables) + heatmaps.groupBy { it.refId to otherLabels(it) }.values.mapNotNull(::bucketsOf)
    }

    /** A query for both a stretch of time and its last moment gives two sets of series. The second one has a name of its own, as in Grafana. */
    private fun momentsLast(frames: List<Frame>, queries: List<SourceQuery>): List<Frame> {
        val both = queries.filter { it.model.optBoolean("instant") && it.model.optBoolean("range") }.mapTo(HashSet()) { it.refId }
        if (both.isEmpty()) return frames
        return frames.map { if (it.refId in both && it.meta.custom.text("resultType") in MOMENTS) it.copy(refId = it.refId + MOMENT) else it }
            .sortedBy { f -> queries.indexOfFirst { f.isOf(it) }.let { if (it < 0) queries.size else it } * 2 + if (f.refId.orEmpty().endsWith(MOMENT)) 1 else 0 }
    }

    /** What all series of a query have in common, which says nothing about any of them. Of a single one, it isn't known what that is. */
    private fun commonLabels(frames: List<Frame>): Map<String, String> {
        val all = frames.flatMap { f -> f.fields.filter { it.labels["__name__"] == it.name }.map { it.labels } }
        if (frames.size < 2 || all.isEmpty()) return emptyMap()
        return all[0].filter { (key, value) -> all.all { it[key] == value } }
    }

    private fun otherLabels(frame: Frame): Map<String, String>? = frame.fields.firstOrNull { it.type == FieldType.NUMBER }?.labels?.minus("le")

    /** A metric's name says nothing next to others of the same name, so labels do, but for those [common] to all. */
    private fun nameByLabels(frame: Frame, all: List<Frame>, common: Map<String, String>): Frame {
        if (frame.fields.none { it.labels["__name__"] == it.name && it.config.displayNameFromDS == null }) return frame
        return frame.copy(
            fields = frame.fields.map { f ->
                if (f.labels["__name__"] != f.name || f.config.displayNameFromDS != null) f
                else f.copy(config = f.config.copy(displayNameFromDS = fieldName(f.copy(name = "Value", labels = f.labels.filter { (key, value) -> common[key] != value }), frame, all)))
            },
        )
    }

    /** One table for each query, with a column for each label. */
    private fun tablesOf(frames: List<Frame>): List<Frame> {
        if (frames.isEmpty() || frames.size == 1 && frames[0].rows == 0) return frames
        val byQuery = frames.groupBy { it.refId }
        return byQuery.map { (refId, all) ->
            val parts = all.filter { it.fields.size > 1 }
            val rows = parts.sumOf { it.fields[0].size }
            val labels = parts.flatMapTo(LinkedHashSet()) { it.fields[1].labels.keys.sorted() }
            val times = LongArray(rows)
            val values = ArrayList<Any?>(rows)
            var at = 0
            for (part in parts) {
                part.fields[0].times.copyInto(times, at)
                values.addAll(part.fields[1].values)
                at += part.fields[0].size
            }
            val columns = labels.map { label ->
                val column = ArrayList<Any?>(rows)
                for (part in parts) {
                    val text = part.fields[1].labels[label].orEmpty()
                    val value: Any? = if (label != "le") text else if (text == "+Inf") Double.POSITIVE_INFINITY else text.toDoubleOrNull()
                    repeat(part.fields[0].size) { column += value }
                }
                Field(label, if (label == "le") FieldType.NUMBER else FieldType.STRING, column)
            }
            Frame(
                refId = refId,
                fields = (listOf(Field("Time", FieldType.TIME, TimeColumn(times))) + columns +
                    Field(if (byQuery.size > 1) "Value #$refId" else "Value", FieldType.NUMBER, values)).inOrderOf(times),
                meta = all[0].meta.with(preferred = "table"),
            )
        }
    }

    /** Rows of several series one after another have to be sorted by their [times]. */
    private fun List<Field>.inOrderOf(times: LongArray): List<Field> {
        if ((1 until times.size).none { times[it] < times[it - 1] }) return this
        val order = times.indices.sortedBy { times[it] }
        return map { f -> f.copy(values = if (f.type == FieldType.TIME) TimeColumn(LongArray(order.size) { times[order[it]] }) else order.map { f.values[it] }) }
    }

    /**
     * Buckets of a histogram in one frame, lowest first. Each one counts what's in the lower ones too, which is taken
     * out here. A series may miss some moments, then nothing is counted there.
     */
    private fun bucketsOf(frames: List<Frame>): Frame? {
        class Bucket(val field: Field, val times: LongArray)

        val buckets = frames.mapNotNull { f ->
            val field = f.fields.firstOrNull { it.type == FieldType.NUMBER } ?: return@mapNotNull null
            Bucket(field, f.time?.times ?: return@mapNotNull null) to (upperBound(field.labels["le"]) ?: upperBound(f.name) ?: Double.NaN)
        }.sortedBy { (_, bound) -> if (bound.isNaN()) Double.NEGATIVE_INFINITY else bound }.map { it.first }
        if (buckets.isEmpty()) return null
        val first = buckets[0].times
        val times = if (buckets.all { it.times.contentEquals(first) }) first
        else buckets.flatMapTo(TreeSet()) { it.times.asList() }.toLongArray()
        var below = DoubleArray(times.size)
        val fields = buckets.map { bucket ->
            val total = below.copyOf()
            val numbers = bucket.field.numbers
            var i = 0
            for (at in times.indices) {
                if (i < bucket.times.size && bucket.times[i] == times[at]) {
                    if (!numbers[i].isNaN()) total[at] = numbers[i]
                    i++
                }
            }
            val lower = below
            below = total
            val own = DoubleArray(times.size) { (total[it] - lower[it]).let { d -> if (d < 1e-9) 0.0 else d } }
            bucket.field.copy(name = bucket.field.config.displayNameFromDS ?: bucket.field.labels["le"] ?: bucket.field.name, values = NumberColumn(own))
        }
        val time = frames.firstNotNullOf { it.time }
        return frames[0].copy(fields = listOf(time.copy(values = TimeColumn(times))) + fields, meta = frames[0].meta.with(type = "heatmap-rows"))
    }

    private fun upperBound(le: String?): Double? = when (le) {
        "+Inf", "Inf" -> Double.POSITIVE_INFINITY
        "-Inf" -> Double.NEGATIVE_INFINITY
        else -> le?.toDoubleOrNull()
    }

    private const val MOMENT = "-Instant"
    private val MOMENTS = setOf("vector", "scalar")

    /** Whether a frame answers this query, also when it's the second answer to it. */
    fun Frame.isOf(query: SourceQuery) = refId == query.refId || refId == query.refId + MOMENT

    private val GROUPING = setOf("by", "without", "on", "ignoring", "group_left", "group_right")
    private val WORDS = setOf("and", "or", "unless", "atan2", "bool", "offset", "inf", "nan", "start", "end")

    /** Adds matchers to every selector of a PromQL query. */
    fun withFilters(expr: String, filters: List<AdHocFilter>): String {
        val matchers = filters.mapNotNull(::matcherOf).joinToString(", ")
        if (matchers.isEmpty()) return expr
        val out = StringBuilder()
        var i = 0
        fun copyTo(end: Int) {
            out.append(expr, i, end)
            i = end
        }
        fun spaceFrom(from: Int): Int {
            var n = from
            while (n < expr.length && expr[n].isWhitespace()) n++
            return n
        }
        while (i < expr.length) {
            val c = expr[i]
            when {
                c == '"' || c == '\'' || c == '`' -> copyTo(endOfString(expr, i))
                c == '#' -> copyTo(expr.indexOf('\n', i).let { if (it < 0) expr.length else it })
                c == '[' -> copyTo(expr.indexOf(']', i).let { if (it < 0) expr.length else it + 1 })
                c == '{' -> {
                    var end = i + 1
                    while (end < expr.length && expr[end] != '}') end = if (expr[end] in "\"'`") endOfString(expr, end) else end + 1
                    val inside = expr.substring(i + 1, end).trim().trimEnd(',')
                    out.append('{').append(inside).append(if (inside.isEmpty()) "" else ", ").append(matchers)
                    i = end
                    if (i < expr.length) copyTo(i + 1)
                }
                // A variable that's left for the server, or a number or duration.
                c == '$' || c.isDigit() -> {
                    var end = i + 1
                    if (end < expr.length && expr[end] == '{') end = expr.indexOf('}', end).let { if (it < 0) expr.length else it + 1 }
                    while (end < expr.length && (expr[end].isLetterOrDigit() || expr[end] == '_' || expr[end] == '.')) end++
                    copyTo(end)
                }
                c.isLetter() || c == '_' || c == ':' -> {
                    var end = i + 1
                    while (end < expr.length && (expr[end].isLetterOrDigit() || expr[end] == '_' || expr[end] == ':')) end++
                    val word = expr.substring(i, end).lowercase()
                    val next = spaceFrom(end)
                    val after = expr.substring(next, expr.length.coerceAtMost(next + 8)).takeWhile { it.isLetter() }.lowercase()
                    copyTo(end)
                    when {
                        word in GROUPING && next < expr.length && expr[next] == '(' ->
                            copyTo(expr.indexOf(')', next).let { if (it < 0) expr.length else it + 1 })
                        word in GROUPING || word in WORDS || after == "by" || after == "without" -> Unit
                        next < expr.length && (expr[next] == '(' || expr[next] == '{') -> Unit
                        else -> out.append('{').append(matchers).append('}')
                    }
                }
                else -> copyTo(i + 1)
            }
        }
        return out.toString()
    }
}

internal fun FrameMeta.with(
    type: String? = this.type, preferred: String? = preferredVisualization, dataSource: String? = dataSourceType, uid: String? = dataSourceUid,
) = FrameMeta(type, preferred, notices, executedQuery, dataSource, custom, topic, channel, uid)
