package io.github.yogevm15.grafana.dashboard.panels.matrix

import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.chart.fullTime
import io.github.yogevm15.grafana.dashboard.chart.ChartLegend
import io.github.yogevm15.grafana.dashboard.chart.LegendItem
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.isolate
import io.github.yogevm15.grafana.dashboard.chart.toggle
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Numbers against numbers: points, bubbles, lines or both. */
@Composable
fun XYChartPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val series = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, props.panel, props.isDark) { xySeries(props.frames, options, props.isDark, props.panel.fieldConfig.overrides) } ?: return
    if (series.isEmpty()) return
    val legend = remember(options) { LegendOptions.of(options) }
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    val shown = remember(series, hidden) { series.filter { it.name !in hidden } }
    val gradient = series.firstNotNullOfOrNull { it.gradient }
    var touched by remember(series) { mutableStateOf<TouchedPoint?>(null) }
    val isTime = series.first().x.type == FieldType.TIME
    val isMine by remember(props.cursor, props.id, isTime) { derivedStateOf { !isTime || props.cursor.source == props.id } }
    val description = stringResource(R.string.dash_matrix_xy_description, series.joinToString { it.name }, series.first().x.name)
    PanelWithLegend(modifier.semantics { contentDescription = description }) { most ->
        Box(Modifier.weight(1f).fillMaxWidth()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Points(shown, props, { touched?.takeIf { isMine } }, { touched = it }, Modifier.fillMaxSize())
            }
            val now = touched
            if (now != null && isMine && now.series in shown && options.obj("tooltip")?.text("mode") != "none") PointTip(now, { touched?.at ?: now.at }, props)
        }
        if (legend.isShown && !(gradient != null && series.size == 1)) ChartLegend(
            series.distinctBy { it.name }.map { LegendItem(it.name, if (it.colorBy != null) MaterialTheme.colorScheme.outline else it.color, isHidden = it.name in hidden) }, legend,
            onIsolate = { hidden = isolate(it, series.map(XYSeries::name).distinct(), hidden) }, onToggle = { hidden = toggle(it, hidden) },
            modifier = Modifier.padding(top = 4.dp), maxHeight = most,
        )
        if (legend.isShown && gradient != null) ColorBar(
            gradient.colors, gradient.low, gradient.high, Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp),
            marked = { touched?.takeIf { isMine }?.let { t -> t.series.colorBy?.field?.numbers?.getOrNull(t.row)?.let(gradient::part) } },
        )
    }
}

private class TouchedPoint(val series: XYSeries, val row: Int, val at: Offset)

/** One scale and its labels for all series with the same unit. */
private class YAxis(val low: Double, val high: Double, val field: DisplayField, val isRight: Boolean, val isHidden: Boolean, val title: String, val series: List<XYSeries>)

private class XYLayout(val points: List<Placed>) {
    fun nearest(at: Offset, reach: Float): TouchedPoint? {
        var best = reach
        var found: TouchedPoint? = null
        for (p in points) for (i in 0 until p.series.size) {
            if (p.xs[i].isNaN()) continue
            // Inside a bubble the distance to its middle counts, so a small one on a large one can be hit.
            val distance = hypot(p.xs[i] - at.x, p.ys[i] - at.y)
            val radius = p.sizes?.get(i)?.div(2) ?: 0f
            val away = if (distance <= radius) distance / radius.coerceAtLeast(1f) else 1 + distance - radius
            if (away < best) { best = away; found = TouchedPoint(p.series, i, at) }
        }
        return found
    }
}

/** A series in pixels. NaN where there's no point. */
private class Placed(val series: XYSeries, val xs: FloatArray, val ys: FloatArray, /** Widths, when they differ. */ val sizes: FloatArray?, val size: Float) {
    fun sizeAt(i: Int): Float = sizes?.get(i) ?: size
}

