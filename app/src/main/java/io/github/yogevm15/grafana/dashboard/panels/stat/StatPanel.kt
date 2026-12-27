package io.github.yogevm15.grafana.dashboard.panels.stat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.ReducedValue
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.field.reduceValues
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import kotlin.math.abs

/** Big numbers with their trend behind them. */
@Composable
fun StatPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = remember(props.panel) { StatOptions.of(props.panel) }
    val values = remember(props.frames, props.panel) { reduceValues(props.frames, props.panel.options.obj("reduceOptions")) }
    StatValues(values, options, props.isDark, modifier, props.window.from, props.window.to) { props.host.openLinks(it.title, it.links) }
}

internal class StatOptions(
    val colorMode: String = "value",
    val hasGraph: Boolean = true,
    val isCentered: Boolean = false,
    /** Then the name of a single value takes the place of the title. */
    val isUntitled: Boolean = false,
    /** value, name, value_and_name, none, or auto for names only when there's more than one value. */
    val textMode: String = "auto",
    val orientation: String = "auto",
    val isWide: Boolean = true,
    val showsChange: Boolean = false,
    val changeColors: String = "standard",
    val sizes: TextSizes = TextSizes(),
) {
    val isColored: Boolean get() = colorMode.startsWith("background")
    val showsValue: Boolean get() = textMode != "name" && textMode != "none"

    companion object {
        fun of(panel: Panel): StatOptions = panel.options.let { o ->
            val textMode = o.text("textMode") ?: "auto"
            // A name someone wrote is there to be seen, also next to a single value.
            val isNamed = panel.fieldConfig.defaults.displayName != null || panel.title.isBlank()
            val names = if (textMode == "auto" && isNamed) "value_and_name" else textMode
            StatOptions(
                colorMode = o.text("colorMode") ?: "value",
                hasGraph = o.text("graphMode") != "none",
                isCentered = o.text("justifyMode") == "center" || panel.title.isBlank() && names == "value",
                isUntitled = panel.title.isBlank(),
                textMode = names,
                orientation = o.text("orientation") ?: "auto",
                isWide = o.optBoolean("wideLayout", true),
                showsChange = o.optBoolean("showPercentChange", false),
                changeColors = o.text("percentChangeColorMode") ?: "standard",
                sizes = TextSizes.of(o),
            )
        }
    }
}

private val GAP = 6.dp

@Composable
internal fun StatValues(
    values: List<ReducedValue>, options: StatOptions, isDark: Boolean, modifier: Modifier = Modifier, from: Long = 0, to: Long = 0,
    onOpen: (ReducedValue) -> Unit = {},
) {
    if (values.isEmpty()) return
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(32)
    val style = numberStyle()
    val writer = remember(measurer, style, density) { ValueWriter(measurer, style, density) }
    val motion = rememberMotion(values)
    val showsName = options.textMode == "value_and_name" || options.textMode == "auto" && values.size > 1

    BoxWithConstraints(modifier) {
        // Values stand on tiles, only a single one without a color has the card for itself.
        val isTile = values.size > 1 || options.isColored && values[0].color.let { it.isSpecified && it.alpha >= 0.05f }
        val outer = if (isTile) 8.dp else 0.dp
        val width = (maxWidth - outer * 2).coerceAtLeast(0.dp)
        // The title above already keeps its distance.
        val height = ((if (constraints.hasBoundedHeight) maxHeight else 200.dp) - outer).coerceAtLeast(0.dp)
        val longest = remember(values, writer) { values.sortedByDescending { it.text.length + it.value.suffix.length / 2 }.take(4) }
        val look = StatLook(
            options, values.size == 1, showsName, isTile,
            hasChange = options.showsChange && options.showsValue && values.any { it.change?.isNaN() == false },
        )
        val shape = remember(values, look, width, height, writer) { statGrid(values.size, longest, look, writer, density, width, height) }
        val valueSize = remember(shape, longest, look) {
            // The same size everywhere, except for a value that's much longer than the others.
            val fits = longest.map { v -> with(density) { valueSize(v, look, writer, shape.width, shape.height) } }
            maxOf(fits.min(), minOf(fits.max(), with(density) { 20.dp.toPx() }))
        }
        val valueRoom = remember(valueSize, longest) { longest.maxOf { writer.width(it, valueSize) } }
        CellGrid(values.size, shape, GAP, padding = PaddingValues(start = outer, end = outer, bottom = outer), stretchLast = true) { i, cell ->
            StatCell(values[i], i, motion, look, valueSize, valueRoom, writer, isDark, from, to, onOpen, cell)
        }
    }
}

