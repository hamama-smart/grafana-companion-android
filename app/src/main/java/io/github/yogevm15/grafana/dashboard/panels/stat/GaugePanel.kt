package io.github.yogevm15.grafana.dashboard.panels.stat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.field.reduceValues
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Values on round scales. */
@Composable
fun GaugePanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = remember(props.panel) { GaugeOptions.of(props.panel) }
    val values = remember(props.frames, props.panel) {
        reduceValues(props.frames, props.panel.options.obj("reduceOptions")).map { wholePercent(it, props.frames) }
    }
    GaugeValues(values, options, props.isDark, modifier, props.window.from, props.window.to) { props.host.openLinks(it.title, it.links) }
}

/** Percentages go from 0 to 100 on a gauge, whatever the data is, unless the dashboard says otherwise. */
private fun wholePercent(value: ReducedValue, frames: List<DisplayFrame>): ReducedValue {
    val field = value.field
    val most = when (field.config.unit) { "percent" -> 100.0; "percentunit" -> 1.0; else -> return value }
    val asSet = frames.firstNotNullOfOrNull { frame -> frame.fields.firstOrNull { it.field === field.field } }?.config ?: return value
    if (asSet.min != null && asSet.max != null) return value
    val config = field.config.copy(min = asSet.min ?: 0.0, max = asSet.max ?: most)
    val whole = DisplayField(field.field, field.name, config, field.color, field.display, field.links)
    return ReducedValue(value.title, value.value, whole, value.trend, value.times, value.links, value.change, value.color)
}

internal class GaugeOptions(
    val isCircle: Boolean = false,
    val showsThresholdLabels: Boolean = false,
    val showsThresholdMarkers: Boolean = true,
    /** Where the bar starts, instead of at the minimum. */
    val neutral: Double? = null,
    val orientation: String = "auto",
    val textMode: String = "auto",
    val minWidth: Float = 0f,
    val minHeight: Float = 0f,
    val barWidth: Float = 0.5f,
    val isRounded: Boolean = true,
    val segments: Int = 1,
    val segmentSpacing: Float = 0.3f,
    val hasGraph: Boolean = false,
    val hasGradient: Boolean = false,
    val hasBarGlow: Boolean = false,
    val hasCenterGlow: Boolean = false,
    /** point, glow or none. */
    val endMark: String = "none",
    val sizes: TextSizes = TextSizes(),
) {
    companion object {
        fun of(panel: Panel): GaugeOptions = panel.options.let { o ->
            val isManual = o.text("sizing") == "manual"
            val effects = o.obj("effects")
            val textMode = o.text("textMode") ?: "auto"
            GaugeOptions(
                isCircle = o.text("shape") == "circle",
                showsThresholdLabels = o.optBoolean("showThresholdLabels", false),
                showsThresholdMarkers = o.optBoolean("showThresholdMarkers", true),
                neutral = o.opt("neutral").asDouble(),
                orientation = o.text("orientation") ?: "auto",
                textMode = if (textMode == "auto" && panel.fieldConfig.defaults.displayName != null) "value_and_name" else textMode,
                minWidth = if (isManual) o.opt("minVizWidth").asDouble()?.toFloat() ?: 75f else 0f,
                minHeight = if (isManual) o.opt("minVizHeight").asDouble()?.toFloat() ?: 75f else 0f,
                barWidth = (o.opt("barWidthFactor").asDouble()?.toFloat() ?: 0.5f).coerceIn(0.05f, 1f),
                isRounded = o.text("barShape") != "flat",
                segments = o.opt("segmentCount").asDouble()?.toInt() ?: 1,
                segmentSpacing = (o.opt("segmentSpacing").asDouble()?.toFloat() ?: 0.3f).coerceIn(0f, 1f),
                // Both are written as off in gauges from before Grafana 13, which didn't have them.
                hasGraph = o.optBoolean("sparkline", true),
                hasGradient = effects?.optBoolean("gradient", true) != false,
                hasBarGlow = effects?.optBoolean("barGlow") == true,
                hasCenterGlow = effects?.optBoolean("centerGlow") == true,
                // Grafana only marks the end of bars that were chosen to be round.
                endMark = o.text("endpointMarker") ?: if (o.text("barShape") == "rounded") "point" else "none",
                sizes = TextSizes.of(o),
            )
        }
    }
}

