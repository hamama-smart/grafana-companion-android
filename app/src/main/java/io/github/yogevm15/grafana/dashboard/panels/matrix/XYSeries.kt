package io.github.yogevm15.grafana.dashboard.panels.matrix

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.FieldOverride
import io.github.yogevm15.grafana.dashboard.model.Matcher
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.parseMatcher
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/** Points (and maybe the lines between them) for one pair of fields. */
internal class XYSeries(
    val name: String,
    val x: DisplayField,
    val y: DisplayField,
    /** Gives each point its color. */
    val colorBy: DisplayField?,
    val sizeBy: DisplayField?,
    /** What else is known about each point. */
    val others: List<DisplayField>,
    val color: Color,
    /** Set when [colorBy] gives colors gradually. */
    val gradient: Gradient? = null,
    /** From the format before Grafana 11, where sizes were set for a series and not for its field. */
    private val oldSize: JSONObject? = null,
) {
    private val custom get() = y.config.custom
    val xs: DoubleArray = if (x.type == FieldType.TIME) DoubleArray(x.field.size) { if (x.field.values[it] == null) Double.NaN else x.field.times[it].toDouble() } else x.field.numbers
    val ys: DoubleArray get() = y.field.numbers
    val size: Int = minOf(xs.size, y.field.size)
    val hasPoints: Boolean get() = custom.text("show") != "lines"
    val hasLine: Boolean get() = custom.text("show").let { it == "lines" || it == "points+lines" }
    val isSquare: Boolean get() = custom.text("pointShape") == "square"
    val pointSize: Float get() = (oldSize?.opt("fixed").asDouble() ?: custom.obj("pointSize")?.opt("fixed").asDouble() ?: custom.opt("pointSize").asDouble() ?: 5.0).coerceIn(1.0, 200.0).toFloat()
    val smallest: Double get() = (oldSize?.opt("min").asDouble() ?: sizeBy?.config?.custom?.obj("pointSize")?.opt("min").asDouble() ?: 5.0).coerceIn(1.0, 500.0)
    val largest: Double get() = (oldSize?.opt("max").asDouble() ?: sizeBy?.config?.custom?.obj("pointSize")?.opt("max").asDouble() ?: 100.0).coerceIn(1.0, 500.0)
    val strokeWidth: Float get() = (custom.opt("pointStrokeWidth").asDouble() ?: 1.0).coerceIn(0.0, 20.0).toFloat()
    val fill: Float get() = ((custom.opt("fillOpacity").asDouble() ?: 50.0) / 100).coerceIn(0.0, 1.0).toFloat()
    val lineWidth: Float get() = (custom.opt("lineWidth").asDouble() ?: 2.0).coerceIn(0.0, 20.0).toFloat()
    /** Lengths of the dashes and the gaps between them, or null for a solid line. */
    val dash: List<Double>? get() = custom.obj("lineStyle")?.let { style ->
        when (style.text("fill")) {
            "dash" -> style.arr("dash")?.numbers()?.takeIf { it.size >= 2 } ?: listOf(10.0, 10.0)
            "dot" -> style.arr("dash")?.numbers()?.takeIf { it.size >= 2 } ?: listOf(0.0, 6.0)
            else -> null
        }
    }

    fun colorOf(row: Int): Color = gradient?.color(colorBy!!.field.numbers.getOrElse(row) { Double.NaN }) ?: colorBy?.at(row)?.color?.orElse(color) ?: color
}

/** The colors for the numbers of the fields that color points, spread over just those numbers and not over all of the panel's. */
internal class Gradient(field: DisplayField, private val from: Double, private val to: Double) {
    val low: String = field.display(from).full
    val high: String = field.display(to).full
    val colors: List<Color>

    init {
        // The field's own scale goes from 0 to 1 between numbers that may be far away. Two values tell where they are.
        val a = field.display(from).percent
        val b = field.display(to).percent
        colors = List(STEPS) { i ->
            val part = i / (STEPS - 1.0)
            field.display(if (b > a) from + (part - a) * (to - from) / (b - a) else from + part * (to - from)).color
        }
    }

    fun part(v: Double): Float = ((v - from) / (to - from)).toFloat()
    fun color(v: Double): Color? = if (v.isNaN()) null else colors[(part(v) * STEPS).toInt().coerceIn(0, STEPS - 1)].takeIf { it != Color.Unspecified }

