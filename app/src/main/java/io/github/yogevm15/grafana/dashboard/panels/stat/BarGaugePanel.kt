package io.github.yogevm15.grafana.dashboard.panels.stat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.chart.ChartLegend
import io.github.yogevm15.grafana.dashboard.chart.LegendItem
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.isolate
import io.github.yogevm15.grafana.dashboard.chart.toggle
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.field.reduceValues
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import kotlin.math.ceil
import kotlin.math.floor

/** Values as bars on a scale. */
@Composable
fun BarGaugePanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = remember(props.panel) { BarGaugeOptions.of(props.panel) }
    val values = remember(props.frames, props.panel) { reduceValues(props.frames, props.panel.options.obj("reduceOptions")) }
    val open = { value: ReducedValue -> props.host.openLinks(value.title, value.links) }
    // The names already stand at the bars, so a legend only says something new when they're hidden.
    if (!options.hasLegend || options.namePlacement != "hidden" || values.size < 2) return BarValues(values, options, props.isDark, modifier, open)

    var hidden by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val names = values.map { it.title }
    val shown = remember(values, hidden) { values.filter { it.title !in hidden }.ifEmpty { values } }
    Column(modifier) {
        BarValues(shown, options, props.isDark, Modifier.weight(1f).fillMaxWidth(), open)
        ChartLegend(
            values.map { LegendItem(it.title, it.color.visibleOr(MaterialTheme.colorScheme.primary), isHidden = it.title in hidden) },
            LegendOptions.of(props.panel.options),
            onIsolate = { hidden = isolate(it, names, hidden.toSet()).toList() },
            onToggle = { hidden = toggle(it, hidden.toSet()).toList() },
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

internal class BarGaugeOptions(
    /** gradient, lcd or basic. */
    val displayMode: String = "gradient",
    val orientation: String = "auto",
    /** color, text or hidden. */
    val valueMode: String = "color",
    /** auto, top, left or hidden. */
    val namePlacement: String = "auto",
    val textMode: String = "auto",
    val showsUnfilled: Boolean = true,
    /** The thickness of the bars, when it was chosen. */
    val minBar: Dp? = null,
    val maxBar: Dp? = null,
    val minWidth: Dp? = null,
    val hasLegend: Boolean = false,
    val sizes: TextSizes = TextSizes(),
) {
    companion object {
        fun of(panel: Panel): BarGaugeOptions = panel.options.let { o ->
            val isManual = o.text("sizing") == "manual"
            fun size(key: String) = if (isManual) o.opt(key).asDouble()?.toFloat()?.takeIf { it > 0 }?.dp else null
            val textMode = o.text("textMode") ?: "auto"
            BarGaugeOptions(
                displayMode = o.text("displayMode") ?: "gradient",
                orientation = o.text("orientation") ?: "auto",
                valueMode = if (textMode == "name" || textMode == "none") "hidden" else o.text("valueMode") ?: "color",
                namePlacement = o.text("namePlacement") ?: "auto",
                textMode = if (textMode == "auto" && panel.fieldConfig.defaults.displayName != null) "value_and_name" else textMode,
                showsUnfilled = o.optBoolean("showUnfilled", true),
                minBar = size("minVizHeight"),
                maxBar = size("maxVizHeight"),
                minWidth = size("minVizWidth"),
                hasLegend = o.obj("legend")?.let { it.optBoolean("showLegend", false) && it.text("displayMode") != "hidden" } == true,
                sizes = TextSizes.of(o),
            )
        }
    }
}

/** How all bars are laid out together, in pixels. */
private class BarLayout(
    val isVertical: Boolean,
    /** The name and value stand above the bar, else next to it. */
    val isStacked: Boolean,
    val showsName: Boolean,
    val showsValue: Boolean,
    val nameSize: Float,
    val valueSize: Float,
    /** Of the column of names, or their height below upright bars. */
    val nameRoom: Float,
    val valueRoom: Float,
    /** Names below upright bars are turned when they're too long. */
    val isNameTurned: Boolean,
    val thickness: Float,
    val grid: GridShape,
    val gap: Dp,
)

@Composable
internal fun BarValues(
    values: List<ReducedValue>, options: BarGaugeOptions, isDark: Boolean, modifier: Modifier = Modifier, onOpen: (ReducedValue) -> Unit = {},
) {
    if (values.isEmpty()) return
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(64)
    val style = numberStyle(FontWeight.SemiBold)
    val label = labelStyle()
    val writer = remember(measurer, style, density) { ValueWriter(measurer, style, density) }
    val motion = rememberMotion(values) { it.scale().fraction(it.value.numeric) }
    // In line with the title above.
    BoxWithConstraints(modifier.padding(horizontal = 4.dp)) {
        val height = if (constraints.hasBoundedHeight) maxHeight else 200.dp
        val layout = remember(values, options, maxWidth, height, writer, label) {
            density.barLayout(values, options, writer, measurer, label, maxWidth, height)
        }
        CellGrid(values.size, layout.grid, layout.gap) { i, cell ->
            BarCell(values[i], i, motion, options, layout, writer, measurer, label, isDark, onOpen, cell)
        }
    }
}

private fun Density.barLayout(
    values: List<ReducedValue>, options: BarGaugeOptions, writer: ValueWriter, measurer: TextMeasurer, label: TextStyle, width: Dp, height: Dp,
): BarLayout {
    val count = values.size
    val showsValue = options.valueMode != "hidden"
    val showsName = options.namePlacement != "hidden" && when (options.textMode) {
        "auto" -> count > 1
        "value", "none" -> false
        else -> true
    }
    val textScale = fontScale.coerceAtMost(1.6f)
    val w = width.toPx()
    val h = height.toPx()
    // For a font size of 1.
    val longestName = if (!showsName) 0f else values.sortedByDescending { it.title.length }.take(30)
        .maxOf { measurer.measure(it.title, label.copy(fontSize = 100f.toSp()), maxLines = 1).size.width / 100f }
    val longest = values.sortedByDescending { it.text.length + it.value.suffix.length / 2 }.take(12)
    fun widest(size: Float) = longest.maxOf { writer.width(it, size) }
    fun fitting(room: Float, most: Float) = longest.minOf { writer.fit(it, room, most * ValueWriter.LINE) }

    // Upright bars, as long as everything written on them can be read.
    val columnGap = if (count > 12) 4.dp else 8.dp
    val columns = gridShape(count, count, width, height, columnGap, 0.dp)
    val column = columns.width.toPx()
    val upright = when {
        !showsValue -> 0f
        else -> fitting(column, minOf(options.sizes.value?.toPx() ?: (20.dp.toPx() * textScale), h * 0.2f))
    }
    val canStand = (!showsValue || upright >= 9.dp.toPx()) && column >= maxOf(14.dp, minOf(options.minWidth ?: 0.dp, 48.dp)).toPx() && h > 72.dp.toPx()
    val namesFit = !showsName || column >= minOf(longestName * 10.5.dp.toPx(), 48.dp.toPx() * textScale)
    val isVertical = canStand && when (options.orientation) {
        "vertical" -> true
        "horizontal" -> false
        else -> w > h && namesFit && (!showsValue || upright >= 11.dp.toPx())
    }
    if (isVertical) {
        val nameSize = options.sizes.title?.toPx()?.coerceAtMost(h * 0.15f) ?: minOf(12.dp.toPx() * textScale, h * 0.12f)
            .let { if (namesFit && longestName * it > column) maxOf(column / longestName * 0.97f, minOf(it, 10.5.dp.toPx())) else it }
        val turned = showsName && !namesFit
        val lines = if (turned || longestName * nameSize <= column) 1 else 2
        return BarLayout(
            true, true, showsName, showsValue, nameSize, upright,
            nameRoom = if (!showsName) 0f else if (turned) minOf(longestName * nameSize * 1.04f + 2f, h * 0.4f) else nameSize * 1.25f * lines,
            valueRoom = if (showsValue) upright * ValueWriter.LINE else 0f,
            isNameTurned = turned, thickness = minOf(column, 72.dp.toPx()), grid = columns, gap = columnGap,
        )
    }

    // Lying bars. Name and value above each other's ends, or all in one line when that leaves too little room.
    val small = 13.dp.toPx() * textScale
    val line = small * 1.3f
    val hasText = showsName || showsValue
    val low = line + 5.dp.toPx() + 6.dp.toPx()
    fun share(gap: Dp) = (h - gap.toPx() * (count - 1)) / count
    val isStacked = showsName && when (options.namePlacement) {
        "left" -> false
        "top" -> true
        else -> !(share(10.dp) < low && share(6.dp) >= line) && !(w > 560.dp.toPx() && share(10.dp) < 72.dp.toPx())
    }
    val gap = if (isStacked) (if (share(16.dp) >= low * 1.2f) 16.dp else 10.dp) else if (share(10.dp) >= line * 1.2f) 10.dp else 6.dp
    val chosen = (options.minBar?.coerceAtMost(200.dp) ?: 0.dp).toPx() + if (isStacked) line + 5.dp.toPx() else 0f
    val least = maxOf(if (isStacked) low else if (hasText) line else 8.dp.toPx(), chosen)
    val room = share(gap).coerceIn(least, maxOf(least, 88.dp.toPx(), options.maxBar?.toPx() ?: 0f))
    val nameSize = options.sizes.title?.toPx()?.coerceIn(1f, room * 0.6f) ?: (room * 0.3f).coerceIn(small, small * 1.3f)
    val valueMost = if (isStacked) nameSize * 1.12f else (room * 0.62f).coerceIn(small, if (showsName) small * 1.4f else 40.dp.toPx())
    val valueShare = w * if (showsName && !isStacked) 0.32f else 0.42f
    val valueSize = if (!showsValue) 0f else fitting(valueShare, (options.sizes.value?.toPx() ?: valueMost).coerceAtMost(room * 0.8f))
        .coerceAtLeast(minOf(9.dp.toPx(), room * 0.6f))
    val textHeight = if (isStacked) maxOf(nameSize * 1.25f, valueSize * ValueWriter.LINE) + 5.dp.toPx() else 0f
    val thickest = options.maxBar?.let { maxOf(it, options.minBar ?: 0.dp) } ?: 36.dp
    val thickness = (room - textHeight).coerceIn(4.dp.toPx(), maxOf(4.dp, thickest).toPx())
    // Rows are as high as what's in them, so that they stay together on a tall panel.
    val row = if (isStacked) textHeight + thickness else maxOf(thickness, if (hasText) line else 0f, valueSize * ValueWriter.LINE)
    val scrolls = row * count + gap.toPx() * (count - 1) > h + 1f
    return BarLayout(
        false, isStacked, showsName, showsValue, nameSize, valueSize,
        nameRoom = if (showsName && !isStacked) minOf(longestName * nameSize * 1.04f + 2f, w * 0.36f) else 0f,
        valueRoom = if (showsValue) ceil(widest(valueSize) * 1.02f) else 0f,
        isNameTurned = false, thickness = thickness, gap = if (scrolls) peekingGap(h, row, gap.toPx(), if (isStacked) 0.3f else 0.55f).toDp() else gap,
        grid = GridShape(1, count, width, floor(row).toDp(), scrolls),
    )
}

/** Up to a bit more than [gap], so that the last bar in sight is cut where it shows that there are more: at [part] of its height. */
private fun peekingGap(height: Float, row: Float, gap: Float, part: Float): Float {
    val whole = floor((height - row * part) / (row + gap))
    return if (whole < 1f) gap else ((height - row * part) / whole - row).coerceIn(gap, gap + row * 0.4f)
}

@Composable
private fun BarCell(
    value: ReducedValue, index: Int, motion: ValueMotion, options: BarGaugeOptions, layout: BarLayout, writer: ValueWriter, measurer: TextMeasurer,
    label: TextStyle, isDark: Boolean, onOpen: (ReducedValue) -> Unit, modifier: Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val ends = remember(value) { value.scale().let { value.field.display(it.min).full to value.field.display(it.max).full } }
    val description = stringResource(R.string.dash_stat_on_scale, describe(value), ends.first, ends.second)
    val open = stringResource(R.string.dash_stat_open_links)
    Spacer(
        modifier.fillMaxSize()
            .then(
                if (value.links.isEmpty()) Modifier
                else Modifier.clip(MaterialTheme.shapes.extraSmall).clickable(onClickLabel = open) { onOpen(value) },
            )
            .semantics { contentDescription = description }
            .drawWithCache {
                if (layout.isVertical) uprightBar(value, index, motion, options, layout, writer, measurer, label, scheme, isDark)
                else lyingBar(value, index, motion, options, layout, writer, measurer, label, scheme, isDark, isLtr)
            },
    )
}

private fun ReducedValue.numberColor(options: BarGaugeOptions, scheme: ColorScheme) =
    if (isNeutral) scheme.onSurfaceVariant
    else if (options.valueMode == "text") scheme.onSurface
    else color.visibleOr(scheme.onSurface).readableOn(scheme.surfaceContainerLow, 4f)

private fun CacheDrawScope.lyingBar(
    value: ReducedValue, index: Int, motion: ValueMotion, options: BarGaugeOptions, layout: BarLayout, writer: ValueWriter, measurer: TextMeasurer,
    label: TextStyle, scheme: ColorScheme, isDark: Boolean, isLtr: Boolean,
): DrawResult {
    val gap = 12.dp.toPx()
    val number = if (layout.showsValue) writer.layout(value, minOf(layout.valueSize, writer.fit(value, size.width * 0.6f, size.height))) else null
    val numberWidth = layout.valueRoom.coerceAtMost(size.width * 0.6f)
    val nameRoom = if (layout.isStacked) size.width - (number?.let { it.size.width + gap } ?: 0f) else layout.nameRoom
    val name = if (layout.showsName) measurer.label(this, value.title, layout.nameSize, nameRoom, label) else null
    val textHeight = size.height - layout.thickness
    val above = textHeight - 5.dp.toPx()
    val numberTop = when {
        number == null -> 0f
        layout.isStacked -> (above - number.size.height).coerceAtLeast(0f)
        else -> (size.height - number.size.height) / 2
    }
    val nameTop = when {
        name == null -> 0f
        !layout.isStacked -> (size.height - name.size.height) / 2
        number != null -> numberTop + number.firstBaseline - name.firstBaseline
        else -> above - name.size.height
    }
    // The bar in the direction of reading; mirrored as a whole for right to left.
    val start = if (layout.isStacked || name == null) 0f else layout.nameRoom + gap
    val end = if (layout.isStacked || number == null) size.width else size.width - numberWidth - gap
    val top = if (layout.isStacked) textHeight else textHeight / 2
    val bar = Rect(start, top, maxOf(start, end), top + layout.thickness)
    val paint = barPaint(value, options, bar, false, scheme, isDark)
    val numberColor = value.numberColor(options, scheme)
    val counting = number?.let { CountingNumber(writer, value, layout.valueSize, it) }

    return onDrawBehind {
        if (isLtr) drawBar(paint, motion.fraction(index)) else scale(-1f, 1f) { drawBar(paint, motion.fraction(index)) }
        if (name != null) drawText(name, scheme.onSurfaceVariant, Offset(if (isLtr) 0f else size.width - name.size.width, nameTop))
        if (number != null && counting != null) {
            val text = counting.at(motion.text(index))
            val room = if (layout.isStacked) number.size.width.toFloat() else numberWidth
            val place = Offset(if (isLtr) size.width - room else 0f, numberTop)
            drawFitting(text, numberColor, place, room, if (isLtr) TextAlign.Right else TextAlign.Left)
        }
    }
}

private fun CacheDrawScope.uprightBar(
    value: ReducedValue, index: Int, motion: ValueMotion, options: BarGaugeOptions, layout: BarLayout, writer: ValueWriter, measurer: TextMeasurer,
    label: TextStyle, scheme: ColorScheme, isDark: Boolean,
): DrawResult {
    val space = 6.dp.toPx()
    val number = if (layout.showsValue) writer.layout(value, minOf(layout.valueSize, writer.fit(value, size.width, size.height * 0.3f))) else null
    val name = if (!layout.showsName) null
        else if (layout.isNameTurned) measurer.label(this, value.title, layout.nameSize, layout.nameRoom, label)
        else measurer.label(this, value.title, layout.nameSize, size.width, label, if (layout.nameRoom > layout.nameSize * 1.5f) 2 else 1, TextAlign.Center)
    val top = if (number == null) 0f else layout.valueRoom + space * 0.7f
    val bottom = size.height - if (name == null) 0f else layout.nameRoom + space
    val left = (size.width - layout.thickness) / 2
    val bar = Rect(left, top, left + layout.thickness, maxOf(top, bottom))
    val paint = barPaint(value, options, bar, true, scheme, isDark)
    val numberColor = value.numberColor(options, scheme)
    val counting = number?.let { CountingNumber(writer, value, layout.valueSize, it) }

    return onDrawBehind {
        drawBar(paint, motion.fraction(index))
        if (number != null && counting != null) {
            val text = counting.at(motion.text(index))
            drawFitting(text, numberColor, Offset(0f, (layout.valueRoom - number.size.height) / 2), size.width, TextAlign.Center)
        }
        if (name != null) {
            if (layout.isNameTurned) {
                // Read from the bottom up, ending at the bar.
                val pivot = Offset(size.width / 2, bar.bottom + space)
                rotate(-90f, pivot) { drawText(name, scheme.onSurfaceVariant, pivot - Offset(name.size.width.toFloat(), name.size.height / 2f)) }
            } else drawText(name, scheme.onSurfaceVariant, Offset((size.width - name.size.width) / 2, bar.bottom + space))
        }
    }
}

/** How a bar is painted: in one piece, or as [cells] that light up one after the other. */
private class BarPaint(val box: Rect, val isVertical: Boolean, val fill: Brush, val track: Color?, val cells: List<Color>, val unlit: Boolean)

private fun CacheDrawScope.barPaint(
    value: ReducedValue, options: BarGaugeOptions, box: Rect, isVertical: Boolean, scheme: ColorScheme, isDark: Boolean,
): BarPaint {
    val color = value.color.visibleOr(scheme.primary)
    val length = if (isVertical) box.height else box.width
    if (options.displayMode == "lcd") {
        val cell = if (isVertical) (length / 16).coerceIn(4.dp.toPx(), 8.dp.toPx()) else (box.height * 0.5f).coerceIn(5.dp.toPx(), 9.dp.toPx())
        val count = ((length + CELL_GAP.toPx()) / (cell + CELL_GAP.toPx())).toInt().coerceIn(1, 200)
        val scale = value.scale()
        val isPlain = value.colorKind == ColorKind.PLAIN
        val cells = List(count) { i -> if (isPlain) color else value.field.display(scale.at((i + 0.5f) / count)).color.visibleOr(color) }
        return BarPaint(box, isVertical, SolidColor(color), null, cells, options.showsUnfilled)
    }
    val fill = if (options.displayMode == "basic") SolidColor(color) else {
        val stops = value.gradient(color, isDark).toTypedArray()
        if (isVertical) Brush.verticalGradient(*stops.reversed().map { (at, c) -> 1 - at to c }.toTypedArray(), startY = box.top, endY = box.bottom)
        else Brush.horizontalGradient(*stops, startX = box.left, endX = box.right)
    }
    return BarPaint(box, isVertical, fill, if (options.showsUnfilled) scheme.surfaceContainerHighest else null, emptyList(), options.showsUnfilled)
}

private val CELL_GAP = 2.5.dp

private fun DrawScope.drawBar(paint: BarPaint, fraction: Float) {
    val box = paint.box
    val length = if (paint.isVertical) box.height else box.width
    val thickness = if (paint.isVertical) box.width else box.height
    if (length <= 0f || thickness <= 0f) return

    /** Between two distances from the start of the bar. */
    fun piece(from: Float, to: Float) =
        if (paint.isVertical) Rect(box.left, box.bottom - to, box.right, box.bottom - from) else Rect(box.left + from, box.top, box.left + to, box.bottom)

    if (paint.cells.isNotEmpty()) {
        val gap = CELL_GAP.toPx()
        val each = (length + gap) / paint.cells.size
        val corner = CornerRadius(minOf(2.dp.toPx(), thickness / 4))
        paint.cells.forEachIndexed { i, color ->
            val isLit = i < fraction * paint.cells.size - 0.001f
            if (!isLit && !paint.unlit) return@forEachIndexed
            val cell = piece(i * each, (i + 1) * each - gap)
            drawRoundRect(if (isLit) color else color.copy(alpha = 0.16f), cell.topLeft, cell.size, corner)
        }
        return
    }
    val corner = minOf(thickness / 2, 8.dp.toPx())
    fun draw(rect: Rect, brush: Brush) =
        drawRoundRect(brush, rect.topLeft, rect.size, CornerRadius(minOf(corner, rect.width / 2, rect.height / 2)))
    // The smallest value is still something.
    val filled = if (fraction > 0f) maxOf(length * fraction, minOf(4.dp.toPx(), length)) else 0f
    if (paint.track != null) {
        // A small gap sets the value off from the rest.
        val rest = if (filled < 1f) 0f else filled + 3.dp.toPx()
        if (length - rest > 3.dp.toPx()) draw(piece(rest, length), SolidColor(paint.track))
    }
    if (filled >= 1f) draw(piece(0f, filled), paint.fill)
}
