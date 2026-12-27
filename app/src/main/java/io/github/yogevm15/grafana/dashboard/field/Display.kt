package io.github.yogevm15.grafana.dashboard.field

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.time.ZoneId
import java.util.IdentityHashMap
import kotlin.math.abs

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
    val full: String get() = if (prefix.isEmpty() && suffix.isEmpty()) text else prefix + text + suffix
}

/** A link with everything filled in. */
data class ResolvedLink(val title: String, val url: String, val opensOutside: Boolean = false, val oneClick: Boolean = false)

/** A field with its settings, name and color worked out. */
class DisplayField(
    val field: Field,
    /** The name to show. No other field of the panel has the same, but for those of type TIME. */
    val name: String,
    /**
     * The settings after overrides. Thresholds are always there. Min and max only when they're set (then they're also the ends
     * of an axis), or when this comes from [reduceValues]; [min] and [max] always have a value.
     */
    val config: FieldConfig,
    /** The color of the series. */
    val color: Color,
    val display: (Any?) -> DisplayValue,
    /** The links of the value in a row. */
    val links: (row: Int) -> List<ResolvedLink> = { emptyList() },
    /** Where it came from. Null when it wasn't made by [processFields]. */
    val origin: FieldOrigin? = null,
) {
    /** Whether its colors are made for a dark background. */
    val isDark: Boolean get() = origin?.of?.env?.isDark ?: true
    val type: FieldType get() = this.field.type

    /** The name as in Grafana, even if another field has the same. For headers, and wherever nothing is found by name. */
    val title: String get() = origin?.title ?: name
    fun at(row: Int): DisplayValue = display(field.values.getOrNull(row))

    private val range: ValueRange by lazy(LazyThreadSafetyMode.PUBLICATION) { origin?.range ?: rangeOf(field, config) }

    /** Where colors and percentages start: as set, or the smallest number of the panel (or of the field, if it's set so). */
    val min: Double get() = config.min ?: range.min

    /** Where colors and percentages end. */
    val max: Double get() = config.max ?: range.max

    /**
     * The value as the label of an axis whose labels are so far apart that they need [decimals], with its unit. Zeros at the end are left
     * out, and decimals set in the dashboard win.
     */
    fun tick(value: Double, decimals: Int? = null): String = ((display as? ValueDisplay)?.tick(value, decimals) ?: display(value)).full

    /** The color it would have as series number [index], called [name]. For panels that give each row, slice or bar a color of its own. */
    fun colorAs(index: Int, name: String = this.name): Color =
        origin?.let { FieldColors(config, type, it.of.env.isDark, index, name, it.range).ofSeries } ?: color

    /** For fields of type FRAMES: the frames in a row, with the same settings applied to them. */
    fun nested(row: Int): List<DisplayFrame> {
        val frames = (field.values.getOrNull(row) as? List<*>)?.filterIsInstance<Frame>().orEmpty()
        if (origin == null || frames.isEmpty()) return emptyList()
        // A sparkline is part of this field, and looks like it. The columns of a table inside a table have settings of their own.
        val isTrend = frames.all { it.time != null && it.fields.size == 2 }
        val shown = if (!isTrend) frames else frames.map { frame ->
            frame.copy(fields = frame.fields.map { it.copy(config = withDefaults(it, config.copy(displayName = null, links = emptyList()))) })
        }
        return processFields(shown, origin.of.source, origin.of.env)
    }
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
    /** Such as "timeseries". Charts and stats differ in how they color fields that don't say it, and in which fields a palette counts. */
    val panelType: String? = null,
)

/** What a [DisplayField] was made from, for what is only worked out when someone asks. */
class FieldOrigin internal constructor(
    internal val of: FrameOrigin,
    internal val title: String,
    /** Its number among the series of the panel. */
    internal val index: Int,
    internal val range: ValueRange,
    internal val scope: DataScope,
)

internal class FrameOrigin(val frame: Frame, val index: Int, val source: FieldConfigSource, val env: FieldEnv) {
    lateinit var fields: List<DisplayField>
    /** The settings that are worked out so far. */
    val configs = IdentityHashMap<Field, FieldConfig>()

    /** The name of the frame, which can come from what its only field is called. */
    val title: String get() = frameName(frame, index) { configs[it] ?: it.config }
}

/** Turns the values of a field into what is shown. Called for each cell and tooltip, so all that can be is prepared. */
internal class ValueDisplay(
    field: Field, private val config: FieldConfig, zone: ZoneId, private val colors: FieldColors, private val range: ValueRange,
) : (Any?) -> DisplayValue {
    private val unit: String? = when (field.type) {
        FieldType.TIME -> config.unit?.takeIf(::isDateUnit) ?: "dateTimeAsSystem"
        FieldType.BOOLEAN -> config.unit?.takeIf { it.startsWith("bool") }
        FieldType.STRING -> config.unit ?: "string"
        else -> config.unit
    }
    private val isDate = isDateUnit(unit)
    private val isText = unit == "string"
    private val isYesNo = field.type == FieldType.BOOLEAN
    private val hasOwnDecimals = config.decimals != null || isDate || field.type != FieldType.NUMBER || unit != null &&
        (unit == "locale" || unit.startsWith("currency") || unit.startsWith("bool"))
    private val format = unitFormat(unit, zone, withMs = field.type == FieldType.TIME && isWithinMinute(field))
    private val mappings = config.mappings.takeIf { it.isNotEmpty() }?.let(::Mappings)

    override fun invoke(value: Any?): DisplayValue = show(value, config.decimals, isTick = false)

    fun tick(value: Double, decimals: Int?): DisplayValue =
        if (hasOwnDecimals || decimals == null) show(value, config.decimals, isTick = false) else show(value, decimals, isTick = true)

    private fun show(value: Any?, decimals: Int?, isTick: Boolean): DisplayValue {
        val number = if (isText) Double.NaN else if (isDate && value is String) parseTime(value) else numberOf(value)
        val mapped = mappings?.find(value)
        var text = mapped?.text
        var prefix = ""
        var suffix = ""
        if (text == null && !number.isNaN() && (value !is Boolean || unit != null)) {
            val shown = format.format(number, decimals)
            text = if (isTick) withoutZeros(shown.text) else shown.text
            prefix = shown.prefix
            suffix = shown.suffix
        }
        if (text == null) text = textOf(value).ifEmpty { config.noValue.orEmpty() }
        val mappedColor = mapped?.color?.let { namedColor(it, colors.isDark) }?.takeIf { it != Color.Unspecified }
        return DisplayValue(
            text, number, prefix, suffix,
            color = mappedColor ?: colors.of(if (number.isNaN()) Double.NEGATIVE_INFINITY else number, value),
            isColorByValue = mappedColor != null || colors.isByValue,
            percent = if (number.isNaN()) 0.0 else if (isYesNo) number else range.fraction(number).coerceIn(0.0, 1.0),
            icon = mapped?.icon,
        )
    }

    private fun withoutZeros(text: String) = if ('.' !in text || 'e' in text) text else text.trimEnd('0').trimEnd('.')

    private fun isWithinMinute(field: Field): Boolean {
        val first = field.values.firstOrNull() as? Number ?: return false
        val last = field.values.last() as? Number ?: return false
        return field.size > 1 && abs(last.toLong() - first.toLong()) < 60_000
    }
}
