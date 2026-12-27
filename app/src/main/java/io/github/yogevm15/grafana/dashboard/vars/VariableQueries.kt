package io.github.yogevm15.grafana.dashboard.vars

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.parseArray
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.net.HttpResult
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.assistant.net.fetch
import io.github.yogevm15.grafana.assistant.net.toBody
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.data.UnauthorizedException
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** The data source can't be asked for values, or not from here. */
internal class NotSupportedException(val dataSource: String) : Exception("Variables with $dataSource can't be loaded in the app")

/** A dashboard keeps a text query of a data source with objects under this key. */
private const val LEGACY_TEXT = "__legacyStringValue"

private fun options(values: Iterable<String>) = values.map { Option(it, it) }

/** Asks data sources for the values of variables and filters, each kind in its own way. */
internal class VariableQueries(private val rest: GrafanaRest) {
    /** @throws NotSupportedException when there's no way to ask [ds] */
    suspend fun find(name: String, saved: JSONObject, ds: DataSourceInfo, vars: Interpolator, moment: Moment): List<Option> {
        val text = saved.text(LEGACY_TEXT) ?: saved.text("query") ?: saved.text("definition")
        // In a text, a key next to it is only the one the app or Grafana added.
        val isText = saved.has(LEGACY_TEXT) || saved.keys().asSequence().all { it == "query" || it == "refId" || it == "definition" }
        if (text == null && isText) return emptyList()
        val type = ds.type
        return when {
            type.isPrometheus -> prometheus(ds, text ?: prometheusText(saved) ?: return emptyList(), vars, moment)
            type.isLoki -> loki(ds, saved, text.takeIf { isText }, vars, moment)
            type == TEST_DATA || type == "testdata" -> testData(ds, saved, text.takeIf { isText }, vars, moment)
            type == "graphite" -> graphite(ds, saved, text ?: return emptyList(), vars, moment)
            type == "elasticsearch" || type == "grafana-opensearch-datasource" -> elasticsearch(ds, saved, text, isText, vars, moment)
            type == "influxdb" -> influx(ds, text ?: return emptyList(), vars, moment)
            type == "cloudwatch" -> cloudWatch(ds, if (isText) cloudWatchObject(text ?: return emptyList()) else saved, vars)
            saved.text("rawSql") != null || isText && type.isSql -> {
                val query = if (isText) JSONObject().put("rawSql", text ?: return emptyList()) else saved
                sql(ds, query, vars, moment)
            }
            !ds.hasBackend || ds.uid.isEmpty() || ds.type == "datasource" -> throw NotSupportedException(ds.name.ifEmpty { ds.type })
            else -> anyBackend(ds, saved, text.takeIf { isText }, vars, moment, name)
        }
    }

    /** The names a filter can have. Empty when the data source has none. */
    suspend fun keys(ds: DataSourceInfo, filters: List<AdHocFilter>, moment: Moment): List<Option> = when {
        ds.type.isPrometheus -> prometheusLabels(ds, selector(filters), moment).let(::options)
        ds.type.isLoki -> lokiList(ds, "labels", selector(filters), moment).let(::options)
        ds.type == "influxdb" -> influxTables(ds, "SHOW TAG KEYS", moment).let(::options)
        ds.type == "elasticsearch" -> elasticsearchFields(ds, emptySet())
        ds.type == "graphite" -> graphiteTags(ds, "tags", emptyMap(), moment)
        else -> emptyList()
    }

