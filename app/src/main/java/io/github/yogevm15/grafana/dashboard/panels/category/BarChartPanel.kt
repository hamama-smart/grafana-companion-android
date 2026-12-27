package io.github.yogevm15.grafana.dashboard.panels.category

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.ui.chart.fullTime
import io.github.yogevm15.grafana.dashboard.chart.ChartWithLegend
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.isolate
import io.github.yogevm15.grafana.dashboard.chart.toggle
import io.github.yogevm15.grafana.dashboard.field.contrastText
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Bars side by side or stacked, for each row of a table or each point in time. */
@Composable
fun BarChartPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = remember(props.panel) { BarOptions(props.panel.options) }
    val data = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, options) { barData(props.frames, options) } ?: return
    if (data.category == null && props.frames.any { it.rows > 0 }) return Note(stringResource(R.string.dash_category_needs_names), modifier)
    if (data.category == null || data.series.isEmpty()) return Note(stringResource(R.string.dash_category_needs_numbers), modifier)

    // Null until someone uses the legend; until then the dashboard decides.
    var chosen by rememberSaveable(props.id) { mutableStateOf<List<String>?>(null) }
    val names = data.series.map { it.name }
    fun hiddenNow() = chosen?.toSet() ?: data.series.filter { it.isHidden("viz") }.mapTo(mutableSetOf()) { it.name }
    val hidden = remember(data, chosen) { hiddenNow() }
    val shown = remember(data, hidden) { data.series.indices.filter { data.series[it].name !in hidden } }
    val legend = remember(props.panel) { LegendOptions.of(props.panel.options) }
    val fallback = MaterialTheme.colorScheme.primary
    val items = remember(data, hidden, legend, props.isDark, fallback) { legendItems(data.series, hidden, legend.calcs, props.isDark, fallback) }

    val direction = LocalLayoutDirection.current
    ChartWithLegend(
        items, legend, { if (it in names) chosen = isolate(it, names, hiddenNow()).toList() }, { if (it in names) chosen = toggle(it, hiddenNow()).toList() },
        props.isExpanded, modifier,
    ) { m ->
        // Numbers and time run left to right in every language.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Bars(props, data, shown, options, direction, m) }
    }
}

/** What's under the finger: a group, and the bar that's nearest. */
private data class Pick(val row: Int, val series: Int)

