package io.github.yogevm15.grafana.dashboard.panels.category

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.ChartWithLegend
import io.github.yogevm15.grafana.dashboard.chart.LegendItem
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.ScaleOptions
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.isolate
import io.github.yogevm15.grafana.dashboard.chart.toggle
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** How often values fall into which range. */
@Composable
fun HistogramPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val countName = stringResource(R.string.dash_category_count)
    val (data) = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, props.panel, countName) {
        listOf(histogram(props.frames, HistogramOptions(props.panel.options), countName))
    } ?: return
    if (data == null) return Note(stringResource(R.string.dash_category_needs_numbers), modifier)
    // Null until someone uses the legend; until then the dashboard decides.
    var chosen by rememberSaveable(props.id) { mutableStateOf<List<String>?>(null) }
    val names = data.series.map { it.name }
    fun hiddenNow() = chosen?.toSet() ?: data.series.filter { it.field.isHidden("viz") }.mapTo(mutableSetOf()) { it.name }
    val hidden = remember(data, chosen) { hiddenNow() }
    val shown = remember(data, hidden) { data.series.indices.filter { data.series[it].name !in hidden } }
    val legend = remember(props.panel) { LegendOptions.of(props.panel.options) }
    val fallback = MaterialTheme.colorScheme.primary
    // A single count is called after its frame rather than its field.
    val items = remember(data, hidden, legend, fallback) {
        data.series.filter { !it.field.isHidden("legend") }.zip(seriesItems(data.series.map { it.field }, emptySet(), legend.calcs, fallback)) { s, item ->
            LegendItem(s.name, item.color, item.values, s.name in hidden, item.numbers)
        }
    }
    val direction = LocalLayoutDirection.current
    ChartWithLegend(items, legend, { chosen = isolate(it, names, hiddenNow()).toList() }, { chosen = toggle(it, hiddenNow()).toList() }, props.isExpanded, modifier) { m ->
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Buckets(props, data, shown, direction, m) }
    }
}

private class Column(val bucket: Int, val series: Int, val from: Float, val to: Float, val isEnd: Boolean)

/** Where the bars go. [lefts] and [rights] are in px, for each bucket. */
private class HistogramPlan(
    val plot: Rect, val lefts: FloatArray, val rights: FloatArray, val columns: List<Column>, val axis: ValueAxisMarks?, val edges: List<Pair<Float, TextLayoutResult>>,
    val brushes: Map<Int, Brush>, val isStacked: Boolean, series: List<Counts>, mins: DoubleArray,
) {
    val keys: List<Any> = columns.map { series[it.series].name to mins[it.bucket] }
    val ends = FloatArray(columns.size * 2) { i -> columns[i / 2].let { if (i % 2 == 0) it.from else it.to } }
    val starts = FloatArray(columns.size * 2)

    fun rect(c: Column, from: Float, to: Float, gap: Float): Rect {
        val left = Math.round(lefts[c.bucket]).toFloat()
        val right = max(left + 1, Math.round(rights[c.bucket]).toFloat() - if (rights[c.bucket] - lefts[c.bucket] > gap * 5) gap else 0f)
        return Rect(left, plot.bottom - plot.height * to, right, plot.bottom - plot.height * from)
    }
}

