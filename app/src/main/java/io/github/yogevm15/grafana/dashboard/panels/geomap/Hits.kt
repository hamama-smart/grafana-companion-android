package io.github.yogevm15.grafana.dashboard.panels.geomap

import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.geo.Feature
import io.github.yogevm15.grafana.dashboard.geo.Shape
import io.github.yogevm15.grafana.dashboard.geo.ShapeKind
import kotlin.math.hypot

/** Something under the finger: a row of data, or a feature from a file. */
internal class Hit(
    val layer: MapLayer, val frame: DisplayFrame?, val row: Int, val feature: Feature?, val shape: Shape?,
    /** On the world. */
    val x: Double, val y: Double, /** In dp. */ val radius: Float = 0f, val shiftX: Float = 0f, val shiftY: Float = 0f,
) {
    fun isSame(other: Hit?) = other != null && other.layer.name == layer.name && other.row == row && other.feature === feature && other.x == x && other.y == y
}

private const val REACH = 26f

/** What is at a point of the screen, the most likely first. [density] pixels make one dp. */
internal fun hits(layers: List<MapLayer>, camera: Camera, sx: Float, sy: Float, density: Float): List<Hit> {
    val near = ArrayList<Pair<Float, Hit>>()
    val areas = ArrayList<Pair<Double, Hit>>()
    val wx = camera.worldXOf(sx)
    val wy = camera.worldYOf(sy)

    fun points(layer: MapLayer, points: Points, hit: (Int) -> Hit) {
        for (copy in camera.copies) for (i in 0 until points.size) {
            // Most are far away, and need no more than that.
            val x = camera.screenX(points.x[i] + copy)
            if (x < sx - 200 * density || x > sx + 200 * density) continue
            val y = camera.screenY(points.y[i])
            if (y < sy - 200 * density || y > sy + 200 * density) continue
            val h = hit(i)
            val away = hypot(x + h.shiftX * density - sx, y + h.shiftY * density - sy) / density
            // Inside a circle the way to its middle counts, so that a small one on a large one can be hit.
            if (away <= maxOf(h.radius, REACH)) near += (if (away <= h.radius) away / h.radius.coerceAtLeast(1f) else 1 + away - h.radius) to h
        }
    }

    fun markers(layer: MapLayer, m: MarkerLayer, feature: (Int) -> Feature? = { null }) = points(layer, m.points) { i ->
        val r = m.radii[i]
        Hit(
            layer, m.frame.takeIf { feature(i) == null }, m.points.rows[i], feature(i), null, m.points.x[i], m.points.y[i], r,
            m.style.alignX * r, m.style.alignY * r,
        )
    }

    fun shapes(layer: MapLayer, frame: DisplayFrame?, all: List<DrawnShape>) {
        for (s in all) for (copy in camera.copies.first - 1..camera.copies.last + 1) {
            val x = wx - copy
            val b = s.shape.bounds
            val reach = REACH * density / camera.world
            if (x < b.left - reach || x > b.right + reach || wy < b.top - reach || wy > b.bottom + reach) continue
            val hit = Hit(layer, frame, s.row, s.feature, s.shape, s.shape.centerX, s.shape.centerY)
            if (s.shape.kind == ShapeKind.POLYGON) { if (contains(s.shape, x, wy)) areas += (b.right - b.left) * (b.bottom - b.top) to hit } else {
                val away = (toLine(s.shape, x, wy) * camera.world / density).toFloat()
                if (away <= 16) near += 2 + away to hit
            }
        }
    }

    for (layer in layers.asReversed()) if (layer.hasTip) when (layer) {
        is MarkerLayer -> { markers(layer, layer); shapes(layer, layer.frame, layer.shapes) }
        is ShapeLayer -> { layer.markers?.let { m -> markers(layer, m) { layer.features.getOrNull(it) } }; shapes(layer, null, layer.shapes) }
        is RouteLayer -> points(layer, layer.points) { i -> Hit(
            layer, layer.frame, layer.points.rows[i], null, null, layer.points.x[i], layer.points.y[i],
            (layer.widths?.get(i) ?: layer.width) / 2 + 1,
        ) }
        is PhotoLayer -> points(layer, layer.points) { i -> Hit(
            layer, layer.frame, layer.points.rows[i], null, null, layer.points.x[i], layer.points.y[i], layer.radius, 0f,
            if (layer.isAnchored) -layer.radius * 1.35f else 0f,
        ) }
        is PinLayer -> points(layer, layer.points) { i -> Hit(
            layer, layer.frame, layer.points.rows[i], null, null, layer.points.x[i], layer.points.y[i], 14f, 0f, -18f,
        ) }
        is NetworkLayer -> {
            markers(layer, layer.nodes)
            val p = layer.nodes.points
            for (copy in camera.copies) for (i in layer.from.indices) {
                val x1 = p.x[layer.from[i]]; val y1 = p.y[layer.from[i]]; val x2 = p.x[layer.to[i]]; val y2 = p.y[layer.to[i]]
                val away = (toSegment(wx - copy, wy, x1, y1, x2, y2) * camera.world / density).toFloat()
                if (away <= 14 + layer.widths[i] / 2) near += 40 + away to Hit(
                    layer, layer.edges, layer.rows[i], null, Shape(ShapeKind.LINES, listOf(doubleArrayOf(x1, y1, x2, y2))), (x1 + x2) / 2,
                    (y1 + y2) / 2,
                )
            }
        }
        is HeatLayer, is NightLayer, is TilesLayer -> Unit
    }
    val sorted = near.sortedBy { it.first }.map { it.second }
    val first = sorted.firstOrNull()
    if (first == null) return areas.sortedBy { it.first }.map { it.second }.take(MOST)
    // A route has points everywhere; the next one along it is no news.
    val others = sorted.drop(1).filter { h -> h.layer !== first.layer || first.layer !is RouteLayer }
        .filter { h -> hypot(
            camera.screenX(h.x) - camera.screenX(first.x), camera.screenY(h.y) - camera.screenY(first.y),
        ) <= (maxOf(first.radius, h.radius, 4f) + 6) * density }
    return (listOf(first) + others).distinctBy { Triple(it.layer, it.frame, it.feature ?: it.row) }.take(MOST)
}

private const val MOST = 50

/** Whether a point is inside, with holes taken out: a line from it to the right crosses the edge an odd number of times. */
internal fun contains(shape: Shape, x: Double, y: Double): Boolean {
    var isIn = false
    for (p in shape.parts) {
        var j = p.size - 2
        for (i in p.indices step 2) {
            if ((p[i + 1] > y) != (p[j + 1] > y) && x < (p[j] - p[i]) * (y - p[i + 1]) / (p[j + 1] - p[i + 1]) + p[i]) isIn = !isIn
            j = i
        }
    }
    return isIn
}

private fun toLine(shape: Shape, x: Double, y: Double): Double =
    shape.parts.minOf { p -> (2 until p.size - 1 step 2).minOfOrNull { toSegment(x, y, p[it - 2], p[it - 1], p[it], p[it + 1]) } ?: Double.MAX_VALUE }

private fun toSegment(x: Double, y: Double, x1: Double, y1: Double, x2: Double, y2: Double): Double {
    val dx = x2 - x1
    val dy = y2 - y1
    val length = dx * dx + dy * dy
    val t = if (length == 0.0) 0.0 else (((x - x1) * dx + (y - y1) * dy) / length).coerceIn(0.0, 1.0)
    return hypot(x - x1 - t * dx, y - y1 - t * dy)
}
