package io.github.yogevm15.grafana.dashboard.field

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.ThresholdStep
import io.github.yogevm15.grafana.dashboard.model.Thresholds

/** What Grafana starts every panel with. */
internal val DEFAULT_THRESHOLDS = Thresholds(false, listOf(ThresholdStep(Double.NEGATIVE_INFINITY, "green"), ThresholdStep(80.0, "red")))

private val WITH_PALETTE = setOf("timeseries", "trend", "candlestick", "barchart", "histogram", "piechart", "xychart")

/** How a panel colors fields that don't say it. */
internal fun defaultColorMode(panelType: String?, hasThresholds: Boolean): String = when {
    panelType in WITH_PALETTE || panelType == null && !hasThresholds -> "palette-classic"
    panelType == "state-timeline" -> "continuous-GrYlRd"
    else -> "thresholds"
}

/** From where to where the colors and percentages of a field go. Only worked out when asked, for it may take a look at all the data. */
internal class ValueRange(find: () -> Pair<Double, Double>) {
    constructor(min: Double, max: Double) : this({ min to max })

    private val ends by lazy(LazyThreadSafetyMode.PUBLICATION, find)
    val min: Double get() = ends.first
    val max: Double get() = ends.second

    /** 0 at the lower end, 1 at the upper one, and less or more for values outside. */
    fun fraction(v: Double): Double = if (v == Double.NEGATIVE_INFINITY) 0.0 else ((v - min) / (max - min)).let { if (it.isNaN()) 0.0 else it }
}

/** Gives the values of a field their colors. */
internal class FieldColors(config: FieldConfig, type: FieldType, val isDark: Boolean, index: Int, name: String, private val range: ValueRange) {
    private val settings = config.color
    private val mode = settings?.mode ?: "thresholds"
    private val palette = palette(mode, isDark)
    private val scale = if (palette != null) null else colorScale(mode, isDark)?.let { if (settings?.reverse == true) it.asReversed() else it }

    /** The one color all values share; null when it depends on the value. */
    val ofSeries: Color? = when {
        palette != null -> when (settings?.assignment ?: if (mode == "palette-classic-by-name") "seriesName" else "seriesIndex") {
            "value" -> null
            "seriesName" -> palette[(nameHash(name) % palette.size).toInt()]
            else -> palette[index % palette.size]
        }
        mode == "fixed" || mode == "gradient" -> fixed(isDark)
        mode == "shades" -> shades(fixed(isDark)).let { it[index % it.size] }
        else -> null
    }
    val isByIndex: Boolean = mode == "shades" || palette != null && ofSeries != null && settings?.assignment != "seriesName" && mode != "palette-classic-by-name"

    private val isPercentage = config.thresholds?.isPercentage == true
    private val steps = config.thresholds?.steps.orEmpty()
    private val stepColors = steps.map { namedColor(it.color, isDark).takeOrElse { FALLBACK } }

    /** Yes and no have colors of their own. */
    private val yesNo = if (type != FieldType.BOOLEAN || palette != null && ofSeries == null) null else
        (scale?.last() ?: namedColor("green", isDark)) to (scale?.first() ?: namedColor("red", isDark))

    val isByValue: Boolean = ofSeries == null || yesNo != null

    private fun fixed(isDark: Boolean) = namedColor(settings?.fixedColor, isDark).takeOrElse { FALLBACK }

    /** The color of [value]; minus infinity stands for something that isn't a number, which [raw] is then. */
    fun of(value: Double, raw: Any? = value): Color = when {
        yesNo != null -> if (value != 0.0 && value != Double.NEGATIVE_INFINITY) yesNo.first else yesNo.second
        ofSeries != null -> ofSeries
        palette != null -> palette[(valueHash(textOf(raw)) % palette.size).toInt()]
        scale != null -> scaleColor(scale, range.fraction(value))
        else -> ofThreshold(if (isPercentage) range.fraction(value) * 100 else value)
    }

    private fun ofThreshold(v: Double): Color {
        if (steps.isEmpty()) return FALLBACK
        var active = 0
        for (i in steps.indices) if (v >= steps[i].value) active = i else break
        return stepColors[active]
    }

    /** What stands for all of a field: the color it has, or that of its last (or smallest, or largest) value. */
    fun ofSeries(field: Field): Color = ofSeries ?: of(numberOf(reduce(field, settings?.seriesBy ?: "last")).let { if (it.isNaN()) 0.0 else it })
}