    suspend fun values(ds: DataSourceInfo, key: String, filters: List<AdHocFilter>, moment: Moment): List<Option> = when {
        ds.type.isPrometheus -> prometheusValues(ds, key, selector(filters), moment).let(::options)
        ds.type.isLoki -> lokiList(ds, "label/${percentEncode(key)}/values", selector(filters), moment).let(::options)
        ds.type == "influxdb" -> influxTables(ds, "SHOW TAG VALUES WITH KEY = \"${key.replace("\"", "\\\"")}\"", moment).let(::options)
        ds.type == "elasticsearch" -> elasticsearchTerms(ds, JSONObject().put("field", key), moment)
        ds.type == "graphite" -> graphiteTags(ds, "values", mapOf("tag" to key), moment)
        else -> emptyList()
    }

    private fun selector(filters: List<AdHocFilter>) = filters.takeIf { it.isNotEmpty() }?.let { "{${labelFilters(it)}}" }

    // Prometheus

    private suspend fun prometheus(ds: DataSourceInfo, saved: String, vars: Interpolator, moment: Moment): List<Option> {
        val step = ds.settings.text("timeInterval") ?: "15s"
        val scoped = mapOf("__interval" to ScopedVar(step), "__interval_ms" to ScopedVar(intervalMs(step) ?: 15_000L))
        val query = vars.replace(saved, scoped, "prometheus").trim()
        LABEL_NAMES.matchEntire(query)?.let { m ->
            val metric = m.groupValues[1]
            return options(prometheusLabels(ds, if (metric.isBlank()) null else "{__name__=~\".*$metric.*\"}", moment).filter { metric.isBlank() || it != "__name__" })
        }
        LABEL_VALUES.matchEntire(query)?.let { m ->
            val selector = m.groupValues[1].takeIf { it.isNotBlank() && it.replace(" ", "") != "{}" }
            return options(prometheusValues(ds, m.groupValues[2].trim(), selector, moment))
        }
        METRICS.matchEntire(query)?.let { return options(prometheusValues(ds, "__name__", "{__name__=~\"${it.groupValues[1]}\"}", moment)) }
        QUERY_RESULT.matchEntire(query)?.let { return prometheusResult(ds, it.groupValues[1].replace(LINE_BREAKS, ""), moment) }
        if (query.isEmpty() || query in EMPTY_CALLS) return emptyList()
        val series = getObject(ds, "api/v1/series", listOf("match[]" to query) + moment.seconds())
        return series.arr("data")?.objects().orEmpty().map { labels -> seriesName(labels) }.let(::options)
    }

    /** For a query of the editor that lacks the text it stands for. */
    private fun prometheusText(o: JSONObject): String? = when (o.text("qryType")) {
        "0" -> "label_names(${o.text("match").orEmpty()})"
        "1" -> o.text("label")?.let { label ->
            val filters = o.arr("labelFilters")?.objects().orEmpty().joinToString(",") { "${it.text("label")}${it.text("op")}\"${it.text("value").orEmpty()}\"" }
            val selector = o.text("metric").orEmpty() + if (filters.isEmpty()) "" else "{$filters}"
            if (selector.isEmpty()) "label_values($label)" else "label_values($selector,$label)"
        }
        "2" -> o.text("metric")?.let { "metrics($it)" }
        "3" -> o.text("varQuery")?.let { "query_result($it)" }
        "4" -> o.text("seriesQuery")
        "5" -> o.text("classicQuery")
        else -> null
    }

    private suspend fun prometheusLabels(ds: DataSourceInfo, selector: String?, moment: Moment): List<String> =
        getObject(ds, "api/v1/labels", moment.seconds() + listOfNotNull(selector?.let { "match[]" to it })).strings("data")

    private suspend fun prometheusValues(ds: DataSourceInfo, label: String, selector: String?, moment: Moment): List<String> {
        val path = "api/v1/label/${percentEncode(escapeLabel(label.removeSurrounding("\"")))}/values"
        return getObject(ds, path, listOf("limit" to "40000") + moment.seconds() + listOfNotNull(selector?.let { "match[]" to it })).strings("data")
    }

    /** `up{instance="a",job="b"} 1 1700000000000` for each series, for the variable's regular expression to pick from. */
    private suspend fun prometheusResult(ds: DataSourceInfo, query: String, moment: Moment): List<Option> {
        val data = getObject(ds, "api/v1/query", listOf("query" to query, "time" to plainText(moment.window.to / 1000.0))).obj("data")
        if (data?.str("resultType") == "scalar" || data?.str("resultType") == "string") return options(listOfNotNull(data.arr("result")?.opt(1)?.toString()))
        return data?.arr("result")?.objects().orEmpty().mapNotNull { series ->
            val sample = series.arr("value") ?: return@mapNotNull null
            "${seriesName(series.obj("metric") ?: JSONObject())} ${sample.opt(1)} ${plainText(sample.optDouble(0) * 1000)}"
        }.let(::options)
    }

    private fun seriesName(labels: JSONObject): String = labels.str("__name__").orEmpty() +
        labels.keys().asSequence().filter { it != "__name__" }.sorted().joinToString(",", "{", "}") { "$it=\"${labels.opt(it)}\"" }

    // Loki

    private suspend fun loki(ds: DataSourceInfo, saved: JSONObject, text: String?, vars: Interpolator, moment: Moment): List<Option> {
        fun fill(value: String?) = value?.let { vars.replace(it, format = "prometheus").trim() }?.takeIf { it.isNotEmpty() }
        if (text != null) {
            val query = fill(text) ?: return emptyList()
            if (LABEL_NAMES.matches(query)) return options(lokiList(ds, "labels", null, moment))
            val (stream, label) = LABEL_VALUES.matchEntire(query)?.destructured ?: return emptyList()
            return options(lokiList(ds, "label/${percentEncode(label.trim())}/values", stream.takeIf { it.isNotBlank() }, moment))
        }
        val label = fill(saved.text("label"))
        val stream = fill(saved.text("stream"))
        return when (saved.text("type")) {
            "0" -> options(lokiList(ds, "labels", null, moment))
            "2" -> if (label == null || stream == null) emptyList() else options(lokiList(ds, "detected_field/${percentEncode(label)}/values", stream, moment))
            else -> if (label == null) emptyList() else options(lokiList(ds, "label/${percentEncode(label)}/values", stream, moment))
        }
    }

    private suspend fun lokiList(ds: DataSourceInfo, path: String, stream: String?, moment: Moment): List<String> {
        val window = moment.window
        val params = listOfNotNull(stream?.let { "query" to it }, "start" to "${window.from}000000", "end" to "${window.to}000000")
        val answer = getObject(ds, path, params, proxied = "loki/api/v1/$path")
        return answer.strings("data").ifEmpty { answer.strings("values") }
    }

    // TestData

    private suspend fun testData(ds: DataSourceInfo, saved: JSONObject, text: String?, vars: Interpolator, moment: Moment): List<Option> {
        val scenario = saved.text("scenarioId")
        if (scenario != null && scenario != "variables-query") return anyBackend(ds, saved, null, vars, moment, "A")
        return options(testTree(vars.replace(text ?: saved.text("stringInput") ?: return emptyList(), ANYTHING_GLOB)))
    }

    // SQL

    private suspend fun sql(ds: DataSourceInfo, saved: JSONObject, vars: Interpolator, moment: Moment): List<Option> {
        val query = vars.replaceAll(saved, ANYTHING_SQL, "sql") as JSONObject
        if (!query.has("format") && ds.type.isSql) query.put("format", "table")
        val meta = saved.obj("meta")
        return ask(ds, query.also { it.remove("meta") }, moment).flatMap { it.toSqlOptions(meta?.text("textField"), meta?.text("valueField")) }.distinctBy { it.text }
    }

    // InfluxDB

    private suspend fun influx(ds: DataSourceInfo, saved: String, vars: Interpolator, moment: Moment): List<Option> {
        val isSql = ds.settings.text("version") == "SQL"
        val query = if (isSql) vars.replace(saved, format = "sql") else vars.replaceInfluxQl(saved)
        val window = moment.window
        return options(influxTables(ds, query.replace("\$timeFilter", "time >= ${window.from}ms and time <= ${window.to}ms"), moment))
    }

    private suspend fun influxTables(ds: DataSourceInfo, text: String, moment: Moment): List<String> {
        val query = JSONObject().put("query", text).put("rawQuery", true)
        if (ds.settings.text("version") == "SQL") query.put("rawSql", text).put("format", "table")
        return ask(ds, query, moment)
            .mapNotNull { table -> table.columns.firstOrNull { it.type == "string" } ?: table.columns.firstOrNull { it.type != "time" } }
            .flatMap { it.texts() }.filterNotNull().distinct()
    }

    // Elasticsearch

    private suspend fun elasticsearch(
        ds: DataSourceInfo, saved: JSONObject, text: String?, isText: Boolean, vars: Interpolator, moment: Moment,
    ): List<Option> {
        if (!isText) return sql(ds, vars.replaceAll(saved, format = "lucene") as JSONObject, Interpolator.None, moment)
        val query = parseObject(text ?: return emptyList())?.let { vars.replaceAll(it, format = "lucene") as JSONObject } ?: return emptyList()
        return when (query.text("find")) {
            "fields" -> elasticsearchFields(ds, query.arr("type")?.toList()?.map(::plainText)?.toSet() ?: setOfNotNull(query.text("type")))
            "terms" -> elasticsearchTerms(ds, query, moment)
            else -> emptyList()
        }
    }

    private suspend fun elasticsearchTerms(ds: DataSourceInfo, terms: JSONObject, moment: Moment): List<Option> {
        val byCount = terms.text("orderBy") == "doc_count"
        val order = terms.text("order") ?: if (byCount) "desc" else "asc"
        val settings = JSONObject().put("min_doc_count", "1").put("size", terms.text("size") ?: "500")
            .put("order", order).put("orderBy", if (byCount) "_count" else "_term")
        val query = JSONObject().put("query", terms.text("query") ?: "").put("timeField", ds.settings.text("timeField") ?: "@timestamp")
            .put("metrics", JSONArray().put(JSONObject().put("id", "1").put("type", "count")))
            .put("bucketAggs", JSONArray().put(JSONObject().put("id", "2").put("type", "terms").put("field", terms.text("field") ?: "").put("settings", settings)))
        return ask(ds, query, moment).flatMap { it.columns.firstOrNull()?.texts().orEmpty() }.filterNotNull().distinct().let(::options)
    }

    private suspend fun elasticsearchFields(ds: DataSourceInfo, types: Set<String>): List<Option> {
        // An index for each day, "[logs-]YYYY.MM.DD", has the same fields as all others.
        val index = ds.settings.text("index").orEmpty().trimEnd('/').let { if ('[' in it) it.replace(DAILY_INDEX) { m -> m.groupValues[1].ifEmpty { "*" } } else it }
        val path = if (index.isEmpty()) "_field_caps" else "${percentEncode(index, "*,")}/_field_caps"
        val fields = getObject(ds, path, listOf("fields" to "*")).obj("fields") ?: return emptyList()
        return fields.keys().asSequence().filter { name ->
            val kinds = fields.obj(name) ?: return@filter false
            kinds.keys().asSequence().any { kind ->
                kind != "object" && kinds.obj(kind)?.optBoolean("metadata_field") != true && (types.isEmpty() || kind in types || ELASTIC_TYPES[kind] in types)
            }
        }.sorted().toList().let(::options)
    }

    // Graphite

    private suspend fun graphite(ds: DataSourceInfo, saved: JSONObject, text: String, vars: Interpolator, moment: Moment): List<Option> {
        val kind = saved.text("queryType")
        if (kind == "Value" || kind == "Metric Name") {
            val tables = ask(ds, JSONObject().put("target", vars.replace(saved.text("target") ?: text)).put("textEditor", true), moment)
            return tables.flatMap { table ->
                val value = table.columns.firstOrNull { it.type == "number" } ?: return@flatMap emptyList()
                if (kind == "Value") value.texts().filterNotNull().filter { it != "0" } else listOf(value.shownName ?: value.name)
            }.distinct().let(::options)
        }
        val query = vars.replace(saved.text("target")?.takeIf { saved.text("query") == null } ?: text, ANYTHING_GLOB).trim()
        GRAPHITE_VALUES.matchEntire(query)?.let { m ->
            val parts = m.groupValues[1].split(OUTSIDE_BRACES).map { it.trim() }.filter { it.isNotEmpty() }
            return graphiteTags(ds, "values", mapOf("tag" to (parts.firstOrNull() ?: return emptyList())), moment, parts.drop(1))
        }
        GRAPHITE_TAGS.matchEntire(query)?.let { m -> return graphiteTags(ds, "tags", emptyMap(), moment, m.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }) }
        val expand = GRAPHITE_EXPAND.matchEntire(query)?.groupValues?.get(1)
        val answer = graphiteCall(ds, if (expand != null) "metrics/expand" else "metrics/find", listOf("query" to (expand ?: query)), moment)
        return (parseArray(answer) ?: parseObject(answer)?.arr("results"))?.toList().orEmpty()
            .map { plainText((it as? Map<*, *>)?.get("text") ?: it) }.let(::options)
    }

    private suspend fun graphiteTags(ds: DataSourceInfo, what: String, params: Map<String, String>, moment: Moment, expressions: List<String> = emptyList()): List<Option> =
        parseArray(graphiteCall(ds, "tags/autoComplete/$what", params.toList() + ("limit" to "10000") + expressions.map { "expr" to it }, moment))
            ?.toList().orEmpty().map(::plainText).let(::options)

    /** Newer servers take a request to the data source, all others pass it on to Graphite itself. */
    private suspend fun graphiteCall(ds: DataSourceInfo, path: String, params: List<Pair<String, String>>, moment: Moment): String {
        val all = params + listOf("from" to "${moment.window.from / 1000}", "until" to "${moment.window.to / 1000}")
        val body = JSONObject()
        all.forEach { (key, value) -> if (key == "expr") body.put(key, (body.optJSONArray(key) ?: JSONArray()).put(value)) else body.put(key, value) }
        val answer = fetch(rest.session.request("api/datasources/uid/${percentEncode(ds.uid)}/resources/$path").post(body.toBody()).build())
        if (answer.ok) return answer.body
        return send("api/datasources/proxy/uid/${percentEncode(ds.uid)}/$path", all).orThrow().body
    }

    // CloudWatch

    /** The older texts, such as `dimension_values(us-east-1, AWS/EC2, CPUUtilization, InstanceId)`, as the object of newer ones. */
    private fun cloudWatchObject(text: String): JSONObject {
        val (name, inside) = CALL.matchEntire(text.trim())?.destructured ?: return JSONObject()
        // The last argument may be JSON with commas of its own.
        val args = inside.substringBefore('{').split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val filters = if ('{' in inside) parseObject(JSON_VARIABLE.replace("{" + inside.substringAfter('{')) { "\"\${${it.groupValues[1]}}\"" }) else null
        fun query(type: String, vararg keys: String) = JSONObject().put("queryType", type).also { o -> keys.forEachIndexed { i, key -> args.getOrNull(i)?.let { o.put(key, it) } } }
        return when (name) {
            "regions", "namespaces", "statistics" -> query(name)
            "metrics" -> query("metrics", "namespace", "region")
            "dimension_keys" -> query("dimensionKeys", "namespace", "region")
            "dimension_values" -> query("dimensionValues", "region", "namespace", "metricName", "dimensionKey").put("dimensionFilters", filters)
            "ebs_volume_ids" -> query("ebsVolumeIDs", "region", "instanceID")
            "ec2_instance_attribute" -> query("ec2InstanceAttributes", "region", "attributeName").put("ec2Filters", filters)
            "resource_arns" -> query("resourceARNs", "region", "resourceType").put("tags", filters)
            else -> JSONObject()
        }
    }

    private suspend fun cloudWatch(ds: DataSourceInfo, query: JSONObject, vars: Interpolator): List<Option> {
        fun fill(key: String) = vars.replace(query.text(key).orEmpty()).trim()
        val region = fill("region").let { if (it.isEmpty() || it == "default") ds.settings.text("defaultRegion").orEmpty() else it }
        fun filters(key: String) = JSONObject().also { filled ->
            val from = query.obj(key) ?: return@also
            from.keys().forEach { name ->
                val values = (from.opt(name) as? JSONArray)?.toList() ?: listOf(from.opt(name))
                val several = values.flatMap { v -> vars.replace(plainText(v), format = "json").let { t -> parseArray(t)?.toList()?.map(::plainText) ?: listOf(t) } }
                filled.put(vars.replace(name), JSONArray(several))
            }
        }.toString()
        suspend fun list(path: String, vararg params: Pair<String, String>): List<Option> =
            parseArray(resource(ds, path, listOf("region" to region) + params, proxied = null).body)?.toList().orEmpty().map(::cloudWatchOption).filter { it.value.isNotEmpty() }
        val account = "accountId" to fill("accountId")
        val metric = arrayOf("namespace" to fill("namespace"), account)
        return when (query.text("queryType")) {
            "regions" -> options(listOf("default")) + list("regions")
            "namespaces" -> list("namespaces")
            "metrics" -> if (fill("namespace").isEmpty()) emptyList() else list("metrics", *metric)
            "dimensionKeys" -> list("dimension-keys", *metric, "metricName" to fill("metricName"), "dimensionFilters" to filters("dimensionFilters"))
            "dimensionValues" -> if (fill("metricName").isEmpty() || fill("dimensionKey").isEmpty()) emptyList() else list(
                "dimension-values", *metric, "metricName" to fill("metricName"), "dimensionKey" to fill("dimensionKey"), "dimensionFilters" to filters("dimensionFilters"),
            )
            "ebsVolumeIDs" -> list("ebs-volume-ids", "instanceId" to fill("instanceID"))
            "ec2InstanceAttributes" -> list("ec2-instance-attribute", "attributeName" to fill("attributeName"), "filters" to filters("ec2Filters"))
            "resourceARNs" -> list("resource-arns", "resourceType" to fill("resourceType"), "tags" to filters("tags"))
            "logGroups" -> list("log-groups", account, "logGroupNamePrefix" to fill("logGroupPrefix"), "listAllLogGroups" to "true")
            "accounts" -> list("accounts").let { if (it.isEmpty()) it else listOf(Option("All", "all")) + it }
            "statistics" -> options(listOf("Average", "Maximum", "Minimum", "Sum", "SampleCount", "IQM"))
            else -> emptyList()
        }
    }

    /** `{"value": "AWS/EC2"}`, `{"value": {"name": …}}` or `{"text": …, "value": …}`. */
    private fun cloudWatchOption(item: Any?): Option {
        val outer = item as? Map<*, *> ?: return Option(plainText(item), plainText(item))
        val inner = outer["value"] as? Map<*, *>
        val value = plainText(inner?.let { it["arn"] ?: it["name"] } ?: outer["value"])
        if (inner != null && inner["id"] != null) return Option(plainText(inner["label"]).ifEmpty { plainText(inner["id"]) }, plainText(inner["id"]))
        return Option(plainText(inner?.get("name") ?: outer["label"] ?: outer["text"]).ifEmpty { value }, value)
    }

    // Everything else

    private suspend fun anyBackend(ds: DataSourceInfo, saved: JSONObject, text: String?, vars: Interpolator, moment: Moment, name: String): List<Option> {
        // It's not known which field such a data source reads a text from.
        val query = if (text == null) saved else JSONObject().put("query", text).put("rawSql", text).put("rawQuery", true)
        val filled = vars.replaceAll(query, ANYTHING_GLOB, if (text != null || saved.has("rawSql")) "sql" else null) as JSONObject
        return ask(ds, filled.put("refId", name), moment).let(::toOptions)
    }

    /** Runs one query. A failure is thrown with the data source's words. */
    private suspend fun ask(ds: DataSourceInfo, query: JSONObject, moment: Moment): List<Table> {
        val refId = query.text("refId") ?: "A".also { query.put("refId", it) }
        query.put("datasource", JSONObject().put("uid", ds.uid).put("type", ds.type)).put("intervalMs", 60_000).put("maxDataPoints", 1000)
        val body = JSONObject().put("from", "${moment.window.from}").put("to", "${moment.window.to}").put("queries", JSONArray().put(query))
        val (code, answer) = rest.post("api/ds/query", body)
        val result = answer.obj("results")?.let { it.obj(refId) ?: it.keys().asSequence().firstNotNullOfOrNull { key -> it.obj(key) } }
        result?.text("error")?.let { throw HttpStatusException(code, it) }
        if (code !in 200..299) throw HttpStatusException(code, answer.text("message") ?: "HTTP $code")
        return result?.arr("frames")?.objects().orEmpty().map(::readTable)
    }

    private suspend fun getObject(ds: DataSourceInfo, path: String, params: List<Pair<String, String>>, proxied: String? = path): JSONObject =
        parseObject(resource(ds, path, params, proxied).body) ?: JSONObject()

    /** Asks the data source through its plugin. An older server may only pass requests on, to [proxied]. */
    private suspend fun resource(ds: DataSourceInfo, path: String, params: List<Pair<String, String>>, proxied: String? = path): HttpResult {
        val answer = send("api/datasources/uid/${percentEncode(ds.uid)}/resources/$path", params)
        if (answer.ok || proxied == null || answer.code !in NO_SUCH_RESOURCE) return answer.orThrow()
        return send("api/datasources/proxy/uid/${percentEncode(ds.uid)}/$proxied", params).let { if (it.ok) it else answer.orThrow() }
    }

    private suspend fun send(path: String, params: List<Pair<String, String>>): HttpResult {
        val query = params.joinToString("&") { (key, value) -> "${percentEncode(key)}=${percentEncode(value)}" }
        return fetch(rest.session.request(if (query.isEmpty()) path else "$path?$query").header("Accept", "application/json").get().build())
    }

    /** Grafana passes on what a data source answers. When that is "unauthorized", only the server knows whether the user's own session is over. */
    private suspend fun fetch(request: Request): HttpResult = try {
        rest.session.fetch(request)
    } catch (_: UnauthorizedException) {
        rest.text("api/user")
        HttpResult(401, "Authentication to data source failed")
    }

    private fun HttpResult.orThrow(): HttpResult = if (ok) this else throw HttpStatusException(
        code, parseObject(body)?.let { it.text("message") ?: it.text("error") } ?: body.trim().lineSequence().first().take(200).ifEmpty { "HTTP $code" },
    )

    private companion object {
        const val TEST_DATA = "grafana-testdata-datasource"
        val NO_SUCH_RESOURCE = setOf(404, 405, 501)
        val ANYTHING_GLOB = mapOf("__searchFilter" to ScopedVar("*"))
        val ANYTHING_SQL = mapOf("__searchFilter" to ScopedVar("%"))
        val LINE_BREAKS = Regex("[\\r\\n]+")
        val LABEL_NAMES = Regex("label_names\\((.*)\\)")
        val LABEL_VALUES = Regex("label_values\\((?:(.+),\\s*)?(.+)\\)", RegexOption.DOT_MATCHES_ALL)
        val METRICS = Regex("metrics\\((.+)\\)")
        val QUERY_RESULT = Regex("query_result\\((.+)\\)", RegexOption.DOT_MATCHES_ALL)
        val EMPTY_CALLS = setOf("label_values()", "metrics()", "query_result()")
        val GRAPHITE_VALUES = Regex("tag_values\\((.*)\\)")
        val GRAPHITE_TAGS = Regex("tags\\((.*)\\)")
        val GRAPHITE_EXPAND = Regex("expand\\((.*)\\)")
        val OUTSIDE_BRACES = Regex(",(?![^{]*\\})")
        val CALL = Regex("(\\w+)\\((.*)\\)")
        val JSON_VARIABLE = Regex("\\$\\{(\\w+):json\\}")
        val DAILY_INDEX = Regex("\\[([^\\]]*)\\]|[^\\[\\]]+")
        val ELASTIC_TYPES = mapOf(
            "float" to "number", "double" to "number", "integer" to "number", "long" to "number", "scaled_float" to "number", "histogram" to "number",
            "date_nanos" to "date", "text" to "string",
        )
    }
}