@Composable
private fun Bars(
    props: PanelProps, data: BarData, shown: List<Int>, options: BarOptions, /** Of texts; the chart itself never turns around. */ direction: LayoutDirection,
    modifier: Modifier,
) = BoxWithConstraints(modifier) {
    val scheme = MaterialTheme.colorScheme
    val styles = labelStyles()
    val measurer = rememberTextMeasurer(64)
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val resources = LocalResources.current
    val locale = remember(resources) { resources.configuration.locales[0] ?: Locale.getDefault() }
    val width = constraints.maxWidth.toFloat()
    val height = constraints.maxHeight.toFloat()
    val name = remember(data, props.zone, locale) { categoryNames(data.category!!, props.zone, locale) }
    val plan = remember(data, shown, options, name, width, height, props.isExpanded, density, styles, scheme) {
        density.planBars(data, shown, options, name, width, height, props.isExpanded, measurer, styles, scheme.primary)
    }
    if (plan == null) return@BoxWithConstraints
    val motion = rememberMotion(plan.keys, plan.starts, plan.ends)
    val fills = remember(data, scheme) { data.series.map { Fill(it, it.color.orElse(scheme.primary)) } }
    val thresholds = remember(plan, props.isDark) {
        plan.axes.firstOrNull()?.let { axis -> shown.firstNotNullOfOrNull { ThresholdMarks.of(data.series[it], axis.scale, props.isDark) } }
    }

    val scroll = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(plan.scrollRange) { scroll.floatValue = scroll.floatValue.coerceIn(0f, plan.scrollRange) }
    val scrolling = rememberScrollableState { delta ->
        val before = scroll.floatValue
        scroll.floatValue = (before - delta).coerceIn(0f, plan.scrollRange)
        before - scroll.floatValue
    }

    val tooltip = remember(props.panel) { TooltipOptions(props.panel.options) }
    val pick = remember(props.id) { mutableStateOf<Pick?>(null) }
    val picked by remember(plan) { derivedStateOf { pick.value?.takeIf { p -> plan.bars.any { it.row == p.row && it.series == p.series } } } }
    fun at(p: Offset): Pick? {
        val group = plan.groupAt(p, scroll.floatValue)
        return plan.barAt(p, group, scroll.floatValue)?.let { Pick(it.row, it.series) }
    }
    fun choose(next: Pick?) {
        if (next != null && next != picked) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        pick.value = next
    }

    val description = remember(data, shown, name) {
        val parts = shown.take(6).map { resources.describe(data.series[it], name) }
        resources.getQuantityString(R.plurals.dash_category_bars, data.rows, data.rows, parts.joinToString("; "))
    }
    val line = scheme.outlineVariant.copy(alpha = 0.6f)
    Spacer(
        Modifier.fillMaxSize()
            .semantics { contentDescription = description }
            .then(if (plan.scrollRange > 0) Modifier.scrollable(scrolling, if (plan.isVertical) Orientation.Horizontal else Orientation.Vertical) else Modifier)
            .picks(
                onTap = { p ->
                    val next = at(p)
                    val direct = next?.let { data.series[it.series].links(it.row).firstOrNull { l -> l.oneClick } }
                    if (direct != null) props.host.openLinks(name(next.row), listOf(direct))
                    else choose(next.takeIf { if (tooltip.isMulti) it?.row != picked?.row else it != picked })
                },
                onDrag = { choose(at(it)) },
                dragsSideways = !(plan.isVertical && plan.scrollRange > 0),
            )
            .drawWithCache {
                val painter = BarPainter()
                val round = 3.dp.toPx()
                val hasGrid = plan.axes.any { it.options.hasGrid }
                onDrawBehind {
                    val offset = scroll.floatValue
                    val focus = picked
                    val first = floor(offset / plan.step).toInt().coerceIn(0, plan.rows.lastIndex)
                    val last = floor((offset + plan.room) / plan.step).toInt().coerceIn(first, plan.rows.lastIndex)
                    plan.axes.forEachIndexed { i, axis -> drawValueAxis(axis, plan.plot, plan.isVertical, line, hasGrid && i == 0) }
                    drawAxisNames(plan.axes, plan.isVertical, measurer, styles.axis)
                    fun isDim(bar: Bar) = focus != null && (bar.row != focus.row || !tooltip.isMulti && bar.series != focus.series)
                    drawNames(plan, first, last, offset, focus, scheme.onSurface)
                    data.category?.config?.custom?.optString("axisLabel")?.takeIf { it.isNotEmpty() && plan.isVertical }?.let {
                        val text = measurer.label(it, styles.axis, size.width.toInt())
                        drawText(text, topLeft = Offset(plan.plot.center.x - text.size.width / 2f, size.height - text.size.height))
                    }
                    // Along the values there's room for labels beyond the plot.
                    val space = if (plan.isVertical) plan.plot.copy(top = 0f, bottom = size.height) else plan.plot.copy(left = plan.namesAt, right = size.width)
                    clipRect(space.left, space.top, space.right, space.bottom) {
                        if (focus != null) {
                            val at = plan.rows.indexOf(focus.row) * plan.step - offset
                            val band = if (plan.isVertical) plan.plot.copy(left = plan.plot.left + at, right = plan.plot.left + at + plan.step)
                            else Rect(plan.plot.left, plan.plot.top + at, size.width, plan.plot.top + at + plan.step)
                            drawRoundRect(scheme.onSurface.copy(alpha = 0.07f), band.topLeft, band.size, CornerRadius(min(6.dp.toPx(), plan.step / 4)))
                        }
                        thresholds?.run { draw(plan.plot, plan.isVertical) }
                        for (i in plan.firsts[first] until plan.firsts[last + 1]) {
                            val bar = plan.bars[i]
                            val from = motion.at(i, 0)
                            val to = motion.at(i, 1)
                            val fill = fills[bar.series]
                            var rect = plan.rect(bar, from, to, offset)
                            // A line of the card between the parts of a stack.
                            if (plan.isInside && !bar.isEnd) rect = rect.shortened(1.dp.toPx(), plan.isVertical, to >= from)
                            val radius = if (!bar.isEnd) 0f else max(options.radius * bar.size, min(round, bar.size / 4))
                            with(painter) {
                                bar(
                                    rect, plan.isVertical, to >= from, radius, plan.brushes[bar.series], fill.solid(bar.color), bar.color,
                                    if (fill.opacity < 1f && bar.size > 3.dp.toPx()) fill.outline else 0f, if (isDim(bar)) DIM else 1f,
                                )
                            }
                        }
                        // The line everything stands on.
                        plan.axes.firstOrNull()?.scale?.let { if (it.min < 0 && it.max > 0) plan.value(it.at(0.0)) else null }?.let { zero ->
                            if (plan.isVertical) drawLine(scheme.outline, Offset(plan.plot.left, zero), Offset(plan.plot.right, zero), 1.dp.toPx())
                            else drawLine(scheme.outline, Offset(zero, plan.plot.top), Offset(zero, plan.plot.bottom), 1.dp.toPx())
                        }
                        for (i in plan.firsts[first] until plan.firsts[last + 1]) {
                            val bar = plan.bars[i]
                            val rect = plan.rect(bar, motion.at(i, 0), motion.at(i, 1), offset)
                            drawValue(plan, bar, rect, motion.done, scheme.onSurface, scheme.surfaceContainerLow, fills[bar.series], isDim(bar))
                        }
                    }
                    drawScrollbar(scheme.onSurfaceVariant.copy(alpha = 0.4f), plan.plot, plan.isVertical, offset, plan.scrollRange)
                }
            },
    )

    val most = if (props.isExpanded) 16 else ((maxHeight.value - 44) / 22).toInt().coerceIn(1, 10)
    val card = picked?.let { p ->
        remember(p, plan, tooltip, most) {
            val group = plan.rows.indexOf(p.row)
            val inGroup = (plan.firsts[group] until plan.firsts[group + 1]).map { plan.bars[it] }
            val near = if (tooltip.isMulti) inGroup else inGroup.filter { it.series == p.series }
            val around = near.map { plan.rect(it, it.from, it.to, scroll.floatValue) }
                .reduce { a, b -> Rect(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom)) }
            val all = shown.filter { !data.series[it].isHidden("tooltip") }.map { i ->
                val field = data.series[i]
                val v = field.field.numbers.getOrElse(p.row) { Double.NaN }
                v to TooltipRow(field.title, valueText(data, shown, i, p.row, options.stacking), barTint(plan, i, p.row, fills[i].color), i == p.series)
            }
            val (rows, more) = tooltip.rows(all, most)
            val rest = data.rest.filter { !it.isHidden("tooltip") && !it.isHidden("viz") }.take(3)
                .map { TooltipRow(it.title, it.at(p.row).full) }.filter { it.value.isNotEmpty() }
            val title = if (data.category!!.type == FieldType.TIME && data.category.config.unit == null) {
                (data.category.field.values.getOrNull(p.row) as? Number)
                    ?.let { fullTime(it.toLong(), props.window.to - props.window.from, props.zone, locale) } ?: name(p.row)
            } else name(p.row)
            Picked(title, if (tooltip.isShown) rows + rest else emptyList(), around, plan.isVertical, more, data.series[p.series].links(p.row))
        }
    }
    PickedCard(card, direction, { props.host.openLinks(card?.title.orEmpty(), it) })
}

