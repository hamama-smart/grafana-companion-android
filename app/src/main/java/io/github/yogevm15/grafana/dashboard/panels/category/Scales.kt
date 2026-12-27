package io.github.yogevm15.grafana.dashboard.panels.category

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.ScaleKind
import io.github.yogevm15.grafana.dashboard.chart.ScaleOptions
import io.github.yogevm15.grafana.dashboard.chart.ValueScale
import io.github.yogevm15.grafana.dashboard.chart.valueScale
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs

/** The axis settings a field has in `custom`. */
internal class AxisOptions(config: FieldConfig) {
    private val custom = config.custom
    /** auto, left, right or hidden. */
    val placement: String = custom.text("axisPlacement") ?: "auto"
    val label: String? = custom.text("axisLabel")
    val hasGrid: Boolean = custom.optBoolean("axisGridShow", true)
    val hasBorder: Boolean = custom.optBoolean("axisBorderShow", false)
    val isSeriesColored: Boolean = custom.text("axisColorMode") == "series"
}

/** Fields that share an axis also share their settings: the widest range wins. */
internal fun scaleOptions(configs: List<FieldConfig>): ScaleOptions {
    val customs = configs.map { it.custom }
    val scale = customs.firstNotNullOfOrNull { c -> c.obj("scaleDistribution")?.takeIf { it.text("type") == "log" || it.text("type") == "symlog" } }
    return ScaleOptions(
        when (scale?.text("type")) { "log" -> ScaleKind.LOG; "symlog" -> ScaleKind.SYMLOG; else -> ScaleKind.LINEAR },
        scale?.opt("log").asDouble()?.takeIf { it > 1 } ?: 10.0, scale?.opt("linearThreshold").asDouble()?.takeIf { it > 0 } ?: 1.0,
        configs.mapNotNull { it.min }.minOrNull(), configs.mapNotNull { it.max }.maxOrNull(),
        customs.mapNotNull { it.opt("axisSoftMin").asDouble() }.minOrNull(), customs.mapNotNull { it.opt("axisSoftMax").asDouble() }.maxOrNull(),
        customs.any { it.optBoolean("axisCenteredZero") }, hasZero = true, unit = configs.firstNotNullOfOrNull { it.unit },
    )
}

/** An axis for bars. [lowest] is the smallest value above zero; its bar has some height on a logarithmic axis, too. */
internal fun barScale(low: Double, high: Double, lowest: Double, options: ScaleOptions, target: Int): ValueScale =
    if (options.kind == ScaleKind.LOG && !(high > 0)) valueScale(low, high, options.copy(kind = ScaleKind.LINEAR), target)
    else valueScale(low, high, options, target, lowest / 1.5)

/** Where a value is, never outside of the chart. */
internal fun ValueScale.at(v: Double): Float = if (v.isNaN()) 0f else position(v).coerceIn(0f, 1f)

/** Where bars start: at zero, or at the end that's closest to it. */
internal val ValueScale.zero: Double get() = if (kind == ScaleKind.LOG) min else 0.0.coerceIn(min, max)

/**
 * The labels of an axis, with as few decimals as show the values as they are. [text] writes a value with a number of decimals,
 * without zeros at the end.
 */
internal fun ValueScale.labels(unit: String?, text: (Double, Int) -> String): List<String> {
    // Far apart in size, each has its own number of decimals.
    if (kind != ScaleKind.LINEAR) return ticks.map { exact(listOf(it), text)?.single() ?: formatNumber(it, unit).full }
    // Mappings can give several the same text.
    return exact(ticks, text)?.takeIf { it.distinct().size == it.size } ?: ticks.map { formatNumber(it, unit).full }
}

private fun exact(ticks: List<Double>, text: (Double, Int) -> String): List<String>? {
    fun all(decimals: Int) = ticks.map { text(it, decimals) }
    return (0..10).firstNotNullOfOrNull { d -> all(d).takeIf { it == all(d + 3) } }
        ?: (0..10).firstNotNullOfOrNull { d -> all(d).takeIf { it.distinct().size == it.size } }
}

/** A number as on an axis: without zeros at the end. */
internal fun tickText(v: Double, unit: String?, decimals: Int): String = formatNumber(v, unit, decimals).let { n ->
    n.prefix + (if ('.' in n.text && 'e' !in n.text) n.text.trimEnd('0').trimEnd('.') else n.text) + n.suffix
}

/** Counts have no halves. */
internal fun ValueScale.wholeTicks() = ValueScale(min, max, ticks.filter { abs(it - Math.rint(it)) < 1e-9 }, kind)
