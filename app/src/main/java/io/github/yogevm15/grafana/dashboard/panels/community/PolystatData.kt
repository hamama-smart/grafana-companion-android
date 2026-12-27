package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.DatePattern
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.Mappings
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.matrix.orElse
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.JsRegex
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.VARIABLE
import io.github.yogevm15.grafana.dashboard.vars.escapeRegex
import io.github.yogevm15.grafana.dashboard.vars.mayHaveVariables
import io.github.yogevm15.grafana.dashboard.vars.percentEncode
import java.time.ZoneId
import kotlin.math.ceil
import org.json.JSONObject

/** One of the shapes of a polystat: a series, or a group of them ("composite") that looks like its worst member. */
internal data class Poly(
    /** The name of the series. Rules go by it. */
    val name: String,
    val label: String,
    val value: Double,
    val text: String,
    val time: Long,
    val color: Color,
    /** 0 ok, 1 warning, 2 critical, 3 something else; -1 without thresholds. */
    val level: Int,
    val timeText: String? = null,
    val link: String = "",
    val showsName: Boolean = true,
    val showsValue: Boolean = true,
    val members: List<Poly> = emptyList(),
    /** Only members past a threshold take turns on the shape. */
    val onlyTriggered: Boolean = false,
) {
    val isComposite: Boolean get() = members.isNotEmpty()

    /** What the shape shows one after the other. */
    val turns: List<Poly> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (onlyTriggered) members.filter { it.level > 0 }.sortedWith(compareByDescending<Poly> { it.level }.thenByDescending { it.value }.thenBy { it.name })
        else members
    }
}

/** What is only known while the numbers are worked out: a color for the thresholds, and how to write times. */
internal class PolyEnv(val interpolator: Interpolator, val zone: ZoneId, val isDark: Boolean, val now: Long)

private class Threshold(val value: Double, val state: Int, val color: String)

private fun thresholds(list: List<JSONObject>?): List<Threshold> = list.orEmpty().mapNotNull { t ->
    Threshold(t.opt("value").asDouble() ?: return@mapNotNull null, t.opt("state").asDouble()?.toInt() ?: 0, t.text("color") ?: "green")
}

/** The last step that isn't above [value]; below all of them it's the first one's. */
private fun List<Threshold>.of(value: Double): Threshold = lastOrNull { value >= it.value } ?: first()

/** A series before any settings are applied. */
private class Source(val name: String, val field: DisplayField, val time: Long)

