package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.table.TablePanel
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.JsRegex
import org.json.JSONObject

/** The Boom Table: a cell for each series, whose row and column are parts of its name. */
@Composable
fun BoomTablePanel(props: PanelProps, modifier: Modifier = Modifier) {
    val table = remember(props) {
        val old = props.panel.options
        val panel = Panel(props.panel.key, props.panel.id, "table", props.panel.title, options = JSONObject().put("showHeader", !old.optBoolean("hide_headers")))
        PanelProps(
            props.id, panel, listOfNotNull(boomTable(props.frames, old, props.isDark, props.interpolator)), props.window, props.zone, props.isDark, props.interpolator, props.annotations, props.cursor,
            props.isExpanded, props.host,
        )
    }
    TablePanel(table, modifier)
}

/** What series with a matching name become. The names of the settings are those of the plugin. */
private class Pattern(private val json: JSONObject, private val interpolator: Interpolator, private val isDark: Boolean) {
    private val regex = json.text("pattern")?.let { p -> JsRegex.parseOrNull(if (p.startsWith("/")) p else "/${p.replace("/", "\\/")}/") }
    val isOn = !json.optBoolean("disabled")
    val delimiter = json.text("delimiter") ?: "."
    val row = json.text("row_name") ?: "_series_"
    val column = json.text("col_name") ?: "Value"
    val calc = when (val name = json.text("valueName") ?: "avg") {
        "avg" -> "mean"
        "current" -> "last"
        "total" -> "sum"
        else -> name
    }
    private val steps = fill("thresholds", "70,90").split(',').mapNotNull { it.trim().toDoubleOrNull() }
    private val template = json.text("displayTemplate") ?: "_value_"
    private val above = json.obj("filter")?.opt("value_above").asDouble()
    private val below = json.obj("filter")?.opt("value_below").asDouble()
    private val link = json.text("clickable_cells_link").takeIf { json.optBoolean("enable_clickable_cells") }
    val hasGround = json.optBoolean("enable_bgColor") || json.optBoolean("enable_bgColor_overrides")
    private val hasInk = json.optBoolean("enable_textColor") || json.optBoolean("enable_textColor_overrides")

    val cell: JSONObject? = if (hasGround) JSONObject().put("type", "color-background").put("mode", "basic") else if (hasInk) JSONObject().put("type", "color-text") else null

    private fun fill(key: String, otherwise: String) = interpolator.replace(json.text(key) ?: otherwise)
    fun fits(name: String) = regex?.matches(name) == true
    fun hides(v: Double) = above != null && v > above || below != null && v < below

    fun show(value: Any?): DisplayValue {
        // There's no such series.
        if (value == null) return DisplayValue("", color = Color.Unspecified)
        val v = numberOf(value)
        if (v.isNaN()) return DisplayValue(json.text("null_value") ?: "No data", color = if (hasGround) color(json.text("null_color") ?: "darkred") else Color.Unspecified, isColorByValue = hasGround)
        val raw = formatNumber(v, json.text("format"), json.opt("decimals").asDouble()?.toInt() ?: 2).full
        val text = (transformed(v) ?: template).replace("_value_raw_", raw).replace("_value_", raw)
        val ink = if (hasGround) pick("bgColor", v, json.text("defaultBGColor"), "bgColors") else pick("textColor", v, json.text("defaultTextColor"), "textColors")
        return DisplayValue(ICON.replace(text, "").trim(), v, color = ink?.let(::color) ?: Color.Unspecified, isColorByValue = ink != null)
    }

    /** The part of a [list] like "green|orange|red" for [v]: by the value itself, or by the thresholds, each when it's switched on. */
    private fun pick(switch: String, v: Double, otherwise: String?, list: String): String? {
        if (json.optBoolean("enable_${switch}_overrides")) fill("${list}_overrides", "").split('|').forEach { rule ->
            val (from, to) = rule.split("->").map(String::trim).takeIf { it.size == 2 } ?: return@forEach
            if (from.toDoubleOrNull() == v) return to
        }
        if (!json.optBoolean("enable_$switch")) return otherwise
        val parts = fill(list, "").split('|')
        return if (parts.size <= steps.size) otherwise else parts[steps.count { v >= it }].trim().ifEmpty { otherwise }
    }

