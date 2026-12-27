package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.toJsonArray
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.escapeRegex
import io.github.yogevm15.grafana.dashboard.vars.replaceAll
import io.github.yogevm15.grafana.dashboard.vars.replaceInfluxQl
import org.json.JSONArray
import org.json.JSONObject

/** A query of a panel, for one data source. [model] is still as written. */
internal class SourceQuery(val refId: String, val index: Int, val isHidden: Boolean, val model: JSONObject)

/** What to fill into the queries for one data source. */
internal class QueryEnv(
    val source: DataSourceInfo,
    val interpolator: Interpolator,
    /** Interval and time range, and the data source when a variable stands for several. */
    val scoped: Map<String, ScopedVar>,
    /** Already filled in. */
    val filters: List<AdHocFilter>,
    /** How far the time zone of the dashboard is ahead of UTC, in seconds. */
    val utcOffset: Int = 0,
) {
    fun fill(text: String, format: String? = null): String = interpolator.replace(text, scoped, format)

    fun fill(model: JSONObject, format: String? = null): JSONObject = interpolator.replaceAll(model, scoped, format) as JSONObject

    /** The same without some variables: the data source's server part fills those in on its own. */
    fun leaving(vararg names: String) = QueryEnv(source, interpolator, scoped + names.associateWith { ScopedVar("\$$it") }, filters, utcOffset)
}

/**
 * What Grafana's web page does to the queries and answers of one kind of data source before and after its
 * server sees them. This is what it does for most.
 */
internal open class Dialect {
    /** The query to send, without refId and the like; null when there's nothing to ask. [all] are those of the same data source. */
    open fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject? = env.fill(query.model)

    /** Reshapes the frames of the [queries], which are still as written. */
    open fun finish(frames: List<Frame>, queries: List<SourceQuery>): List<Frame> = frames

    /** The shortest interval worth asking for. */
    open fun minInterval(source: DataSourceInfo): String? = source.settings.text("timeInterval")

    open val headers: Map<String, String> get() = emptyMap()

    companion object {
        fun of(source: DataSourceInfo, query: JSONObject? = null): Dialect = when (source.type) {
            "prometheus", "grafana-amazonprometheus-datasource", "grafana-azureprometheus-datasource" -> PrometheusDialect
            "loki" -> LokiDialect
            "elasticsearch", "grafana-opensearch-datasource" -> LuceneDialect
            "influxdb" -> InfluxDialect
            "graphite" -> GraphiteDialect
            "cloudwatch" -> CloudWatchDialect
            "grafana-azure-monitor-datasource" -> AzureDialect
            "grafana-testdata-datasource", "testdata" -> TestDataDialect
            else -> if (source.type in SQL || query?.has("rawSql") == true) SqlDialect else Default
        }

        private val SQL = setOf("mysql", "mssql", "postgres", "grafana-postgresql-datasource")
        private val Default = Dialect()
    }
}

/** A copy with some values changed; null takes one out. */
internal fun JSONObject.with(vararg changes: Pair<String, Any?>): JSONObject {
    val copy = JSONObject()
    keys().forEach { copy.put(it, opt(it)) }
    changes.forEach { (key, value) -> if (value == null) copy.remove(key) else copy.put(key, value) }
    return copy
}

internal object SqlDialect : Dialect() {
    /** Without a setting, Grafana's own SQL sources take a point a minute at most. Others have a [Dialect] of their own. */
    override fun minInterval(source: DataSourceInfo) = super.minInterval(source) ?: "1m"

    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject? {
        val sql = query.model.text("rawSql")?.takeIf { it.isNotBlank() } ?: return null
        return query.model.with("rawSql" to env.fill(sql, "sql"))
    }
}

internal object LuceneDialect : Dialect() {
    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject {
        val model = env.leaving("__interval", "__interval_ms").fill(query.model.with("query" to null), "lucene")
        val text = env.fill(query.model.text("query").orEmpty(), "lucene")
        return model.put("query", withFilters(text, env.filters))
    }

    /** Grafana 9 only names the frames. Their labels are said in these names already. */
    override fun finish(frames: List<Frame>, queries: List<SourceQuery>): List<Frame> = frames.map { frame ->
        if (frame.name.isNullOrEmpty() || frame.fields.none { "metricId" in it.labels }) return@map frame
        frame.copy(fields = frame.fields.map { f ->
            if ("metricId" !in f.labels || f.config.displayNameFromDS != null) f else f.copy(config = f.config.copy(displayNameFromDS = frame.name))
        })
    }

    private fun withFilters(query: String, filters: List<AdHocFilter>): String {
        val parts = filters.mapNotNull { f ->
            val key = f.key.replace(":", "\\:")
            val phrase = f.value.replace("\\", "\\\\").replace("\"", "\\\"")
            when (f.operator) {
                "=" -> "$key:\"$phrase\""
                "!=" -> "-$key:\"$phrase\""
                "=~" -> "$key:/${f.value.replace("/", "\\/")}/"
                "!~" -> "-$key:/${f.value.replace("/", "\\/")}/"
                ">", "<" -> "$key:${f.operator}${f.value}"
                "=|", "!=|" -> f.values.joinToString(" OR ", if (f.operator == "=|") "$key:(" else "-$key:(", ")") { "\"${it.replace("\"", "\\\"")}\"" }
                else -> null
            }
        }
        return when {
            parts.isEmpty() -> query
            query.isBlank() -> parts.joinToString(" AND ")
            else -> "($query) AND ${parts.joinToString(" AND ")}"
        }
    }
}

