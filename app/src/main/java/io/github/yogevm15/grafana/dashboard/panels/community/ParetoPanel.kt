package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.toFixed
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.matrix.AxisLabel
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.axisStyle
import io.github.yogevm15.grafana.dashboard.panels.matrix.drawAxisLabels
import io.github.yogevm15.grafana.dashboard.panels.matrix.orElse
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointing
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.matrix.spread
import io.github.yogevm15.grafana.dashboard.panels.stat.content
import io.github.yogevm15.grafana.dashboard.panels.stat.label
import kotlin.math.ceil
import kotlin.math.floor
import org.json.JSONObject

internal class Cause(val name: String, val value: Double, val shown: DisplayValue, /** Of all, and of all up to this one, in percent. */ val share: Double, val sum: Double, val isVital: Boolean)

/** The causes from the largest to the smallest, and which few of them matter most. */
internal fun causesOf(frames: List<DisplayFrame>, options: JSONObject): List<Cause> {
    class Raw(val name: String, val value: Double, val shown: DisplayValue)

    val table = frames.firstOrNull { it.fields.any { f -> f.type == FieldType.STRING } && it.fields.any { f -> f.type == FieldType.NUMBER } }
    val all = if (table != null) {
        val names = table.field(null, FieldType.STRING)!!
        val values = table.field(null, FieldType.NUMBER)!!
        List(table.rows) { Raw(names.at(it).full, numberOf(values.field.values.getOrNull(it)), values.at(it)) }
    } else frames.flatMap { it.fields }.filter { it.type == FieldType.NUMBER }.mapNotNull { f ->
        val row = f.field.values.indexOfFirst { it != null }
        if (row < 0) null else Raw(f.name, numberOf(f.field.values[row]), f.at(row))
    }
    val sorted = all.filter { it.value.isFinite() && it.value >= 0 }.sortedByDescending { it.value }
    val total = sorted.sumOf { it.value }
    if (total <= 0) return emptyList()
    val limit = options.opt("vitalBreakpointVal").asDouble() ?: 20.0
    val isInclusive = options.optBoolean("isInclusive")
    var before = 0.0
    return sorted.mapIndexed { i, raw ->
        val share = raw.value / total * 100
        val sum = minOf(100.0, before + share)
        // The first one always counts, even when it alone is past the limit.
        Cause(raw.name, raw.value, raw.shown, share, sum, isVital = i == 0 || (if (isInclusive) before else sum) < limit).also { before = sum }
    }
}

/** Which few causes have most of the effect: bars by size, and a line for how much they are together. */
@Composable
fun ParetoPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val causes = rememberPrepared(props.frames.sumOf { it.rows }, props.frames, options) { causesOf(props.frames, options) } ?: return
    if (causes.isEmpty()) return Note(stringResource(R.string.dash_category_needs_numbers), modifier)
    val decimals = options.opt("valToFixed").asDouble()?.toInt()?.coerceIn(0, 10) ?: 2
    val description = stringResource(R.string.dash_community_pareto_description, causes.take(12).joinToString { "${it.name} ${it.shown.full}" })
    val picked = remember(causes) { Picked<Pair<Int, Offset>>() }
    Box(modifier.semantics { contentDescription = description }) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Bars(causes, options, props.isDark, { picked.now?.first }) { i, at -> picked.pick(if (i == null || picked.recent()?.first == i) null else i to at) }
        }
        picked.now?.let { (i, at) ->
            val cause = causes[i]
            Tip(cause.name, listOf(TooltipRow("${toFixed(cause.share, decimals)}%", cause.shown.full, barColor(cause, options, props.isDark), isEmphasized = true), TooltipRow("∑", "${toFixed(cause.sum, decimals)}%")), at, picked::close)
        }
    }
}

private fun barColor(cause: Cause, options: JSONObject, isDark: Boolean) =
    namedColor(options.text(if (cause.isVital) "vitalColor" else "trivialColor"), isDark).orElse(namedColor(if (cause.isVital) "red" else "green", isDark))