private fun range(values: Sequence<Double>): Pair<Double, Double> {
    var low = Double.POSITIVE_INFINITY
    var high = Double.NEGATIVE_INFINITY
    for (v in values) if (v.isFinite()) { low = minOf(low, v); high = maxOf(high, v) }
    return low to high
}

private fun axesOf(series: List<XYSeries>): List<YAxis> = series.groupBy { it.y.config.unit.orEmpty() }.values.mapIndexed { i, group ->
    val field = group.first().y
    val (low, high) = range(group.asSequence().flatMap { s -> s.ys.asSequence().filterIndexed { n, _ -> n < s.size && s.xs[n].isFinite() } })
    val placement = field.config.custom.text("axisPlacement")
    val title = field.config.custom.text("axisLabel") ?: sharedName(group.map { it.y.name }.let { names -> if (i == 0) names else names.take(1) })
    YAxis(low, high, field, placement == "right" || placement != "left" && i == 1, placement == "hidden" || i > 1, title, group)
}

private fun xScale(field: DisplayField?, range: Pair<Double, Double>, props: PanelProps, margin: Double): NumberScale {
    val (low, high) = range
    return when {
        field == null -> NumberScale(0.0, 1.0)
        field.type != FieldType.TIME -> NumberScale.of(low, high, field.config, margin)
        !(low <= high) -> NumberScale(props.window.from.toDouble(), props.window.to.toDouble())
        else -> ((high - low) * margin / 2).coerceAtLeast(if (high > low) 0.0 else 60_000.0).let { NumberScale(low - it, high + it) }
    }
}

private class Written(val y: Float, val text: TextLayoutResult, val isRight: Boolean)