/** What all cells of a panel have in common. */
private data class StatLook(
    val options: StatOptions,
    val isAlone: Boolean,
    val showsName: Boolean,
    val isTile: Boolean,
    /** Some of the values have a change to show. */
    val hasChange: Boolean,
) {
    /** The change is below the value, in the same place for all of them. A single value has it beside, if it fits. */
    val stacksChange: Boolean get() = hasChange && !isAlone
    val canBeRow: Boolean get() = showsName && options.isWide && options.textMode != "name" && !options.isCentered
}

private fun statGrid(
    count: Int, longest: List<ReducedValue>, look: StatLook, writer: ValueWriter, density: Density, width: Dp, height: Dp,
): GridShape {
    val scale = density.fontScale.coerceIn(1f, 1.4f)
    fun minHeight(columns: Int): Dp = when {
        // As a row, with the change below the value when there's no room beside it.
        columns == 1 && width >= NARROWEST_ROW && look.canBeRow -> if (look.hasChange && width < CHANGE_BESIDE) 52.dp else 40.dp
        look.showsName -> if (look.hasChange) 78.dp else 58.dp
        else -> if (look.hasChange) 58.dp else 40.dp
    } * scale
    if (count == 1) return gridShape(1, 1, width, height, GAP, 0.dp)
    if (look.options.orientation == "horizontal") return gridShape(count, 1, width, height, GAP, minHeight(1))
    val columns = gridShape(count, count, width, height, GAP, minHeight(count))
    if (look.options.orientation == "vertical" && columns.width >= 72.dp) return columns
    return bestGrid(count, width, height, GAP, 80.dp, ::minHeight) { shape ->
        val size = with(density) { longest.minOf { valueSize(it, look, writer, shape.width, shape.height) }.toDp() }
        val name = if (look.showsName) longest.maxOf { it.title.length } * 7f + 24f else 0f
        minOf(size.value, 44f) * (0.6f + 0.4f * minOf(1f, shape.width.value / name.coerceAtLeast(1f)))
    }
}

/** Where a name and a value next to each other still can be read. */
private val NARROWEST_ROW = 150.dp
private val CHANGE_BESIDE = 260.dp

