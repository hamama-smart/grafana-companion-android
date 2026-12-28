package io.github.yogevm15.grafana.dashboard.panels.timeseries

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.ChartPopup
import io.github.yogevm15.grafana.dashboard.chart.ChartTooltip
import io.github.yogevm15.grafana.dashboard.chart.ChartTouch
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.Diamond
import io.github.yogevm15.grafana.dashboard.chart.MarkOptions
import io.github.yogevm15.grafana.dashboard.chart.OpenMarks
import io.github.yogevm15.grafana.dashboard.chart.ScaleKind
import io.github.yogevm15.grafana.dashboard.chart.ValueScale
import io.github.yogevm15.grafana.dashboard.chart.chartTouch
import io.github.yogevm15.grafana.dashboard.chart.drawDiamonds
import io.github.yogevm15.grafana.dashboard.chart.drawMarks
import io.github.yogevm15.grafana.dashboard.chart.drawRegions
import io.github.yogevm15.grafana.dashboard.chart.lanesOf
import io.github.yogevm15.grafana.dashboard.chart.marksOf
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.thresholdLines
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.query.Annotation
import kotlin.math.abs

/** What is on the screen: shapes are only right together with the layout they were made for. */
private class Drawing(val layout: ChartLayout, val shapes: List<Shape>, val candles: CandleShapes?)

/** When a touch outside of a tooltip or card closed it, and what it was about. */
private class Dismissed(var at: Long = -10_000, var pick: Pick? = null) {
    fun now(pick: Pick?) {
        at = SystemClock.uptimeMillis()
        this.pick = pick
    }
}

/** The chart without its legend. Time runs from left to right in every language. */
@Composable
internal fun Plot(
    props: PanelProps, source: ChartSource, chart: List<PlacedSeries>, horizontal: Horizontal, isHeavy: Boolean, description: String,
    modifier: Modifier,
) {
    val direction = LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(modifier.fillMaxSize().semantics { contentDescription = description }) {
            val size = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
            if (constraints.hasBoundedHeight && size.width >= 48 && size.height >= 48) SizedPlot(
                props, source, chart, horizontal, isHeavy, size, direction,
            )
        }
    }
}

