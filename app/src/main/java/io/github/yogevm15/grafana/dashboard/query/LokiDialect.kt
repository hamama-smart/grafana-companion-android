package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

internal object LokiDialect : Dialect() {
    override fun minInterval(source: DataSourceInfo): String? = null

    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject? {
        val model = query.model
        val expr = model.text("expr")?.takeIf { it.isNotBlank() } ?: return null
        val own = env.leaving("__auto", "__interval", "__interval_ms", "__range", "__range_s", "__range_ms")
        val filled = own.fill(expr, "prometheus")
        val type = typeOf(model)
        return model.with(
            "expr" to withFilters(filled, env.filters),
            // Log lines at a single moment make no sense.
            "queryType" to if (type == "instant" && filled.trimStart().startsWith("{")) "range" else type,
            "maxLines" to (model.opt("maxLines").asDouble()?.toInt() ?: env.source.settings.text("maxLines")?.toIntOrNull() ?: 1000),
            "legendFormat" to model.text("legendFormat")?.let { own.fill(it) },
            "step" to model.text("step")?.let { own.fill(it) },
        )
    }

    override fun finish(frames: List<Frame>, queries: List<SourceQuery>): List<Frame> {
        val (logs, numbers) = frames.partition { f -> f.meta.custom.text("frameType") == "LabeledTimeValues" || f.fields.any { it.name == "Line" } }
        val moments = queries.filter { typeOf(it.model) == "instant" }.mapTo(HashSet()) { it.refId }
        val (single, ranges) = numbers.partition { it.refId in moments }
        return ranges.map { it.copy(meta = it.meta.with(preferred = "graph")) } + single.groupBy { it.refId }.map { (id, all) -> tableOf(id, all) } +
            logs.map { it.copy(meta = it.meta.with(preferred = "logs")) }
    }

    private fun typeOf(model: JSONObject) = model.text("queryType") ?: if (model.optBoolean("instant")) "instant" else "range"

    /** The values at a single moment as rows, with a column for each label. */
    private fun tableOf(refId: String?, frames: List<Frame>): Frame {
        val parts = frames.mapNotNull { f -> f.fields.firstOrNull { it.type == FieldType.NUMBER }?.let { (f.time ?: return@mapNotNull null) to it } }
        val columns = parts.flatMap { (_, value) -> value.labels.keys }.toSortedSet().map { label ->
            Field(label, FieldType.STRING, parts.flatMap { (_, value) -> List(value.size) { value.labels[label].orEmpty() } })
        }
        return Frame(
            refId = refId, meta = (frames[0].meta).with(type = "numeric-long", preferred = "table"),
            fields = listOf(Field("Time", FieldType.TIME, parts.flatMap { it.first.values })) + columns +
                Field("Value #$refId", FieldType.NUMBER, parts.flatMap { it.second.values }),
        )
    }

    private val PARSERS = setOf("json", "logfmt", "pattern", "regexp", "unpack")

    /** Adds filters to every stream selector, or behind the last parser, since they may be about a label it finds. */
    fun withFilters(expr: String, filters: List<AdHocFilter>): String {
        val matchers = filters.mapNotNull(::matcherOf)
        if (matchers.isEmpty()) return expr
        val inserts = ArrayList<Pair<Int, String>>()
        var opened = 0
        var selector = -1
        var parserEnd = -1
        var inParser = false
        var depth = 0
        fun endPipeline() {
            if (selector < 0) return
            if (parserEnd >= 0) {
                inserts += parserEnd to matchers.joinToString("") { " | $it" }
            } else {
                val inside = expr.substring(opened + 1, selector).trim()
                inserts += selector to (if (inside.isEmpty() || inside.endsWith(",")) "" else ", ") + matchers.joinToString(", ")
            }
            selector = -1
            parserEnd = -1
            inParser = false
        }
        var i = 0
        while (i < expr.length) {
            when (val c = expr[i]) {
                '"', '`' -> {
                    i = endOfString(expr, i)
                    if (inParser) parserEnd = i
                    continue
                }
                '{' -> {
                    var end = i + 1
                    while (end < expr.length && expr[end] != '}') end = if (expr[end] == '"' || expr[end] == '`') endOfString(expr, end) else end + 1
                    endPipeline()
                    opened = i
                    if (end < expr.length) selector = end
                    depth = 0
                    i = end
                }
                '|' -> {
                    val word = expr.substring(i + 1).trimStart().takeWhile { it.isLetter() || it == '_' }
                    inParser = word in PARSERS
                    if (inParser) {
                        i = expr.indexOf(word, i) + word.length
                        parserEnd = i
                        continue
                    }
                }
                '!' -> inParser = false
                '(' -> depth++
                ')' -> if (--depth < 0) endPipeline()
                '[' -> endPipeline()
                else -> if (inParser && !c.isWhitespace()) parserEnd = i + 1
            }
            i++
        }
        endPipeline()
        val out = StringBuilder(expr)
        inserts.sortedByDescending { it.first }.forEach { (at, text) -> out.insert(at, text) }
        return out.toString()
    }
}