/** Where things go in a cell, in pixels. */
private class StatSpace(density: Density, val width: Float, val height: Float, look: StatLook) {
    private val options = look.options
    /** Name, graph and value next to each other, for low and wide cells. */
    val isRow = look.canBeRow && width > height * 2.5f && with(density) {
        width >= NARROWEST_ROW.toPx() && (look.isTile && width > 220.dp.toPx() || height < 60.dp.toPx())
    }
    val side = with(density) { if (look.isTile) minOf(12.dp.toPx(), width * 0.1f) else 16.dp.toPx() }
    val showsName = look.showsName && (isRow || height > with(density) { 44.dp.toPx() } || !options.showsValue)
    /** There's only room for a hint of the graph behind the text. */
    val isGraphBehind = options.hasGraph && options.showsValue && !isRow && look.isTile &&
        with(density) { height < (if (showsName) 84.dp else 60.dp).toPx() + if (look.hasChange) 18.dp.toPx() else 0f }
    /** Of the height, for a graph below the text. */
    private val graphShare = if (showsName && height < with(density) { 110.dp.toPx() }) 0.3f else 0.38f
    val graph = with(density) {
        when {
            !options.hasGraph || isRow || isGraphBehind || height < 48.dp.toPx() -> 0f
            options.textMode == "none" -> height * 0.8f
            else -> (height * graphShare).coerceAtMost(maxOf(120.dp.toPx(), height * 0.3f))
        }
    }
    val top = with(density) {
        when {
            look.isTile -> minOf(10.dp.toPx(), height * 0.1f)
            options.isUntitled -> minOf(10.dp.toPx(), height * 0.12f)
            else -> minOf(2.dp.toPx(), height * 0.04f)
        }
    }
    val bottom = with(density) { if (graph > 0f) graph + 2.dp.toPx() else minOf((if (look.isTile) 10.dp else 14.dp).toPx(), height * 0.12f) }
    /** For texts. A number without a tile may come a little closer to the end of the card. */
    val inner = (width - side - if (look.isTile || isRow) side else with(density) { 10.dp.toPx() }).coerceAtLeast(1f)
    val room = (height - top - bottom).coerceAtLeast(1f)
    val nameSize = with(density) {
        val scale = fontScale.coerceAtMost(1.5f)
        options.sizes.title?.let { maxOf(it, 12.dp * scale) }?.toPx()?.coerceIn(1f, maxOf(1f, height * 0.4f))
            // Like the titles of the cards beside it.
            ?: if (options.isUntitled && !look.isTile) minOf(14.dp.toPx() * scale, height * 0.2f)
            else minOf(
                13.dp.toPx() * scale * (1f + ((minOf(width, height * 1.6f) - 160.dp.toPx()) / 1200.dp.toPx()).coerceIn(0f, 0.6f)),
                height * if (isRow) 0.34f else if (look.hasChange) 0.2f else 0.27f,
            )
    }
    val nameHeight = if (showsName && !isRow) nameSize * 1.3f else 0f
    val changeSize = with(density) {
        options.sizes.percent?.toPx()?.coerceIn(1f, maxOf(1f, height * 0.3f)) ?: minOf(
            maxOf((if (look.isTile) 12.dp else 13.dp).toPx() * fontScale.coerceAtMost(1.4f), room * 0.17f),
            room * if (isRow || !look.stacksChange) 0.4f else 0.24f, 28.dp.toPx(),
        )
    }
    val isChangeBeside = isRow && width >= with(density) { CHANGE_BESIDE.toPx() }
    val changeHeight = if (look.stacksChange && !isChangeBeside) changeSize * 1.25f else 0f
    val numberWidth = if (!isRow) inner else inner * if (isChangeBeside) 0.42f else 0.5f
    val numberHeight = with(density) {
        val free = when {
            isRow -> height * 0.9f
            // As much as with a graph, so that cards beside each other have numbers of the same size.
            graph == 0f && !look.isTile -> minOf(room, height * (1 - graphShare) - top - 2.dp.toPx()) - nameHeight
            else -> room - nameHeight
        }
        (free - changeHeight).coerceAtLeast(1f)
    }
}

private fun Density.valueSize(value: ReducedValue, look: StatLook, writer: ValueWriter, width: Dp, height: Dp): Float {
    val space = StatSpace(this, width.toPx(), height.toPx(), look)
    // A size was chosen for a place on a large screen. In a card of its own here, it doesn't have to be that small.
    val chosen = look.options.sizes.value?.let { if (look.isTile) it else maxOf(it, 28.dp) }?.toPx()
    val most = when {
        chosen != null -> chosen
        space.isRow -> 30.dp.toPx()
        // Not much bigger in a narrow card than a longer number beside it can be.
        else -> minOf(28.dp.toPx() + 0.14f * minOf(space.width, space.height * 1.6f), space.width * 0.28f)
    }
    return minOf(writer.fit(value, space.numberWidth, space.numberHeight), most)
}

/** The change in percent without its sign, or null when there's none to speak of. */
internal fun changeText(change: Double): String? = when {
    change.isNaN() -> null
    change.isInfinite() -> "∞%"
    else -> ValueFormat("percent").format(abs(change) * 100)
}

