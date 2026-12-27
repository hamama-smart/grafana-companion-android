package io.github.yogevm15.grafana.dashboard.panels.timeseries

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.ScaleKind
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

internal enum class DrawStyle { LINE, BARS, POINTS }
internal enum class Curve { LINEAR, SMOOTH, STEP_BEFORE, STEP_AFTER }
internal enum class Gradient { NONE, OPACITY, HUE, SCHEME }
internal enum class Stacking { NONE, NORMAL, PERCENT }
internal enum class Placement { AUTO, LEFT, RIGHT, HIDDEN }
internal enum class PointMode { AUTO, ALWAYS, NEVER }
internal enum class Flip { NONE, NEGATIVE, CONSTANT }

/** How to draw one series: Grafana's GraphFieldConfig. Sizes are in dp, as the web's are in CSS pixels. */
internal data class SeriesStyle(
    val drawStyle: DrawStyle = DrawStyle.LINE,
    val curve: Curve = Curve.LINEAR,
    val lineWidth: Float = 1f,
    /** Lengths of dashes and gaps; empty for a solid line. */
    val dashes: List<Float> = emptyList(),
    val isDotted: Boolean = false,
    val fillOpacity: Float = 0f,
    val gradient: Gradient = Gradient.NONE,
    val fillBelowTo: String? = null,
    val points: PointMode = PointMode.AUTO,
    val pointSize: Float = 5f,
    val showValues: Boolean = false,
    /** -1 ends a bar at its time, 0 centers it, 1 starts it there. */
    val barAlignment: Int = 0,
    val barWidth: Float = 0.6f,
    val barMaxWidth: Float? = null,
    /** Gaps at most this long are bridged. Infinite for all, 0 for none. */
    val spanNulls: Double = 0.0,
    /** Points further apart than this aren't connected. */
    val insertNulls: Double? = null,
    val stacking: Stacking = Stacking.NONE,
    val stackGroup: String = "A",
    val flip: Flip = Flip.NONE,
    val placement: Placement = Placement.AUTO,
    val axisLabel: String? = null,
    val hasGrid: Boolean = true,
    val hasColoredAxis: Boolean = false,
    /** Where the chart ends, a line in the color of the axis. */
    val hasAxisLine: Boolean = false,
    /** At least this wide, so that charts below each other line up. */
    val axisWidth: Float? = null,
    val softMin: Double? = null,
    val softMax: Double? = null,
    val isCentered: Boolean = false,
    val scale: ScaleKind = ScaleKind.LINEAR,
    val logBase: Double = 10.0,
    val linearUpTo: Double = 1.0,
    val thresholds: ThresholdStyle = ThresholdStyle(),
    val isHidden: Boolean = false,
    val hidesLegend: Boolean = false,
    val hidesTooltip: Boolean = false,
) {
    companion object {
        fun of(custom: JSONObject): SeriesStyle {
            val line = custom.obj("lineStyle")
            val stacking = custom.obj("stacking")
            val scale = custom.obj("scaleDistribution")
            val hide = custom.obj("hideFrom")
            val dashes = line?.arr("dash")?.let { list ->
                (0 until list.length()).mapNotNull { list.opt(it).asDouble()?.toFloat()?.coerceAtLeast(0f) }
            }.orEmpty()
            return SeriesStyle(
                drawStyle = when (custom.text("drawStyle")) { "bars" -> DrawStyle.BARS; "points" -> DrawStyle.POINTS; else -> DrawStyle.LINE },
                curve = when (custom.text("lineInterpolation")) {
                    "smooth" -> Curve.SMOOTH
                    "stepBefore" -> Curve.STEP_BEFORE
                    "stepAfter" -> Curve.STEP_AFTER
                    else -> Curve.LINEAR
                },
                lineWidth = custom.opt("lineWidth").asDouble()?.toFloat()?.coerceIn(0f, 20f) ?: 1f,
                dashes = when (line?.text("fill")) {
                    "dash" -> dashes.ifEmpty { listOf(10f, 10f) }
                    "dot" -> dashes.ifEmpty { listOf(0f, 10f) }
                    else -> emptyList()
                }.let { if (it.size % 2 == 1) it + it else it }.takeIf { it.sum() > 0 }.orEmpty(),
                isDotted = line?.text("fill") == "dot",
                fillOpacity = ((custom.opt("fillOpacity").asDouble() ?: 0.0) / 100).toFloat().coerceIn(0f, 1f),
                gradient = when (custom.text("gradientMode")) {
                    "opacity" -> Gradient.OPACITY
                    "hue" -> Gradient.HUE
                    "scheme" -> Gradient.SCHEME
                    else -> Gradient.NONE
                },
                fillBelowTo = custom.text("fillBelowTo"),
                points = when (custom.text("showPoints")) { "always" -> PointMode.ALWAYS; "never" -> PointMode.NEVER; else -> PointMode.AUTO },
                pointSize = custom.opt("pointSize").asDouble()?.toFloat()?.coerceIn(1f, 40f) ?: 5f,
                showValues = custom.optBoolean("showValues"),
                barAlignment = custom.opt("barAlignment").asDouble()?.toInt()?.coerceIn(-1, 1) ?: 0,
                barWidth = custom.opt("barWidthFactor").asDouble()?.toFloat()?.coerceIn(0.05f, 1f) ?: 0.6f,
                barMaxWidth = custom.opt("barMaxWidth").asDouble()?.toFloat()?.takeIf { it > 0 },
                spanNulls = custom.opt("spanNulls").let { if (it == true) Double.POSITIVE_INFINITY else it.asDouble() ?: 0.0 },
                insertNulls = custom.opt("insertNulls").asDouble()?.takeIf { it > 0 },
                stacking = when (stacking?.text("mode")) { "normal" -> Stacking.NORMAL; "percent" -> Stacking.PERCENT; else -> Stacking.NONE },
                stackGroup = stacking?.text("group") ?: "A",
                flip = when (custom.text("transform")) { "negative-Y" -> Flip.NEGATIVE; "constant" -> Flip.CONSTANT; else -> Flip.NONE },
                placement = when (custom.text("axisPlacement")) {
                    "left" -> Placement.LEFT
                    "right" -> Placement.RIGHT
                    "hidden" -> Placement.HIDDEN
                    else -> Placement.AUTO
                },
                axisLabel = custom.text("axisLabel"),
                hasGrid = custom.optBoolean("axisGridShow", true),
                hasColoredAxis = custom.text("axisColorMode") == "series",
                hasAxisLine = custom.optBoolean("axisBorderShow"),
                axisWidth = custom.opt("axisWidth").asDouble()?.toFloat()?.takeIf { it > 0 },
                softMin = custom.opt("axisSoftMin").asDouble(),
                softMax = custom.opt("axisSoftMax").asDouble(),
                isCentered = custom.optBoolean("axisCenteredZero"),
                scale = when (scale?.text("type")) { "log" -> ScaleKind.LOG; "symlog" -> ScaleKind.SYMLOG; else -> ScaleKind.LINEAR },
                logBase = scale?.opt("log").asDouble()?.takeIf { it > 1 } ?: 10.0,
                linearUpTo = scale?.opt("linearThreshold").asDouble()?.takeIf { it > 0 } ?: 1.0,
                thresholds = ThresholdStyle.of(custom.obj("thresholdsStyle")?.text("mode")),
                // "graph" is what early versions called it.
                isHidden = hide?.optBoolean("viz") == true || hide?.optBoolean("graph") == true,
                hidesLegend = hide?.optBoolean("legend") == true,
                hidesTooltip = hide?.optBoolean("tooltip") == true,
            )
        }
    }
}

internal data class ThresholdStyle(val hasLines: Boolean = false, val isDashed: Boolean = false, val hasAreas: Boolean = false) {
    val isOn: Boolean get() = hasLines || hasAreas

    companion object {
        fun of(mode: String?) = ThresholdStyle(
            mode in setOf("line", "dashed", "line+area", "dashed+area"), mode in setOf("dashed", "dashed+area"),
            mode in setOf("area", "line+area", "dashed+area"),
        )
    }
}