internal fun polystats(frames: List<DisplayFrame>, options: JSONObject, defaults: FieldConfig, env: PolyEnv): List<Poly> {
    val sources = frames.flatMap { series(it, env.now) }
    val calc = options.text("globalOperator") ?: "mean"
    val fill = options.text("globalFillColor") ?: "#0a55a1"
    val fillColor = namedColor(fill, env.isDark).orElse(BLUE)
    val steps = thresholds(options.arr("globalThresholdsConfig")?.objects())
    val pattern = options.text("globalRegexPattern")?.let(JsRegex::parseOrNull)
    val showsValue = options.optBoolean("globalShowValueEnabled", true)
    val unit = options.text("globalUnitFormat") ?: "short"
    val decimals = if (options.has("globalDecimals")) options.opt("globalDecimals").asDouble()?.toInt() else 2
    val hasTime = options.optBoolean("globalShowTimestampEnabled")
    val timePattern = DatePattern(options.text("globalShowTimestampFormat") ?: "YYYY-MM-DD HH:mm:ss")
    val overrides = options.obj("overrideConfig")?.arr("overrides")?.objects().orEmpty().filter { it.optBoolean("enabled", true) }
        .flatMap { o -> spread(o.text("metricName") ?: return@flatMap emptyList(), env.interpolator).mapNotNull { name -> JsRegex.parseOrNull(name)?.let { it to o } } }

    var all = sources.map { source ->
        val (regex, own) = overrides.firstOrNull { (regex, _) -> regex.matches(source.name) } ?: (null to null)
        val raw = valueOf(source, own?.text("operatorName") ?: calc)
        val number = numberOf(raw)
        val mapped = mappingOf(source.field, defaults, raw)
        val level = (own?.let { thresholds(it.arr("thresholds")?.objects()) }?.ifEmpty { null } ?: steps).takeIf { it.isNotEmpty() && !number.isNaN() }?.of(number)
        val byLevel = level?.let { namedColor(it.color, env.isDark).orElse(BLUE) }
        val byMapping = mapped?.let { m -> m.color?.let { namedColor(it, env.isDark) }?.orElse(fillColor) ?: fillColor }
        val text = when {
            mapped != null -> mapped.text.orEmpty()
            raw is String -> raw
            number.isNaN() -> "–"
            own != null -> formatNumber(number, own.text("unitFormat"), own.opt("decimals").asDouble()?.toInt(), env.zone).full
            else -> formatNumber(number, unit, decimals, env.zone).full
        }
        Poly(
            name = source.name,
            label = own?.text("alias") ?: pattern?.find(source.name)?.firstOrNull()?.groups?.filterNot { it.isNullOrEmpty() }?.joinToString(" ")?.ifEmpty { null }
                ?: source.name,
            value = number,
            text = listOfNotNull(own?.text("prefix"), text, own?.text("suffix")).joinToString(" "),
            time = source.time,
            color = when {
                number.isNaN() && raw !is String -> namedColor("#808080", env.isDark)
                // As in the web, a mapping only wins over the thresholds of an override.
                own != null -> byMapping ?: byLevel ?: fillColor
                else -> byLevel ?: byMapping ?: fillColor
            },
            level = level?.state ?: if (number.isNaN()) 3 else -1,
            timeText = when {
                own?.optBoolean("showTimestampEnabled") == true -> DatePattern(own.text("showTimestampFormat") ?: "HH:mm:ss").format(source.time.toDouble(), env.zone)
                hasTime -> timePattern.format(source.time.toDouble(), env.zone)
                else -> null
            },
            showsValue = showsValue,
        ) to own?.text("clickThrough")?.let { it to regex!! }
    }.let { list ->
        val plain = list.map { it.first }
        list.mapIndexed { i, (poly, click) -> if (click == null) poly else poly.copy(link = address(click.first, i, plain, env, click.second)) }
    }
    val composites = options.obj("compositeConfig")
    if (composites?.optBoolean("enabled", true) == true) {
        all = withComposites(all, composites.arr("composites")?.objects().orEmpty(), pattern.takeIf { options.optBoolean("compositeGlobalAliasingEnabled") }, env)
    }
    options.text("globalClickthrough")?.let { link -> all = all.mapIndexed { i, p -> if (p.link.isEmpty()) p.copy(link = address(link, i, all, env)) else p } }
    if (options.text("globalDisplayMode") == "triggered") {
        all = all.filter { it.level > 0 }.ifEmpty { all.filter { it.isComposite } }
    }
    val sorted = sorted(all, options.text("sortByField") ?: "name", direction(options.opt("sortByDirection"), 1))
    val limit = options.opt("layoutDisplayLimit").asDouble()?.toInt() ?: 100
    return if (limit > 0) sorted.take(limit) else sorted
}

internal val BLUE = Color(0xFF0A55A1)

/** Each column of numbers over time, or each row of a table without times. */
private fun series(frame: DisplayFrame, now: Long): List<Source> {
    val numbers = frame.fields.filter { it.type == FieldType.NUMBER }
    val times = frame.fields.filter { it.type == FieldType.TIME }
    if (times.isNotEmpty()) {
        val last = times.maxOf { (it.field.values.lastOrNull() as? Number)?.toLong() ?: 0L }.takeIf { it > 0 } ?: now
        return numbers.map { Source(it.name, it, last) }
    }
    val names = frame.fields.filter { it.type == FieldType.STRING }
    return numbers.flatMap { field ->
        (0 until frame.rows).mapNotNull { row ->
            val value = field.field.values.getOrNull(row) ?: return@mapNotNull null
            val name = names.joinToString(" ") { textOf(it.field.values.getOrNull(row)) }.trim()
            val full = if (name.isEmpty()) field.name else if (numbers.size > 1) "$name ${field.name}" else name
            val one = Field(field.field.name, FieldType.NUMBER, listOf(value), field.field.labels, field.field.config)
            Source(full, DisplayField(one, full, field.config, field.color, field.display), now)
        }
    }
}