/** How strong the bars are that aren't picked. */
private const val DIM = 0.4f

private fun Rect.shortened(by: Float, isVertical: Boolean, isUp: Boolean): Rect = when {
    (if (isVertical) height else width) <= by * 2 -> this
    isVertical -> if (isUp) copy(top = top + by) else copy(bottom = bottom - by)
    else -> if (isUp) copy(right = right - by) else copy(left = left + by)
}

private fun barTint(plan: BarPlan, series: Int, row: Int, color: Color): Color {
    val group = plan.rows.indexOf(row)
    return (plan.firsts[group] until plan.firsts[group + 1]).map { plan.bars[it] }.firstOrNull { it.series == series }?.color ?: color
}

/** The value, and its share where that's what the bar shows. */
private fun valueText(data: BarData, shown: List<Int>, series: Int, row: Int, stacking: Stacking): String {
    val text = data.series[series].at(row).full
    if (stacking != Stacking.PERCENT) return text
    val total = shown.sumOf { data.series[it].field.numbers.getOrElse(row) { 0.0 }.let { v -> if (v.isFinite()) abs(v) else 0.0 } }
    val v = data.series[series].field.numbers.getOrElse(row) { Double.NaN }
    return if (total > 0 && v.isFinite()) "$text · ${formatNumber(abs(v) / total, "percentunit", data.series[series].config.decimals).full}" else text
}

