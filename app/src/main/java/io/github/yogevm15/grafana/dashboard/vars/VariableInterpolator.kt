package io.github.yogevm15.grafana.dashboard.vars

import io.github.yogevm15.grafana.assistant.engine.parseTime
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.data.GrafanaUser
import io.github.yogevm15.grafana.util.TimeRange
import java.time.Instant
import java.time.ZoneId
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONObject

/** The time range as of one moment. */
internal class Moment(val range: TimeRange, val now: Instant, val zone: ZoneId) {
    val window: TimeWindow by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val to = parseTime(range.to, now, zone, roundUp = true) ?: now.toEpochMilli()
        TimeWindow(parseTime(range.from, now, zone, roundUp = false) ?: (to - SIX_HOURS), to)
    }

    private companion object {
        const val SIX_HOURS = 6 * 3_600_000L
    }
}

/** Fills in variables as they were at one moment. Cheap to make: everything is looked up when it's asked for. */
internal class VariableInterpolator(
    private val states: List<VariableState>,
    private val dashboard: Dashboard,
    private val user: GrafanaUser,
    private val namespace: String,
    private val moment: Moment,
) : Interpolator {
    private val byName by lazy(LazyThreadSafetyMode.PUBLICATION) { states.associateBy { it.name } }

    override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?): String = replace(text, scoped, format, 0)

    private fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?, depth: Int): String {
        if (!mayHaveVariables(text)) return text
        return VARIABLE.replace(text) { m ->
            val written = m.groupValues[3].ifEmpty { m.groupValues[6] }.ifEmpty { format }
            valueOf(m.variableName(), m.groupValues[5], scoped, written, depth) ?: m.value
        }
    }

    private fun valueOf(name: String, path: String, scoped: Map<String, ScopedVar>, format: String?, depth: Int): String? {
        scoped[name]?.let { return ofScoped(name, it, path, format) }
        byName[name]?.let { return ofVariable(it, path, format, depth) }
        return ofGrafana(name, path.removePrefix("."), format)
    }

    private fun ofScoped(name: String, scoped: ScopedVar, path: String, format: String?): String {
        // A repeated panel's variable is still one of the dashboard, which knows how it has to be escaped.
        val variable = byName[name]?.variable as? Variable.Listed
        fun write(value: Any?, text: String): String = formatValue(value, format, Formatted(name, variable?.isMulti == true, variable?.includeAll == true, moment.zone, { text }))
        if (path.isEmpty()) return write(if (scoped.value.isObject()) scoped.text else scoped.value, scoped.text)
        val value = if (variable != null && !scoped.value.isObject()) {
            optionOf(name, plainText(scoped.value))?.let { valueIn(it, path) } ?: scoped.value
        } else {
            follow(scoped.value, path)
        }
        return write(value, plainText(value))
    }

    private fun optionOf(name: String, value: String): Option? = byName[name]?.options?.firstOrNull { it.value == value }

    private fun ofVariable(state: VariableState, path: String, format: String?, depth: Int): String {
        val variable = state.variable
        val listed = variable as? Variable.Listed
        val allValue = listed?.allValue?.takeIf { state.choice.isAll && it.isNotEmpty() }
        fun parameters() = encodeParameters(parametersOf(state))
        if (allValue != null) return when (format?.substringBefore(':')) {
            "text" -> state.choice.text
            "percentencode" -> percentEncode(allValue)
            "queryparam" -> parameters()
            // It may name other variables, and in Grafana nothing stops it from naming itself.
            else -> if (depth < MAX_DEPTH) replace(allValue, emptyMap(), null, depth + 1) else allValue
        }
        var value = valueOf(state)
        var text = if (variable is Variable.AdHoc) value.toString() else state.choice.text
        if (path.isNotEmpty() && listed != null) {
            value = when (value) {
                is List<*> -> path.trim('.', '[', ']').toIntOrNull()?.let { value.getOrNull(it) } ?: value.map { v -> optionOf(state.name, v.toString())?.let { valueIn(it, path) } ?: v }
                else -> optionOf(state.name, value.toString())?.let { valueIn(it, path) } ?: ""
            }
            text = (value as? List<*>)?.joinToString(" + ") { plainText(it) } ?: plainText(value)
        }
        return formatValue(
            value, format,
            Formatted(
                state.name, listed?.isMulti == true || variable is Variable.GroupBy, listed?.includeAll == true, moment.zone, { text },
                if (path.isEmpty() && variable !is Variable.Constant) ::parameters else null,
            ),
        )
    }

    /** A text, or a list when more than one can be picked. */
    fun valueOf(state: VariableState): Any {
        val picked = state.choice.values
        return when (val v = state.variable) {
            is Variable.Listed -> when {
                state.choice.isAll -> state.options.map { it.value }.filter { it != Choice.ALL }
                v.isMulti -> picked
                else -> picked.firstOrNull().orEmpty()
            }
            is Variable.GroupBy -> picked
            is Variable.Interval -> picked.firstOrNull().orEmpty().let { if (it == AUTO) autoInterval(v, moment.window.span) else it }
            is Variable.AdHoc -> labelFilters(v.baseFilters + state.filters)
            else -> picked.firstOrNull().orEmpty()
        }
    }

    /** What a variable stands for, for comparing; null when there's none of that name. */
    fun valueOf(name: String): Any? = byName[name]?.let { state ->
        val allValue = (state.variable as? Variable.Listed)?.allValue
        if (state.choice.isAll && !allValue.isNullOrEmpty()) allValue else valueOf(state)
    }

    private fun ofGrafana(name: String, path: String, format: String?): String? {
        val span = moment.window.span
        fun plain(value: Any?, text: String = plainText(value)): String = formatValue(value, format, Formatted(name, zone = moment.zone, text = { text }))
        fun time(ms: Long) = plain(ms, formatMoment(Instant.ofEpochMilli(ms).atZone(moment.zone), "YYYY-MM-DD HH:mm:ss"))
        return when (name) {
            "__from" -> time(moment.window.from)
            "__to" -> time(moment.window.to)
            "__range" -> plain("${(span / 1000.0).roundToLong()}s")
            "__range_s" -> plain((span / 1000.0).roundToLong())
            "__range_ms" -> plain(span)
            "__timezone" -> plain(moment.zone.id)
            "__dashboard" -> plain(if (path == "uid") dashboard.uid else dashboard.title)
            "__org" -> plain(if (path == "name") user.orgName else user.orgId)
            "__user" -> plain(when (path) { "login" -> user.login; "email" -> user.email; else -> user.id })
            "__namespace" -> plain(namespace)
            "__url_time_range" -> encodeParameters(
                listOf("from" to moment.range.from, "to" to moment.range.to, "timezone" to (dashboard.timezone ?: "browser")),
            )
            "__all_variables" -> encodeParameters(states.flatMap(::parametersOf))
            else -> null
        }
    }

    private companion object {
        const val MAX_DEPTH = 3
    }
}