/** A round scale: where it starts, how far it goes, and how far below the center it reaches for a radius of 1. */
private enum class Dial(val start: Float, val sweep: Float, val below: Float) { ARC(160f, 220f, 0.342f), CIRCLE(-90f, 360f, 1f) }

@Composable
internal fun GaugeValues(
    values: List<ReducedValue>, options: GaugeOptions, isDark: Boolean, modifier: Modifier = Modifier, from: Long = 0, to: Long = 0,
    onOpen: (ReducedValue) -> Unit = {},
) {
    if (values.isEmpty()) return
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(48)
    val style = numberStyle(FontWeight.Medium)
    val writer = remember(measurer, style, density) { ValueWriter(measurer, style, density) }
    val motion = rememberMotion(values) { it.scale().fraction(it.value.numeric) }
    val showsName = options.textMode == "value_and_name" || options.textMode == "auto" && values.size > 1
    val dial = if (options.isCircle) Dial.CIRCLE else Dial.ARC

    BoxWithConstraints(modifier.closerToTheEdge()) {
        val height = if (constraints.hasBoundedHeight) maxHeight else 200.dp
        val gap = 12.dp
        val nameHeight = if (showsName) 20.dp * density.fontScale else 0.dp
        val shape = remember(values.size, options, maxWidth, height, showsName) {
            val minWidth = maxOf(72f, options.minWidth).dp.coerceAtMost(maxWidth)
            val minHeight = maxOf(62.dp + nameHeight, options.minHeight.dp).coerceAtMost(maxOf(height, 96.dp))
            val columns = gridShape(values.size, values.size, maxWidth, height, gap, minHeight)
            when {
                values.size == 1 -> gridShape(1, 1, maxWidth, height, gap, 0.dp)
                options.orientation == "horizontal" -> gridShape(values.size, 1, maxWidth, height, gap, minHeight)
                options.orientation == "vertical" && columns.width >= minWidth -> columns
                else -> bestGrid(values.size, maxWidth, height, gap, minWidth, { minHeight }) {
                    minOf(it.width / 2, (it.height - nameHeight) / (1 + dial.below)).value
                }
            }
        }
        CellGrid(values.size, shape, gap) { i, cell ->
            GaugeCell(values[i], i, motion, options, dial, showsName, values.size == 1, writer, measurer, isDark, from, to, onOpen, cell)
        }
    }
}

/** In a narrow card something round needs less distance to the sides than text does, and every bit of width. */
private fun Modifier.closerToTheEdge() = layout { measurable, constraints ->
    val more = if (constraints.hasBoundedWidth && constraints.maxWidth < 130.dp.roundToPx()) 6.dp.roundToPx() else 0
    val placeable = measurable.measure(constraints.offset(horizontal = 2 * more))
    layout(placeable.width - 2 * more, placeable.height) { placeable.place(-more, 0) }
}

@Composable
private fun GaugeCell(
    value: ReducedValue, index: Int, motion: ValueMotion, options: GaugeOptions, dial: Dial, showsName: Boolean, isAlone: Boolean,
    writer: ValueWriter, measurer: TextMeasurer, isDark: Boolean, from: Long, to: Long, onOpen: (ReducedValue) -> Unit, modifier: Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val label = labelStyle()
    val icon = iconPainter(value.value.icon)
    val runs = remember(value, from, to, options.hasGraph) {
        val trend = value.trend
        if (options.hasGraph && trend != null) sparkline(trend, value.times, from, to, 60) else emptyList()
    }
    val ends = remember(value) { value.scale().let { value.field.display(it.min).full to value.field.display(it.max).full } }
    val description = stringResource(R.string.dash_stat_on_scale, describe(value, showsName || options.textMode == "name"), ends.first, ends.second)
    val open = stringResource(R.string.dash_stat_open_links)
    Spacer(
        modifier.fillMaxSize()
            .then(if (value.links.isEmpty()) Modifier else Modifier.clip(MaterialTheme.shapes.large).clickable(onClickLabel = open) { onOpen(value) })
            .semantics { contentDescription = description }
            .drawWithCache { gauge(value, index, motion, options, dial, showsName, isAlone, writer, measurer, label, scheme, icon, runs, isDark) },
    )
}

