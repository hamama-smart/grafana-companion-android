package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.ui.chart.fullTime
import io.github.yogevm15.grafana.dashboard.chart.TooltipRow
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.namedColor
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.matrix.Tip
import io.github.yogevm15.grafana.dashboard.panels.matrix.Picked
import io.github.yogevm15.grafana.dashboard.panels.matrix.pointing
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberPrepared
import io.github.yogevm15.grafana.dashboard.panels.matrix.rememberReveal
import io.github.yogevm15.grafana.dashboard.panels.stat.content
import io.github.yogevm15.grafana.dashboard.panels.stat.label
import io.github.yogevm15.grafana.dashboard.panels.stat.labelStyle
import io.github.yogevm15.grafana.dashboard.panels.stat.shifted
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

/** Many states at a glance: a honeycomb with a cell for each series or group of series. */
@Composable
fun PolystatPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val options = props.panel.options
    val shown = rememberPrepared(props.frames.sumOf { it.rows * it.fields.size }, props.frames, options, props.isDark, props.zone) {
        polystats(props.frames, options, props.panel.fieldConfig.defaults, PolyEnv(props.interpolator, props.zone, props.isDark, props.window.to))
    } ?: return
    if (shown.isEmpty()) {
        val isQuiet = options.text("globalDisplayMode") == "triggered" && props.frames.any { it.rows > 0 }
        return Note(if (isQuiet) options.text("globalDisplayTextTriggeredEmpty") ?: "OK" else stringResource(R.string.dash_category_needs_numbers), modifier)
    }
    val picked = remember { Picked<Touched>() }
    val description = stringResource(R.string.dash_community_polystat_description, shown.take(MOST_SPOKEN).joinToString { "${it.label} ${it.text}" })
    val hasTips = options.optBoolean("globalTooltipsEnabled", true)
    fun links(poly: Poly) = if (poly.link.isBlank() || SCRIPT.containsMatchIn(poly.link)) emptyList() else listOf(ResolvedLink(poly.label, poly.link))
    Box(modifier.semantics { contentDescription = description }) {
        Honeycomb(shown, options, props, { picked.now?.name }) { name, at ->
            val poly = shown.firstOrNull { it.name == name }
            when {
                poly == null || picked.recent()?.name == name -> picked.pick(null)
                hasTips -> picked.pick(Touched(name!!, at))
                else -> links(poly).takeIf { it.isNotEmpty() }?.let { props.host.openLinks(poly.label, it) }
            }
        }
        val now = picked.now ?: return@Box
        val poly = shown.firstOrNull { it.name == now.name } ?: return@Box
        PolyTip(poly, now.at, options, props, links(poly), picked::close)
    }
}

private const val MOST_SPOKEN = 30
private val SCRIPT = Regex("^\\s*(javascript|data|vbscript)\\s*:", RegexOption.IGNORE_CASE)

private data class Touched(val name: String, val at: Offset)

@Composable
private fun PolyTip(poly: Poly, at: Offset, options: JSONObject, props: PanelProps, links: List<ResolvedLink>, onClose: () -> Unit) {
    val hasValues = options.optBoolean("globalTooltipsShowValueEnabled", true)
    fun row(p: Poly) = TooltipRow(p.label, if (hasValues) p.text else "", p.color)
    val time = if (options.optBoolean("globalTooltipsShowTimestampEnabled", true)) fullTime(poly.time, 0, props.zone) else null
    val members = remember(poly, options) { sortedMembers(poly.members, options).let { all -> if (options.text("tooltipDisplayMode") == "triggered") all.filter { it.level > 0 } else all } }
    val most = if (props.isExpanded) 16 else 8
    val rows = when {
        !poly.isComposite -> listOf(row(poly))
        members.isEmpty() -> listOf(TooltipRow(poly.label, options.text("tooltipDisplayTextTriggeredEmpty") ?: "OK", poly.color))
        else -> members.take(most).map(::row)
    }
    val title = if (poly.isComposite) listOfNotNull(poly.label, time).joinToString(" · ") else time
    Tip(title, rows, at, onClose, links, { props.host.openLinks(poly.label, links) }, (members.size - most).coerceAtLeast(0))
}

internal enum class PolyShape { HEXAGON, CIRCLE, SQUARE, BRICK;
    companion object {
        fun of(name: String?) = when (name) {
            "circle" -> CIRCLE
            "square" -> SQUARE
            "rectangle" -> BRICK
            else -> HEXAGON
        }
    }
}

private const val SQRT3 = 1.7320508f