@Composable
private fun Points(series: List<XYSeries>, props: PanelProps, touched: () -> TouchedPoint?, onTouch: (TouchedPoint?) -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(32)
    val style = axisStyle()
    val titleStyle = style.copy(fontWeight = FontWeight.Medium)
    val reveal = rememberReveal()
    val axes = remember(series) { axesOf(series) }
    val xRange = remember(series) { range(series.asSequence().flatMap { s -> s.xs.asSequence() }) }
    val sizeRange = remember(series) { range(series.asSequence().flatMap { it.sizeBy?.field?.numbers?.asSequence().orEmpty() }) }
    val shown = remember { arrayOfNulls<XYLayout>(1) }
    val current by rememberUpdatedState(props)
    val isTime = series.firstOrNull()?.x?.type == FieldType.TIME

    val reach = with(LocalDensity.current) { 32.dp.toPx() }
    fun point(at: Offset, reach: Float): Boolean {
        val before = touched()
        val found = shown[0]?.nearest(at, reach) ?: return false
        onTouch(found)
        if (isTime) current.cursor.point(current.id, found.series.xs[found.row].toLong())
        return before == null || before.series !== found.series || before.row != found.row
    }
    Spacer(
        modifier.pointing(
            onTap = { at ->
                val before = touched()
                if (!point(at, reach) && (before != null || touched() == null)) {
                    onTouch(null)
                    if (isTime) current.cursor.point(current.id, null)
                } else touched()?.let { t -> t.series.y.links(t.row).firstOrNull { it.oneClick }?.let { current.host.openLinks(t.series.name, listOf(it)) } }
            },
            onPoint = { point(it, Float.MAX_VALUE) },
        ).drawWithCache {
            val lineHeight = measurer.measure("0", style).size.height
            val gap = 8.dp.toPx()
            fun title(text: String, max: Float) = measurer.measure(text, titleStyle, TextOverflow.Ellipsis, maxLines = 1, constraints = Constraints(maxWidth = max.roundToInt().coerceAtLeast(0)))
            val xField = series.firstOrNull()?.x
            val xCustom = xField?.config?.custom
            val hasX = xCustom?.text("axisPlacement") != "hidden"
            val xTitle = (xCustom?.text("axisLabel") ?: sharedName(series.map { it.x.name })).takeIf { hasX && it.isNotEmpty() }?.let { title(it, size.width * 0.8f) }
            val written = axes.filter { !it.isHidden }
            val titles = written.filter { it.title.isNotEmpty() }.map { it to title(it.title, size.width * (if (written.size > 1) 0.45f else 0.9f)) }
            val top = if (titles.isEmpty()) lineHeight / 2f else lineHeight + 8.dp.toPx() + lineHeight / 2f
            val bottom = (size.height - (if (hasX) lineHeight + 6.dp.toPx() else 0f) - (if (xTitle != null) lineHeight + 2.dp.toPx() else 0f)).coerceAtLeast(top + 1)
            // Sizes are meant for a computer's screen.
            val shrink = minOf(size.width / 640.dp.toPx(), size.height / 400.dp.toPx()).coerceIn(0.4f, 1f)
            // Bubbles are whole, also those at the edge.
            val bubble = series.filter { it.hasPoints }.maxOfOrNull { if (it.sizeBy != null) it.largest.toFloat() * shrink else it.pointSize }?.let { it.dp.toPx() / 2 } ?: 0f
            val scales = axes.associateWith { NumberScale.of(it.low, it.high, it.field.config, (bubble / (bottom - top)).toDouble().coerceIn(0.06, 0.4)) }
            val ticks = written.flatMap { axis ->
                scales.getValue(axis).labels(((bottom - top) / (lineHeight * 1.6f)).toInt().coerceIn(2, 8), axis.field.config.unit, axis.field.config.decimals).map {
                    Triple(axis, it.value, measurer.measure(it.label, style, maxLines = 1))
                }
            }
            fun room(isRight: Boolean) = ticks.filter { it.first.isRight == isRight }.maxOfOrNull { it.third.size.width + gap } ?: 0f
            val plot = Rect(room(false), top, maxOf(size.width - room(true), room(false) + 1), bottom)
            val xScale = xScale(xField, xRange, props, (bubble / plot.width).toDouble().coerceIn(0.06, 0.4))
            fun y(axis: YAxis, v: Double) = plot.bottom - plot.height * scales.getValue(axis).at(v)
            fun x(v: Double) = plot.left + plot.width * xScale.at(v)
            val points = axes.flatMap { axis ->
                axis.series.map { s ->
                    val sizes = pointSizes(s, sizeRange.first, sizeRange.second, shrink)?.also { all -> for (i in all.indices) all[i] = all[i].dp.toPx() }
                    val xs = FloatArray(s.size) { if (s.xs[it].isFinite() && s.ys[it].isFinite()) x(s.xs[it]) else Float.NaN }
                    Placed(s, xs, FloatArray(s.size) { if (xs[it].isNaN()) Float.NaN else y(axis, s.ys[it]) }, sizes, s.pointSize.dp.toPx())
                }
            }
            shown[0] = XYLayout(points)
            val grid = ticks.filter { it.first === written.firstOrNull() }.map { y(it.first, it.second) }
            val labels = ticks.map { (axis, v, text) -> Written(y(axis, v), text, axis.isRight) }
            val xLabels = when {
                xField == null || !hasX -> emptyList()
                isTime -> timeAxis(measurer, style, xScale.min.toLong(), xScale.max.toLong(), props.zone, plot.left, plot.right, 20.dp.toPx())
                else -> {
                    var count = (plot.width / 40.dp.toPx()).toInt().coerceIn(2, 12)
                    var all: List<AxisLabel>
                    // Long numbers get fewer labels instead of losing some at random.
                    do {
                        all = xScale.labels(count, xField.config.unit, xField.config.decimals).map { AxisLabel(x(it.value), measurer.measure(it.label, style, maxLines = 1)) }
                        val isTight = all.zipWithNext().any { (a, b) -> b.at - b.text.size.width / 2f < a.at + a.text.size.width / 2f + gap }
                        count--
                    } while (isTight && count > 1)
                    spread(all, 4.dp.toPx())
                }
            }
            val shapes = points.map { Shapes(it, this) }
            val total = points.sumOf { it.series.size }
            // Thousands of circles are drawn once, not for every frame.
            val picture = if (total > 3000) picture(shapes, plot, this) else null
            onDrawBehind {
                val grey = scheme.outlineVariant.copy(alpha = 0.5f)
                for (ty in grid) drawLine(grey, Offset(plot.left, ty), Offset(plot.right, ty), 1.dp.toPx())
                for (l in xLabels) drawLine(grey, Offset(l.at, plot.top), Offset(l.at, plot.bottom), 1.dp.toPx())
                for (l in labels) drawText(l.text, topLeft = Offset(if (l.isRight) plot.right + gap else plot.left - gap - l.text.size.width, l.y - l.text.size.height / 2f))
                drawAxisLabels(xLabels, plot.bottom + 6.dp.toPx())
                xTitle?.let { drawText(it, topLeft = Offset(plot.left + (plot.width - it.size.width) / 2, size.height - it.size.height)) }
                for ((axis, text) in titles) drawText(text, topLeft = Offset(if (axis.isRight) size.width - text.size.width else 0f, 0f))
                val visible = reveal()
                clipRect(plot.left - gap / 2, plot.top - gap / 2, plot.left + plot.width * visible + gap / 2, plot.bottom + gap / 2) {
                    if (picture != null) drawImage(picture) else shapes.forEach { it.draw(this) }
                    val t = if (isTime) props.cursor.shownIn(props.id) else null
                    if (t != null) x(t.toDouble()).let { drawLine(scheme.onSurface.copy(alpha = 0.7f), Offset(it, plot.top), Offset(it, plot.bottom), 1.dp.toPx()) }
                }
                val mark = touched() ?: return@onDrawBehind
                val placed = points.firstOrNull { it.series === mark.series } ?: return@onDrawBehind
                val at = Offset(placed.xs.getOrElse(mark.row) { return@onDrawBehind }, placed.ys[mark.row])
                val radius = placed.sizeAt(mark.row) / 2
                drawCircle(mark.series.colorOf(mark.row), radius, at)
                drawCircle(scheme.surfaceContainerLow, radius + 2.dp.toPx(), at, style = Stroke(2.dp.toPx()))
                drawCircle(scheme.onSurface, radius + 4.dp.toPx(), at, style = Stroke(2.dp.toPx()))
            }
        },
    )
}