private fun toward(angle: Float) = (angle * PI / 180).let { Offset(cos(it).toFloat(), sin(it).toFloat()) }
private fun degrees(length: Float, radius: Float) = (length / radius.coerceAtLeast(1f) * 180 / PI).toFloat()

private class ScaleLabel(val text: TextLayoutResult, val angle: Float, /** Stands below the end of the arc instead of outside of it. */ val isEnd: Boolean)

private class DialPlace(val labels: List<ScaleLabel>, val radius: Float, val above: Float, val below: Float)

private fun CacheDrawScope.gauge(
    value: ReducedValue, index: Int, motion: ValueMotion, options: GaugeOptions, dial: Dial, showsName: Boolean, isAlone: Boolean,
    writer: ValueWriter, measurer: TextMeasurer, label: TextStyle, scheme: ColorScheme, icon: Painter?, runs: List<Run>, isDark: Boolean,
): DrawResult {
    if (size.width < 8.dp.toPx() || size.height < 8.dp.toPx()) return onDrawBehind {}
    val scale = value.scale()
    val color = value.color.visibleOr(scheme.primary)
    val kind = value.colorKind
    val bands = if (options.showsThresholdMarkers || options.showsThresholdLabels) value.bands(isDark) else emptyList()
    val stops = if (options.hasGradient) value.gradient(color, isDark) else null
    val textScale = fontScale.coerceAtMost(1.5f)

    fun text(s: String, sizePx: Float, room: Float = size.width, lines: Int = 1) =
        measurer.label(this, s, sizePx, room, label, lines, TextAlign.Center)

    val nameSize = options.sizes.title?.toPx()?.coerceIn(1f, size.height * 0.25f)
        ?: min(12.dp.toPx() * textScale * (size.width / 170.dp.toPx()).coerceIn(1f, 1.4f), size.height * 0.16f)
    val name = if (!showsName || value.title.isBlank()) null else text(value.title, nameSize).let { line ->
        // A long name gets a second line when the gauge doesn't need the room.
        val spare = size.height - size.width / 2 * (1 + dial.below)
        if (line.hasVisualOverflow && spare > nameSize * 3f) text(value.title, nameSize, lines = 2) else line
    }

    val labelSize = 11.dp.toPx() * textScale
    fun labels(hasUnits: Boolean) = buildList {
        fun add(v: Double, isEnd: Boolean) {
            val shown = value.field.display(v).let { if (hasUnits) it.full else it.text }
            add(ScaleLabel(text(shown, labelSize), dial.start + dial.sweep * scale.fraction(v), isEnd))
        }
        if (dial == Dial.ARC) { add(scale.min, true); add(scale.max, true) }
        bands.forEach { b -> b.value?.takeIf { it < scale.max }?.let { add(it, false) } }
        options.neutral?.takeIf { n -> n > scale.min && n < scale.max && bands.none { it.value == n } }?.let { add(it, false) }
    }
    val away = 5.dp.toPx()
    fun box(l: ScaleLabel, radius: Float): Rect {
        val d = toward(l.angle)
        val w = l.text.size.width.toFloat()
        val h = l.text.size.height.toFloat()
        val center = if (l.isEnd) Offset(d.x * radius * 0.9f, d.y * radius + h / 2 + away / 2)
            else d * (radius + away) + Offset(d.x * w / 2, d.y * h / 2)
        return Rect(center - Offset(w / 2, h / 2), Size(w, h))
    }
    /** The largest radius at which the arc, the [labels] around it and the name below it have room. */
    fun fit(labels: List<ScaleLabel>): DialPlace {
        val under = name?.let { it.size.height + 2.dp.toPx() } ?: 0f
        var radius = min(size.width / 2, size.height / (1 + dial.below)).coerceAtMost(280.dp.toPx())
        while (true) {
            val boxes = labels.map { box(it, radius) }
            val above = maxOf(radius, boxes.maxOfOrNull { -it.top } ?: 0f)
            val below = maxOf(radius * dial.below + 2.dp.toPx(), boxes.maxOfOrNull { it.bottom } ?: 0f) + under
            val beside = maxOf(radius, boxes.maxOfOrNull { maxOf(-it.left, it.right) } ?: 0f)
            if (radius <= 4f || beside <= size.width / 2 + 0.5f && above + below <= size.height + 0.5f) return DialPlace(labels, radius, above, below)
            radius *= 0.98f
        }
    }
    // Labels may take some room from the gauge, but not make it tiny: then they go without their unit, or not at all.
    val plain = fit(emptyList())
    val hasRoom = isAlone || size.width >= 140.dp.toPx()
    val place = if (!options.showsThresholdLabels || !hasRoom) plain
        else sequenceOf(true, false).map { fit(labels(it)) }.firstOrNull { it.radius >= plain.radius * 0.72f } ?: plain
    val radius = place.radius
    val above = place.above
    val below = place.below
    val center = Offset(size.width / 2, (size.height - above - below) / 2 + above)

    // From the outside: thresholds, the bar, the text.
    val hasBand = options.showsThresholdMarkers && (if (kind == ColorKind.THRESHOLDS || !options.hasGradient) bands.size > 1 else true)
    val bandWidth = if (hasBand) (radius * 0.035f).coerceIn(2.5.dp.toPx(), 5.dp.toPx()) else 0f
    val bandGap = if (hasBand) (bandWidth * 0.75f).coerceAtLeast(2.dp.toPx()) else 0f
    val outer = radius - bandWidth - bandGap
    val barWidth = (options.barWidth * radius / 3).coerceIn(min(4.dp.toPx(), radius / 4), 56.dp.toPx())
    val middle = (outer - barWidth / 2).coerceAtLeast(1f)
    val inner = (outer - barWidth).coerceAtLeast(1f)
    val corner = if (options.isRounded) barWidth / 2 else min(barWidth * 0.2f, 4.dp.toPx())
    val pause = degrees(if (options.isRounded) 3.dp.toPx() else 2.5.dp.toPx(), middle)
    val base = options.neutral?.let(scale::fraction) ?: 0f

    val path = Path()
    val fill = stops?.let { sweep(it, dial, center) } ?: SolidColor(color)
    val track = SolidColor(scheme.surfaceContainerHighest)
    val bandFill = if (!hasBand || kind == ColorKind.THRESHOLDS || stops == null) null else fill
    // A rest shorter than it is thick would look like a crumb.
    val least = degrees(barWidth * 0.6f, middle)
    val bandPause = degrees(1.5.dp.toPx(), radius)

    val segments = if (options.segments < 2) 0 else min(options.segments, (middle * dial.sweep * PI / 180 / 5.dp.toPx()).toInt()).coerceAtLeast(2)
    val segmentColors = List(segments) { i ->
        val place = i.toFloat() / segments
        SolidColor(stops?.colorAt(place) ?: if (kind == ColorKind.PLAIN) color else value.field.display(scale.at(place)).color.visibleOr(color))
    }

    // The text in the middle.
    val showsValue = options.textMode != "name" && options.textMode != "none"
    val hasGraph = runs.isNotEmpty() && options.textMode != "none" && inner > 34.dp.toPx()
    val iconRoom = if (value.value.icon == null) 0f else 1.2f
    val lift = if (dial == Dial.ARC) inner * (if (hasGraph) 0.17f else 0.02f) else inner * (if (hasGraph) 0.1f else 0f)
    val valueWidth = inner * 1.6f
    val big = if (!showsValue) 0f else min(options.sizes.value?.toPx() ?: 96.dp.toPx(), writer.fit(value, valueWidth, inner * 0.62f))
    val number = if (showsValue) writer.layout(value, big) else null
    val middleName = if (options.textMode != "name") null
        else text(value.title, min(options.sizes.title?.toPx() ?: 28.dp.toPx(), inner * 0.36f), valueWidth)
    val spark = if (!hasGraph) null else {
        val top = center.y + inner * (if (dial == Dial.ARC) 0.2f else 0.3f)
        val box = Rect(center.x - inner * 0.56f, top, center.x + inner * 0.56f, top + inner * 0.24f)
        sparkShape(runs.thinned((box.width / 5.dp.toPx()).toInt()), box)
    }
    val shownLabels = buildList<Pair<ScaleLabel, Rect>> {
        place.labels.forEach { l -> box(l, radius).translate(center).let { b -> if (none { it.second.inflate(2.dp.toPx()).overlaps(b) }) add(l to b) } }
    }
    val mark = color.content()
    val counting = number?.let { CountingNumber(writer, value, big, it) }

    return onDrawBehind {
        val at = motion.fraction(index)
        // As long as it's thick at least: anything shorter looks like a flaw.
        val shortest = if (at == base) 0f else degrees(barWidth * 0.95f, middle)
        val start = min(min(base, at) * dial.sweep, dial.sweep - shortest)
        val end = maxOf(maxOf(base, at) * dial.sweep, start + shortest)
        if (options.hasCenterGlow) {
            val far = inner * if (dial == Dial.ARC) 0.72f else 0.95f
            val middle = if (dial == Dial.ARC) center - Offset(0f, inner * 0.24f) else center
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.24f), color.copy(alpha = 0f)), middle, far), far, middle)
        }

        if (segments > 0) {
            val each = dial.sweep / segments
            val gap = (options.segmentSpacing * maxOf(dial.sweep / 1.5f / options.segments, 2f)).coerceIn(degrees(1.dp.toPx(), middle), each * 0.7f)
            for (i in 0 until segments) {
                val isLit = i * each >= start - 0.01f && i * each < end - 0.01f
                val brush = if (isLit) segmentColors[i] else track
                sector(path, center, middle, barWidth, dial.start + i * each + gap / 2, each - gap, min(corner, barWidth * 0.14f), brush)
            }
        } else {
            val hasBar = end - start > 0.1f
            // A small gap sets the bar off from the rest of the track.
            val before = if (hasBar) start - pause else start
            val after = if (hasBar) end + pause else end
            if (!hasBar) sector(path, center, middle, barWidth, dial.start, dial.sweep, corner, track)
            else {
                if (before > least) sector(path, center, middle, barWidth, dial.start, before, corner, track)
                val rest = dial.sweep - after - if (dial == Dial.CIRCLE && base == 0f) pause else 0f
                if (rest > least) sector(path, center, middle, barWidth, dial.start + after, rest, corner, track)
                if (options.hasBarGlow) for (i in 5 downTo 1) {
                    val more = i * barWidth * 0.12f
                    sector(path, center, middle, barWidth + more, dial.start + start, end - start, corner + more / 2, SolidColor(color.copy(alpha = 0.06f)))
                }
                rotate(dial.start, center) {
                    sector(path, center, middle, barWidth, start, end - start, corner, fill)
                    if (options.endMark == "glow") {
                        val tail = min(end - start, 40f)
                        val from = if (at >= base) end - tail else start
                        val light = Color.White.copy(alpha = 0.45f)
                        val (first, last) = listOf(Color.Transparent, light).let { if (at >= base) it else it.reversed() }
                        val shine = Brush.sweepGradient(from / 360 to first, (from + tail) / 360 to last, center = center)
                        sector(path, center, middle, barWidth, start, end - start, corner, shine)
                    }
                }
                if (options.endMark == "point" && options.isRounded && end - start > degrees(barWidth, middle)) {
                    val angle = dial.start + if (at >= base) end - degrees(corner, middle) else start + degrees(corner, middle)
                    drawCircle(mark, barWidth * 0.17f, center + toward(angle) * middle)
                }
            }
        }
        if (bandFill != null) rotate(dial.start, center) {
            sector(path, center, radius - bandWidth / 2, bandWidth, 0f, dial.sweep, bandWidth / 2, bandFill)
        } else if (hasBand) bands.forEachIndexed { i, b ->
            val s = b.start * dial.sweep + if (i > 0) bandPause / 2 else 0f
            val e = b.end * dial.sweep - if (i < bands.lastIndex) bandPause / 2 else 0f
            sector(path, center, radius - bandWidth / 2, bandWidth, dial.start + s, e - s, bandWidth * 0.3f, SolidColor(b.color.visibleOr(color)))
        }
        shownLabels.forEach { (l, b) -> drawText(l.text, scheme.onSurfaceVariant, b.topLeft) }

        if (number != null && counting != null) {
            val top = center.y - lift - number.size.height / 2f
            val side = big * iconRoom
            if (icon != null) {
                val place = Offset(center.x - (number.size.width + side) / 2, top + (number.size.height - big) / 2)
                drawIcon(icon, value.color.visibleOr(scheme.onSurface).readableOn(scheme.surfaceContainerLow), place, big)
            }
            val text = if (value.isNeutral) scheme.onSurfaceVariant else scheme.onSurface
            drawFitting(counting.at(motion.text(index)), text, Offset(center.x - valueWidth / 2 + side / 2, top), valueWidth, TextAlign.Center)
        }
        if (middleName != null) {
            val half = Offset(middleName.size.width / 2f, middleName.size.height / 2f)
            drawText(middleName, scheme.onSurface, center - Offset(0f, lift) - half)
        }
        if (spark != null) drawSpark(spark, color, 1.5.dp.toPx(), 0f)
        if (name != null) drawText(name, scheme.onSurfaceVariant, Offset((size.width - name.size.width) / 2, center.y + below - name.size.height))
    }
}