@Composable
private fun SizedPlot(
    props: PanelProps, source: ChartSource, chart: List<PlacedSeries>, horizontal: Horizontal, isHeavy: Boolean, size: Size, direction: LayoutDirection,
) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer(64)
    val label = MaterialTheme.typography.labelSmall
    val text = remember(measurer, label, scheme.onSurfaceVariant) { ChartText(measurer, label, scheme.onSurfaceVariant, scheme.onSurface) }
    val tooltipOptions = remember(props.panel.options) { TooltipOptions.of(props.panel.options) }

    // The part the user zoomed into, until it becomes the time range. A refresh, which only moves the end, leaves it alone.
    var view by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val before = remember { arrayOf(horizontal) }
    if (before[0] !== horizontal) {
        val isRefresh = abs((horizontal.to - horizontal.from) / (before[0].to - before[0].from) - 1) < 0.01
        if (!props.isExpanded || !isRefresh) view = null
        before[0] = horizontal
    }
    val room = remember(chart, horizontal) { barRoom(chart, source.candles, horizontal.from, horizontal.to) }
    val from = view?.first ?: (horizontal.from - room.first)
    val to = view?.second ?: (horizontal.to + room.second)
    val annotations = if (horizontal.isTime) props.annotations else emptyList()
    val markOptions = remember(props.panel.options) { MarkOptions.of(props.panel.options) }
    val lanes = if (annotations.isEmpty()) 0 else maxOf(1, lanesOf(annotations, markOptions.hasLanes).size)
    val layout = remember(chart, horizontal, size, from, to, text, density, lanes) {
        layOut(chart, source.candles, horizontal, from, to, size, text, density, lanes)
    }
    // While heavy shapes are made, the old ones are moved to where they belong now.
    val drawing = rememberPrepared(isHeavy, chart, layout, props.isDark) {
        Drawing(layout, shapesOf(chart, layout, density, props.isDark), source.candles?.let { candleShapes(it, layout, density) })
    }
    val marks = remember(annotations, layout, props.isDark) { marksOf(annotations, layout.from, layout.to, props.isDark, markOptions.hasLanes) }
    val exemplars = remember(props.exemplars, source, chart, layout) {
        if (horizontal.isTime) diamondsOf(props.exemplars + source.exemplars, chart, layout) else emptyList()
    }
    val limits = remember(chart, layout, props.isDark) { limitsOf(chart, layout, props.isDark) }

    val shown = remember { arrayOfNulls<ChartLayout>(1) }
    val motion = remember(chart, horizontal) {
        Motion.between(shown[0]?.takeIf { view == null && !props.isStreaming && it.size == layout.size }, layout)
    }
    SideEffect { shown[0] = if (view == null) layout else null }
    LaunchedEffect(motion) { motion.progress.animateTo(1f, tween(450, easing = FastOutSlowInEasing)) }
    // The lines appear from left to right once, not each time the user scrolls back to them.
    var wasSeen by rememberSaveable { mutableStateOf(false) }
    val reveal = remember { Animatable(if (wasSeen) 1f else 0f) }
    LaunchedEffect(drawing != null) {
        if (drawing == null) return@LaunchedEffect
        wasSeen = true
        reveal.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
    }

    val cursor = props.cursor
    var pick by remember { mutableStateOf<Pick?>(null) }
    val openMarks = remember { OpenMarks() }
    val currentLayout by rememberUpdatedState(layout)
    val currentChart by rememberUpdatedState(chart)
    // Another chart of the dashboard is being touched.
    val synced by remember(cursor, horizontal) {
        derivedStateOf {
            if (!horizontal.isTime || cursor.source == props.id) null else cursor.shownIn(props.id)?.toDouble()?.takeIf {
                it >= currentLayout.from && it <= currentLayout.to
            }
        }
    }
    val hits by remember {
        derivedStateOf {
            val at = pick?.x ?: synced ?: return@derivedStateOf emptyList()
            hitsAt(currentChart, currentLayout, at)
        }
    }
    fun point(to: Pick?) {
        if (to?.x != pick?.x) {
            if (to != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
            if (horizontal.isTime && (to != null || cursor.source == props.id)) cursor.point(props.id, to?.x?.toLong())
        }
        pick = to
    }
    // What was pointed at has left the chart.
    LaunchedEffect(layout) { if (pick?.x?.let { it < layout.from || it > layout.to } == true) point(null) }
    DisposableEffect(cursor) { onDispose { if (cursor.source == props.id) cursor.point(props.id, null) } }
    // Only one chart has the crosshair.
    LaunchedEffect(cursor) { snapshotFlow { cursor.source }.collect { if (it != null && it != props.id) pick = null } }

    val dismissed = remember { Dismissed() }
    val touch = object : ChartTouch {
        fun pickAt(at: Offset) = snap(chart, layout, layout.at(at.x))?.let { Pick(it, at.y) }
        override fun onScrub(at: Offset, isStart: Boolean) {
            openMarks.close()
            pickAt(at)?.let(::point)
        }

        // What was found stays to be read, and for its links.
        override fun onScrubEnd() = Unit

        override fun onTap(at: Offset) {
            // The same tap already closed what was open.
            val wasOpen = SystemClock.uptimeMillis() - dismissed.at < 600
            if (openMarks.tap(at, marks, layout.plot, with(density) { 24.dp.toPx() }, exemplars, layout::x)) return point(null)
            // Next to it, a tap moves the tooltip instead.
            val before = pick ?: dismissed.pick.takeIf { wasOpen }
            val isSame = before != null && abs(layout.x(before.x) - at.x) < with(density) { 32.dp.toPx() }
            point(if (isSame || wasOpen && before == null) null else pickAt(at))
        }

        override val onDoubleTap: ((Offset) -> Unit)? = if (view == null) null else { _ -> view = null }
        override val canZoom = true
        override fun onZoom(centroid: Offset, pan: Offset, zoom: Float) {
            point(null)
            // More than one of these may come before the next frame, so what is on the screen may be behind.
            val (start, end) = view ?: (layout.from to layout.to)
            val whole = horizontal.to - horizontal.from
            val span = ((end - start) / zoom.coerceIn(0.2f, 5f)).coerceIn(if (horizontal.isTime) minOf(whole, 100.0) else whole / 1e6, whole * 4)
            val plot = currentLayout.plot
            val fixed = start + (end - start) * ((centroid.x - pan.x - plot.left) / plot.width)
            val first = fixed - span * ((centroid.x - plot.left) / plot.width)
            view = first to first + span
        }

        override fun onZoomEnd() {
            val (start, end) = view ?: return
            val whole = horizontal.to - horizontal.from
            // On a card nothing says how to get back, so it becomes the time range at once.
            if (abs((end - start) / whole - 1) < 0.03 && abs(start - horizontal.from) < whole * 0.03) view = null
            else if (!props.isExpanded) if (horizontal.isTime) props.host.zoom(start.toLong(), end.toLong()) else view = null
        }
    }

    val gridColor = scheme.outlineVariant.copy(alpha = 0.55f)
    val zeroColor = scheme.outlineVariant
    val valueLabels = remember(drawing) { drawing?.let { valueLabels(it.shapes, it.layout, text, density) }.orEmpty() }
    // Lines that aren't meant step back, when there are many.
    val canFocus = (!tooltipOptions.hasAll && chart.size > 2 || chart.size > 8) && source.candles == null
    val isFocused by remember(canFocus) { derivedStateOf { canFocus && pick != null } }
    val focus by animateFloatAsState(if (isFocused) 0.3f else 1f, tween(150), label = "focus")

    val span = remember(chart) {
        chart.filter { it.points.size > 0 }.takeIf { it.isNotEmpty() }?.let { all ->
            all.minOf { it.points.x.first() } to all.maxOf { it.points.x.last() }
        }
    }
    val isOutside = horizontal.isTime && view == null && span != null && (span.second < from || span.first > to)

    Box(Modifier.fillMaxSize().chartTouch(touch)) {
        Spacer(
            Modifier.fillMaxSize().drawBehind {
                val shift = motion.shift
                drawRegions(marks, layout.plot, markOptions.regionOpacity) { shift.x(layout.x(it)) }
                limits.forEach { it.drawArea(this, layout, shift) }
                if (span != null && !isOutside) drawGrid(layout, shift, gridColor, zeroColor)
            },
        )
        if (drawing != null) {
            val dotRoom = remember(drawing) { drawing.shapes.maxOfOrNull { if (it.dots.isEmpty()) 0f else it.dotSize / 2 } ?: 0f }
            Box(
                Modifier.fillMaxSize().drawWithContent {
                    // Points at the edges are shown whole.
                    val room = maxOf(4.dp.toPx(), dotRoom)
                    val below = maxOf(3.dp.toPx(), dotRoom)
                    val plot = layout.plot
                    clipRect(
                        plot.left - room, plot.top - room, plot.left - room + (plot.width + room * 2) * reveal.value, plot.bottom + below,
                    ) { this@drawWithContent.drawContent() }
                },
            ) {
                // A layer of its own: while the crosshair or the chart as a whole moves, nothing in it is drawn again.
                Spacer(
                    Modifier.fillMaxSize().graphicsLayer {
                        val shift = Shift.between(drawing.layout, layout).then(motion.shift)
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = shift.scaleX
                        scaleY = shift.scaleY
                        translationX = shift.x
                        translationY = shift.y
                        alpha = motion.alpha * focus
                        compositingStrategy = if (isHeavy || drawing.shapes.size > 12) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                    }.drawBehind {
                        drawing.candles?.let { draw(it) }
                        drawing.shapes.forEach { draw(it, drawing.layout.plot) }
                    },
                )
            }
        }
        Spacer(
            Modifier.fillMaxSize().drawBehind {
                val shift = motion.shift
                limits.forEach { it.drawLines(this, layout, shift) }
                drawMarks(marks, layout.plot, markOptions.hasLines) { shift.x(layout.x(it)) }
                if (reveal.value == 1f && motion.progress.value == 1f) drawDiamonds(exemplars, scheme.surfaceContainerLow)
                if (reveal.value == 1f && motion.progress.value == 1f && view == null) valueLabels.forEach { (value, at) -> drawText(value, topLeft = at) }
            },
        )
        Spacer(
            Modifier.fillMaxSize().drawBehind {
                val own = pick
                val at = own?.x ?: synced
                // Without a tooltip, the axis says which moment it is.
                val time = if (at == null || own != null && tooltipOptions.isShown) null
                else measurer.measure(horizontal.describe(at, stepOf(hits)), text.label.copy(color = scheme.inverseOnSurface), maxLines = 1)
                val pill = time?.let { pillAt(layout, layout.x(at!!), it) }
                for (row in layout.rows.indices) for ((label, place) in layout.timeLabels(row, 12.dp.toPx()) { motion.shift.x(layout.x(it)) }) {
                    val gap = 4.dp.toPx()
                    if (pill == null || row > 0 || place.x > pill.right + gap || place.x + label.size.width < pill.left - gap) drawText(label, topLeft = place)
                }
                layout.name?.let { drawText(it, topLeft = Offset(layout.plot.center.x - it.size.width / 2f, size.height - it.size.height)) }
                if (at == null) return@drawBehind
                val main = if (own != null && isFocused) hits.minByOrNull { it.distance(own.y) } else null
                if (main != null && drawing != null) drawing.shapes.firstOrNull { it.series === main.series }?.let { shape ->
                    val shift = Shift.between(drawing.layout, layout).then(motion.shift)
                    val plot = layout.plot
                    clipRect(plot.left, plot.top - 4.dp.toPx(), plot.right + 4.dp.toPx(), plot.bottom + 1.dp.toPx()) {
                        val move: DrawTransform.() -> Unit = { translate(shift.x, shift.y); scale(shift.scaleX, shift.scaleY, Offset.Zero) }
                        withTransform(move) { draw(shape, drawing.layout.plot, isEmphasized = true) }
                    }
                }
                val space = if (own == null) 0f else maxOf(drawing?.candles?.space ?: 0f, drawing?.shapes?.maxOfOrNull { it.barSpace } ?: 0f)
                drawCrosshair(layout, layout.x(at), if (main != null) listOf(main) else hits, space, scheme.onSurface, scheme.surfaceContainerLow)
                if (time != null && pill != null) {
                    drawRoundRect(scheme.inverseSurface, pill.topLeft, pill.size, CornerRadius(pill.height / 2))
                    drawText(time, topLeft = Offset(pill.left + (pill.width - time.size.width) / 2, pill.top + (pill.height - time.size.height) / 2))
                }
            },
        )
        if (tooltipOptions.isShown) {
            Tooltips(
                props, source, layout, horizontal, tooltipOptions, { pick }, { synced }, { hits }, direction,
            ) { dismissed.now(pick); point(null) }
        }
        openMarks.Card(props.zone, props.host, direction) { chart.firstOrNull()?.series?.field?.display(it)?.full.orEmpty() }
        if (view != null && props.isExpanded) {
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (horizontal.isTime) FilledTonalButton({ props.host.zoom(from.toLong(), to.toLong()) }) {
                    Text(stringResource(R.string.dash_timeseries_apply))
                }
                FilledTonalIconButton({ view = null }) { Icon(Icons.Rounded.Close, stringResource(R.string.dash_timeseries_reset)) }
            }
        }
        if (isOutside) {
            Message(
                stringResource(R.string.dash_timeseries_outside), Modifier.padding(bottom = 24.dp),
                stringResource(R.string.dash_timeseries_zoom_to_data),
            ) {
                // One point alone has no length.
                val extra = ((span!!.second - span.first) * 0.05).coerceAtLeast(60_000.0)
                props.host.zoom((span.first - extra).toLong(), (span.second + extra).toLong())
            }
        } else if (span == null && chart.isNotEmpty()) Message(stringResource(R.string.dash_timeseries_no_values), Modifier.padding(bottom = 24.dp))
    }
}