private fun Density.planHistogram(
    data: Histogram, shown: List<Int>, stacking: Stacking, width: Float, height: Float, measurer: TextMeasurer, styles: LabelStyles, colors: List<Fill>,
): HistogramPlan? {
    if (shown.isEmpty() || width < 24.dp.toPx() || height < 24.dp.toPx()) return null
    val line = measurer.label("0", styles.axis).size.height.toFloat()
    val gap = 6.dp.toPx()
    val stacks = Array(data.buckets) { b -> stack(DoubleArray(shown.size) { data.series[shown[it]].values[b] }, stacking) }
    val high = stacks.maxOf { s -> shown.indices.maxOf { s[it * 2 + 1].let { v -> if (v.isNaN()) 0.0 else v } } }
    val config = data.series[shown[0]].field.config
    val isPercent = stacking == Stacking.PERCENT
    val isWhole = !isPercent && shown.all { s -> data.series[s].values.all { it % 1.0 == 0.0 } }
    val target = ((height - line * 2) / 30.dp.toPx()).toInt().coerceIn(1, 6)
    val unit = if (isPercent) "percentunit" else config.unit.takeIf { it == "short" }
    val scale = barScale(0.0, if (isPercent) 1.0 else high, 1.0, ScaleOptions(hasZero = true, max = if (isPercent) 1.0 else null), target)
        .let { if (isWhole) it.wholeTicks() else it }
    val labels = scale.labels(unit) { v, decimals -> tickText(v, unit, decimals) }
    val options = AxisOptions(config)
    val axis = if (options.placement == "hidden") null
    else ValueAxisMarks(scale, labels.map { measurer.label(it, styles.axis) }, options, Color.Unspecified, options.placement == "right")
    val room = axis?.let { a -> a.labels.maxOf { it.size.width } + gap } ?: 0f
    val top = (if (axis != null) line / 2 else 0f) + if (axis?.options?.label != null) line + 2.dp.toPx() else 0f
    val plot = Rect(if (axis?.isFar == false) room else 0f, top, max(1f, width - if (axis?.isFar == true) room else 0f), max(top + 1, height - line - gap))

    // Along the buckets.
    fun bend(v: Double) = if (data.scale == BucketScale.LOG) ln(v) else v
    val n = data.buckets
    val isOrdinal = data.scale == BucketScale.ORDINAL
    val lows = if (isOrdinal) DoubleArray(n) { it.toDouble() } else data.mins
    val highs = if (isOrdinal) DoubleArray(n) { it + 1.0 } else data.maxs
    var from = lows.first()
    var to = highs.max()
    if (data.scale == BucketScale.LINEAR) {
        // Grafana takes the limits of the values as those of the buckets.
        config.min?.let { from = floor(it / data.size + 1e-9) * data.size }
        config.max?.let { to = ceil(it / data.size - 1e-9) * data.size }
        if (!(to > from)) { from = lows.first(); to = highs.max() }
    }
    val start = bend(from)
    val span = (bend(to) - start).takeIf { it > 0 && it.isFinite() } ?: 1.0
    fun x(v: Double) = (plot.left + plot.width * ((bend(v) - start) / span)).toFloat()
    val lefts = FloatArray(n) { x(lows[it]) }
    val rights = FloatArray(n) { x(highs[it]) }

    val columns = ArrayList<Column>()
    for ((place, s) in shown.withIndex()) {
        var last: Column? = null
        for (b in 0 until n) {
            val v = stacks[b][place * 2 + 1]
            if (v.isNaN() || data.series[s].values[b] == 0.0 || rights[b] < plot.left + 0.5f || lefts[b] > plot.right - 0.5f) continue
            val isEnd = stacking == Stacking.NONE || (place + 1..shown.lastIndex).none { data.series[shown[it]].values[b] > 0 }
            val next = Column(b, s, scale.at(stacks[b][place * 2]), scale.at(v), isEnd)
            // Of the buckets that share a pixel only the highest can be seen.
            val previous = last
            if (previous != null && Math.round(lefts[b]) == Math.round(lefts[previous.bucket])) {
                if (next.to <= previous.to) continue
                columns.removeAt(columns.lastIndex)
            }
            columns += next
            last = next
        }
    }

    // Labels at the edges.
    val edges = ArrayList<Pair<Float, TextLayoutResult>>()
    var free = Float.NEGATIVE_INFINITY
    fun add(at: Float, text: String) {
        if (text.isEmpty()) return
        val label = measurer.label(text, styles.axis)
        val left = (at - label.size.width / 2f).coerceIn(0f, max(0f, width - label.size.width))
        // One that would have to move far from its edge says the wrong thing.
        if (left < free || abs(left + label.size.width / 2f - at) > label.size.width * 0.6f) return
        edges += left to label
        free = left + label.size.width + 10.dp.toPx()
    }
    if (data.scale == BucketScale.LINEAR && data.size > 0 && span / data.size < 1e6) {
        val count = Math.round(span / data.size).toInt()
        val first = Math.round(from / data.size)
        val offset = from - first * data.size
        val widest = max(measurer.label(data.text(from), styles.axis).size.width, measurer.label(data.text(to), styles.axis).size.width) + 14.dp.toPx()
        val every = edgeStep(count + 1, (plot.width / widest).toInt() + 1)
        for (i in first..first + count) if (i % every == 0L) (i * data.size + offset).let { add(x(it), data.text(Math.rint(it * 1e9) / 1e9)) }
    } else {
        val widest = (0..n step max(1, n / 40)).maxOf { measurer.label(data.edge(it), styles.axis).size.width } + 10.dp.toPx()
        val every = if (isOrdinal) ceil((n + 1f) / ((plot.width / widest).toInt() + 1)).toInt() else 1
        for (i in 0..n step every) add(if (i < n) lefts[i] else rights[n - 1], data.edge(i))
    }
    val brushes = shown.mapNotNull { s -> colors[s].brush(scale, Offset(0f, plot.bottom), Offset(0f, plot.top))?.let { s to it } }.toMap()
    return HistogramPlan(plot, lefts, rights, columns, axis, edges, brushes, stacking != Stacking.NONE, data.series, data.mins)
}