    private fun transformed(v: Double) = pick("transform", v, null, "transform_values")

    private fun color(name: String) = namedColor(name.trim(), isDark)

    fun links(series: String, rowName: String, columnName: String, v: Any?): List<ResolvedLink> {
        val url = link?.replace("_series_", series)?.replace("_row_name_", rowName)?.replace("_col_name_", columnName)?.replace("_value_", show(v).text) ?: return emptyList()
        return listOf(ResolvedLink(rowName, interpolator.replace(parts(url, series, this))))
    }
}

/** Icons of a font this app doesn't have. */
private val ICON = Regex("(^|\\s)_(fa|img)-\\S*_(?=\\s|$)")
private val LABEL = Regex("(\\w+)=~?\"([^\"]*)\"")

/** `_0_`, `_1_`… are the parts of a name; with the delimiter "tag" it's `{{label}}`. */
private fun parts(text: String, series: String, pattern: Pattern): String {
    if (pattern.delimiter.lowercase() == "tag") {
        val name = series.substringBefore('{').trim()
        return LABEL.findAll(series).fold(text.replace("{{metric_name}}", name)) { t, m -> t.replace("{{${m.groupValues[1]}}}", m.groupValues[2]).replace("{{${m.groupValues[1]}:label}}", m.groupValues[1]) }
    }
    return series.split(pattern.delimiter).foldIndexed(text) { i, t, part -> t.replace("_${i}_", part.trim()) }
}

internal fun boomTable(frames: List<DisplayFrame>, options: JSONObject, isDark: Boolean, interpolator: Interpolator): DisplayFrame? {
    class Entry(val series: String, val row: String, val column: String, val value: Any?, val pattern: Pattern)

    val patterns = options.arr("patterns")?.objects().orEmpty().map { Pattern(it, interpolator, isDark) }.filter { it.isOn }
    val rest = Pattern(options.obj("defaultPattern") ?: JSONObject(), interpolator, isDark)
    val entries = frames.flatMap { frame -> frame.fields.filter { it.type == FieldType.NUMBER } }.mapNotNull { field ->
        val pattern = patterns.firstOrNull { it.fits(field.name) } ?: rest
        val value = reduce(field.field, pattern.calc)
        if (pattern.hides(numberOf(value))) return@mapNotNull null
        fun name(template: String) = interpolator.replace(ICON.replace(parts(template.replace("_series_", field.name), field.name, pattern), "")).trim()
        val row = name(pattern.row)
        Entry(field.name, row, name(pattern.column).replace("_row_name_", row), value ?: Double.NaN, pattern)
    }
    if (entries.isEmpty()) return null
    val rows = entries.map { it.row }.distinct()
    val columns = entries.groupBy { it.column }
    val fields = buildList {
        if (!options.optBoolean("hide_first_column")) {
            val names = Field(options.text("default_title_for_rows") ?: "Metric", FieldType.STRING, rows)
            add(DisplayField(names, names.name, FieldConfig(), Color.Unspecified, { DisplayValue(it?.toString().orEmpty()) }))
        }
        for ((name, cells) in columns) {
            val byRow = cells.associateBy { it.row }
            // Series of one column nearly always go by the same pattern.
            val pattern = cells.first().pattern
            val config = FieldConfig(custom = JSONObject().also { c -> pattern.cell?.let { c.put("cellOptions", it) } })
            val field = Field(name, FieldType.NUMBER, rows.map { byRow[it]?.value })
            add(DisplayField(field, name, config, Color.Unspecified, pattern::show, { row -> rows.getOrNull(row)?.let(byRow::get)?.let { it.pattern.links(it.series, it.row, name, it.value) }.orEmpty() }))
        }
    }
    return DisplayFrame(Frame(fields = fields.map { it.field }), fields)
}
