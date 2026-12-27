package io.github.yogevm15.grafana.dashboard.panels.geomap

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.colorScale
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import java.time.ZoneId
import org.json.JSONObject

/** The look of points, lines and areas: `style` of a layer. Lengths are in dp. */
internal class MarkerStyle(
    val color: String, val colorField: String?, val opacity: Float, val lineWidth: Float, val size: Float, val sizeField: String?,
    val sizes: ClosedFloatingPointRange<Float>,
    /** The address or name of a picture. Without one it's a circle, or only the text when there is one. */
    val symbol: String?,
    /** To which side of its place a symbol stands: -1 for the left or above, 1 for the right or below. */
    val alignX: Int, val alignY: Int,
    val text: String?, val textField: String?, val textSize: Float, val textX: Float, val textY: Float, val textAlign: String,
    val textBaseline: String,
    val rotation: Float, val rotationField: String?, val maxRotation: Double, val isRotationClamped: Boolean,
) {
    val hasText: Boolean get() = text != null || textField != null
    val dependsOnData: Boolean get() = colorField != null || sizeField != null || textField != null || rotationField != null

    companion object {
        fun of(json: JSONObject?, opacity: Double = 0.4, lineWidth: Double = 1.0): MarkerStyle {
            val color = json?.obj("color")
            val size = json?.obj("size")
            val align = json?.obj("symbolAlign")
            val text = json?.obj("text")
            val config = json?.obj("textConfig")
            val rotation = json?.obj("rotation")
            fun JSONObject?.number(key: String, other: Double) = (this?.opt(key).asDouble() ?: other).toFloat()
            val low = size.number("min", 2.0).coerceIn(0f, 200f)
            val byField = text?.text("mode") == "field"
            return MarkerStyle(
                color?.text("fixed") ?: "dark-green", color?.text("field"), json.number("opacity", opacity).coerceIn(0f, 1f),
                json.number("lineWidth", lineWidth).coerceIn(0f, 60f),
                size.number("fixed", 5.0).coerceIn(0f, 200f), size?.text("field"), low..size.number("max", 15.0).coerceIn(low, 200f),
                json?.obj("symbol")?.text("fixed"),
                when (align?.text("horizontal")) { "left" -> -1; "right" -> 1; else -> 0 },
                when (align?.text("vertical")) { "top" -> -1; "bottom" -> 1; else -> 0 },
                text?.text("fixed").takeIf { !byField }, text?.text("field").takeIf { byField },
                config.number("fontSize", 12.0).coerceIn(4f, 60f), config.number("offsetX", 0.0), config.number("offsetY", 0.0),
                config?.text("textAlign") ?: "center", config?.text("textBaseline") ?: "middle",
                rotation.number("fixed", 0.0), rotation?.text("field"), rotation?.opt("max").asDouble() ?: 360.0,
                rotation?.text("mode") == "clamped",
            )
        }

        /** Settings of a layer of markers as Grafana 8.1 and 8.2 wrote them. */
        fun ofLayer(config: JSONObject?): MarkerStyle = of(
            config?.obj("style") ?: config?.takeIf { it.has("color") || it.has("size") || it.has("shape") }?.let { old ->
                JSONObject().put("color", old.obj("color")).put("size", old.obj("size")).put("opacity", old.opt("fillOpacity"))
                    .put("symbol", JSONObject().put("fixed", old.text("shape") ?: "circle"))
            },
        )
    }
}

/** What a style makes of the rows of a frame. */
internal class RowStyle(private val style: MarkerStyle, frame: DisplayFrame?, isDark: Boolean) {
    private fun field(name: String?): DisplayField? = name?.let { n -> frame?.fields?.firstOrNull { it.field.name == n } ?: frame?.fields?.firstOrNull { it.name == n || it.title == n } }
    private val frame = frame

    /** Its colors go from its own smallest number to its largest, whatever else the panel shows. */
    val colorBy: DisplayField? = field(style.colorField)?.withOwnRange(isDark)
    private val fixed = namedColor(style.color, isDark).let { if (it == Color.Unspecified) Color(0xFF37872D) else it }.toArgb()
    private val sizeBy = field(style.sizeField)
    private val rotateBy = field(style.rotationField)
    private val textBy = field(style.textField)
    private val low: Double
    private val high: Double

    init {
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        if (sizeBy != null) for (v in sizeBy.field.numbers) if (v.isFinite()) { low = minOf(low, v); high = maxOf(high, v) }
        this.low = sizeBy?.config?.min ?: low
        this.high = sizeBy?.config?.max ?: high
    }

    val hasSizes: Boolean get() = sizeBy != null
    val hasColors: Boolean get() = colorBy != null
    val fixedColor: Color get() = Color(fixed)

    fun color(row: Int): Int = colorBy?.at(row)?.color?.takeIf { it != Color.Unspecified }?.toArgb() ?: fixed

    fun size(row: Int): Float {
        val v = (sizeBy ?: return style.size).field.numbers.getOrElse(row) { Double.NaN }
        val part = if (v.isNaN() || !(high > low)) 0.0 else ((v - low) / (high - low)).coerceIn(0.0, 1.0)
        return style.sizes.start + (style.sizes.endInclusive - style.sizes.start) * part.toFloat()
    }

    fun rotation(row: Int): Float {
        val v = (rotateBy ?: return style.rotation).field.numbers.getOrElse(row) { Double.NaN }
        return if (v.isNaN()) 0f else (if (style.isRotationClamped) v.coerceIn(-style.maxRotation, style.maxRotation) else v % style.maxRotation.coerceAtLeast(1.0)).toFloat()
    }

    fun text(row: Int): String? = (if (style.textField != null) textBy?.at(row)?.full else style.text)?.takeIf { it.isNotEmpty() }
}

/** The same field, with colors that only go by its own values. */
internal fun DisplayField.withOwnRange(isDark: Boolean): DisplayField {
    val needsRange = type == FieldType.NUMBER && (config.min == null || config.max == null) && (config.thresholds?.isPercentage == true || colorScale(config.color?.mode.orEmpty(), isDark) != null)
    if (!needsRange) return this
    val alone = Frame(fields = listOf(field.copy(config = config.copy(fieldMinMax = true, displayName = name))))
    return processFields(listOf(alone), FieldConfigSource(), FieldEnv(isDark, ZoneId.of("UTC"), panelType = "geomap")).first().fields.first()
}