private fun valueOf(source: Source, calc: String): Any? = when (calc) {
    "name" -> source.name
    "last_time" -> source.time.toDouble()
    "avg" -> reduce(source.field.field, "mean")
    "current" -> reduce(source.field.field, "last")
    "total" -> reduce(source.field.field, "sum")
    "time_step" -> reduce(source.field.field, "step")
    else -> reduce(source.field.field, calc)
}

private fun mappingOf(field: DisplayField, defaults: FieldConfig, value: Any?) =
    (field.config.mappings.ifEmpty { defaults.mappings }).takeIf { it.isNotEmpty() }?.let { Mappings(it).find(value) }?.takeIf { !it.text.isNullOrEmpty() }

/** [text] once for each value of the variable in it. */
private fun spread(text: String, interpolator: Interpolator): List<String> {
    if (!mayHaveVariables(text)) return listOf(text)
    return VARIABLE.findAll(text).flatMap { m -> interpolator.replace(m.value, format = "pipe").split('|').map { text.replace(m.value, it) } }.toList().ifEmpty { listOf(text) }
}

private fun withComposites(all: List<Poly>, settings: List<JSONObject>, pattern: JsRegex?, env: PolyEnv): List<Poly> {
    val series = all.toMutableList()
    val hidden = mutableSetOf<Int>()
    val kept = mutableSetOf<Int>()
    val made = mutableListOf<Poly>()
    for (composite in settings.filter { it.optBoolean("showComposite", true) }) {
        for (name in env.interpolator.replace(composite.text("name").orEmpty(), format = "pipe").split('|')) {
            val found = mutableListOf<Int>()
            for (metric in composite.arr("metrics")?.objects().orEmpty()) {
                val alias = metric.text("alias")
                for (match in memberPatterns(metric.text("seriesMatch") ?: continue, name, env.interpolator)) {
                    for (i in series.indices) {
                        val hit = match.find(series[i].name).firstOrNull() ?: continue
                        found += i
                        if (alias != null) series[i] = series[i].copy(label = aliasOf(alias, hit, env.interpolator))
                    }
                }
            }
            if (found.isEmpty()) continue
            if (composite.optBoolean("showMembers")) kept += found else hidden += found
            composite.text("clickThrough")?.let { link ->
                for (i in found) series[i] = series[i].copy(link = address(link.replace("\${__composite_name}", name), i, series, env))
            }
            if (composite.optBoolean("showTimestampEnabled")) {
                val format = DatePattern(composite.text("showTimestampFormat") ?: "HH:mm:ss")
                for (i in found) series[i] = series[i].copy(timeText = format.format(series[i].time.toDouble(), env.zone))
            }
            // "Something else" is the highest state, yet a warning or a problem is worse.
            val members = found.map { series[it] }
            val worst = members.maxBy { if (it.level == 3) 0.5 else it.level.toDouble() }
            made += worst.copy(
                name = name,
                label = pattern?.find(name)?.firstOrNull()?.groups?.filterNot { it.isNullOrEmpty() }?.joinToString(" ")?.ifEmpty { null } ?: name,
                showsName = composite.optBoolean("showName", true), showsValue = composite.optBoolean("showValue", true),
                members = members, onlyTriggered = composite.text("displayMode") == "triggered",
            )
        }
    }
    return series.filterIndexed { i, _ -> i !in hidden || i in kept } + made
}

/** Members can be picked by the variable the composite is named after; only the value of this one counts then. */
private fun memberPatterns(pattern: String, composite: String, interpolator: Interpolator): List<JsRegex> {
    if (!mayHaveVariables(pattern)) return listOfNotNull(JsRegex.parseOrNull(pattern))
    val variables = VARIABLE.findAll(pattern).toList()
    // The end of a regular expression looks like the start of a variable.
    if (variables.isEmpty()) return listOfNotNull(JsRegex.parseOrNull(pattern))
    return variables.flatMap { m ->
        interpolator.replace(m.value, mapOf("compositeName" to ScopedVar(composite)), "pipe").split('|').filter { it == composite }
            .mapNotNull { JsRegex.parseOrNull(pattern.replace(m.value, escapeRegex(it))) }
    }
}

