package io.github.yogevm15.grafana.dashboard.panels.table

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.assistant.ui.markdown.Block
import io.github.yogevm15.grafana.assistant.ui.markdown.Inline
import io.github.yogevm15.grafana.assistant.ui.markdown.parseMarkdown
import io.github.yogevm15.grafana.assistant.ui.markdown.plainText
import io.github.yogevm15.grafana.assistant.ui.markdown.parseInline
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.classicColor
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class RowSize { SMALL, MEDIUM, LARGE }

data class SortBy(val name: String, val isDescending: Boolean)

/** `options` of a table. */
class TableOptions(
    val frameIndex: Int,
    val hasHeader: Boolean,
    val sortBy: List<SortBy>,
    val rowSize: RowSize,
    /** In dp, for rows with wrapped text. */
    val maxRowHeight: Float?,
    val pinned: Int,
    val showsCount: Boolean,
) {
    companion object {
        fun of(options: JSONObject): TableOptions {
            return TableOptions(
                frameIndex = options.opt("frameIndex").asDouble()?.toInt() ?: 0,
                hasHeader = options.optBoolean("showHeader", true),
                sortBy = options.arr("sortBy")?.objects().orEmpty().mapNotNull { s -> s.text("displayName")?.let { SortBy(it, s.optBoolean("desc")) } },
                rowSize = when (options.text("cellHeight")) {
                    "md" -> RowSize.MEDIUM
                    "lg" -> RowSize.LARGE
                    else -> RowSize.SMALL
                },
                maxRowHeight = options.opt("maxRowHeight").asDouble()?.toFloat()?.takeIf { it > 0 },
                pinned = options.obj("frozenColumns")?.opt("left").asDouble()?.toInt() ?: 0,
                showsCount = options.optBoolean("enablePagination"),
            )
        }
    }
}

enum class GaugeMode { BASIC, GRADIENT, LCD }
enum class SparkStyle { LINE, BARS, POINTS }

/** How the cells of a column look. */
sealed interface CellLook {
    data object Plain : CellLook
    data object ColoredText : CellLook
    data class Filled(val isGradient: Boolean, val fillsRow: Boolean) : CellLook
    data class Gauge(val mode: GaugeMode, val hasValue: Boolean, val hasColoredValue: Boolean) : CellLook
    data class Spark(val style: SparkStyle, val lineWidth: Float, val fill: Float, val pointSize: Float, val hasValue: Boolean) : CellLook
    data object Json : CellLook
    data class Picture(val alt: String?) : CellLook
    data object Pills : CellLook
    data object Rich : CellLook
    data object Links : CellLook
}

/** START and END follow the layout direction. */
enum class CellAlign { START, CENTER, END }

/** One column, with what its field's settings ask for. */
@Immutable
class TableColumn(val field: DisplayField) {
    private val custom = field.config.custom
    /** What sorting and filters know it by. */
    val name: String get() = this.field.name
    val title: String get() = this.field.title
    val look: CellLook = cellLook(field)

    val align: CellAlign = when (custom.text("align")) {
        "left" -> CellAlign.START
        "right" -> CellAlign.END
        "center" -> CellAlign.CENTER
        else -> if (field.type == FieldType.NUMBER && (look == CellLook.Plain || look == CellLook.ColoredText || look is CellLook.Filled)) CellAlign.END else CellAlign.START
    }

    /** The calculations of the footer. */
    val calcs: List<String> = custom.obj("footer")?.arr("reducers")?.strings().orEmpty()

    /** In dp. */
    val width: Float? = custom.opt("width").asDouble()?.toFloat()?.takeIf { it > 0 }
    val minWidth: Float? = custom.opt("minWidth").asDouble()?.toFloat()?.takeIf { it > 0 }
    val wraps: Boolean = custom.optBoolean("wrapText") || custom.obj("cellOptions")?.optBoolean("dynamicHeight") == true
    val wrapsHeader: Boolean = custom.optBoolean("wrapHeaderText")
    val isFilterable: Boolean = custom.optBoolean("filterable")
    val isSortable: Boolean = custom.optBoolean("sortable", true)
    val hasHeader: Boolean = !custom.optBoolean("hideHeader")

    fun matches(name: String): Boolean = this.name == name || title == name

    /** Where a value is between the smallest and the largest, for gauges. */
    fun fraction(value: Double): Float {
        val span = field.max - field.min
        return if (value.isNaN() || !(span > 0)) 0f else ((value - field.min) / span).coerceIn(0.0, 1.0).toFloat()
    }