internal const val AUTO = "\$__auto"

internal val Choice.text: String get() = if (isAll) "All" else options.joinToString(" + ") { it.text }

private fun Any?.isObject(): Boolean = this is Map<*, *> || this is JSONObject || this is JSONArray || this is List<*> && any { it.isObject() }

private fun valueIn(option: Option, path: String): Any? = follow(option.properties, path) ?: when (path) {
    ".text" -> option.text
    ".value" -> option.value
    else -> ""
}

private val STEP = Regex("""\.?([^.\[\]]+)|\["([^"]*)"\]|\['([^']*)'\]|\[([^\]"']*)\]""")

/** Goes down `.a.b["c d"][0]` in maps, lists and JSON; null when there's nothing. */
internal fun follow(root: Any?, path: String): Any? {
    var at = root
    for (m in STEP.findAll(path)) {
        val key = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: ""
        val here = when (val value = at) {
            is JSONObject -> value.toMap()
            is JSONArray -> value.toList()
            else -> value
        }
        at = when (here) {
            is Map<*, *> -> when {
                key in here -> here[key]
                // The labels of a field: `${__field.labels.__values}`.
                key == "__values" -> here.values.map(::plainText).sorted().joinToString(", ")
                else -> key.toIntOrNull()?.let { here.values.elementAtOrNull(it) }
            }
            is List<*> -> key.toIntOrNull()?.let { here.getOrNull(it) } ?: here.firstOrNull { (it as? Map<*, *>)?.get("name") == key }
            else -> null
        }
        if (at == null) return null
    }
    return at
}

/** `a="b",c=~"d|e"`, as for Prometheus and Loki. */
internal fun labelFilters(filters: List<AdHocFilter>): String = filters.joinToString(",") { f ->
    fun exact(value: String) = value.replace("\\", "\\\\").replace("\n", "\\n").replace("\"", "\\\"")
    when (f.operator) {
        "=|" -> "${f.key}=~\"${f.values.joinToString("|") { exact(escapeLabelRegex(it)) }}\""
        "!=|" -> "${f.key}!~\"${f.values.joinToString("|") { exact(escapeLabelRegex(it)) }}\""
        else -> "${f.key}${f.operator}\"${exact(f.value)}\""
    }
}

