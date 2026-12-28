package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A picture of a heatmap for a part of the world, which can be moved and scaled along with the map until there's a newer one. */
internal class HeatImage(val bitmap: Bitmap, val left: Double, val top: Double, val right: Double, val bottom: Double)

/**
 * Adds up soft spots around all points on a coarse grid; drawn larger, it's as smooth as it should be. [world] is the width of the world and
 * [width] and [height] the size of the map in pixels, [x] and [y] its middle. The picture reaches over the edges, for the way the map moves.
 */
internal fun heatImage(
    layer: HeatLayer, x: Double, y: Double, world: Double, width: Double, height: Double, copies: IntRange, density: Float,
): HeatImage? {
    val cell = 3.0 * density
    val columns = ceil(width * (1 + 2 * MARGIN) / cell).toInt()
    val rows = ceil(height * (1 + 2 * MARGIN) / cell).toInt()
    if (columns !in 1..2000 || rows !in 1..2000) return null
    val left = x - columns * cell / 2 / world
    val top = y - rows * cell / 2 / world
    val reach = ((layer.radius + layer.blur) * density / cell).toFloat()
    // As on the web. When it's more blur than radius, not even the middle of a spot is as hot as its weight says.
    val slope = layer.radius / layer.blur
    // What is still see-through: several faint spots add up, but never to more than all.
    val open = FloatArray(columns * rows) { 1f }
    val points = layer.points
    for (copy in copies.first - 1..copies.last + 1) for (i in 0 until points.size) {
        val weight = layer.weights[i]
        if (weight <= 0f) continue
        val cx = ((points.x[i] + copy - left) * world / cell - 0.5).toFloat()
        val cy = ((points.y[i] - top) * world / cell - 0.5).toFloat()
        if (cx + reach < 0 || cy + reach < 0 || cx - reach >= columns || cy - reach >= rows) continue
        val near = maxOf(0, floor(cx - reach).toInt())..minOf(columns - 1, ceil(cx + reach).toInt())
        for (r in maxOf(0, floor(cy - reach).toInt())..minOf(rows - 1, ceil(cy + reach).toInt())) for (c in near) {
            val away = sqrt((c - cx) * (c - cx) + (r - cy) * (r - cy)) / reach
            if (away >= 1) continue
            val v = ((1 - away) * slope).coerceAtMost(1f)
            open[r * columns + c] *= 1 - v * v * (3 - 2 * v) * weight
        }
    }
    val pixels = IntArray(open.size) { i ->
        val heat = ((1 - open[i]) * 255).roundToInt()
        if (heat == 0) 0 else (layer.colors[heat] and 0xFFFFFF) or (minOf(255, heat * 5 / 4) shl 24)
    }
    val bitmap = Bitmap.createBitmap(pixels, columns, rows, Bitmap.Config.ARGB_8888)
    return HeatImage(bitmap, left, top, left + columns * cell / world, top + rows * cell / world)
}

private const val MARGIN = 0.3