@Composable
private fun Bars(causes: List<Cause>, options: JSONObject, isDark: Boolean, touched: () -> Int?, onTouch: (Int?, Offset) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(48)
    val style = axisStyle()
    val reveal = rememberReveal()
    val touch by rememberUpdatedState(onTouch)
    val shown = remember { arrayOf(Rect.Zero) }
    val count by rememberUpdatedState(causes.size)
    fun barAt(at: Offset): Int? = shown[0].let { plot -> if (plot.width <= 0) null else floor((at.x - plot.left) / plot.width * count).toInt().takeIf { it in 0 until count } }
    Spacer(
        Modifier.fillMaxSize().pointing(
            onTap = { touch(barAt(it), it) },
            onPoint = { at -> barAt(at).let { i -> (i != null && i != touched()).also { if (it) touch(i, at) } } },
        ).drawWithCache {
            val percents = listOf(0, 25, 50, 75, 100).map { it to measurer.measure("$it%", style) }
            val line = percents.last().second.size
            val plot = Rect(line.width + 8.dp.toPx(), line.height / 2f, size.width.coerceAtLeast(line.width + 9.dp.toPx()), (size.height - line.height - 6.dp.toPx()).coerceAtLeast(line.height / 2f + 1))
            shown[0] = plot
            val step = plot.width / causes.size
            val gap = minOf((options.opt("barPadding").asDouble() ?: 2.0).toFloat().coerceIn(0f, 20f).dp.toPx() + 1.dp.toPx(), step * 0.35f)
            val every = maxOf(1, ceil(44.dp.toPx() / step).toInt())
            val names = spread(causes.indices.step(every).map { AxisLabel(plot.left + step * (it + 0.5f), measurer.label(this, causes[it].name, style.fontSize.toPx(), step * every - 6.dp.toPx(), style, align = TextAlign.Center)) }, 2.dp.toPx())
            fun y(percent: Double) = plot.bottom - plot.height * (percent / 100).toFloat()
            // Both go by the same scale, so the line starts at the top of the first bar.
            val sums = Path().apply { causes.forEachIndexed { i, c -> (plot.left + step * (i + 0.5f)).let { x -> if (i == 0) moveTo(x, y(c.sum)) else lineTo(x, y(c.sum)) } } }
            val sumColor = namedColor(options.text("curveLineColor"), isDark).orElse(scheme.onSurface)
            val limit = (options.opt("vitalBreakpointVal").asDouble() ?: 20.0).coerceIn(0.0, 100.0)
            val limitColor = namedColor(options.text("vitalLineColor"), isDark).orElse(namedColor("red", isDark))
            val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
            val values = if (options.optBoolean("showBarValue") && step > 26.dp.toPx()) causes.map { measurer.label(this, it.shown.full, style.fontSize.toPx(), step - 2.dp.toPx(), style, align = TextAlign.Center) } else null
            val bars = causes.mapIndexed { i, c ->
                val x = plot.left + step * i + gap / 2
                val round = CornerRadius(minOf(4.dp.toPx(), (step - gap) / 3))
                Path().apply { addRoundRect(RoundRect(Rect(x, y(c.share), x + step - gap, plot.bottom), round, round)) }
            }
            onDrawBehind {
                for ((p, text) in percents) {
                    val at = y(p.toDouble())
                    drawLine(scheme.outlineVariant.copy(alpha = 0.5f), Offset(plot.left, at), Offset(plot.right, at), 1.dp.toPx())
                    drawText(text, topLeft = Offset(plot.left - 8.dp.toPx() - text.size.width, at - text.size.height / 2f))
                }
                drawAxisLabels(names, plot.bottom + 6.dp.toPx())
                val progress = reveal()
                val mine = touched()
                clipRect(plot.left, plot.bottom - (plot.height + plot.top) * progress, plot.right, plot.bottom) {
                    bars.forEachIndexed { i, bar -> drawPath(bar, barColor(causes[i], options, isDark), if (mine == null || mine == i) 1f else 0.45f) }
                    values?.forEachIndexed { i, text ->
                        // The line starts at the top of the first bar, so its number goes below that.
                        val isInside = i == 0 && plot.bottom - y(causes[0].share) > text.size.height + 8.dp.toPx()
                        val top = if (isInside) y(causes[0].share) + 6.dp.toPx() else y(causes[i].share) - text.size.height - 1.dp.toPx()
                        drawText(text, if (isInside) barColor(causes[0], options, isDark).content() else style.color, Offset(plot.left + step * (i + 0.5f) - text.size.width / 2f, top.coerceAtLeast(0f)))
                    }
                }
                clipRect(plot.left, 0f, plot.left + plot.width * progress, plot.bottom) {
                    if (options.optBoolean("showVitalFew", true)) drawLine(limitColor, Offset(plot.left, y(limit)), Offset(plot.right, y(limit)), 1.5.dp.toPx(), pathEffect = dash)
                    drawPath(sums, scheme.surfaceContainerLow, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(sums, sumColor, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    if (step > 10.dp.toPx()) causes.forEachIndexed { i, c ->
                        val at = Offset(plot.left + step * (i + 0.5f), y(c.sum))
                        drawCircle(scheme.surfaceContainerLow, 4.5.dp.toPx(), at)
                        drawCircle(sumColor, 3.dp.toPx(), at)
                    }
                }
            }
        },
    )
}