@Composable
private fun Buckets(props: PanelProps, data: Histogram, shown: List<Int>, direction: LayoutDirection, modifier: Modifier) = BoxWithConstraints(modifier) {
    val scheme = MaterialTheme.colorScheme
    val styles = labelStyles()
    val measurer = rememberTextMeasurer(48)
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val resources = LocalResources.current
    val width = constraints.maxWidth.toFloat()
    val height = constraints.maxHeight.toFloat()
    val stacking = remember(data) { Stacking.of(data.series.firstOrNull()?.field?.config?.custom?.obj("stacking")?.text("mode")) }
    val fills = remember(data, scheme) { data.series.map { Fill(it.field, it.field.color.orElse(scheme.primary)) } }
    val plan = remember(data, shown, stacking, width, height, density, styles, fills) {
        density.planHistogram(data, shown, stacking, width, height, measurer, styles, fills)
    }
    if (plan == null) return@BoxWithConstraints
    val motion = rememberMotion(plan.keys, plan.starts, plan.ends)
    val tooltip = remember(props.panel) { TooltipOptions(props.panel.options) }

    // A bucket by where it starts, since the next data can have others before it.
    var pick by remember(props.id) { mutableStateOf<Pair<Double, Int>?>(null) }
    val bucket = pick?.let { (min, series) -> data.mins.indexOfFirst { it == min }.takeIf { it >= 0 && series in shown } }
    fun at(p: Offset): Pair<Double, Int>? {
        val near = plan.columns.minByOrNull { c -> max(0f, max(plan.lefts[c.bucket] - p.x, p.x - plan.rights[c.bucket])) } ?: return null
        val same = plan.columns.filter { it.bucket == near.bucket }
        // The bar whose end is just above the finger, or the highest.
        fun top(c: Column) = plan.plot.bottom - plan.plot.height * c.to
        val best = same.filter { top(it) <= p.y }.maxByOrNull(::top) ?: same.minBy(::top)
        return data.mins[best.bucket] to best.series
    }
    fun choose(next: Pair<Double, Int>?) {
        if (next != null && next != pick) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        pick = next
    }
    val description = remember(data, shown) {
        val sums = DoubleArray(data.buckets) { b -> shown.sumOf { data.series[it].values[b] } }
        val most = sums.indices.maxBy { sums[it] }
        resources.getString(R.string.dash_category_histogram, data.edge(0), data.edge(data.buckets), data.range(most))
    }
    val line = scheme.outlineVariant.copy(alpha = 0.6f)
    // Lying over each other they have to let the others through.
    val isOverlaid = !plan.isStacked && shown.size > 1
    Spacer(
        Modifier.fillMaxSize().semantics { contentDescription = description }
            .picks(
                onTap = { p -> at(p).let { next -> choose(next.takeIf { if (tooltip.isMulti) it?.first != pick?.first else it != pick }) } },
                onDrag = { choose(at(it)) },
            )
            .drawWithCache {
                val painter = BarPainter()
                onDrawBehind {
                    plan.axis?.let { drawValueAxis(it, plan.plot, true, line, it.options.hasGrid) }
                    drawAxisNames(listOfNotNull(plan.axis), true, measurer, styles.axis)
                    for ((x, text) in plan.edges) drawText(text, topLeft = Offset(x, plan.plot.bottom + 6.dp.toPx()))
                    for (i in plan.columns.indices) {
                        val c = plan.columns[i]
                        val fill = fills[c.series]
                        var rect = plan.rect(c, motion.at(i, 0), motion.at(i, 1), 1.dp.toPx())
                        if (plan.isStacked && !c.isEnd && rect.height > 3.dp.toPx()) rect = rect.copy(top = rect.top + 1.dp.toPx())
                        val opacity = if (isOverlaid) min(fill.opacity, 0.45f) else fill.opacity
                        val alpha = if (bucket != null && bucket != c.bucket) 0.4f else 1f
                        with(painter) {
                            bar(
                                rect, true, true, if (c.isEnd) min(3.dp.toPx(), rect.width / 4) else 0f, plan.brushes[c.series], fill.color.copy(alpha = opacity), fill.color,
                                if (opacity < 1f && rect.width > 3.dp.toPx()) max(fill.outline, if (isOverlaid) 1f else 0f) else 0f, alpha,
                            )
                        }
                    }
                    drawLine(scheme.outlineVariant, Offset(plan.plot.left, plan.plot.bottom), Offset(plan.plot.right, plan.plot.bottom), 1.dp.toPx())
                }
            },
    )
    val most = if (props.isExpanded) 16 else ((maxHeight.value - 44) / 22).toInt().coerceIn(1, 10)
    val card = bucket?.let { b ->
        remember(b, pick, data, shown, plan, most) {
            val sum = shown.sumOf { data.series[it].values[b] }
            val (rows, more) = tooltip.rows(shown.filter { !data.series[it].field.isHidden("tooltip") }.map { s ->
                val c = data.series[s]
                val share = if (stacking == Stacking.PERCENT && sum > 0) " · " + formatNumber(c.values[b] / sum, "percentunit").full else ""
                c.values[b] to TooltipRow(c.name, c.text(c.values[b]) + share, fills[s].color, s == pick?.second)
            }, most)
            val top = plan.columns.filter { it.bucket == b }.maxOfOrNull { it.to } ?: 0f
            val around = Rect(plan.lefts[b], plan.plot.bottom - plan.plot.height * top, plan.rights[b], plan.plot.bottom)
            Picked(data.range(b), if (tooltip.isShown) rows else emptyList(), around, true, more)
        }
    }
    PickedCard(card, direction, { props.host.openLinks(card?.title.orEmpty(), it) })
}