private fun DrawScope.drawNames(plan: BarPlan, first: Int, last: Int, scroll: Float, focus: Pick?, focusColor: Color) {
    val names = plan.categories ?: return
    val plot = plan.plot
    val gap = 6.dp.toPx()
    val isScrolled = plan.scrollRange > 0
    var free = Float.NEGATIVE_INFINITY
    val space = if (!isScrolled) size.toRect() else if (plan.isVertical) size.toRect().copy(left = plot.left) else size.toRect().copy(top = plot.top, bottom = plot.bottom)
    clipRect(space.left, space.top, space.right, space.bottom) {
        for (g in first..last) {
            val text = names[g] ?: continue
            val color = if (focus?.row == plan.rows[g]) focusColor else Color.Unspecified
            val middle = (if (plan.isVertical) plot.left else plot.top) + (g + 0.5f) * plan.step - scroll
            if (!plan.isVertical) {
                drawText(text, color, Offset(plan.namesAt - gap * 1.33f - text.size.width, middle - text.size.height / 2f))
            } else if (names.rotation != 0f) {
                // Turned around the end that's at the bar.
                val top = plan.namesAt + gap
                rotate(names.rotation, Offset(middle, top)) {
                    val up = if (abs(names.rotation) > 60) text.size.height / 2f else 0f
                    drawText(text, color, Offset(if (names.rotation > 0) middle else middle - text.size.width, top - up))
                }
            } else {
                val x = (middle - text.size.width / 2f).let { if (isScrolled) it else it.coerceIn(0f, max(0f, size.width - text.size.width)) }
                if (x < free) continue
                drawText(text, color, Offset(x, plan.namesAt + gap))
                free = x + text.size.width + gap / 2
            }
        }
    }
}

private fun DrawScope.drawValue(plan: BarPlan, bar: Bar, rect: Rect, alpha: Float, color: Color, card: Color, fill: Fill, isDim: Boolean) {
    val text = bar.label ?: return
    val gap = 3.dp.toPx()
    val w = text.size.width.toFloat()
    val h = text.size.height.toFloat()
    val at = when {
        plan.isInside -> Offset(rect.center.x - w / 2, rect.center.y - h / 2)
        plan.isVertical -> Offset((if (plan.scrollRange > 0) rect.center.x else inside(rect.center.x, w / 2, plan.plot)) - w / 2, if (bar.to >= bar.from) rect.top - gap - h else rect.bottom + gap)
        else -> Offset(if (bar.to >= bar.from) rect.right + gap * 1.5f else rect.left - gap * 1.5f - w, rect.center.y - h / 2)
    }
    val behind = fill.solid(bar.color).let { if (isDim) it.copy(alpha = it.alpha * DIM) else it }.compositeOver(card)
    drawText(text, if (plan.isInside) contrastText(behind) else color, at, alpha)
}