/** What to draw for a series: a line, and points sorted by color so each color is set once. */
private class Shapes(private val placed: Placed, density: CacheDrawScope) {
    private val series = placed.series
    private val line: Path? = if (!series.hasLine) null else Path().apply {
        var isOpen = false
        for (i in placed.xs.indices) {
            if (placed.xs[i].isNaN()) { isOpen = false; continue }
            if (isOpen) lineTo(placed.xs[i], placed.ys[i]) else moveTo(placed.xs[i], placed.ys[i])
            isOpen = true
        }
    }
    private val lineStroke = with(density) {
        Stroke(series.lineWidth.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = series.dash?.let { d ->
            // An odd number of lengths would be refused.
            val all = if (d.size % 2 == 0) d else d + d
            PathEffect.dashPathEffect(FloatArray(all.size) { all[it].toFloat().coerceAtLeast(0.1f).dp.toPx() })
        })
    }
    private val border = with(density) { series.strokeWidth.dp.toPx() }
    /** Points of the same size as x and y after each other, by color. */
    private val groups: List<Pair<Color, FloatArray>> = if (!series.hasPoints || placed.sizes != null) emptyList() else {
        val rows = placed.xs.indices.filter { !placed.xs[it].isNaN() }
        (if (series.colorBy == null) mapOf(series.color to rows) else rows.groupBy(series::colorOf)).map { (color, at) ->
            color to FloatArray(at.size * 2) { if (it % 2 == 0) placed.xs[at[it / 2]] else placed.ys[at[it / 2]] }
        }
    }
    /** Large ones first, so they don't cover small ones. */
    private val bubbles: List<Pair<Int, Color>> = if (!series.hasPoints || placed.sizes == null) emptyList()
    else placed.xs.indices.filter { !placed.xs[it].isNaN() && placed.sizes[it] > 0 }.sortedByDescending { placed.sizes[it] }.map { it to series.colorOf(it) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = if (series.isSquare) Paint.Cap.SQUARE else Paint.Cap.ROUND }