/** Where the shapes are, with [radius] as in a circle around them. */
internal class PolyGrid(
    val shape: PolyShape, val count: Int, val columns: Int, val radius: Float, private val width: Float, height: Float, private val isMirrored: Boolean = false,
) {
    val rows: Int = (count + columns - 1) / columns
    val cell: Size = when (shape) {
        PolyShape.HEXAGON -> Size(SQRT3 * radius, 2 * radius)
        PolyShape.BRICK -> Size(2 * radius, radius)
        else -> Size(2 * radius, 2 * radius)
    }
    private val step = if (shape == PolyShape.HEXAGON) 1.5f * radius else cell.height
    private val left = (width - cell.width * (columns + if (shape == PolyShape.HEXAGON && rows > 1) 0.5f else 0f)) / 2
    private val top = (height - step * (rows - 1) - cell.height) / 2

    fun center(i: Int): Offset {
        val row = i / columns
        val x = left + cell.width * (i % columns + 0.5f + if (shape == PolyShape.HEXAGON && row % 2 == 1) 0.5f else 0f)
        return Offset(if (isMirrored) width - x else x, top + cell.height / 2 + step * row)
    }

    /** The shape at a place, or null beside all of them. */
    fun at(place: Offset): Int? {
        val row = floor((place.y - top) / step).toInt()
        // The rows of a honeycomb overlap: of the two that may be meant, the nearer cell is the one.
        val near = (row - 1..row).filter { it in 0 until rows }.flatMap { r -> (r * columns until min(count, (r + 1) * columns)) }
            .minByOrNull { (center(it) - place).let { d -> if (shape == PolyShape.HEXAGON) hypot(d.x, d.y) else max(kotlin.math.abs(d.x) / cell.width, kotlin.math.abs(d.y) / cell.height) } } ?: return null
        val away = center(near) - place
        return near.takeIf { kotlin.math.abs(away.x) <= cell.width / 2 && kotlin.math.abs(away.y) <= cell.height / 2 }
    }
}

/** The grid with the largest shapes, or the one asked for as long as it doesn't get lost on a phone. */
internal fun polyGrid(
    count: Int, shape: PolyShape, width: Float, height: Float, columns: Int?, rows: Int?, radius: Float?, smallest: Float, isMirrored: Boolean = false,
): PolyGrid {
    fun fitting(columns: Int): Float {
        val r = (count + columns - 1) / columns
        return when (shape) {
            PolyShape.HEXAGON -> min(width / (SQRT3 * (columns + if (r > 1) 0.5f else 0f)), height / (1.5f * r + 0.5f))
            PolyShape.BRICK -> min(width / (2f * columns), height / r)
            else -> min(width / (2f * columns), height / (2f * r))
        }.coerceAtLeast(0f)
    }
    val best = (1..count).maxBy(::fitting)
    val wanted = (columns ?: rows?.let { (count + it - 1) / it })?.coerceIn(1, count)
    val chosen = if (wanted != null && (fitting(wanted) >= smallest || fitting(best) < fitting(wanted) * 1.2f)) wanted else best
    return PolyGrid(shape, count, chosen, min(fitting(chosen), radius ?: Float.MAX_VALUE), width, height, isMirrored)
}

/** What is written on a shape at one moment. */
private class Face(val lines: List<TextLayoutResult>) {
    val height = lines.sumOf { it.size.height }.toFloat()
}

/** Sizes of the text that all shapes share, so that none looks more important than the others. */
private class Writing(val label: Float, val value: Float, val labelLines: Int, val room: Float) {
    val hasLabel get() = label > 0
    val hasValue get() = value > 0
}