private val String.isPrometheus get() = "prometheus" in this
private val String.isLoki get() = this == "loki"

/** Grafana's own. Others also take SQL, but not all of them the same `format`. */
private val String.isSql get() = "mysql" in this || "postgres" in this || "mssql" in this

private fun Moment.seconds() = listOf("start" to "${window.from / 1000}", "end" to "${window.to / 1000}")
private fun JSONObject.strings(key: String): List<String> = arr(key)?.toList().orEmpty().map(::plainText)

private val PLAIN_LABEL = Regex("[A-Za-z_][A-Za-z0-9_]*")

/** How Prometheus wants label names with other letters in a path. */
private fun escapeLabel(label: String): String = if (PLAIN_LABEL.matches(label)) label else buildString {
    append("U__")
    label.codePoints().forEach { c ->
        when {
            c == '_'.code -> append("__")
            c < 128 && c.toChar().isLetterOrDigit() -> appendCodePoint(c)
            else -> append('_').append(c.toString(16).uppercase()).append('_')
        }
    }
}

private val INFLUX_REGEX = Regex("([=!]~\\s*)(/(?:\\\\/|[^/])*/)")

/** Escapes values that are put into a regular expression, and leaves others as they are. */
fun Interpolator.replaceInfluxQl(query: String, scoped: Map<String, ScopedVar> = emptyMap()): String {
    if (!mayHaveVariables(query)) return query
    val filled = StringBuilder()
    var end = 0
    // Piece by piece, so that a value with a slash isn't taken for the end of an expression.
    for (m in INFLUX_REGEX.findAll(query)) {
        filled.append(replace(query.substring(end, m.range.first), scoped, "influxql")).append(replace(m.value, scoped, "regex"))
        end = m.range.last + 1
    }
    return filled.append(replace(query.substring(end), scoped, "influxql")).toString()
}