/** Reads what is pointed at on its own, so that nothing else is composed again while a finger moves. */
@Composable
private fun BoxScope.Tooltips(
    props: PanelProps, source: ChartSource, layout: ChartLayout, horizontal: Horizontal, options: TooltipOptions,
    pick: () -> Pick?, synced: () -> Double?, hits: () -> List<Hit>, direction: LayoutDirection, onDismiss: () -> Unit,
) {
    val own = pick()
    val found = hits()
    if (found.isEmpty()) return
    if (own != null) {
        val content = if (source.candles != null) candleTooltip(source.candles, found) else tooltipFor(found, own.y, options)
        val links = remember(content.main?.series, content.main?.row) { content.links() }
        ChartPopup(layout.x(own.x), layout.plot.top, layout.plot.bottom, onDismiss, direction) {
            ChartTooltip(
                horizontal.describe(own.x, stepOf(found)), content.rows, more = content.more,
                footer = if (links.isEmpty()) null else { { LinkButton(content.main?.series?.series?.title.orEmpty(), links, props) } },
            )
        }
    } else if (props.cursor.sync == CursorSync.TOOLTIP) {
        // Several windows at once would cover the page, so the others only show the most telling values inside of the chart.
        val at = synced() ?: return
        if (layout.plot.height < with(LocalDensity.current) { 100.dp.toPx() }) return
        val content = remember(found) { found.sortedByDescending { abs(it.value) }.take(3) }
        val isLeft = layout.x(at) > layout.plot.center.x
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            val side = if (isLeft == (direction == LayoutDirection.Ltr)) Alignment.TopStart else Alignment.TopEnd
            // Beside the crosshair, but not over the labels of the axis.
            val edge = with(LocalDensity.current) { (if (isLeft) layout.plot.left else layout.size.width - layout.plot.right).toDp() } + 4.dp
            ChartTooltip(
                null, content.map { TooltipRow(it.series.series.title, it.series.series.field.at(it.row).full, it.color) },
                Modifier.align(side).padding(horizontal = edge, vertical = 6.dp),
            )
        }
    }
}