private fun CacheDrawScope.writing(polys: List<Poly>, grid: PolyGrid, options: JSONObject, measurer: TextMeasurer, style: TextStyle): Writing {
    val r = grid.radius
    val (width, height) = when (grid.shape) {
        PolyShape.HEXAGON -> SQRT3 * r * 0.88f to r * 1.2f
        PolyShape.CIRCLE -> r * 1.6f to r * 1.25f
        PolyShape.SQUARE -> r * 1.8f to r * 1.7f
        PolyShape.BRICK -> r * 1.8f to r * 0.85f
    }
    fun widest(texts: Sequence<String>) = texts.distinct().take(200).maxOfOrNull { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width }?.div(style.fontSize.toPx()) ?: 0f
    val isAuto = options.optBoolean("globalAutoScaleFonts", true)
    fun limit(key: String, auto: Dp) = (if (isAuto) null else options.opt(key).asDouble()?.takeIf { it > 0 }?.toFloat()?.dp) ?: auto
    val least = 9.dp.toPx()
    if (height < least * 1.2f) return Writing(0f, 0f, 1, width)
    val hasValues = polys.any { it.showsValue }
    val value = if (!hasValues) 0f else min(min(height * 0.46f, limit("globalValueFontSize", 30.dp).toPx()), width / widest(polys.asSequence().filter { it.showsValue }.map { it.text }).coerceAtLeast(0.5f))
        .coerceAtLeast(least)
    val rest = height - value * LINE
    if (rest < least * LINE || polys.none { it.showsName }) return Writing(0f, value, 1, width)
    val most = min(limit("globalLabelFontSize", 15.dp).toPx(), rest / LINE)
    val inOne = width / widest(polys.asSequence().map { it.label }).coerceAtLeast(0.5f)
    // Smaller in one line or larger in two, whichever can be read better.
    val inTwo = min(rest / LINE / 2, 13.dp.toPx())
    return if (inOne >= 10.dp.toPx() || inTwo < least) Writing(min(most, max(inOne, least)), value, 1, width) else Writing(min(most, inTwo), value, 2, width)
}

private const val LINE = 1.25f

@Composable
private fun Honeycomb(polys: List<Poly>, options: JSONObject, props: PanelProps, touched: () -> String?, onTouch: (String?, Offset) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(256)
    val style = labelStyle()
    val reveal = rememberReveal()
    val turn = rememberTurn(options.obj("compositeConfig")?.opt("animationSpeed").asDouble()?.toLong() ?: 2500L, polys.any { it.turns.size > 1 })
    val tint = rememberTint(polys, { it.name }, { it.color })
    val isMirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shown = remember { arrayOfNulls<PolyGrid>(1) }
    val current by rememberUpdatedState(polys)
    fun nameAt(at: Offset) = shown[0]?.at(at)?.let { current.getOrNull(it)?.name }
    Spacer(
        Modifier.fillMaxSize().pointing(
            onTap = { onTouch(nameAt(it), it) },
            onPoint = { at -> nameAt(at).let { name -> (name != null && name != touched()).also { if (it) onTouch(name, at) } } },
        ).drawWithCache {
            val shape = PolyShape.of(options.text("globalShape"))
            fun set(auto: String, key: String) = if (options.optBoolean(auto, true)) null else options.opt(key).asDouble()?.toInt()?.takeIf { it > 0 }
            val radius = if (options.optBoolean("autoSizePolygons", true)) null else options.text("globalPolygonSize")?.let { props.interpolator.replace(it).toFloatOrNull() }?.takeIf { it > 0 }?.dp?.toPx()
            val grid = polyGrid(polys.size, shape, size.width, size.height, set("autoSizeColumns", "layoutNumColumns"), set("autoSizeRows", "layoutNumRows"), radius, 20.dp.toPx(), isMirrored)
            shown[0] = grid
            val gap = (grid.radius * 0.05f).coerceIn(0.5f, 2.dp.toPx())
            val outline = outline(shape, grid, gap)
            val writing = writing(polys, grid, options, measurer, style)
            val faces = polys.map { faces(it, writing, options, measurer, style, this) }
            val border = namedColor(options.text("globalPolygonBorderColor"), props.isDark).takeIf { it != Color.Unspecified && it.alpha > 0f && options.has("globalPolygonBorderColor") }
            val borderWidth = (options.opt("globalPolygonBorderSize").asDouble() ?: 2.0).toFloat().coerceIn(0f, 8f).dp.toPx().coerceAtMost(grid.radius * 0.1f)
            val hasGradient = options.optBoolean("globalGradientsEnabled", true)
            val ink = if (options.optBoolean("globalTextFontAutoColorEnabled", true)) null else namedColor(options.text("globalTextFontColor"), props.isDark).takeIf { it != Color.Unspecified }
            val pickedWidth = 2.5.dp.toPx()
            onDrawBehind {
                val progress = reveal()
                val name = touched()
                for (i in polys.indices) {
                    // One after the other, but all of them at the end.
                    val own = (progress * 1.5f - 0.5f * i / polys.size).coerceIn(0f, 1f)
                    if (own == 0f) continue
                    val at = grid.center(i)
                    val color = tint(polys[i].name, polys[i].color)
                    translate(at.x, at.y) {
                        scale(0.6f + 0.4f * own, Offset.Zero) {
                            if (hasGradient) drawPath(outline, Brush.verticalGradient(listOf(color.shifted(light = 0.05f), color.shifted(light = -0.07f)), -grid.radius, grid.radius), own)
                            else drawPath(outline, color, own)
                            if (border != null && borderWidth > 0) drawPath(outline, border, own, Stroke(borderWidth))
                            if (polys[i].name == name) drawPath(outline, scheme.onSurface, style = Stroke(pickedWidth))
                            drawFaces(faces[i], turn(), ink ?: color.content(), own)
                        }
                    }
                }
            }
        },
    )
}