private fun aliasOf(alias: String, match: JsRegex.Match, interpolator: Interpolator): String {
    val groups = (listOf(match.text) + match.groups).mapIndexed { i, g -> "$i" to ScopedVar(g.orEmpty()) }
    return interpolator.replace(alias, (groups + match.named.map { (name, g) -> name to ScopedVar(g.orEmpty()) }).toMap())
}

private val CELL = Regex("""\$\{__cell(_name)?(?:_(\d+))?(:raw)?\}""")

private fun address(link: String, index: Int, all: List<Poly>, env: PolyEnv, regex: JsRegex? = null): String {
    val own = all[index]
    val withCells = CELL.replace(link) { m ->
        val (isName, number, isRaw) = m.destructured
        val of = if (number.isEmpty()) own else all.getOrNull(number.toIntOrNull() ?: -1) ?: return@replace ""
        percentEncode(if (isName.isNotEmpty()) of.name else if (isRaw.isNotEmpty()) textOf(of.value) else of.text)
    }
    val hit = regex?.find(own.name)?.firstOrNull() ?: return env.interpolator.replace(withCells)
    val groups = (listOf(hit.text) + hit.groups).mapIndexed { i, g -> "$i" to ScopedVar(g.orEmpty()) } + hit.named.map { (name, g) -> name to ScopedVar(g.orEmpty()) }
    val filled = VARIABLE.replace(withCells) { m ->
        val name = m.groupValues[1].ifEmpty { m.groupValues[4] }
        groups.lastOrNull { it.first == name }?.second?.value?.toString() ?: m.value
    }
    return env.interpolator.replace(filled)
}

/** Directions are numbers, or "asc" and "desc" in old dashboards. */
private fun direction(saved: Any?, otherwise: Int): Int = when (saved) {
    "asc" -> 1
    "desc" -> 2
    else -> saved.asDouble()?.toInt() ?: otherwise
}

/** By the settings for tooltips: the worst first, unless the dashboard says otherwise. */
internal fun sortedMembers(members: List<Poly>, options: JSONObject): List<Poly> {
    val second = sorted(members, options.text("tooltipSecondarySortByField") ?: "value", direction(options.opt("tooltipSecondarySortDirection"), 2))
    return sorted(second, options.text("tooltipPrimarySortByField") ?: "thresholdLevel", direction(options.opt("tooltipPrimarySortDirection"), 2))
}

private val DIGITS = Regex("\\d+")

/** [direction] counts pairs of up and down: plain, by the number in it, without upper case, and as people count ("a2" before "a10"). */
private fun sorted(all: List<Poly>, by: String, direction: Int): List<Poly> {
    if (direction <= 0) return all
    val order: Comparator<Poly> = when (by) {
        "value" -> compareBy { if (it.value.isNaN()) Double.NEGATIVE_INFINITY else it.value }
        "thresholdLevel" -> compareBy { it.level }
        else -> when (ceil(direction / 2.0).toInt()) {
            1 -> compareBy { it.name }
            2 -> compareBy { p -> DIGITS.find(p.name)?.value?.toDoubleOrNull() ?: -1.0 }
            3 -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            else -> Comparator { a, b -> compareNaturally(a.name, b.name) }
        }
    }
    return if (direction % 2 == 0) all.sortedWith(order.reversed()) else all.sortedWith(order)
}

private val PARTS = Regex("\\d+|\\D+")

internal fun compareNaturally(a: String, b: String): Int {
    val x = PARTS.findAll(a).iterator()
    val y = PARTS.findAll(b).iterator()
    while (x.hasNext() && y.hasNext()) {
        val p = x.next().value
        val q = y.next().value
        val m = p.toDoubleOrNull()
        val n = q.toDoubleOrNull()
        val c = if (m != null && n != null) m.compareTo(n) else p.compareTo(q, ignoreCase = true)
        if (c != 0) return c
    }
    return x.hasNext().compareTo(y.hasNext())
}