    companion object {
        private const val STEPS = 32

        fun of(fields: List<DisplayField>): Gradient? {
            val field = fields.firstOrNull() ?: return null
            if (field.config.color?.mode?.startsWith("continuous") != true || field.config.mappings.isNotEmpty()) return null
            val numbers = fields.distinct().flatMap { it.field.numbers.asIterable() }.filter(Double::isFinite)
            val low = field.config.min ?: numbers.minOrNull() ?: return null
            val high = field.config.max ?: numbers.maxOrNull() ?: return null
            return if (high > low) Gradient(field, low, high) else null
        }
    }
}

private fun JSONArray.numbers(): List<Double> = (0 until length()).mapNotNull { opt(it).asDouble() }.filter { it >= 0 }

/** The part of Grafana's field matchers that series of this chart use. */
internal fun matches(matcher: Matcher, field: DisplayField, frame: DisplayFrame): Boolean {
    val options = matcher.options
    fun isNamed(name: Any?) = name != null && (field.name == name.toString() || field.field.name == name.toString())
    return when (matcher.id) {
        "byName" -> isNamed(options)
        "byNames" -> {
            val o = options as? JSONObject
            val names = (o?.arr("names") ?: options as? JSONArray)?.strings().orEmpty()
            names.any(::isNamed) != (o?.text("mode") == "exclude")
        }
        "byRegexp" -> regex(options)?.let { it.containsMatchIn(field.name) || it.containsMatchIn(field.field.name) } == true
        "byType" -> isOfType(field, options?.toString())
        "byTypes" -> ((options as? JSONArray)?.strings() ?: options?.toString()?.split(',')).orEmpty().any { isOfType(field, it.trim()) }
        "numeric" -> field.type == FieldType.NUMBER
        "time" -> field.type == FieldType.TIME
        "first" -> frame.fields.firstOrNull() === field
        "firstTimeField" -> frame.time === field
        "byFrameRefID" -> frame.frame.refId == options?.toString()
        "anyMatch" -> true
        else -> false
    }
}

private fun regex(pattern: Any?): Regex? {
    val text = pattern?.toString() ?: return null
    val isWrapped = text.startsWith("/") && text.lastIndexOf('/') > 0
    val body = if (isWrapped) text.substring(1, text.lastIndexOf('/')) else text
    val flags = if (isWrapped && 'i' in text.substringAfterLast('/')) setOf(RegexOption.IGNORE_CASE) else emptySet()
    return runCatching { Regex(body, flags) }.getOrNull()
}

private fun isOfType(field: DisplayField, type: String?) = when (type) {
    "number" -> field.type == FieldType.NUMBER
    "time" -> field.type == FieldType.TIME
    "string" -> field.type == FieldType.STRING
    "boolean" -> field.type == FieldType.BOOLEAN
    else -> false
}

private val ANY_NUMBER = Matcher("byType", "number")

/** The settings of one series, also in the format before Grafana 11 that names fields directly. */
private class SeriesSettings(json: JSONObject, shared: JSONObject?, isOld: Boolean, index: Int) {
    private fun matcher(o: Any?): Matcher? = when (o) {
        is JSONObject -> parseMatcher(o.obj("matcher"))
        is String -> if (o.isEmpty()) null else Matcher("byName", o)
        else -> null
    }

    val name: String? = json.obj("name")?.text("fixed")
    val frame: Int? = if (isOld) json.opt("frame").asDouble()?.toInt() ?: index else json.obj("frame")?.obj("matcher")?.opt("options").asDouble()?.toInt()
    val x: Matcher? = matcher(json.opt("x")) ?: matcher(shared?.opt("x"))
    val y: Matcher? = matcher(json.opt("y"))
    val color: Matcher? = matcher(json.opt("color")) ?: matcher(json.obj("pointColor")?.opt("field"))
    val size: Matcher? = matcher(json.opt("size")) ?: matcher(json.obj("pointSize")?.opt("field"))
    val exclude: Set<String> = shared?.arr("exclude")?.strings().orEmpty().toSet()
    val oldColor: String? = json.obj("pointColor")?.takeIf { it.text("field") == null }?.text("fixed")
    val oldSize: JSONObject? = json.obj("pointSize")
}

