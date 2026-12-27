package io.github.yogevm15.grafana.dashboard.field

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.time.ZoneId

/** One value, ready to show. */
class DisplayValue(
    /** Without the unit. */
    val text: String,
    val numeric: Double = Double.NaN,
    val prefix: String = "",
    /** With the space in front of it, when there is one. */
    val suffix: String = "",
    /** By the field's color settings, for this very value. */
    val color: Color = Color.Unspecified,
    /** Whether a mapping or threshold chose [color], and not just the series. */
    val isColorByValue: Boolean = false,
    /** Between the field's min and max, 0 to 1. */
    val percent: Double = 0.0,
    val icon: String? = null,
) {
    val full: String get() = prefix + text + suffix
}

/** A link with everything filled in. */
data class ResolvedLink(val title: String, val url: String, val opensOutside: Boolean = false, val oneClick: Boolean = false)

/** A field with its settings, name and color worked out. */
class DisplayField(
    val field: Field,
    /** The name to show, unique in the panel. */
    val name: String,
    /** The settings after overrides. Thresholds, min and max are filled in where they're needed. */
    val config: FieldConfig,
    /** The color of the series. */
    val color: Color,
    val display: (Any?) -> DisplayValue,
    /** The links of the value in a row. */
    val links: (row: Int) -> List<ResolvedLink> = { emptyList() },
) {
    val type: FieldType get() = this.field.type
    fun at(row: Int): DisplayValue = display(field.values.getOrNull(row))
}

class DisplayFrame(val frame: Frame, val fields: List<DisplayField>) {
    val name: String? get() = frame.name
    val rows: Int get() = frame.rows
    val time: DisplayField? get() = fields.firstOrNull { it.type == FieldType.TIME }
}

/** What the look of values depends on, besides the panel. */
class FieldEnv(
    val isDark: Boolean,
    val zone: ZoneId,
    val interpolator: Interpolator = Interpolator.None,
    /** Of the dashboard, in ms. For links and times. */
    val from: Long = 0,
    val to: Long = 0,
)

/** Applies the panel's field settings: overrides, units, mappings, thresholds, colors, names and links. */
fun processFields(frames: List<Frame>, source: FieldConfigSource, env: FieldEnv): List<DisplayFrame> {
    // TODO(field): only defaults for now.
    var index = 0
    return frames.map { frame ->
        DisplayFrame(
            frame,
            frame.fields.map { field ->
                val config = source.defaults.copy(displayNameFromDS = field.config.displayNameFromDS, unit = source.defaults.unit ?: field.config.unit)
                val color = if (field.type == FieldType.NUMBER) classicColor(index++) else Color.Unspecified
                val format = ValueFormat(config.unit, config.decimals)
                DisplayField(field, fieldName(field, frame, frames), config, color, { v ->
                    when (v) {
                        null -> DisplayValue(config.noValue.orEmpty())
                        is Double -> format.parts(v).let { (n, u) -> DisplayValue(n, v, suffix = if (u.isEmpty()) "" else " $u", color = color) }
                        else -> DisplayValue(v.toString())
                    }
                })
            },
        )
    }
}

/** The name of a field as Grafana shows it: what sets it apart from the [all] others. Also what transformations and overrides go by. */
fun fieldName(field: Field, frame: Frame?, all: List<Frame> = emptyList()): String =
    // TODO(field)
    field.config.displayName ?: field.config.displayNameFromDS ?: field.name

private val CLASSIC = listOf(0xFF73BF69, 0xFFFADE2A, 0xFF5794F2, 0xFFFF9830, 0xFFF2495C, 0xFFB877D9, 0xFF8AB8FF, 0xFFFFA6B0)

/** The color of the series at [index] in Grafana's own order. */
fun classicColor(index: Int): Color = Color(CLASSIC[index % CLASSIC.size])

/** Colors as written in dashboards: "green", "semi-dark-red", "#fff", "rgba(…)", "text", "transparent"… */
fun namedColor(name: String?, isDark: Boolean): Color =
    // TODO(field)
    Color.Unspecified
