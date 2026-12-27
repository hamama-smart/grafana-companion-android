package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** A name that found room on the map. Turned by [angle] degrees around its middle. */
internal class PlacedName(val name: PlaceName, val x: Double, val y: Double, val lines: List<String>, val angle: Float)

/** What names look like. Sizes in pixels. */
internal class NameStyle(private val colors: MapColors, private val density: Float, fontScale: Float) {
    private val scale = density * fontScale.coerceIn(1f, 1.35f)
    private val paints = PlaceName.Kind.entries.associateWith { kind ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = scale * when (kind) {
                PlaceName.Kind.COUNTRY -> 12f
                PlaceName.Kind.CAPITAL, PlaceName.Kind.CITY -> 12f
                PlaceName.Kind.STATE, PlaceName.Kind.TOWN -> 11f
                PlaceName.Kind.QUARTER, PlaceName.Kind.STREET -> 10f
            }
            letterSpacing = if (kind == PlaceName.Kind.COUNTRY || kind == PlaceName.Kind.STATE) 0.06f else 0f
            typeface = Typeface.create(if (kind <= PlaceName.Kind.CITY) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 2.5f * density
        }
    }

    fun widthOf(name: PlaceName, lines: List<String>) = paints.getValue(name.kind).let { p -> lines.maxOf(p::measureText) }
    fun lineHeight(name: PlaceName) = paints.getValue(name.kind).textSize * 1.15f

    fun draw(scope: DrawScope, name: PlacedName, x: Float, y: Float, alpha: Float) {
        val paint = paints.getValue(name.name.kind)
        val canvas = scope.drawContext.canvas.nativeCanvas
        val height = paint.textSize * 1.15f
        canvas.save()
        if (name.angle != 0f) canvas.rotate(name.angle, x, y)
        for (isEdge in listOf(true, false)) {
            paint.style = if (isEdge) Paint.Style.STROKE else Paint.Style.FILL
            val strength = if (isEdge) 0.85f else if (name.name.kind == PlaceName.Kind.STATE) 0.65f else 1f
            paint.color = (if (isEdge) colors.land else colors.text).copy(alpha = strength * alpha).toArgb()
            name.lines.forEachIndexed { i, line -> canvas.drawText(
                line, x, y + height * (i - (name.lines.size - 1) / 2f) + paint.textSize * 0.35f, paint,
            ) }
        }
        canvas.restore()
    }
}

/** From which level on a kind of name helps. */
private fun PlaceName.Kind.isShownAt(zoom: Double): Boolean = when (this) {
    PlaceName.Kind.COUNTRY -> zoom in 1.4..7.5
    PlaceName.Kind.STATE -> zoom in 4.2..7.5
    PlaceName.Kind.CAPITAL -> zoom in 3.6..13.0
    PlaceName.Kind.CITY -> zoom in 4.8..14.0
    PlaceName.Kind.TOWN -> zoom in 7.5..15.5
    PlaceName.Kind.QUARTER -> zoom >= 11.5
    PlaceName.Kind.STREET -> zoom >= 14.3
}

/** A part of the map that's in use, in pixels of the world. */
internal class Taken(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun touches(o: Taken) = left < o.right && right > o.left && top < o.bottom && bottom > o.top
}

/** Chooses which [names] to show when the world is [world] pixels wide, so that none touch each other or the [others]. Those that matter most come first. */
internal fun placeNames(
    names: List<Pair<Tile, List<PlaceName>>>, zoom: Double, world: Double, density: Float, style: NameStyle,
    others: List<Taken> = emptyList(),
): List<PlacedName> {
    val all = names.flatMap { (tile, list) ->
        val count = (1 shl tile.level).toDouble()
        list.filter { it.kind.isShownAt(zoom) }.map { Triple(
            it, (tile.x + it.x / TileMap.SIZE) / count, (tile.y + it.y / TileMap.SIZE) / count,
        ) to count }
    }.sortedBy { it.first.first.rank }
    val taken = ArrayList(others)
    val streets = HashSet<String>()
    val result = ArrayList<PlacedName>()
    for ((found, count) in all) {
        if (result.size >= MOST) break
        val (name, x, y) = found
        val lines = if (name.kind != PlaceName.Kind.STREET && name.text.length > 13 && ' ' in name.text) inTwo(name.text) else listOf(name.text)
        val wide = style.widthOf(name, lines)
        val high = style.lineHeight(name) * lines.size
        if (name.kind == PlaceName.Kind.STREET && (name.length / TileMap.SIZE / count * world < wide * 1.1 || name.text in streets)) continue
        val turn = Math.toRadians(name.angle.toDouble())
        val halfWide = ((abs(cos(turn)) * wide + abs(sin(turn)) * high) / 2 + 5 * density).toFloat()
        val halfHigh = ((abs(sin(turn)) * wide + abs(cos(turn)) * high) / 2 + 3 * density).toFloat()
        val cx = (x * world).toFloat()
        val cy = (y * world).toFloat()
        val box = Taken(cx - halfWide, cy - halfHigh, cx + halfWide, cy + halfHigh)
        if (taken.any(box::touches)) continue
        taken += box
        if (name.kind == PlaceName.Kind.STREET) streets += name.text
        result += PlacedName(name, x, y, lines, name.angle)
    }
    return result
}

private const val MOST = 90

/** Where the texts of markers stand, which say more than the names of places. */
internal fun textsOf(
    layers: List<MapLayer>, world: Double, density: Float, fontScale: Float,
): List<Taken> = layers.filterIsInstance<MarkerLayer>().filter { it.texts != null && it.points.size <= 300 }.flatMap { layer ->
    val style = layer.style
    val size = style.textSize * fontScale
    layer.texts!!.indices.mapNotNull { i ->
        val wide = (layer.texts[i] ?: return@mapNotNull null).length * size * 0.55f
        val x = (layer.points.x[i] * world / density).toFloat() + style.textX - when (style.textAlign) { "left" -> 0f; "right" -> wide; else -> wide / 2 }
        val y = (layer.points.y[i] * world / density).toFloat() + style.textY - size / 2
        Taken(x * density, y * density, (x + wide) * density, (y + size) * density)
    }
}

/** At the space nearest to the middle. */
private fun inTwo(text: String): List<String> {
    val at = text.indices.filter { text[it] == ' ' }.minBy { abs(it - text.length / 2) }
    return listOf(text.substring(0, at), text.substring(at + 1))
}