    fun draw(scope: DrawScope) = with(scope) {
        if (line != null) drawPath(line, series.color, style = lineStroke)
        val fill = series.fill
        val native = drawContext.canvas.nativeCanvas
        for ((color, points) in groups) {
            if (series.isSquare || border <= 0) {
                paint.strokeWidth = placed.size
                paint.color = color.copy(alpha = color.alpha * (if (border > 0) maxOf(fill, 0.75f) else fill)).toArgb()
                native.drawPoints(points, paint)
            } else {
                paint.style = Paint.Style.FILL
                val radius = placed.size / 2
                val inside = color.copy(alpha = color.alpha * fill).toArgb()
                for (i in points.indices step 2) {
                    paint.style = Paint.Style.FILL
                    paint.color = inside
                    native.drawCircle(points[i], points[i + 1], radius, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = border
                    paint.color = color.toArgb()
                    native.drawCircle(points[i], points[i + 1], radius - border / 2, paint)
                }
                paint.style = Paint.Style.FILL
            }
        }
        for ((i, color) in bubbles) {
            val size = placed.sizeAt(i)
            val at = Offset(placed.xs[i], placed.ys[i])
            if (series.isSquare) {
                val corner = Offset(at.x - size / 2, at.y - size / 2)
                drawRect(color, corner, Size(size, size), alpha = fill)
                if (border > 0) drawRect(color, corner, Size(size, size), style = Stroke(border))
            } else {
                drawCircle(color, size / 2, at, alpha = fill)
                if (border > 0) drawCircle(color, size / 2, at, style = Stroke(border))
            }
        }
    }
}

private fun picture(shapes: List<Shapes>, plot: Rect, scope: CacheDrawScope): ImageBitmap {
    val image = ImageBitmap(scope.size.width.roundToInt().coerceAtLeast(1), scope.size.height.roundToInt().coerceAtLeast(1))
    CanvasDrawScope().draw(scope, LayoutDirection.Ltr, Canvas(image), scope.size) { shapes.forEach { it.draw(this) } }
    return image
}

@Composable
private fun PointTip(point: TouchedPoint, at: () -> Offset, props: PanelProps) {
    val s = point.series
    val row = point.row
    fun value(f: DisplayField) = if (f.type == FieldType.TIME) (f.field.values.getOrNull(row) as? Number)?.let { fullTime(it.toLong(), 0, props.zone) }.orEmpty() else f.at(row).full
    fun name(f: DisplayField) = if (f.name != s.name && ' ' in f.name) f.name.replace(s.name, "").trim().ifEmpty { f.name } else f.name
    val fields = (listOf(s.x, s.y) + listOfNotNull(s.sizeBy, s.colorBy) + s.others).distinct().filter { !it.hides("tooltip") && it.type != FieldType.FRAMES }
    val most = if (props.isExpanded) 14 else 6
    val rows = fields.take(most).map { f -> TooltipRow(name(f), value(f), if (f === (s.colorBy ?: s.y)) s.colorOf(row) else Color.Unspecified) }
    val links = remember(s, row) { s.y.links(row) }
    Tip(s.name, rows, at, links, { props.host.openLinks(s.name, links) }, more = (fields.size - most).coerceAtLeast(0))
}
