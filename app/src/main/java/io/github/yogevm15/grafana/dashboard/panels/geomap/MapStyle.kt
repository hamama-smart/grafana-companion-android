package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb

/** The colors of the map itself. Quiet, for what's on it matters more. */
internal data class MapColors(
    val isDark: Boolean, val land: Color, val water: Color, val green: Color, val road: Color, val border: Color, val building: Color,
    val text: Color,
) {
    companion object {
        /** A light or dark map with a touch of the app's own color. */
        fun of(scheme: ColorScheme, isDark: Boolean): MapColors {
            val tint = scheme.primary
            // A light map can be wanted in a dark app, and the other way round.
            val fits = (scheme.surface.luminance() < 0.5f) == isDark
            fun touch(color: Long, much: Float) = lerp(Color(color), if (fits) tint else Color(color), much)
            return if (isDark) MapColors(
                true, touch(0xFF15181C, 0.02f), touch(0xFF25323C, 0.02f), touch(0xFF18211D, 0.02f), touch(0xFF343A42, 0.04f),
                touch(0xFF606A74, 0.05f),
                touch(0xFF1E2227, 0.02f), Color(0xFFA9B2BB),
            ) else MapColors(
                false, touch(0xFFF6F5F1, 0.02f), touch(0xFFCBDDE8, 0.01f), touch(0xFFE6EDDF, 0.03f), touch(0xFFFFFFFF, 0f),
                touch(0xFFA7AFB6, 0.05f),
                touch(0xFFEBE9E4, 0.02f), Color(0xFF59636D),
            )
        }
    }
}

/** Paints the square of a tile that belongs to the finer tile ([x], [y]) of [level], [size] pixels wide, of which [density] make one dp. */
internal fun paintTile(map: TileMap, colors: MapColors, tileLevel: Int, level: Int, x: Int, y: Int, size: Int, density: Float): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    bitmap.setHasAlpha(false)
    val canvas = Canvas(bitmap)
    canvas.drawColor(colors.land.toArgb())
    val parts = 1 shl (level - tileLevel)
    val scale = size * parts / TileMap.SIZE
    canvas.scale(scale, scale)
    canvas.translate(-(x % parts) * TileMap.SIZE / parts, -(y % parts) * TileMap.SIZE / parts)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    for (kind in Ground.entries) {
        val path = map.ground[kind] ?: continue
        val width = widthOf(kind, level)
        val color = when (kind) {
            Ground.GREEN -> colors.green
            Ground.WATER, Ground.RIVER -> colors.water
            Ground.BUILDING -> if (level < 14) continue else colors.building
            Ground.BORDER, Ground.STATE_BORDER -> colors.border
            Ground.RAIL -> if (level < 12) continue else lerp(colors.land, colors.border, 0.35f)
            // On a light map white streets need the grey beside them to be seen, which is drawn first, below the crossings.
            else -> colors.road
        }
        paint.color = color.toArgb()
        paint.pathEffect = null
        if (width == null) {
            paint.style = Paint.Style.FILL
        } else {
            if (width <= 0f) continue
            paint.style = Paint.Style.STROKE
            if (kind >= Ground.STREET && kind <= Ground.MOTORWAY && !colors.isDark) {
                paint.color = lerp(colors.land, colors.border, if (kind == Ground.MOTORWAY) 0.75f else 0.45f).toArgb()
                paint.strokeWidth = (width + if (width < 1.5f) 0f else 1.2f) * density / scale
                canvas.drawPath(path, paint)
                if (width < 1.5f) continue
                paint.color = color.toArgb()
            }
            if (kind == Ground.STATE_BORDER) paint.pathEffect = DashPathEffect(floatArrayOf(3 * density / scale, 3 * density / scale), 0f)
            if (kind == Ground.PATH) paint.color = lerp(colors.land, if (colors.isDark) colors.road else colors.border, 0.4f).toArgb()
            paint.strokeWidth = width * density / scale
        }
        canvas.drawPath(path, paint)
    }
    return bitmap
}

/** In dp; null for areas, 0 for what isn't shown yet. */
private fun widthOf(kind: Ground, level: Int): Float? {
    fun from(start: Int, vararg widths: Float) = if (level < start) 0f else widths[(level - start).coerceAtMost(widths.lastIndex)]
    return when (kind) {
        Ground.GREEN, Ground.WATER, Ground.BUILDING -> null
        Ground.RIVER -> from(8, 0.6f, 0.7f, 0.9f, 1f, 1.2f, 1.6f, 2f, 3f)
        Ground.RAIL -> from(12, 0.6f, 0.8f, 1f)
        Ground.PATH -> from(15, 0.6f, 1f, 1.4f, 2f, 3f)
        Ground.STREET -> from(13, 0.7f, 1.4f, 2.4f, 4.5f, 7f, 10f, 14f)
        Ground.ROAD -> from(10, 0.5f, 0.8f, 1.2f, 1.8f, 2.8f, 4f, 6.5f, 10f, 14f)
        Ground.MAIN_ROAD -> from(7, 0.4f, 0.6f, 0.8f, 1.2f, 1.6f, 2f, 2.8f, 4f, 5.5f, 8f, 12f, 16f)
        Ground.MOTORWAY -> from(6, 0.5f, 0.7f, 0.9f, 1.2f, 1.6f, 2f, 2.6f, 3.4f, 4.5f, 6f, 9f, 13f, 18f)
        Ground.STATE_BORDER -> from(4, 0.5f, 0.6f, 0.7f, 0.8f, 1f)
        Ground.BORDER -> from(0, 0.4f, 0.5f, 0.6f, 0.8f, 1f, 1.1f, 1.2f, 1.4f)
    }
}