private fun stepOf(hits: List<Hit>): Double = hits.map { it.series.series.points.step }.filter { it > 0 }.minOrNull() ?: 60_000.0

@Composable
private fun LinkButton(title: String, links: List<ResolvedLink>, props: PanelProps) {
    TextButton({ props.host.openLinks(title, links) }, Modifier.height(36.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.padding(end = 6.dp).size(16.dp))
        Text(
            links.singleOrNull()?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.dash_timeseries_links), maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Where the exemplars go: on the first axis, in the color of the series whose labels they have. */
private fun diamondsOf(exemplars: List<Annotation>, chart: List<PlacedSeries>, layout: ChartLayout): List<Diamond> {
    val first = chart.firstOrNull() ?: return emptyList()
    return exemplars.filter { it.time >= layout.from && it.time <= layout.to }.map { e ->
        val labels = e.exemplar!!.labels.toMap()
        val series = chart.firstOrNull { s ->
            s.series.field.field.labels.let { it.isNotEmpty() && it.all { (name, value) -> name == "__name__" || labels[name] == value } }
        } ?: first
        // Those beyond the axis stay at its end, where they can still be tapped.
        val y = layout.y(series.series.axis, e.exemplar.value).coerceIn(layout.plot.top, layout.plot.bottom)
        Diamond(e, Offset(layout.x(e.time.toDouble()), y), series.color)
    }
}

private fun DrawScope.drawGrid(layout: ChartLayout, shift: Shift, grid: Color, zero: Color) {
    val plot = layout.plot
    val hasGrid = layout.axes.firstOrNull { it.hasGrid }
    for (axis in layout.axes) axis.scale.ticks.forEachIndexed { i, v ->
        val y = shift.y(plot.bottom - plot.height * axis.scale.position(v))
        if (y < plot.top - 1 || y > plot.bottom + 1) return@forEachIndexed
        if (axis === hasGrid && (axis.labels[i].size.width > 0 || axis.scale.kind == ScaleKind.LINEAR)) {
            val isZero = v == 0.0 && axis.scale.min < 0
            drawLine(if (isZero) zero else grid, Offset(plot.left, y), Offset(plot.right, y), if (isZero) 1.dp.toPx() else 0.75f.dp.toPx())
        }
        val label = axis.labels[i]
        if (label.size.width == 0) return@forEachIndexed
        drawText(label, topLeft = Offset(if (axis.isLeft) axis.x - label.size.width else axis.x, y - label.size.height / 2f))
    }
    for (axis in layout.axes) if (axis.hasLine) {
        val x = if (axis.isLeft) axis.x + 6.dp.toPx() else axis.x - 6.dp.toPx()
        drawLine(axis.color.copy(alpha = 0.6f), Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
    }
    for (axis in layout.axes) axis.title?.let { title ->
        drawText(
            title,
            topLeft = Offset(
                if (axis.isLeft) (axis.x - axis.labels.maxOf { it.size.width }).coerceAtLeast(0f) else size.width - title.size.width, 0f,
            ),
        )
    }
}

/** The place of a label for one moment, below the chart. */
private fun DrawScope.pillAt(layout: ChartLayout, x: Float, time: TextLayoutResult): Rect {
    val width = time.size.width + 14.dp.toPx()
    val left = (x - width / 2).coerceIn(0f, (layout.size.width - width).coerceAtLeast(0f))
    val height = time.size.height + 4.dp.toPx()
    return Rect(Offset(left, layout.labelBottom - height + 2.dp.toPx()), Size(width, height))
}

/** A line through the chart at [x] with a dot on each series, or a light band as wide as the bar there. */
private fun DrawScope.drawCrosshair(layout: ChartLayout, x: Float, hits: List<Hit>, space: Float, color: Color, card: Color) {
    val plot = layout.plot
    if (space >= 8.dp.toPx()) {
        val left = (x - space / 2).coerceIn(plot.left, plot.right)
        drawRoundRect(
            color.copy(alpha = 0.1f), Offset(left, plot.top), Size((x + space / 2).coerceIn(plot.left, plot.right) - left, plot.height),
            CornerRadius(4.dp.toPx()),
        )
    } else drawLine(color.copy(alpha = 0.55f), Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
    clipRect(plot.left - 8.dp.toPx(), plot.top - 8.dp.toPx(), plot.right + 8.dp.toPx(), plot.bottom + 8.dp.toPx()) {
        for (hit in if (hits.size > 40) hits.take(40) else hits) {
            if (!hit.series.series.isDrawn || hit.series.style.drawStyle == DrawStyle.BARS) continue
            drawCircle(card, 5.5f.dp.toPx(), hit.at)
            drawCircle(hit.color, 3.75f.dp.toPx(), hit.at)
        }
    }
}

/** The thresholds of one axis, drawn as lines, areas or both. */
private class Limit(val steps: List<Pair<Double, Color>>, val style: ThresholdStyle, val scale: ValueScale) {
    fun drawArea(scope: DrawScope, layout: ChartLayout, shift: Shift) = with(scope) {
        if (!style.hasAreas) return@with
        val plot = layout.plot
        fun y(v: Double) = shift.y(
            plot.bottom - plot.height * (if (v.isInfinite()) if (v < 0) -1f else 2f else scale.position(v)),
        ).coerceIn(plot.top, plot.bottom)
        steps.forEachIndexed { i, (value, color) ->
            if (color.alpha == 0f) return@forEachIndexed
            val top = y(steps.getOrNull(i + 1)?.first ?: Double.POSITIVE_INFINITY)
            val bottom = y(value)
            if (bottom > top) drawRect(color.copy(alpha = color.alpha * 0.13f), Offset(plot.left, top), Size(plot.width, bottom - top))
        }
    }

    fun drawLines(scope: DrawScope, layout: ChartLayout, shift: Shift) = with(scope) {
        if (!style.hasLines) return@with
        val plot = layout.plot
        val effect = if (style.isDashed) PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx())) else null
        for ((value, color) in thresholdLines(steps)) {
            if (value.isInfinite() || color.alpha == 0f) continue
            val y = shift.y(plot.bottom - plot.height * scale.position(value))
            if (y in plot.top - 1..plot.bottom + 1) drawLine(color, Offset(plot.left, y), Offset(plot.right, y), 1.5f.dp.toPx(), pathEffect = effect)
        }
    }
}

private fun limitsOf(chart: List<PlacedSeries>, layout: ChartLayout, isDark: Boolean): List<Limit> =
    chart.filter { it.style.thresholds.isOn }.distinctBy { it.series.axis }.map {
        val scale = layout.scales.getValue(it.series.axis)
        Limit(thresholds(it.series.field, scale, isDark), it.style.thresholds, scale)
    }

/** The values the dashboard wants written next to the points, as many as fit without covering each other. */
private fun valueLabels(
    shapes: List<Shape>, layout: ChartLayout, text: ChartText, density: Density,
): List<Pair<TextLayoutResult, Offset>> = with(density) {
    val taken = ArrayList<Rect>()
    val result = ArrayList<Pair<TextLayoutResult, Offset>>()
    for (shape in shapes) {
        val s = shape.series
        if (!s.style.showValues) continue
        val style = text.label.copy(color = text.color)
        for (i in s.points.indexFrom(layout.from) until s.points.size) {
            if (s.points.x[i] > layout.to || result.size >= 150) break
            val row = s.points.rows[i]
            if (row < 0) continue
            val at = Offset(layout.x(s.points.x[i]), layout.y(s.series.axis, s.points.y[i]))
            if (taken.any { it.contains(at) }) continue
            val value = text.measurer.measure(s.series.field.at(row).full, style, maxLines = 1)
            val gap = 4.dp.toPx() + shape.dotSize / 2
            // Above the point, or below where there's no room and where a bar hangs down.
            val above = at.y - gap - value.size.height
            val isDown = s.style.drawStyle == DrawStyle.BARS && s.points.y[i] < 0 && at.y + gap + value.size.height <= layout.labelBottom - value.size.height
            val y = if (above < 0 || isDown) at.y + gap else above
            val x = (at.x - value.size.width / 2f).coerceIn(
                layout.plot.left, (layout.plot.right + 4.dp.toPx() - value.size.width).coerceAtLeast(layout.plot.left),
            )
            val place = Rect(x, y, x + value.size.width, y + value.size.height)
            if (taken.any { it.overlaps(place) }) continue
            taken += place.inflate(2.dp.toPx())
            result += value to place.topLeft
        }
    }
    result
}
