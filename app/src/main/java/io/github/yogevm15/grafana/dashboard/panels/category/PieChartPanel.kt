package io.github.yogevm15.grafana.dashboard.panels.category

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.chart.LegendOptions
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.chart.toggle
import io.github.yogevm15.grafana.dashboard.field.contrastText
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.ui.isolated
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Shares of a whole, as a pie or a ring. */
@Composable
fun PieChartPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = remember(props.panel) { PieOptions(props.panel.options) }
    val all = remember(props.frames, options) { slices(props.frames, options) }
    if (all.isEmpty()) return Note(stringResource(R.string.dash_category_needs_numbers), modifier)
    // Null until someone uses the legend; until then the dashboard decides.
    var chosen by rememberSaveable(props.id) { mutableStateOf<List<String>?>(null) }
    val hidden = remember(all, chosen) { chosen?.toSet() ?: all.filter { it.isHidden }.mapTo(mutableSetOf()) { it.key } }
    val shown = remember(all, hidden) { all.filter { it.key !in hidden } }
    val total = remember(shown) { shown.sumOf { it.weight } }
    var picked by remember(props.id) { mutableStateOf<String?>(null) }
    val pick = shown.firstOrNull { it.key == picked && it.weight > 0 }
    val haptics = LocalHapticFeedback.current
    fun choose(key: String?) {
        if (key != null && key != picked) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        picked = key
    }

    val legend = remember(props.panel) { LegendOptions.of(props.panel.options) }
    val inLegend = remember(all) { all.filter { it.inLegend } }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val hasLegend = legend.isShown && inLegend.isNotEmpty()
        val room = maxHeight
        val whole = maxWidth
        val rowSize = legendRow(inLegend, options)
        // Whatever makes the larger pie; where the dashboard wants the legend beside it, it may cost some.
        // Half of the height is fine for a legend that then shows in full, but one that has to scroll gets less.
        val legendRoom = rowSize.height(whole, inLegend.size).let { if (it <= room * 0.5f) it else room * 0.4f }
        val below = minOf(whole, room - legendRoom - 8.dp)
        val beside = minOf(room, maxOf(whole - rowSize.wanted - 16.dp, whole * 0.45f))
        val isBeside = whole >= 260.dp && beside >= if (legend.isRight) below * 0.7f else below
        val rows = @Composable { m: Modifier, width: Dp ->
            PieLegend(inLegend, hidden, pick?.key, total, options, rowSize.fit(width, inLegend.size), props.isExpanded, { choose(if (picked == it) null else it) }, { key ->
                chosen = toggle(key, hidden).toList()
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }, m)
        }
        val chart = @Composable { m: Modifier -> Pie(props, shown, total, pick, options, hasLegend, { choose(it) }, m) }
        when {
            !hasLegend || !isBeside && room < 150.dp -> chart(Modifier.fillMaxSize())
            isBeside -> {
                Row(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    // Labels may need some room around the pie.
                    val width = if (options.hasLabels && whole > 500.dp) minOf(room * 1.5f, whole * 0.6f) else beside
                    chart(Modifier.width(width).fillMaxHeight())
                    // A long way from a name to its value is hard to follow.
                    val rest = (whole - width - 16.dp).coerceAtMost(if (inLegend.size > 8) 720.dp else 360.dp)
                    rows(Modifier.width(rest), rest)
                }
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                chart(Modifier.weight(1f).fillMaxWidth())
                rows(Modifier.heightIn(max = legendRoom), whole)
            }
        }
    }
}

private val SHARE_WIDTH = 38.sp
private val ROW = 26.dp
private val TALL_ROW = 38.dp

private class LegendShape(val columns: Int, /** The name has a line for itself. */ val isTall: Boolean)

/** How wide a row of the legend would like to be. */
private class LegendRow(private val name: Dp, private val value: Dp, private val share: Dp) {
    private val frame = 40.dp

    /** For one line beside the pie; long names are cut rather than taking all of the room. */
    val wanted: Dp get() = (frame + name.coerceAtMost(130.dp) + value + share).coerceAtMost(240.dp)