    /** The colors of values from the smallest to the largest. */
    val scale: List<Color> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        List(SCALE_STEPS) { i -> field.display(field.min + (field.max - field.min) * i / (SCALE_STEPS - 1)).color }
    }

    /** What a cell shows, without its links. */
    fun value(row: Int): DisplayValue = when (look) {
        is CellLook.Spark -> field.display(trendOf(field.field.values.getOrNull(row))?.value)
        else -> field.at(row)
    }

    /** What a cell says in words, for measuring, copying, filtering and screen readers. */
    fun text(row: Int): String = when (look) {
        CellLook.Json -> json(row, 0)
        CellLook.Pills -> pills(row).joinToString(", ") { it.text }
        CellLook.Rich -> paragraphs(field.at(row).full).joinToString("\n") { plainText(it) }
        CellLook.Links -> field.links(row).joinToString(", ") { it.title.ifEmpty { it.url } }
        else -> value(row).full.trim()
    }

    fun json(row: Int, indent: Int): String = when (val raw = field.field.values.getOrNull(row)) {
        is JSONObject -> if (indent > 0) raw.toString(indent) else raw.toString()
        is JSONArray -> if (indent > 0) raw.toString(indent) else raw.toString()
        else -> {
            val text = field.at(row).full
            if (indent > 0) prettyJson(text) ?: text else text
        }
    }

    /** What a text gets that no mapping is about, such as the color of the lowest threshold. */
    private val unmappedColor: Color by lazy(LazyThreadSafetyMode.PUBLICATION) { field.display("\u0000").color }

    fun pills(row: Int): List<Pill> = pillTexts(field.field.values.getOrNull(row)).map { text ->
        val shown = field.display(text)
        val label = shown.full.ifEmpty { text }
        val number = text.toDoubleOrNull()
        val color = when {
            field.config.mappings.isNotEmpty() && shown.color != unmappedColor && shown.color != Color.Unspecified -> shown.color
            number != null && field.config.thresholds != null && field.config.color?.mode.let { it == null || it == "thresholds" || it.startsWith("continuous") } ->
                field.display(number).takeIf { it.isColorByValue }?.color
            else -> null
        }
        Pill(label, color ?: classicColor(label.hashCode(), field.isDark))
    }
}