/** What a shape shows in turn. [now] counts them, with a fraction while one takes the place of another. */
private fun DrawScope.drawFaces(faces: List<Face>, now: Float, color: Color, alpha: Float) {
    if (faces.isEmpty()) return
    val whole = floor(now).toInt()
    val part = now - whole
    fun draw(face: Face, alpha: Float) {
        var y = -face.height / 2
        for (line in face.lines) {
            drawText(line, color, Offset(-line.size.width / 2f, y), alpha)
            y += line.size.height
        }
    }
    draw(faces[whole % faces.size], alpha * if (faces.size > 1) 1 - part else 1f)
    if (part > 0 && faces.size > 1) draw(faces[(whole + 1) % faces.size], alpha * part)
}

private const val MOST_TURNS = 24

private fun faces(poly: Poly, writing: Writing, options: JSONObject, measurer: TextMeasurer, style: TextStyle, scope: CacheDrawScope): List<Face> {
    fun line(text: String, size: Float, style: TextStyle, lines: Int = 1) = measurer.label(scope, text, size, writing.room, style, lines, TextAlign.Center)
    val label = if (poly.showsName && writing.hasLabel) line(poly.label, writing.label, style.copy(fontWeight = FontWeight.Medium), writing.labelLines) else null
    fun face(value: String?, caption: String?) = Face(
        listOfNotNull(
            label,
            value?.takeIf { poly.showsValue && writing.hasValue }?.let { line(it, writing.value, style.copy(fontWeight = FontWeight.Bold)) },
            // Only where it leaves the rest as it is.
            caption?.takeIf { writing.hasLabel && writing.room > 72 * scope.density }?.let { line(it, writing.label * 0.85f, style.copy(fontWeight = FontWeight.Normal)) },
        ),
    )
    if (!poly.isComposite) return listOf(face(poly.text, poly.timeText))
    if (poly.turns.isEmpty()) return listOf(face(options.text("globalDisplayTextTriggeredEmpty") ?: "OK", null))
    return poly.turns.take(MOST_TURNS).map { m -> face(m.text, listOfNotNull(m.label.takeIf { it != poly.label }, m.timeText).joinToString(" · ").ifEmpty { null }) }
}

/** The outline of a shape around (0, 0), with soft corners. */
private fun outline(shape: PolyShape, grid: PolyGrid, gap: Float): Path = Path().apply {
    val r = (grid.radius - gap).coerceAtLeast(0.5f)
    val corner = CornerRadius(r * 0.18f)
    when (shape) {
        PolyShape.CIRCLE -> addOval(Rect(Offset.Zero, r))
        PolyShape.SQUARE -> addRoundRect(RoundRect(Rect(Offset.Zero, r), corner))
        PolyShape.BRICK -> addRoundRect(RoundRect(Rect(-r, -grid.radius / 2 + gap, r, grid.radius / 2 - gap), corner))
        PolyShape.HEXAGON -> {
            val x = r * SQRT3 / 2
            val corners = listOf(Offset(0f, -r), Offset(x, -r / 2), Offset(x, r / 2), Offset(0f, r), Offset(-x, r / 2), Offset(-x, -r / 2))
            val soft = 0.14f
            corners.forEachIndexed { i, p ->
                val before = corners[(i + 5) % 6]
                val after = corners[(i + 1) % 6]
                val start = p + (before - p) * soft
                val end = p + (after - p) * soft
                if (i == 0) moveTo(start.x, start.y) else lineTo(start.x, start.y)
                quadraticTo(p.x, p.y, end.x, end.y)
            }
            close()
        }
    }
}

/** Counts up while the panel is seen, for shapes with several members to show. */
@Composable
private fun rememberTurn(everyMs: Long, isNeeded: Boolean): () -> Float {
    val turn = remember { Animatable(0f) }
    if (isNeeded) WhileSeen({ everyMs }) {
        turn.animateTo(ceil(turn.value + 0.001f), tween(350))
    }
    return remember { { turn.value } }
}