/** Which fields go against which, as the options say or simply the first number against all others. */
internal fun xySeries(frames: List<DisplayFrame>, options: JSONObject, isDark: Boolean = false, overrides: List<FieldOverride> = emptyList()): List<XYSeries> {
    val isManual = (options.text("mapping") ?: options.text("seriesMapping")) == "manual"
    val shared = options.obj("dims")
    val all = options.arr("series")?.objects().orEmpty()
    val isOld = shared != null || options.has("seriesMapping") || all.any { it.opt("x") is String || it.opt("y") is String }
    // What an old chart found by itself is not in its settings, whatever they say.
    val shownFrame = (shared?.opt("frame").asDouble() ?: 0.0).toInt()
    val settings = (if (isOld && !isManual) emptyList() else all).ifEmpty { listOf(JSONObject()) }
        .mapIndexed { i, json -> SeriesSettings(json, shared, isOld, if (isManual) i else shownFrame) }
    class Draft(val name: String, val x: DisplayField, val y: DisplayField, val color: DisplayField?, val size: DisplayField?, val frame: DisplayFrame, val settings: SeriesSettings)

    val drafts = settings.flatMap { s ->
        if (isManual && s.x == null && s.y == null) return@flatMap emptyList()
        frames.filterIndexed { i, _ -> s.frame == null || s.frame == i }.flatMap { frame ->
            val numbers = frame.fields.filter { it.type == FieldType.NUMBER }
            val x = frame.fields.firstOrNull { (it.type == FieldType.NUMBER || it.type == FieldType.TIME) && matches(s.x ?: ANY_NUMBER, it, frame) }
                ?: return@flatMap emptyList()
            val color = s.color?.let { m -> numbers.firstOrNull { matches(m, it, frame) } }
            val size = s.size?.let { m -> numbers.firstOrNull { matches(m, it, frame) } }
            val ys = numbers.filter { y ->
                y !== x && (isManual || y !== color && y !== size) && y.name !in s.exclude && matches(s.y ?: ANY_NUMBER, y, frame) && !y.hides("viz")
            }
            (if (isManual) ys.take(1) else ys).map { y -> Draft(s.name ?: y.name, x, y, color, size, frame, s) }
        }
    }
    val names = shortNames(drafts.map { it.name })
    val gradient = Gradient.of(drafts.mapNotNull { it.color })
    var next = 0
    return drafts.mapIndexed { i, d ->
        val used = drafts.filter { it.frame === d.frame }.flatMap { listOfNotNull(it.x, it.y, it.color, it.size) }
        val mode = d.y.config.color?.mode
        val old = d.settings.oldColor?.takeIf { overrides.none { o -> o.matcher.id == "byName" && o.matcher.options == d.y.name && o.properties.any { it.first == "color" } } }
        val color = if (old != null) namedColor(old, isDark).orElse(classicColor(i)).copy(alpha = 1f) else if (mode == null || mode == "palette-classic") classicColor(next++) else d.y.color.orElse(classicColor(i))
        XYSeries(names[i], d.x, d.y, d.color, d.size, d.frame.fields.filter { f -> used.none { it === f } }, color, gradient.takeIf { d.color != null }, d.settings.oldSize)
    }
}

/** Without the words that all of them start or end with. */
internal fun shortNames(names: List<String>): List<String> {
    if (names.size < 2) return names
    val words = names.map { it.split(Regex("\\s+")) }
    val shortest = words.minOf { it.size }
    val start = (0 until shortest).takeWhile { i -> words.all { it[i] == words[0][i] } }.size
    val end = (1..shortest - start).takeWhile { i -> words.all { it[it.size - i] == words[0][words[0].size - i] } }.size
    return words.map { it.subList(start, it.size - end).joinToString(" ") }.mapIndexed { i, short -> short.ifBlank { names[i] } }
}

/** The widths of the points, in dp, for sizes that come from a field. The area grows with the value. */
internal fun pointSizes(series: XYSeries, low: Double, high: Double, shrink: Float): FloatArray? {
    val by = series.sizeBy ?: return null
    val min = series.smallest * shrink
    val max = series.largest * shrink
    val numbers = by.field.numbers
    return FloatArray(series.size) { i ->
        val v = numbers.getOrElse(i) { Double.NaN }
        when {
            !v.isFinite() -> 0f
            high <= low -> series.pointSize
            else -> sqrt(min * min + (v - low) / (high - low) * (max * max - min * min)).toFloat().coerceAtLeast(2f)
        }
    }
}

/** The words that all [names] share, for an axis that stands for all of them. */
internal fun sharedName(names: List<String>): String {
    val all = names.distinct()
    if (all.size < 2) return all.firstOrNull().orEmpty()
    val words = all.map { it.split(' ') }
    val shortest = words.minOf { it.size }
    val start = (0 until shortest).takeWhile { i -> words.all { it[i] == words[0][i] } }.size
    val end = (1..shortest - start).takeWhile { i -> words.all { it[it.size - i] == words[0][words[0].size - i] } }.size
    return (words[0].take(start) + words[0].takeLast(end)).joinToString(" ")
}