/** A gradient along the dial, for something drawn turned by its start. */
private fun sweep(stops: List<Pair<Float, Color>>, dial: Dial, center: Offset): Brush =
    Brush.sweepGradient(*stops.map { (at, color) -> at * dial.sweep / 360 to color }.toTypedArray(), center = center)

/** A piece of a ring with rounded corners. [corner] of half the [width] makes round ends. */
private fun DrawScope.sector(path: Path, center: Offset, radius: Float, width: Float, start: Float, sweep: Float, corner: Float, brush: Brush) {
    if (sweep <= 0.05f || width <= 0f) return
    val inner = radius - width / 2
    if (sweep >= 359.9f) return drawCircle(brush, radius, center, style = Stroke(width))
    val round = min(corner, (abs(sweep) * PI / 180 * radius / 2).toFloat())
    val inset = degrees(round, radius)
    val box = Rect(center, radius)
    if (round >= width / 2 - 0.5f) {
        val stroke = Stroke(width, cap = StrokeCap.Round)
        return drawArc(brush, start + inset, (sweep - 2 * inset).coerceAtLeast(0.01f), false, box.topLeft, box.size, style = stroke)
    }
    path.rewind()
    path.arcTo(Rect(center, radius + width / 2 - round), start + inset, sweep - 2 * inset, true)
    path.arcTo(Rect(center, (inner + round).coerceAtLeast(0.1f)), start + sweep - inset, -(sweep - 2 * inset), false)
    path.close()
    drawPath(path, brush)
    if (round > 0.2f) drawPath(path, brush, style = Stroke(round * 2, join = StrokeJoin.Round))
}