    fun height(width: Dp, count: Int): Dp = fit(width, count).let { shape -> (if (shape.isTall) TALL_ROW else ROW) * ((count + shape.columns - 1) / shape.columns) }

    /** One line for each slice, or two when names would be cut, and as many columns as fit. */
    fun fit(width: Dp, count: Int): LegendShape {
        val flat = frame + name + value + share
        val tall = frame + maxOf(name, value + share)
        val flats = (width / flat).toInt().coerceIn(0, 4)
        val talls = (width / tall).toInt().coerceIn(1, 4)
        if (value == 0.dp || share == 0.dp) return LegendShape(flats.coerceIn(1, count), false)
        fun rows(columns: Int) = (count + columns - 1) / columns
        return if (flats > 0 && ROW * rows(flats) <= TALL_ROW * rows(talls)) LegendShape(flats.coerceAtMost(count), false) else LegendShape(talls.coerceAtMost(count), true)
    }
}

@Composable
private fun legendRow(slices: List<Slice>, options: PieOptions): LegendRow {
    val measurer = rememberTextMeasurer(0)
    val style = MaterialTheme.typography.labelMedium
    val density = LocalDensity.current
    return remember(slices, options, style, density) {
        fun widest(text: (Slice) -> String) = with(density) { slices.take(60).maxOfOrNull { measurer.measure(text(it), style).size.width }?.toDp() ?: 0.dp }
        LegendRow(
            widest { it.title }.coerceAtMost(220.dp), if (options.legendHasValue) widest { it.text } + 8.dp else 0.dp,
            when {
                !options.legendHasPercent -> 0.dp
                options.legendHasValue -> with(density) { SHARE_WIDTH.toDp() } + 8.dp
                else -> widest { s -> percentText(1.0, s.decimals) } + 8.dp
            },
        )
    }
}