private const val TEST_LETTERS = "ABCDEFGH"

/**
 * The made-up tree of the TestData source: each of A to H has AA to AH below it, and so on for six levels.
 * "*" is everything at a level, "{A,B}" some, and a name that starts with "value" is taken as it is.
 */
internal fun testTree(query: String): List<String> {
    fun below(name: String) = if (name.length > 5) emptyList() else TEST_LETTERS.map { name + it }
    val steps = query.split('.')
    fun look(names: List<String>, at: Int): List<String> {
        val step = steps.getOrNull(at)
        if (step == null || step == "*") return names
        val wanted = if (step.startsWith("{")) step.filter { it != '{' && it != '}' }.split(',') else listOf(step)
        return names.flatMap { name ->
            wanted.flatMap { w ->
                when {
                    '*' in w -> if (name.startsWith(w.replaceFirst("*", ""), ignoreCase = true)) look(listOf(name), at + 1) else emptyList()
                    name == w -> look(below(name), at + 1)
                    else -> emptyList()
                }
            }
        }
    }
    return if (query.startsWith("value")) listOf(query) else look(below(""), 0)
}

internal class Column(val name: String, val shownName: String?, val type: String, private val values: JSONArray) {
    fun texts(): List<String?> = (0 until values.length()).map { i -> values.opt(i)?.takeIf { it != JSONObject.NULL }?.let(::plainText) }
}

