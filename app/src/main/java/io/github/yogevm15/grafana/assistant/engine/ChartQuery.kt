package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONArray
import org.json.JSONObject
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.max

/**
 * "now-6h", "now-1d/d", epoch ms or an ISO time, as Grafana reads them; null when it's none of them. Like there, a week
 * starts on Sunday unless a dashboard says otherwise, and the fiscal year ("now/fy") is the calendar year.
 */
fun parseTime(text: String, now: Instant, zone: ZoneId, roundUp: Boolean, weekStart: DayOfWeek = DayOfWeek.SUNDAY): Long? {
    val t = text.trim()
    if (Regex("\\d{12,}").matches(t)) return t.toLongOrNull()
    if (!t.startsWith("now")) {
        return tryParse { OffsetDateTime.parse(t).toInstant() }
            ?: tryParse { LocalDateTime.parse(t.replace(' ', 'T')).atZone(zone).toInstant() }
            ?: tryParse { LocalDate.parse(t).atStartOfDay(zone).toInstant() }
    }
    val math = t.removePrefix("now")
    if (!Regex("([+-]\\d+[smhdwMQy]|/f?[smhdwMQy])*").matches(math)) return null
    var time = now.atZone(zone)
    for (m in Regex("([+-])(\\d+)([smhdwMQy])|/f?([smhdwMQy])").findAll(math)) {
        val (sign, n, unit, round) = m.destructured
        time = try {
            if (round.isNotEmpty()) startOf(time, round, weekStart).let { if (roundUp) plus(it, 1, round).minus(1, ChronoUnit.MILLIS) else it }
            else plus(time, if (sign == "-") -n.toLong() else n.toLong(), unit)
        } catch (_: RuntimeException) {
            return null
        }
    }
    return time.toInstant().toEpochMilli()
}

private fun tryParse(parse: () -> Instant): Long? = try {
    parse().toEpochMilli()
} catch (_: DateTimeParseException) {
    null
} catch (_: DateTimeException) {
    null
}

private fun plus(t: ZonedDateTime, n: Long, unit: String): ZonedDateTime = when (unit) {
    "s" -> t.plusSeconds(n)
    "m" -> t.plusMinutes(n)
    "h" -> t.plusHours(n)
    "d" -> t.plusDays(n)
    "w" -> t.plusWeeks(n)
    "M" -> t.plusMonths(n)
    "Q" -> t.plusMonths(3 * n)
    else -> t.plusYears(n)
}

private fun startOf(t: ZonedDateTime, unit: String, weekStart: DayOfWeek): ZonedDateTime = when (unit) {
    "s" -> t.truncatedTo(ChronoUnit.SECONDS)
    "m" -> t.truncatedTo(ChronoUnit.MINUTES)
    "h" -> t.truncatedTo(ChronoUnit.HOURS)
    else -> t.truncatedTo(ChronoUnit.DAYS).let {
        when (unit) {
            "w" -> it.with(TemporalAdjusters.previousOrSame(weekStart))
            "M" -> it.withDayOfMonth(1)
            "Q" -> it.withMonth((it.monthValue - 1) / 3 * 3 + 1).withDayOfMonth(1)
            "y" -> it.withDayOfYear(1)
            else -> it
        }
    }
}

class BadChartException(message: String) : Exception(message)

/** Checks the model's arguments and turns them into a chart, or says what is wrong. */
fun chartFromArgs(args: JSONObject, typeOf: (String) -> String?, now: Instant, zone: ZoneId): ChartSpec {
    val uid = args.str("datasourceUid").orEmpty()
    val dsType = uid.takeIf { it.isNotEmpty() }?.let(typeOf)
        ?: throw BadChartException("There is no data source with the UID \"$uid\". Find it with list_datasources.")
    val queries = args.arr("queries")?.objects().orEmpty()
    if (queries.isEmpty()) {
        throw BadChartException(
            "queries must have at least one query object, written as in a panel (e.g. {\"expr\": \"up\"} for Prometheus, " +
                "{\"rawSql\": \"…\", \"format\": \"time_series\"} for SQL).",
        )
    }
    fun time(key: String, fallback: String, roundUp: Boolean) =
        parseTime(args.opt(key)?.toString()?.takeIf { it.isNotBlank() && it != "null" } ?: fallback, now, zone, roundUp)
    val from = time("from", "now-1h", false)
    val to = time("to", "now", true)
    if (from == null || to == null || from >= to) {
        throw BadChartException("from and to must be a valid time range, e.g. \"now-6h\" and \"now\", or ISO times.")
    }
    val built = queries.mapIndexed { i, q ->
        JSONObject().also { o ->
            if (dsType in PROMETHEUS_TYPES) o.put("range", true).put("instant", false).put("legendFormat", "__auto")
            if (q.str("rawSql") != null) o.put("rawQuery", true).put("editorMode", "code").put("format", "time_series")
            q.keys().forEach { k -> o.put(k, q.get(k)) }
            o.put("refId", q.str("refId")?.takeIf { it.isNotEmpty() } ?: ('A' + i % 26).toString())
            o.put("datasource", JSONObject().put("uid", uid).put("type", dsType))
        }
    }
    return ChartSpec(
        title = args.str("title")?.trim()?.ifEmpty { null } ?: "Chart",
        type = ChartType.of(args.str("type")),
        datasourceUid = uid,
        datasourceType = dsType,
        queries = JSONArray(built).toString(),
        from = from,
        to = to,
        unit = args.str("unit")?.ifEmpty { null },
        decimals = args.int("decimals")?.coerceIn(0, 10),
        stacked = args.opt("stacked") == true,
    )
}

private const val MAX_POINTS = 400

/** The body of POST api/ds/query for a chart. */
fun chartRequest(spec: ChartSpec): JSONObject {
    val interval = max(1000L, niceInterval((spec.to - spec.from) / MAX_POINTS))
    val queries = JSONArray(spec.queries).objects().onEach { q ->
        q.put("maxDataPoints", MAX_POINTS)
        q.put("intervalMs", interval)
        // Prometheus backends read the legend template; the web resolves the rest itself.
        if (q.str("legendFormat") == "__auto" && spec.datasourceType !in PROMETHEUS_TYPES) q.remove("legendFormat")
    }
    return JSONObject()
        .put("from", spec.from.toString())
        .put("to", spec.to.toString())
        .put("queries", JSONArray(queries))
}

private fun niceInterval(ms: Long): Long =
    longArrayOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400, 604800, 2592000)
        .map { it * 1000 }.firstOrNull { it >= ms } ?: ms

/** The path of Explore with these queries, below Grafana's base URL. */
fun explorePath(orgId: Long, datasourceUid: String, queries: JSONArray, from: String, to: String): String {
    val pane = JSONObject()
        .put("datasource", datasourceUid)
        .put("queries", queries)
        .put("range", JSONObject().put("from", from).put("to", to))
    val panes = java.net.URLEncoder.encode(JSONObject().put("a", pane).toString(), "UTF-8").replace("+", "%20")
    return "/explore?schemaVersion=1&orgId=$orgId&panes=$panes"
}

fun explorePath(orgId: Long, spec: ChartSpec): String =
    explorePath(orgId, spec.datasourceUid, JSONArray(spec.queries), spec.from.toString(), spec.to.toString())