internal object InfluxDialect : Dialect() {
    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject? {
        if (query.model.has("rawSql")) return SqlDialect.prepare(query, all, env)
        val own = env.leaving("__interval", "__interval_ms")
        val isFlux = env.source.settings.text("version") == "Flux"
        val filled = own.fill(query.model, if (isFlux) null else "influxql")
        if (!isFlux) query.model.text("query")?.let { filled.put("query", env.interpolator.replaceInfluxQl(it, own.scoped)) }
        query.model.text("alias")?.let { filled.put("alias", own.fill(it)) }
        if (!isFlux && env.filters.isNotEmpty()) {
            filled.put("adhocFilters", env.filters.toJsonArray { JSONObject().put("key", it.key).put("operator", it.operator).put("value", it.value) })
        }
        return filled
    }
}

internal object GraphiteDialect : Dialect() {
    private val REFERENCE = Regex("#([A-Z])")

    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject? {
        if (query.model.text("target") == null) return null
        val targets = all.associate { it.refId to it.model.text("target").orEmpty() }
        val target = env.fill(expand(query.refId, targets, emptySet()))
        return query.model.with("target" to target, "targetFull" to target)
    }

    /** Puts the query itself where another one names it, as in "sumSeries(#A)". */
    private fun expand(refId: String, targets: Map<String, String>, seen: Set<String>): String =
        REFERENCE.replace(targets.getValue(refId)) { m ->
            val other = m.groupValues[1]
            if (targets[other].isNullOrEmpty() || other == refId || other in seen) m.value else expand(other, targets, seen + refId)
        }
}

internal object CloudWatchDialect : Dialect() {
    // Queries of logs take a while. Only for expressions does the server wait for the result instead of handing out a ticket.
    override val headers get() = mapOf("X-Grafana-From-Expr" to "true")

    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject {
        val filled = env.fill(query.model)
        query.model.obj("dimensions")?.let { dimensions ->
            val each = JSONObject()
            for (key in dimensions.keys()) {
                val values = dimensions.arr(key)?.let { a -> (0 until a.length()).map { a.opt(it).toString() } } ?: listOf(dimensions.opt(key).toString())
                each.put(env.fill(key), JSONArray(values.flatMap { env.interpolator.valuesOf(it, env.scoped) }))
            }
            filled.put("dimensions", each)
        }
        if (filled.text("queryMode") != "Logs" && !filled.has("type")) filled.put("type", "timeSeriesQuery")
        return filled
    }
}

internal object AzureDialect : Dialect() {
    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject {
        val filled = env.fill(query.model)
        for (part in listOf("azureLogAnalytics", "azureResourceGraph")) {
            val text = query.model.obj(part)?.text("query") ?: continue
            filled.obj(part)?.put("query", env.fill(text, "sql"))
        }
        return filled
    }
}

internal object TestDataDialect : Dialect() {
    private val FILLED = listOf("labels", "alias", "scenarioId", "stringInput", "csvContent", "rawFrameContent")

    override fun prepare(query: SourceQuery, all: List<SourceQuery>, env: QueryEnv): JSONObject {
        val model = query.model.with(*FILLED.mapNotNull { key -> query.model.text(key)?.let { key to env.fill(it) } }.toTypedArray())
        if (model.text("scenarioId") == "manual_entry") {
            val points = model.arr("points").let { a -> (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONArray(it) } }
            model.put("scenarioId", "csv_content").put("csvContent", points.joinToString("", "Time,Value\n") { "${it.opt(1)},${it.opt(0)}\n" })
        }
        return model
    }
}

private val ONE_VARIABLE = Regex("""\$(\w+)|\$\{(\w+)(?::\w+)?\}|\[\[(\w+)(?::\w+)?]]""")

/** The name of the variable when [text] is nothing else. */
internal fun variableIn(text: String): String? = ONE_VARIABLE.matchEntire(text.trim())?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }

/** Each value on its own when [text] is just a variable, which may stand for several. */
internal fun Interpolator.valuesOf(text: String, scoped: Map<String, ScopedVar> = emptyMap()): List<String> {
    val name = variableIn(text) ?: return listOf(replace(text, scoped))
    val json = replace("\${$name:json}", scoped)
    val list = if (json.startsWith("[")) runCatching { JSONArray(json) }.getOrNull() else null
    return list?.let { a -> (0 until a.length()).map { a.opt(it).toString() } } ?: listOf(replace(text, scoped))
}

/** Where the string that starts at [from] ends, behind its closing quote. */
internal fun endOfString(text: String, from: Int): Int {
    val quote = text[from]
    var i = from + 1
    while (i < text.length && text[i] != quote) i += if (text[i] == '\\' && quote != '`') 2 else 1
    return minOf(i + 1, text.length)
}

/** For a string in double quotes, as PromQL and LogQL read it. */
internal fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

private val PLAIN_LABEL = Regex("[a-zA-Z_][a-zA-Z0-9_]*")

/** `key="value"`, as a matcher of PromQL and LogQL; null for an operator they don't have. */
internal fun matcherOf(filter: AdHocFilter): String? {
    val key = if (PLAIN_LABEL.matches(filter.key)) filter.key else quoted(filter.key)
    return when (filter.operator) {
        "=", "!=", "=~", "!~" -> key + filter.operator + quoted(filter.value)
        "=|" -> key + "=~" + quoted(filter.values.joinToString("|", transform = ::escapeRegex))
        "!=|" -> key + "!~" + quoted(filter.values.joinToString("|", transform = ::escapeRegex))
        else -> null
    }
}