private val HIDDEN = Regex("<(style|script)\\b.*?</\\1>|<!--.*?-->", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val PICTURES = Regex("<img\\b[^>]*?\\bsrc=[\"']([^\"']*)[\"'][^>]*>", RegexOption.IGNORE_CASE)
private val BREAKS = Regex("</?(?:p|div|br|li|tr|dt|dd|h\\d)\\b[^>]*>", RegexOption.IGNORE_CASE)
private val TAGS = Regex("</?[a-zA-Z][^>]*>")

/** The lines of a Markdown text. Cells have no room for more than words, so of HTML only those are left. */
internal fun paragraphs(text: String): List<List<Inline>> {
    val plain = if ('<' !in text) text
    else text.replace(HIDDEN, "").replace(PICTURES) { "[${fileName(it.groupValues[1])}](${it.groupValues[1]})" }.replace(BREAKS, "\n\n").replace(TAGS, "")
    return parseMarkdown(plain).flatMap(::linesOf)
}

private fun linesOf(block: Block): List<List<Inline>> = when (block) {
    is Block.Heading -> listOf(listOf(Inline.Strong(parseInline(block.text))))
    is Block.Paragraph -> block.text.split('\n').filter { it.isNotBlank() }.map { parseInline(it.trim()) }
    is Block.Code -> block.code.lines().filter { it.isNotBlank() }.map { listOf(Inline.Code(it)) }
    is Block.Quote -> block.blocks.flatMap(::linesOf)
    is Block.Items -> block.items.flatMapIndexed { i, item ->
        val mark = Inline.Text(if (block.ordered) "${block.start + i}. " else "• ")
        item.blocks.flatMap(::linesOf).mapIndexed { n, line -> listOf(if (n == 0) mark else Inline.Text("   ")) + line }
    }
    is Block.Table -> (listOf(block.header) + block.rows).mapIndexed { i, row ->
        row.flatMapIndexed { n, cell -> (if (n > 0) listOf(Inline.Text("  ")) else emptyList()) + parseInline(cell) }.let { if (i == 0) listOf(Inline.Strong(it)) else it }
    }
    Block.Rule -> emptyList()
}

internal fun fileName(url: String): String = url.substringBefore('?').trimEnd('/').substringAfterLast('/')

private const val SCALE_STEPS = 33

class Pill(val text: String, val color: Color)

private val COMMA = Regex("\\s*,\\s*")

internal fun pillTexts(value: Any?): List<String> {
    fun JSONArray.texts() = (0 until length()).map { opt(it) }.filter { it != null && it != JSONObject.NULL }.map { it.toString().trim() }
    val text = when (value) {
        null -> return emptyList()
        is JSONArray -> return value.texts()
        is List<*> -> return value.filterNotNull().map { it.toString().trim() }
        else -> value.toString().trim()
    }
    if (text.startsWith("[")) try {
        return JSONArray(text).texts()
    } catch (_: JSONException) {
        // Only looks like a list.
    }
    return text.split(COMMA).filter { it.isNotEmpty() }
}

/** Null when it isn't an object or a list. */
internal fun prettyJson(text: String): String? = try {
    when (text.trimStart().firstOrNull()) {
        '{' -> JSONObject(text).toString(2)
        '[' -> JSONArray(text).toString(2)
        else -> null
    }
} catch (_: JSONException) {
    null
}

/** A small chart in a cell. */
class Trend(val times: LongArray?, val values: DoubleArray, /** The one calculated for it, or the last. */ val value: Double?)

internal fun trendOf(value: Any?): Trend? = when (value) {
    is Frame -> value.fields.firstOrNull { it.type == FieldType.NUMBER }?.let { numbers ->
        val given = value.meta.custom.opt("value").asDouble()
        Trend(value.time?.times, numbers.numbers, given ?: numbers.numbers.lastOrNull { !it.isNaN() })
    }
    is List<*> -> if (value.firstOrNull() is Frame) trendOf(value.first()) else value.mapNotNull { it.asDouble() }.toTrend()
    is JSONArray -> (0 until value.length()).mapNotNull { value.opt(it).asDouble() }.toTrend()
    else -> null
}

private fun List<Double>.toTrend() = if (isEmpty()) null else Trend(null, toDoubleArray(), last())

/** The names Grafana gives to fields that hold whole tables. */
private val NESTED_NAMES = setOf("__nestedFrames", "nested")

/** Tells small charts from tables inside a table; both are fields with frames. */
internal fun isNested(field: DisplayField): Boolean {
    if (field.type != FieldType.FRAMES) return false
    if (field.field.name in NESTED_NAMES) return true
    val first = field.field.values.firstNotNullOfOrNull { v -> ((v as? List<*>)?.firstOrNull() ?: v) as? Frame } ?: return false
    return !(first.meta.custom.has("value") || first.time != null && first.fields.size == 2 && first.fields.any { it.type == FieldType.NUMBER })
}

private fun cellLook(field: DisplayField): CellLook {
    val custom = field.config.custom
    val options = custom.obj("cellOptions") ?: JSONObject()
    val mode = options.text("mode")
    val first by lazy(LazyThreadSafetyMode.NONE) { field.field.values.firstOrNull { it != null } }
    fun auto() = when {
        field.type == FieldType.FRAMES -> spark(options)
        first is JSONObject || first is JSONArray || first is Map<*, *> -> CellLook.Json
        else -> CellLook.Plain
    }
    return when (options.text("type")) {
        "color-text" -> CellLook.ColoredText
        "color-background" -> CellLook.Filled(mode != "basic", options.optBoolean("applyToRow"))
        "gauge" -> if (field.type != FieldType.NUMBER) auto() else CellLook.Gauge(
            when (mode) {
                "basic" -> GaugeMode.BASIC
                "lcd" -> GaugeMode.LCD
                else -> GaugeMode.GRADIENT
            },
            hasValue = options.text("valueDisplayMode") != "hidden",
            hasColoredValue = options.text("valueDisplayMode") == "color",
        )
        "sparkline" -> if (field.type == FieldType.FRAMES || trendOf(first) != null) spark(options) else auto()
        "json-view" -> CellLook.Json
        "image" -> CellLook.Picture(options.text("alt"))
        "pill" -> if (field.type == FieldType.STRING || first is JSONArray || first is List<*>) CellLook.Pills else auto()
        "markdown" -> if (field.type == FieldType.STRING) CellLook.Rich else auto()
        "data-links" -> CellLook.Links
        else -> auto()
    }
}

private fun spark(o: JSONObject) = CellLook.Spark(
    style = when (o.text("drawStyle")) {
        "bars" -> SparkStyle.BARS
        "points" -> SparkStyle.POINTS
        else -> SparkStyle.LINE
    },
    lineWidth = o.opt("lineWidth").asDouble()?.toFloat()?.coerceIn(0f, 10f) ?: 1f,
    fill = (o.opt("fillOpacity").asDouble()?.toFloat() ?: 17f).coerceIn(0f, 100f) / 100,
    pointSize = (o.opt("pointSize").asDouble()?.toFloat() ?: 2f).coerceIn(1f, 12f),
    hasValue = !o.optBoolean("hideValue"),
)

/** A frame to show as a table, with the tables that belong to single rows of it. */
class TableSource(val frame: DisplayFrame, val children: Map<Int, List<DisplayFrame>> = emptyMap()) {
    /** The field with a table for each row. */
    val nested: DisplayField? = frame.fields.firstOrNull { isNested(it) }
    val isNested: Boolean get() = nested != null || children.isNotEmpty()
    val startsExpanded: Boolean get() = frame.frame.meta.custom.optBoolean("expandAllRows")
}

/** Older data sources send tables of rows as frames of their own that name the row they belong to. */
internal fun tableSources(frames: List<DisplayFrame>): List<TableSource> {
    fun DisplayFrame.parentRow() = frame.meta.custom.opt("parentRowIndex").asDouble()?.toInt()
    val children = frames.filter { it.parentRow() != null }
    if (children.isEmpty()) return frames.map { TableSource(it) }
    return frames.filter { it.parentRow() == null }.map { main ->
        TableSource(main, children.filter { it.frame.refId == main.frame.refId }.groupBy { it.parentRow() ?: 0 })
    }
}

/** The columns to show; those for tables in rows and hidden ones are left out. */
internal fun tableColumns(frame: DisplayFrame): List<TableColumn> =
    frame.fields.filter { !isNested(it) && it.config.custom.obj("hideFrom")?.optBoolean("viz") != true }.map { TableColumn(it) }