/** The names and shares. A tap picks a slice, as on the chart, and holding it takes the slice out or puts it back. */
@Composable
private fun PieLegend(
    slices: List<Slice>, hidden: Set<String>, picked: String?, total: Double, options: PieOptions, shape: LegendShape, isRoomy: Boolean,
    onPick: (String) -> Unit, onToggle: (String) -> Unit, modifier: Modifier,
) {
    val state = rememberLazyGridState()
    LaunchedEffect(picked) {
        val at = slices.indexOfFirst { it.key == picked }
        val isSeen = state.layoutInfo.run { visibleItemsInfo.any { it.index == at && it.offset.y >= 0 && it.offset.y + it.size.height <= viewportEndOffset } }
        if (at >= 0 && !isSeen) state.animateScrollToItem(at)
    }
    val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
    val scheme = MaterialTheme.colorScheme
    LazyVerticalGrid(
        GridCells.Fixed(shape.columns), modifier.fadingEnds(state), state, PaddingValues(0.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(slices, key = { it.key }) { slice ->
            val isHidden = slice.key in hidden
            val isPicked = slice.key == picked
            Row(
                Modifier.animateItem().clip(MaterialTheme.shapes.small)
                    .background(if (isPicked) scheme.secondaryContainer else Color.Transparent)
                    .combinedClickable(
                        onLongClick = { onToggle(slice.key) },
                        onLongClickLabel = stringResource(if (isHidden) R.string.dash_timeseries_show else R.string.dash_timeseries_hide),
                    ) { if (isHidden) onToggle(slice.key) else onPick(slice.key) }
                    .semantics { selected = isPicked }
                    .heightIn(min = if (isRoomy) 44.dp else ROW).padding(horizontal = 6.dp, vertical = 3.dp).alpha(if (isHidden) 0.4f else 1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(10.dp).background(slice.color, CircleShape))
                val ink = if (isPicked) scheme.onSecondaryContainer else scheme.onSurface
                val value = @Composable { if (options.legendHasValue) Text(slice.text.isolated(), color = ink, style = style, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                val share = @Composable { m: Modifier ->
                    if (options.legendHasPercent) {
                        val text = if (isHidden || total <= 0 || slice.value < 0) "–" else percentText(slice.weight / total, slice.decimals)
                        val color = if (options.legendHasValue && !isPicked) scheme.onSurfaceVariant else ink
                        Text(text.isolated(), m, color, style = style, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, maxLines = 1, softWrap = false)
                    }
                }
                if (shape.isTall) {
                    Column(Modifier.weight(1f)) {
                        Text(slice.title.isolated(), color = if (isPicked) ink else scheme.onSurfaceVariant, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { value(); share(Modifier) }
                    }
                    return@Row
                }
                Text(slice.title.isolated(), Modifier.weight(1f), if (isPicked) ink else scheme.onSurfaceVariant, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                value()
                // Shares line up below each other.
                share(if (options.legendHasValue) Modifier.width(with(LocalDensity.current) { SHARE_WIDTH.toDp() }) else Modifier)
            }
        }
    }
}

/** Fades out where the list goes on. */
private fun Modifier.fadingEnds(state: LazyGridState): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val fade = min(18.dp.toPx(), size.height / 4)
    fun fade(from: Float, to: Float, top: Float) =
        drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), from, to), Offset(0f, top), Size(size.width, fade), blendMode = BlendMode.DstIn)
    if (state.canScrollForward) fade(size.height - fade, size.height, size.height - fade)
    if (state.canScrollBackward) fade(fade, 0f, 0f)
}

/** Where the circle and the labels go. */
private class PiePlan(val radius: Float, val inner: Float, val labels: Map<Int, TextLayoutResult>, val inside: Map<Int, Offset>, val outside: List<OutsideLabel>)

private fun Density.planPie(
    slices: List<Slice>, angles: List<Pair<Float, Float>>, total: Double, options: PieOptions, width: Float, height: Float, hasLegend: Boolean,
    measurer: TextMeasurer, style: TextStyle,
): PiePlan {
    val lift = 6.dp.toPx()
    val full = min(min(width, height) / 2 - lift, 220.dp.toPx()).coerceAtLeast(4f)
    fun hole(r: Float) = if (options.isDonut) r - max(r * 0.3f, min(20.dp.toPx(), r * 0.6f)).coerceAtMost(56.dp.toPx()) else 0f
    if (!options.hasLabels || total <= 0) return PiePlan(full, hole(full), emptyMap(), emptyMap(), emptyList())
    val named = slices.indices.filter { angles[it].second > 0.03f }.sortedByDescending { angles[it].second }.take(40)
    val most = min(width * 0.28f, 140.dp.toPx()).toInt()
    fun parts(slice: Slice, withName: Boolean) = listOfNotNull(
        slice.title.takeIf { withName }, slice.text.takeIf { options.hasValue }, percentText(slice.weight / total, slice.decimals).takeIf { options.hasPercent },
    )
    fun text(parts: List<String>, align: TextAlign, widest: Int) = measurer.measure(
        parts.joinToString("\n"), style.copy(textAlign = align), TextOverflow.Ellipsis, maxLines = 4, constraints = Constraints(maxWidth = widest.coerceAtLeast(1)),
    )
    fun plan(withName: Boolean, widest: Int = (full * 0.95f).toInt()): PiePlan {
        val texts = named.associateWith { text(parts(slices[it], withName), TextAlign.Center, widest) }
        fun inside(r: Float) = named.filter { !texts.getValue(it).hasBrokenWord() }.mapNotNull { i ->
            insideSlice(angles[i].first, angles[i].second, texts.getValue(i).size, hole(r), r, 4.dp.toPx())?.let { i to it }
        }.toMap()
        val within = inside(full)
        // The legend is enough for the small ones.
        val left = named.filter { it !in within && (!hasLegend || angles[it].second > 0.4f) }
        val plain = PiePlan(full, hole(full), texts, within, emptyList())
        if (left.isEmpty()) return plain
        // Some need a place outside, so the circle gets smaller. Not by much, and less when the legend has their names.
        val reach = 20.dp.toPx()
        // Words that are too long for one line are cut here rather than broken.
        fun beside(i: Int): TextLayoutResult {
            val align = if (angles[i].first + angles[i].second / 2 < PI) TextAlign.Left else TextAlign.Right
            val parts = parts(slices[i], withName)
            return text(parts, align, most).takeIf { !it.hasBrokenWord() } ?: text(parts.map { cut(it, most, measurer, style) }, align, most)
        }
        val outer = named.associateWith(::beside)
        val radius = min(full, min(width / 2 - reach - left.maxOf { outer.getValue(it).size.width }, height / 2 - left.maxOf { outer.getValue(it).size.height } * 0.6f))
        if (radius < full * (if (hasLegend) 0.72f else 0.5f) || radius < 32.dp.toPx()) return plain
        val now = inside(radius)
        val out = named.filter { it !in now && (it in within || it in left) }.sorted()
        val labels = outsideLabels(out.map { it to angles[it] }, outer.mapValues { it.value.size }, radius, height / 2, reach, 3.dp.toPx())
        return PiePlan(radius, hole(radius), texts + outer.filterKeys { it !in now }, now, labels)
    }
    // All larger slices have a label or none has its name in it, which the legend tells as well.
    fun isWhole(plan: PiePlan) = named.all { i -> angles[i].second < 0.5f || i in plan.inside || plan.outside.any { it.index == i } }
    val first = plan(options.hasName)
    if (!options.hasName || isWhole(first) && (hasLegend || first.outside.isEmpty())) return first
    // On two lines they may fit after all.
    val narrow = plan(true, (full * 0.7f).toInt())
    if (isWhole(narrow) && narrow.outside.isEmpty()) return narrow
    if (!hasLegend) return first
    return if (options.hasValue || options.hasPercent) plan(false) else PiePlan(full, hole(full), emptyMap(), emptyMap(), emptyList())
}

/** As much of [text] as fits on a line of [width]. */
private fun cut(text: String, width: Int, measurer: TextMeasurer, style: TextStyle): String {
    fun fits(n: Int) = measurer.measure(if (n < text.length) text.take(n) + "…" else text, style, softWrap = false).size.width <= width
    return if (fits(text.length)) text else text.take((text.length - 1 downTo 1).firstOrNull(::fits) ?: 1) + "…"
}

@Composable
private fun Pie(
    props: PanelProps, slices: List<Slice>, total: Double, pick: Slice?, options: PieOptions, hasLegend: Boolean, onPick: (String?) -> Unit, modifier: Modifier,
) = BoxWithConstraints(modifier) {
    val scheme = MaterialTheme.colorScheme
    val card = scheme.surfaceContainerLow
    val measurer = rememberTextMeasurer(48)
    val density = LocalDensity.current
    val resources = LocalResources.current
    val label = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum", textAlign = TextAlign.Center, lineHeight = 15.sp)
    val width = constraints.maxWidth.toFloat()
    val height = constraints.maxHeight.toFloat()
    val angles = remember(slices) { angles(slices.map { it.weight }) }
    val plan = remember(slices, options, width, height, hasLegend, density, label) {
        density.planPie(slices, angles, total, options, width, height, hasLegend, measurer, label)
    }

    // Start, length, and how far a slice is lifted and how strong its color is.
    val keys = remember(slices) { slices.map { it.key } }
    val to = remember(slices, pick?.key) {
        FloatArray(slices.size * 4) { i ->
            val isPicked = slices[i / 4].key == pick?.key
            when (i % 4) { 0 -> angles[i / 4].first; 1 -> angles[i / 4].second; 2 -> if (isPicked) 1f else 0f; else -> if (pick == null || isPicked) 1f else 0.42f }
        }
    }
    val start = remember(slices) { FloatArray(slices.size * 4) { i -> if (i % 4 == 3) 1f else if (i % 4 == 0) angles[i / 4].first * 0.6f else 0f } }
    val motion = rememberMotion(keys, start, to)

    val tooltip = remember(props.panel) { TooltipOptions(props.panel.options) }
    val summary = remember(slices, total) {
        val parts = slices.filter { it.weight > 0 }.take(8).map { "${it.title} ${it.text}, ${percentText(it.weight / total, it.decimals)}" }
        resources.getString(R.string.dash_category_pie, parts.joinToString("; "))
    }
    fun at(p: Offset): Slice? {
        val from = Offset(p.x - width / 2, p.y - height / 2)
        if (from.getDistance() < plan.inner * 0.8f || from.getDistance() > plan.radius + 20 * density.density) return null
        val angle = angleOf(from)
        return slices.indices.firstOrNull { angles[it].second > 0 && angle >= angles[it].first && angle < angles[it].first + angles[it].second }?.let { slices[it] }
    }
    val track = scheme.surfaceContainerHighest
    val leader = scheme.outline
    val outsideInk = scheme.onSurface
    Spacer(
        Modifier.fillMaxSize().semantics { contentDescription = summary }
            .picks(
                onTap = { p ->
                    val slice = at(p)
                    val direct = slice?.links?.firstOrNull { it.oneClick }
                    if (direct != null) props.host.openLinks(slice.title, listOf(direct)) else onPick(slice?.key?.takeIf { it != pick?.key })
                },
                onDrag = { p -> at(p)?.let { onPick(it.key) } },
            )
            .drawWithCache {
                val path = Path()
                onDrawBehind {
                    translate(size.width / 2, size.height / 2) {
                        val thickness = plan.radius - plan.inner
                        if (total <= 0) {
                            if (options.isDonut) drawCircle(track, plan.radius - thickness / 2, Offset.Zero, style = Stroke(thickness))
                            else drawCircle(track, plan.radius, Offset.Zero)
                            return@translate
                        }
                        slices.forEachIndexed { i, slice ->
                            val lift = motion.at(i, 2) * 6.dp.toPx()
                            slice(path, motion.at(i, 0), motion.at(i, 1), plan.inner, plan.radius + lift, lerp(card, slice.color, motion.at(i, 3)))
                        }
                        val alpha = motion.done
                        plan.inside.forEach { (i, place) ->
                            val text = plan.labels.getValue(i)
                            val color = lerp(card, slices[i].color, motion.at(i, 3))
                            drawText(text, contrastText(color), Offset(place.x - text.size.width / 2f, place.y - text.size.height / 2f), alpha)
                        }
                        for (o in plan.outside) {
                            val strength = alpha * motion.at(o.index, 3)
                            path.rewind()
                            o.line.forEachIndexed { n, p -> if (n == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
                            drawPath(path, leader, strength, Stroke(1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawText(plan.labels.getValue(o.index), outsideInk, o.box.topLeft, strength)
                        }
                    }
                }
            },
    )

    // A ring has room for what matters in its middle.
    val room = with(density) { (plan.inner * 2 * 0.86f).toDp() }
    val hasCenter = options.isDonut && room >= 52.dp
    if (hasCenter) {
        Box(Modifier.requiredSize(room).align(Alignment.Center), Alignment.Center) {
            Crossfade(pick, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(), label = "center") { p ->
                val sum = remember(slices) { totalText(slices.filter { it.weight > 0 }) }
                when {
                    p != null -> Center(p.text, p.title, percentText(p.weight / total, p.decimals), room)
                    sum != null -> Center(sum, stringResource(R.string.dash_category_total), null, room)
                    else -> Spacer(Modifier.size(room))
                }
            }
        }
    }

    val most = if (props.isExpanded) 16 else ((maxHeight.value - 24) / 22).toInt().coerceIn(1, 8)
    val shown = pick?.let { p ->
        remember(p, slices, plan, most) {
            val a = angles[slices.indexOf(p)]
            val middle = onCircle(a.first + a.second / 2, (plan.inner + plan.radius) / 2) + Offset(width / 2, height / 2)
            // One slice has its name above, where there's more room for it.
            val (rows, more) = tooltip.rows(slices.filter { it.inTooltip }.map { s ->
                val share = percentText(s.weight / total, s.decimals)
                s.value to if (tooltip.isMulti) TooltipRow(s.title, "${s.text} · $share", s.color, s === p) else TooltipRow(s.text, share, s.color, s === p)
            }, most)
            val isSaid = hasCenter && !tooltip.isMulti
            // Then only the links are shown, below what the middle says.
            val around = if (isSaid) Rect(width / 2 - plan.inner, 0f, width / 2 + plan.inner, height / 2 + plan.inner * 0.7f) else Rect(middle, 22 * density.density)
            Picked(p.title.takeIf { !tooltip.isMulti }, if (tooltip.isShown && !isSaid) rows else emptyList(), around, false, more, p.links)
        }
    }
    PickedCard(shown, LocalLayoutDirection.current, { props.host.openLinks(pick?.title.orEmpty(), it) })
}

@Composable
private fun Center(value: String, name: String, share: String?, room: Dp) {
    val type = MaterialTheme.typography
    val style = when { room >= 150.dp -> type.headlineLarge; room >= 104.dp -> type.headlineSmall; room >= 76.dp -> type.titleLarge; else -> type.titleSmall }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val fitting = remember(value, style, room, density) {
        val needed = measurer.measure(value, style.copy(fontWeight = FontWeight.SemiBold)).size.width
        val scale = with(density) { room.toPx() } * 0.94f / needed.coerceAtLeast(1)
        if (scale < 1) style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight * scale) else style
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (room >= 64.dp) Text(
            name, Modifier.widthIn(max = room * 0.84f), MaterialTheme.colorScheme.onSurfaceVariant, style = type.labelMedium, textAlign = TextAlign.Center,
            maxLines = if (room >= 100.dp) 2 else 1, overflow = TextOverflow.Ellipsis,
        )
        Text(value.isolated(), style = fitting.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
        if (share != null) Text(share.isolated(), style = type.labelMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/**
 * One slice around (0, 0) with round corners and a gap to its neighbors. The shape is drawn smaller by the radius of the
 * corners, and a round line of twice that width around it brings it back to size.
 */
private fun DrawScope.slice(path: Path, start: Float, sweep: Float, inner: Float, outer: Float, color: Color) {
    if (sweep <= 0f || outer <= inner) return
    val thickness = outer - inner
    if (sweep > 2 * PI.toFloat() - 0.012f) {
        if (inner > 0) drawCircle(color, outer - thickness / 2, Offset.Zero, style = Stroke(thickness)) else drawCircle(color, outer, Offset.Zero)
        return
    }
    val chord = 2 * outer * sin(min(sweep, PI.toFloat()) / 2)
    val half = sin(min(sweep, PI.toFloat()) / 2)
    // Many thin slices would otherwise leave a hole in the middle.
    val gap = min(min(1.dp.toPx(), chord / 5), if (inner > 0) outer else outer * 0.04f * half)
    val round = min(min(5.dp.toPx(), if (inner > 0) thickness / 4 else outer * 0.05f), max(0f, chord / 2 - gap) * if (inner > 0) 0.5f else 0.08f)
    val inset = round + gap
    val far = outer - round
    val near = inner + round
    val end = start + sweep
    fun side(r: Float) = asin((inset / r).coerceIn(0f, 1f))
    val a = min(side(far), sweep / 2)
    val degrees = 180f / PI.toFloat()
    path.rewind()
    path.arcTo(Rect(-far, -far, far, far), (start + a) * degrees - 90, max(0.01f, (sweep - 2 * a) * degrees), true)
    val b = if (near > inset) side(near) else Float.MAX_VALUE
    if (inner > 0 && b * 2 < sweep) {
        path.arcTo(Rect(-near, -near, near, near), (end - b) * degrees - 90, -(sweep - 2 * b) * degrees, false)
    } else {
        // The sides meet before they reach the middle.
        val away = (inset / sin(sweep / 2).coerceAtLeast(0.001f)).coerceIn(if (inner > 0) near else 0f, if (sweep > PI && inner <= 0) inset * 1.5f else far)
        onCircle(start + sweep / 2, away).let { path.lineTo(it.x, it.y) }
    }
    path.close()
    drawPath(path, color)
    if (round > 0.2f) drawPath(path, color, style = Stroke(round * 2, join = StrokeJoin.Round))
}