@Composable
private fun StatCell(
    value: ReducedValue, index: Int, motion: ValueMotion, look: StatLook, valueSize: Float, valueRoom: Float, writer: ValueWriter,
    isDark: Boolean, from: Long, to: Long, onOpen: (ReducedValue) -> Unit, modifier: Modifier,
) {
    val options = look.options
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(8)
    val label = labelStyle()
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val data = value.color.visibleOr(if (options.isColored) Color.Unspecified else scheme.primary)
    val isColored = options.isColored && data.isSpecified && !value.isNeutral
    val tile = if (look.isTile) scheme.surfaceContainerHigh else scheme.surfaceContainerLow
    val target = if (isColored) data else tile
    val fill by animateColorAsState(target, tween(400), label = "fill")
    val content = when {
        isColored -> data.content()
        value.isNeutral -> scheme.onSurfaceVariant
        options.colorMode == "none" || options.isColored -> scheme.onSurface
        else -> value.color.visibleOr(scheme.onSurface).readableOn(tile)
    }
    val number by animateColorAsState(content, tween(400), label = "number")
    val quiet = if (isColored) content.copy(alpha = content.alpha * 0.85f) else scheme.onSurfaceVariant
    val change = value.change?.takeIf { look.hasChange && !it.isNaN() }
    val changeColor = when {
        change == null || change == 0.0 -> quiet
        isColored || options.changeColors == "same_as_value" -> content
        (change > 0) == (options.changeColors != "inverted") -> namedColor("green", isDark).visibleOr(Color(0xFF56A64B)).readableOn(tile, 4f)
        else -> namedColor("red", isDark).visibleOr(Color(0xFFE02F44)).readableOn(tile, 4f)
    }
    val arrow = rememberVectorPainter(if ((change ?: 0.0) >= 0) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward)
    val icon = iconPainter(value.value.icon)
    val runs = remember(value, from, to, options.hasGraph) {
        val trend = value.trend
        if (options.hasGraph && trend != null) sparkline(trend, value.times, from, to, 160) else emptyList()
    }
    val description = describe(value, look.showsName || options.textMode == "name", change)
    val open = stringResource(R.string.dash_stat_open_links)

    Spacer(
        modifier.fillMaxSize()
            .clip(if (look.isTile) MaterialTheme.shapes.medium else RectangleShape)
            .then(if (value.links.isEmpty()) Modifier else Modifier.clickable(onClickLabel = open) { onOpen(value) })
            .semantics { contentDescription = description }
            .drawWithCache {
                val space = StatSpace(this, size.width, size.height, look)
                fun text(s: String, sizePx: Float, room: Float, lines: Int = 1) = measurer.label(this, s, sizePx, room, label, lines)

                /** From the left, for something [width] wide that is [start] away from where reading starts. */
                fun left(start: Float, width: Float) = if (isLtr) start else size.width - start - width

                val gap = 8.dp.toPx()
                val changeLabel = change?.let(::changeText)?.let { text(it, space.changeSize, space.inner) }
                val arrowSide = if (change == null || change == 0.0) 0f else space.changeSize * 1.1f
                val changeWidth = changeLabel?.let { it.size.width + arrowSide * 1.1f } ?: 0f
                val canName = space.showsName || options.textMode == "name"

                // How big the number is, and whether the change fits next to it.
                var changeBeside = false
                var big = if (options.showsValue) minOf(valueSize, writer.fit(value, space.numberWidth, space.numberHeight)) else 0f
                if (changeLabel != null && !look.stacksChange) {
                    val beside = minOf(big, writer.fit(value, space.inner - gap - changeWidth, space.height))
                    val below = minOf(big, writer.fit(value, space.inner, (space.numberHeight - changeLabel.size.height).coerceAtLeast(1f)))
                    changeBeside = beside >= below * 0.92f
                    big = if (changeBeside) beside else below
                }
                // Long texts are easier to read in a few lines than tiny in one.
                val legible = minOf(15.dp.toPx() * fontScale.coerceAtMost(1.3f), maxOf(space.room / 2.45f, minOf(12.dp.toPx(), space.room * 0.7f)))
                val isWordy = value.text.length > 24 || value.text.length > 12 && ' ' in value.text
                val isLong = options.showsValue && value.value.icon == null && big < legible && isWordy
                if (isLong) big = minOf(legible, writer.fitWords(value, space.numberWidth) * 0.98f).coerceAtLeast(legible * 0.6f)
                val iconSide = if (value.value.icon == null || !options.showsValue) 0f else big
                val iconRoom = if (iconSide == 0f) 0f else iconSide * 1.2f
                val numberLayout = when {
                    !options.showsValue || value.text.isEmpty() -> null
                    isLong -> (space.numberHeight / (big * ValueWriter.LINE)).toInt().coerceIn(1, 6)
                        .let { lines -> writer.layout(value, big, maxLines = lines, maxWidth = space.numberWidth) }
                    else -> writer.layout(value, big)
                }
                val numberWidth = numberLayout?.size?.width?.toFloat() ?: 0f
                val numberHeight = numberLayout?.size?.height?.toFloat() ?: iconSide

                val sparkWidth = (if (space.isRow) 1.75.dp else 2.dp).toPx().coerceAtMost(size.height * 0.05f)
                val nameLayout: TextLayoutResult?
                val spark: SparkShape?
                val namePlace: Offset
                val numberPlace: Offset
                val numberRoom: Float
                val changePlace: Offset
                val numberAlign: TextAlign
                if (space.isRow) {
                    // As wide as the widest value, so that what's before it lines up in all rows.
                    val end = space.inner - maxOf(iconRoom + numberWidth, minOf(valueRoom, space.inner * 0.5f))
                    numberRoom = numberWidth
                    numberAlign = if (isLtr) TextAlign.Right else TextAlign.Left
                    val changeUnder = changeLabel != null && !space.isChangeBeside
                    val block = if (changeLabel != null && changeUnder) numberHeight * 0.94f + changeLabel.size.height else numberHeight
                    numberPlace = Offset(left(space.side + space.inner - iconRoom - numberWidth, iconRoom + numberWidth), (size.height - block) / 2)
                    var free = if (changeLabel == null) end else if (changeUnder) minOf(end, space.inner - changeWidth) else end - gap - changeWidth
                    changePlace = when {
                        changeLabel == null -> Offset.Zero
                        changeUnder -> Offset(left(space.side + space.inner - changeWidth, changeWidth), numberPlace.y + numberHeight * 0.94f)
                        else -> Offset(left(space.side + free, changeWidth), (size.height - changeLabel.size.height) / 2)
                    }
                    free -= gap * 1.5f
                    // The graph stands in the middle, at the same place in every row.
                    val graphWidth = space.inner * 0.24f
                    val graphStart = space.side + space.inner * 0.34f
                    val hasGraph = runs.isNotEmpty() && size.width > 240.dp.toPx() && graphStart + graphWidth <= space.side + free
                    val nameRoom = if (hasGraph) space.inner * 0.34f - gap * 1.5f else free
                    val nameLines = if (size.height > space.nameSize * 2.75f) 2 else 1
                    nameLayout = if (nameRoom < 24.dp.toPx()) null else text(value.title, space.nameSize, nameRoom, nameLines)
                    namePlace = if (nameLayout == null) Offset.Zero
                        else Offset(left(space.side, nameLayout.size.width.toFloat()), (size.height - nameLayout.size.height) / 2)
                    val graphLeft = left(graphStart, graphWidth)
                    val graphBox = Rect(graphLeft, size.height * 0.24f, graphLeft + graphWidth, size.height * 0.76f)
                    spark = if (hasGraph) sparkShape(runs.thinned((graphWidth / 4.dp.toPx()).toInt()), graphBox) else null
                } else {
                    val isNameBig = options.textMode == "name"
                    val nameLines = if (space.room - numberHeight - space.changeHeight > space.nameSize * 3.6f && look.isTile || isNameBig) 2 else 1
                    var nameSize = space.nameSize
                    if (isNameBig) {
                        // The name takes the place of the number.
                        val ratio = text(value.title, 100f, 30_000f).size.width / 100f
                        val most = (options.sizes.title ?: options.sizes.value ?: 40.dp).toPx()
                        val inTwoLines = minOf(18.dp.toPx(), space.room / 2.6f)
                        nameSize = minOf(most, space.room / 1.25f, maxOf(space.inner / ratio.coerceAtLeast(0.1f), inTwoLines))
                    }
                    nameLayout = if (canName) text(value.title, nameSize, space.inner, nameLines) else null
                    val changeHeight = if (changeLabel == null || changeBeside) 0f else changeLabel.size.height.toFloat()
                    val block = (nameLayout?.size?.height ?: 0) + numberHeight + changeHeight
                    val slack = ((space.room - block) / 2).coerceAtLeast(0f)
                    // With a graph the text stays at the top and the graph takes the room that's left. Cards beside each other look
                    // the same then, whether they have a graph or not.
                    val staysUp = size.height < 220.dp.toPx() && (space.graph > 0f || !look.isTile && !options.isCentered)
                    var y = space.top + if (staysUp) minOf(slack, (if (look.isTile) 6.dp else 4.dp).toPx()) else if (space.graph > 0f) slack * 0.6f else slack
                    val graph = if (space.isGraphBehind) size.height * 0.6f
                        else if (space.graph == 0f) 0f
                        else (size.height - y - block - gap).coerceIn(space.graph, maxOf(space.graph, minOf(size.height * 0.6f, 200.dp.toPx())))
                    fun start(width: Float) = if (options.isCentered) (size.width - width) / 2 else left(space.side, width)
                    namePlace = nameLayout?.let { Offset(start(it.size.width.toFloat()), y).also { _ -> y += it.size.height } } ?: Offset.Zero
                    val line = iconRoom + numberWidth + if (changeBeside) gap + changeWidth else 0f
                    numberPlace = Offset(if (options.isCentered) (size.width - line) / 2 else left(space.side, iconRoom + numberWidth), y)
                    // While it counts, a number may use all the room there is.
                    numberRoom = if (changeBeside || options.isCentered || !isLtr) numberWidth else space.inner - iconRoom
                    numberAlign = if (options.isCentered) TextAlign.Center else if (isLtr) TextAlign.Left else TextAlign.Right
                    changePlace = if (changeLabel == null) Offset.Zero else if (changeBeside) Offset(
                        if (options.isCentered) numberPlace.x + iconRoom + numberWidth + gap else left(space.side + iconRoom + numberWidth + gap, changeWidth),
                        y + (numberLayout?.firstBaseline ?: 0f) - changeLabel.firstBaseline,
                    ) else Offset(start(changeWidth), y + numberHeight)
                    val graphBox = Rect(0f, size.height - graph + sparkWidth, size.width, size.height - maxOf(graph * 0.2f, sparkWidth * 1.5f))
                    spark = if (graph == 0f || runs.isEmpty()) null
                        else sparkShape(runs.thinned((size.width / 3.dp.toPx()).toInt()), graphBox, size.height)
                }
                val sparkColor = if (isColored) content.copy(alpha = 0.7f) else value.color.visibleOr(scheme.primary)
                val counting = numberLayout?.let { CountingNumber(writer, value, big, it) }
                val iconPlace = Offset(
                    if (isLtr) numberPlace.x else numberPlace.x + numberWidth + iconRoom - iconSide,
                    numberPlace.y + (numberHeight - iconSide) / 2,
                )

                onDrawBehind {
                    if (isColored) {
                        val shades = listOf(fill.shifted(8f, -0.05f), fill.shifted(-8f, 0.04f))
                        if (options.colorMode == "background_solid") drawRect(fill) else drawRect(Brush.linearGradient(shades))
                    } else if (look.isTile) drawRect(fill)
                    if (spark != null) clipRect(right = size.width * motion.reveal) {
                        if (space.isGraphBehind) drawSpark(spark, sparkColor, 0f, 0.36f)
                        else drawSpark(spark, sparkColor, sparkWidth, if (space.isRow) 0f else 0.3f)
                    }
                    if (nameLayout != null) drawText(nameLayout, if (options.textMode == "name") number else quiet, namePlace)
                    if (icon != null && iconSide > 0f) drawIcon(icon, number, iconPlace, iconSide)
                    if (counting != null) {
                        val layout = counting.at(if (isLong) value.text else motion.text(index))
                        drawFitting(layout, number, if (isLtr) numberPlace + Offset(iconRoom, 0f) else numberPlace, numberRoom, numberAlign)
                    }
                    if (changeLabel != null) {
                        if (arrowSide > 0f) drawIcon(arrow, changeColor, changePlace + Offset(0f, (changeLabel.size.height - arrowSide) / 2), arrowSide)
                        drawText(changeLabel, changeColor, changePlace + Offset(arrowSide * 1.1f, 0f))
                    }
                }
            },
    )
}

/** What a screen reader says about a value. */
@Composable
internal fun describe(value: ReducedValue, withName: Boolean = true, change: Double? = null): String {
    val number = value.value.prefix + value.text + value.value.suffix
    val named = if (withName && value.title.isNotBlank()) stringResource(R.string.dash_stat_named, value.title, number) else number
    val percent = change?.let(::changeText)
    return when {
        percent == null || change == 0.0 -> named
        change > 0 -> stringResource(R.string.dash_stat_up, named, percent)
        else -> stringResource(R.string.dash_stat_down, named, percent)
    }
}