/** A frame of api/ds/query, only as far as variables need it. */
internal class Table(val columns: List<Column>)

internal fun readTable(frame: JSONObject): Table {
    val values = frame.obj("data")?.arr("values")
    return Table(
        frame.obj("schema")?.arr("fields")?.objects().orEmpty().mapIndexed { i, f ->
            val config = f.obj("config")
            Column(f.text("name").orEmpty(), config?.text("displayName") ?: config?.text("displayNameFromDS"), f.text("type") ?: "other", values?.optJSONArray(i) ?: JSONArray())
        },
    )
}

/** Columns `__text` and `__value`, or those named in the query; without them, every value of every column. */
internal fun Table.toSqlOptions(textField: String?, valueField: String?): List<Option> {
    val text = columns.firstOrNull { it.name == (textField ?: "__text") }
    val value = columns.firstOrNull { it.name == (valueField ?: "__value") }
    if (text != null && value != null || (textField ?: valueField) != null && (text ?: value) != null) {
        return (text ?: value)!!.texts().zip((value ?: text)!!.texts()) { t, v -> Option(t.orEmpty(), v.orEmpty()) }
    }
    return options(columns.flatMap { it.texts() }.filterNotNull())
}

/** Columns "text" and "value", else the first one with texts or numbers. The other columns can be had with `${name.column}`. */
internal fun toOptions(tables: List<Table>): List<Option> = tables.flatMap { table ->
    fun Column.named(name: String) = (shownName ?: this.name).lowercase().removePrefix("__") == name
    val columns = table.columns.filter { it.type == "string" || it.type == "number" }
    val value = columns.firstOrNull { it.named("value") }
    val text = columns.firstOrNull { it.named("text") && it.type == "string" }
    val values = (value ?: text ?: columns.firstOrNull())?.texts() ?: return@flatMap emptyList()
    val texts = (text ?: value)?.texts() ?: values
    val others = columns.filter { it !== value && it !== text }.map { it.name.lowercase() to it.texts() }
    values.indices.mapNotNull { i ->
        val v = values[i] ?: texts[i] ?: return@mapNotNull null
        Option(texts[i] ?: v, v, if (value == null && text == null && others.size < 2) emptyMap() else others.associate { (name, all) -> name to all.getOrNull(i) })
    }
}