private val LABEL_REGEX = Regex("""[*+?()|\\.\[\]{}^$]""")
private fun escapeLabelRegex(value: String) = LABEL_REGEX.replace(value) { "\\" + it.value }

private val INTERVAL = Regex("(\\d+(?:\\.\\d+)?)(ms|[Mwdhmsy])?")
private val UNIT_MS = mapOf("ms" to 1L, "s" to 1_000L, "m" to 60_000L, "h" to 3_600_000L, "d" to 86_400_000L, "w" to 604_800_000L, "M" to 2_592_000_000L, "y" to 31_536_000_000L)

/** "10s", also ">10s" and plain seconds, in ms. */
internal fun intervalMs(text: String): Long? = INTERVAL.matchEntire(text.trim().removePrefix(">"))?.let {
    (it.groupValues[1].toDouble() * UNIT_MS.getValue(it.groupValues[2].ifEmpty { "s" })).toLong()
}

/** Below each limit, the interval that is used. */
private val ROUND_INTERVALS = longArrayOf(
    10, 1, 15, 10, 35, 20, 75, 50, 150, 100, 350, 200, 750, 500, 1_500, 1_000, 3_500, 2_000, 7_500, 5_000, 12_500, 10_000, 17_500, 15_000,
    25_000, 20_000, 45_000, 30_000, 90_000, 60_000, 210_000, 120_000, 450_000, 300_000, 750_000, 600_000, 1_050_000, 900_000,
    1_500_000, 1_200_000, 2_700_000, 1_800_000, 5_400_000, 3_600_000, 9_000_000, 7_200_000, 16_200_000, 10_800_000, 32_400_000, 21_600_000,
    86_400_000, 43_200_000, 604_800_000, 86_400_000, 1_814_400_000, 604_800_000, 3_628_800_000, 2_592_000_000, Long.MAX_VALUE, 31_536_000_000,
)

/** The interval that splits [span] ms in about as many steps as the variable asks for, such as "5m". */
internal fun autoInterval(variable: Variable.Interval, span: Long): String {
    val step = span.toDouble() / variable.autoCount.coerceAtLeast(1)
    val rounded = ROUND_INTERVALS.indices.step(2).first { step < ROUND_INTERVALS[it] }.let { ROUND_INTERVALS[it + 1] }
    return intervalText(max(rounded, intervalMs(variable.autoMin) ?: 1L))
}

internal fun intervalText(ms: Long): String {
    for (unit in listOf("y", "d", "h", "m", "s")) {
        val count = floor(ms.toDouble() / UNIT_MS.getValue(unit)).toLong()
        if (count > 0) return "$count$unit"
    }
    return "${ms.coerceAtLeast(1)}ms"
}

/** As in Grafana's addresses: "var-name" with each value. */
internal fun parametersOf(state: VariableState): List<Pair<String, String>> {
    val name = "var-${state.name}"
    return when (state.variable) {
        is Variable.Constant -> emptyList()
        is Variable.AdHoc -> state.filters.map { name to it.toParameter() }.ifEmpty { listOf(name to "") }
        else -> if (state.choice.isAll) listOf(name to Choice.ALL) else state.choice.values.map { name to it }.ifEmpty { listOf(name to "") }
    }
}

private val DELIMITERS = listOf("|" to "__gfp__", "," to "__gfc__", "#" to "__gfh__")

private fun AdHocFilter.toParameter(): String {
    fun escape(part: String) = DELIMITERS.fold(part) { text, (char, code) -> text.replace(char, code) }
    return (listOf(key, operator) + if (isMultiValued) values else listOf(value)).joinToString("|", transform = ::escape)
}

internal val AdHocFilter.isMultiValued: Boolean get() = operator == "=|" || operator == "!=|"

/** Reads `key|operator|value` of an address, where each part may be followed by a comma and how it's shown; null when it's none. */
internal fun parseFilter(parameter: String): AdHocFilter? {
    val parts = parameter.substringBefore('#').split('|').map { part ->
        DELIMITERS.fold(part.substringBefore(',')) { text, (char, code) -> text.replace(code, char) }
    }
    if (parts.size < 3 || parts[0].isEmpty() || parts[1].isEmpty()) return null
    val filter = AdHocFilter(parts[0], parts[1], parts[2])
    return if (filter.isMultiValued) filter.copy(values = parts.drop(2)) else filter
}
