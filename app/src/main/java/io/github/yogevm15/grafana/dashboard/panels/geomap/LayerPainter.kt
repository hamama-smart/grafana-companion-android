package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import io.github.yogevm15.grafana.dashboard.field.contrast
import io.github.yogevm15.grafana.dashboard.geo.Shape
import io.github.yogevm15.grafana.dashboard.geo.ShapeKind
import io.github.yogevm15.grafana.dashboard.panels.content.cachedPicture
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot

private fun Int.faded(by: Float): Int = ((this ushr 24) * by).toInt().coerceIn(0, 255) shl 24 or (this and 0xFFFFFF)

private fun mix(a: Int, b: Int, t: Float): Int {
    if (a == b) return a
    fun part(shift: Int) = ((a ushr shift and 255) + ((b ushr shift and 255) - (a ushr shift and 255)) * t).toInt() shl shift
    return part(24) or part(16) or part(8) or part(0)
}

/** Draws layers of data onto the map as [camera] sees it. Belongs to one map, since it keeps what it needs from frame to frame. */
internal class LayerPainter(
    private val camera: Camera, private val density: Float, private val fontScale: Float, private val colors: MapColors,
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); fontFeatureSettings = "tnum"; strokeJoin = Paint.Join.ROUND }
    private val rect = RectF()
    private val path = Path()
    private val source = Rect()
    private val halo = colors.land.toArgb()
    /** Outlines, relative to the middle of their shape and enlarged to numbers that suit a path. */
    private val outlines = java.util.WeakHashMap<Shape, Path>()
    private val batches = java.util.WeakHashMap<MarkerLayer, List<Batch>>()

    /** Many markers that look the same. */
    private class Batch(val color: Int, val radius: Float, val points: IntArray) { val at = FloatArray(points.size * 2) }

    /** [appear] goes from 0 to 1 when the layer is first seen. */
    fun draw(canvas: Canvas, layer: MapLayer, heat: HeatImage?, appear: Float) {
        when (layer) {
            is MarkerLayer -> { shapes(canvas, layer.shapes, 1f); markers(canvas, layer, appear) }
            is HeatLayer -> heat?.let { heat(canvas, it, layer.opacity * appear) }
            is RouteLayer -> route(canvas, layer)
            is ShapeLayer -> { shapes(canvas, layer.shapes, layer.opacity * appear); layer.markers?.let { markers(canvas, it, appear) } }
            is NetworkLayer -> { edges(canvas, layer); markers(canvas, layer.nodes, appear) }
            is NightLayer -> night(canvas, layer)
            is PhotoLayer -> photos(canvas, layer, appear)
            is PinLayer -> pin(canvas, layer)
            is TilesLayer -> Unit
        }
    }

    private inline fun eachPoint(points: Points, i: Int, margin: Float, draw: (Float, Float) -> Unit) {
        val y = camera.screenY(points.y[i])
        if (y < -margin || y > camera.height + margin) return
        for (copy in camera.copies) {
            val x = camera.screenX(points.x[i] + copy)
            if (x >= -margin && x <= camera.width + margin) draw(x, y)
        }
    }

    private fun markers(canvas: Canvas, layer: MarkerLayer, appear: Float) {
        val opacity = layer.style.opacity
        if (opacity > 0 && layer.symbol != null) {
            if (layer.points.size > MANY && (layer.symbol == Symbol.Circle || layer.symbol is Symbol.Icon)) many(canvas, layer, appear) else for (i in layer.order) {
                val radius = layer.radii[i] * density * appear
                if (radius <= 0) continue
                eachPoint(layer.points, i, radius * 2) { px, py ->
                    symbol(
                        canvas, layer.symbol, px + layer.style.alignX * radius, py + layer.style.alignY * radius, radius, layer.colors[i],
                        opacity, layer.angles?.get(i) ?: 0f, layer.style.lineWidth,
                    )
                }
            }
        }
        if (layer.texts != null) texts(canvas, layer, appear)
    }

    fun symbol(canvas: Canvas, symbol: Symbol, x: Float, y: Float, radius: Float, color: Int, opacity: Float, angle: Float, lineWidth: Float) {
        val edge = color.faded(maxOf(opacity, 0.85f))
        when (symbol) {
            Symbol.Circle -> {
                paint.color = color.faded(opacity)
                canvas.drawCircle(x, y, radius, paint)
                line.color = edge
                line.strokeWidth = lineWidth.coerceAtLeast(1.25f) * density
                canvas.drawCircle(x, y, radius, line)
            }
            is Symbol.Outline, is Symbol.Icon -> {
                canvas.save()
                canvas.translate(x, y)
                if (angle != 0f) canvas.rotate(angle)
                canvas.scale(radius, radius)
                if (symbol is Symbol.Icon) {
                    // Icons are thin, so they need an edge of the map's color to stand out.
                    line.color = halo.faded(0.8f)
                    line.strokeWidth = 2.5f * density / radius
                    canvas.drawPath(symbol.path, line)
                    paint.color = edge
                    canvas.drawPath(symbol.path, paint)
                } else if (symbol is Symbol.Outline) {
                    paint.color = color.faded(opacity)
                    if (!symbol.isOpen) canvas.drawPath(symbol.path, paint)
                    line.color = edge
                    line.strokeWidth = (if (symbol.isOpen) maxOf(lineWidth, 2f) else lineWidth.coerceAtLeast(1.25f)) * density / radius
                    canvas.drawPath(symbol.path, line)
                }
                canvas.restore()
            }
            is Symbol.Picture -> {
                val bitmap = symbol.image.asAndroidBitmap()
                val most = maxOf(bitmap.width, bitmap.height).toFloat()
                rect.set(
                    -radius * bitmap.width / most, -radius * bitmap.height / most, radius * bitmap.width / most,
                    radius * bitmap.height / most,
                )
                paint.color = -0x1000000
                paint.alpha = (255 * opacity).toInt()
                canvas.save()
                canvas.translate(x, y)
                if (angle != 0f) canvas.rotate(angle)
                canvas.drawBitmap(bitmap, null, rect, paint)
                canvas.restore()
            }
        }
    }

    /** Thousands of markers as plain dots, all of one look at once. */
    private fun many(canvas: Canvas, layer: MarkerLayer, appear: Float) {
        val all = batches.getOrPut(layer) {
            // Colors that can't be told apart and halves of a dp don't deserve batches of their own.
            layer.order.groupBy { i -> (layer.colors[i].toLong() and 0xFFF8F8F8 shl 8) or (layer.radii[i] * 2).toInt().toLong() }.values
                .map { list -> Batch(layer.colors[list[0]], layer.radii[list[0]], list.toIntArray()) }
        }
        line.strokeCap = Paint.Cap.ROUND
        for (batch in all) {
            val margin = batch.radius * density
            var count = 0
            fun flush() { if (count > 0) canvas.drawPoints(batch.at, 0, count, line) ; count = 0 }
            line.color = batch.color.faded(layer.style.opacity.coerceAtLeast(0.5f))
            line.strokeWidth = batch.radius * 2 * density * appear
            for (i in batch.points) eachPoint(layer.points, i, margin) { x, y ->
                if (count == batch.at.size) flush()
                batch.at[count++] = x
                batch.at[count++] = y
            }
            flush()
        }
    }

    private fun texts(canvas: Canvas, layer: MarkerLayer, appear: Float) {
        val style = layer.style
        label.textSize = style.textSize * density * fontScale.coerceIn(1f, 1.4f)
        val taken = ArrayList<RectF>()
        for (i in layer.order) {
            val text = layer.texts?.get(i) ?: continue
            eachPoint(layer.points, i, 60 * density) { x, y ->
                if (taken.size < MOST_TEXTS) written(
                    canvas, text, x + style.textX * density, y + style.textY * density, layer.colors[i], style.textAlign,
                    style.textBaseline, appear, taken,
                )
            }
        }
    }

    /** Writes [text] unless it would cover another one. */
    private fun written(
        canvas: Canvas, text: String, x: Float, y: Float, color: Int, align: String, baseline: String, alpha: Float,
        taken: MutableList<RectF>,
    ) {
        val wide = label.measureText(text)
        val left = when (align) { "left", "start" -> x; "right", "end" -> x - wide; else -> x - wide / 2 }
        val size = label.textSize
        val bottom = when (baseline) { "top" -> y + size * 0.85f; "bottom" -> y - size * 0.15f; else -> y + size * 0.35f }
        val box = RectF(left, bottom - size, left + wide, bottom + size * 0.2f)
        if (taken.any { RectF.intersects(it, box) }) return
        taken += box
        label.style = Paint.Style.STROKE
        label.strokeWidth = 3 * density
        label.color = halo.faded(0.9f * alpha)
        canvas.drawText(text, left, bottom, label)
        label.style = Paint.Style.FILL
        // A pale color can't be read on a pale map.
        label.color = (if (contrast(Color(color), colors.land) >= 2.5) color else colors.text.toArgb()).faded(alpha)
        canvas.drawText(text, left, bottom, label)
    }

    private fun heat(canvas: Canvas, image: HeatImage, opacity: Float) {
        paint.color = -0x1000000
        paint.alpha = (255 * opacity).toInt()
        rect.set(camera.screenX(image.left), camera.screenY(image.top), camera.screenX(image.right), camera.screenY(image.bottom))
        canvas.drawBitmap(image.bitmap, null, rect, paint)
    }

    private fun route(canvas: Canvas, layer: RouteLayer) {
        val points = layer.points
        if (points.size == 0) return
        for (copy in camera.copies) {
            val xs = FloatArray(points.size)
            val ys = FloatArray(points.size)
            val rows = IntArray(points.size)
            var count = 0
            // Steps too small to see are left out, but the end stays where it is.
            for (i in 0 until points.size) {
                val x = camera.screenX(points.x[i] + copy)
                val y = camera.screenY(points.y[i])
                if (count == 0 || abs(x - xs[count - 1]) > 2 || abs(y - ys[count - 1]) > 2 || i == points.size - 1) { xs[count] = x; ys[count] = y; rows[count] = i; count++ }
            }
            path.rewind()
            for (i in 0 until count) if (i == 0) path.moveTo(xs[0], ys[0]) else path.lineTo(xs[i], ys[i])
            val widest = (layer.widths?.maxOrNull() ?: layer.width) * density
            line.color = halo.faded(0.7f * layer.opacity)
            line.strokeWidth = (layer.widths?.minOrNull() ?: layer.width) * density + 3 * density
            canvas.drawPath(path, line)
            if (layer.colors == null && layer.widths == null) {
                line.color = layer.color.faded(layer.opacity)
                line.strokeWidth = layer.width * density
                canvas.drawPath(path, line)
            } else for (i in 1 until count) {
                val length = hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
                val a = rows[i - 1]
                val b = rows[i]
                val from = layer.colors?.get(a) ?: layer.color
                val to = layer.colors?.get(b) ?: layer.color
                val thin = (layer.widths?.get(a) ?: layer.width) * density
                val thick = (layer.widths?.get(b) ?: layer.width) * density
                val parts = if (from == to && thin == thick) 1 else ceil(length / (4 * density)).toInt().coerceIn(1, 48)
                // Without that, see-through pieces would be darker where they meet.
                line.strokeCap = if (layer.opacity < 1 && parts > 1) Paint.Cap.BUTT else Paint.Cap.ROUND
                for (p in 0 until parts) {
                    val t = p / parts.toFloat()
                    val u = (p + 1) / parts.toFloat()
                    line.color = mix(from, to, (t + u) / 2).faded(layer.opacity)
                    line.strokeWidth = thin + (thick - thin) * (t + u) / 2
                    canvas.drawLine(
                        xs[i - 1] + (xs[i] - xs[i - 1]) * t, ys[i - 1] + (ys[i] - ys[i - 1]) * t, xs[i - 1] + (xs[i] - xs[i - 1]) * u,
                        ys[i - 1] + (ys[i] - ys[i - 1]) * u, line,
                    )
                }
            }
            line.strokeCap = Paint.Cap.ROUND
            if (layer.arrow != 0) {
                // The one at the very end always shows, others only where there's room.
                var since = Float.MAX_VALUE / 2
                val every = maxOf(26 * density, widest * 3)
                for (i in if (layer.arrow > 0) count - 1 downTo 1 else 1 until count) {
                    if (since < every) { since += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]); continue }
                    since = hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
                    val at = if (layer.arrow > 0) i else i - 1
                    val other = if (layer.arrow > 0) i - 1 else i
                    val width = (layer.widths?.get(rows[at]) ?: layer.width) * density
                    arrow(canvas, xs[other], ys[other], xs[at], ys[at], width, (layer.colors?.get(rows[at]) ?: layer.color).faded(layer.opacity))
                }
            }
            // All of it is one spot from this far away.
            if (count == 1 || count == 2 && hypot(xs[1] - xs[0], ys[1] - ys[0]) < 2) {
                paint.color = (layer.colors?.get(0) ?: layer.color).faded(layer.opacity)
                canvas.drawCircle(xs[0], ys[0], maxOf(widest, 6 * density), paint)
            }
        }
    }

    /** The tip of an arrow from one point to another, at the other. */
    private fun arrow(canvas: Canvas, fromX: Float, fromY: Float, x: Float, y: Float, width: Float, color: Int) {
        val size = maxOf(width * 1.1f, 5.5f * density)
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(Math.toDegrees(atan2((y - fromY).toDouble(), (x - fromX).toDouble())).toFloat())
        path.rewind()
        path.moveTo(size * 0.6f, 0f); path.lineTo(-size, -size * 0.85f); path.lineTo(-size * 0.6f, 0f); path.lineTo(-size, size * 0.85f); path.close()
        line.color = halo.faded(0.9f)
        line.strokeWidth = 1.5f * density
        canvas.drawPath(path, line)
        paint.color = color
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    private fun outline(shape: Shape): Path = outlines.getOrPut(shape) {
        val cx = shape.centerX
        val cy = shape.centerY
        Path().apply {
            fillType = Path.FillType.EVEN_ODD
            for (part in shape.parts) {
                for (i in 0 until part.size - 1 step 2) {
                    val x = ((part[i] - cx) * UNIT).toFloat()
                    val y = ((part[i + 1] - cy) * UNIT).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                if (shape.kind == ShapeKind.POLYGON) close()
            }
        }
    }

    /** Calls [draw] with a canvas on which the outline of [shape] is in its place, and how many pixels one of its units has. */
    private inline fun placed(canvas: Canvas, shape: Shape, draw: (Path, Float) -> Unit) {
        val top = camera.screenY(shape.bounds.top)
        val bottom = camera.screenY(shape.bounds.bottom)
        if (bottom < 0 || top > camera.height) return
        for (copy in camera.copies.first - 1..camera.copies.last + 1) {
            if (camera.screenX(shape.bounds.right + copy) < 0 || camera.screenX(shape.bounds.left + copy) > camera.width) continue
            val scale = (camera.world / UNIT).toFloat()
            canvas.save()
            canvas.translate(camera.screenX(shape.centerX + copy), camera.screenY(shape.centerY))
            canvas.scale(scale, scale)
            draw(outline(shape), scale)
            canvas.restore()
        }
    }

    private fun shapes(canvas: Canvas, shapes: List<DrawnShape>, opacity: Float) {
        for (s in shapes) placed(canvas, s.shape) { outline, scale ->
            if (s.fill ushr 24 != 0) {
                paint.color = s.fill.faded(opacity)
                canvas.drawPath(outline, paint)
            }
            if (s.width > 0) {
                line.color = s.stroke.faded(opacity * if (s.shape.kind == ShapeKind.POLYGON) 0.8f else 1f)
                line.strokeWidth = s.width * density / scale
                canvas.drawPath(outline, line)
            }
        }
        if (shapes.none { it.text != null }) return
        val taken = ArrayList<RectF>()
        label.textSize = 12 * density * fontScale.coerceIn(1f, 1.4f)
        for (s in shapes) if (s.text != null) for (copy in camera.copies) written(
            canvas, s.text, camera.screenX(s.shape.centerX + copy), camera.screenY(s.shape.centerY), s.stroke, "center", "middle", opacity,
            taken,
        )
    }

    private fun edges(canvas: Canvas, layer: NetworkLayer) {
        val points = layer.nodes.points
        label.textSize = 11 * density * fontScale.coerceIn(1f, 1.4f)
        val taken = ArrayList<RectF>()
        for (copy in camera.copies) for (i in layer.from.indices) {
            val x1 = camera.screenX(points.x[layer.from[i]] + copy)
            val y1 = camera.screenY(points.y[layer.from[i]])
            val x2 = camera.screenX(points.x[layer.to[i]] + copy)
            val y2 = camera.screenY(points.y[layer.to[i]])
            if (maxOf(x1, x2) < 0 || minOf(x1, x2) > camera.width || maxOf(y1, y2) < 0 || minOf(y1, y2) > camera.height) continue
            val width = layer.widths[i] * density
            val color = layer.colors[i].faded(layer.opacityOfEdges)
            line.color = color
            line.strokeWidth = width
            canvas.drawLine(x1, y1, x2, y2, line)
            // An arrow ends where the circle of its node begins.
            val length = hypot(x2 - x1, y2 - y1).coerceAtLeast(1f)
            fun tip(fx: Float, fy: Float, tx: Float, ty: Float, node: Int) {
                val back = ((layer.nodes.radii[node] + 3) * density / length).coerceAtMost(0.5f)
                arrow(
                    canvas, fx, fy, tx - (tx - fx) * back, ty - (ty - fy) * back, width,
                    layer.colors[i].faded(maxOf(layer.opacityOfEdges, 0.8f)),
                )
            }
            if (layer.arrow >= 1) tip(x1, y1, x2, y2, layer.to[i])
            if (layer.arrow == -1 || layer.arrow == 2) tip(x2, y2, x1, y1, layer.from[i])
            layer.texts?.get(i)?.let { written(canvas, it, (x1 + x2) / 2, (y1 + y2) / 2, layer.colors[i], "center", "middle", 1f, taken) }
        }
    }

    private fun night(canvas: Canvas, layer: NightLayer) {
        paint.color = layer.color.toArgb().faded(layer.opacity)
        placed(canvas, layer.night) { outline, _ -> canvas.drawPath(outline, paint) }
        if (layer.hasSun) for (copy in camera.copies) {
            val x = camera.screenX(layer.sunX + copy)
            val y = camera.screenY(layer.sunY)
            paint.color = SUN.faded(0.3f * layer.opacity)
            canvas.drawCircle(x, y, 18 * density, paint)
            paint.color = SUN
            canvas.drawCircle(x, y, 11 * density, paint)
        }
    }

    private fun photos(canvas: Canvas, layer: PhotoLayer, appear: Float) {
        val radius = layer.radius * density * appear
        for (i in 0 until layer.points.size) eachPoint(layer.points, i, radius * 2) { x, ground ->
            // One with a point stands above its place.
            val y = if (layer.isAnchored) ground - radius * 1.35f else ground
            val picture = layer.pictures[i]?.let(::cachedPicture)?.asAndroidBitmap()
            rect.set(x - radius, y - radius, x + radius, y + radius)
            path.rewind()
            if (layer.isRound) path.addCircle(x, y, radius, Path.Direction.CW) else path.addRoundRect(rect, 3 * density, 3 * density, Path.Direction.CW)
            if (layer.isAnchored) { path.moveTo(x - radius * 0.3f, y + radius - 1); path.lineTo(x, ground); path.lineTo(x + radius * 0.3f, y + radius - 1); path.close() }
            if (layer.hasShadow) {
                line.color = 0x30000000
                line.strokeWidth = (layer.border * 2 + 3) * density
                canvas.save(); canvas.translate(0f, 1.5f * density); canvas.drawPath(path, line); canvas.restore()
            }
            if (layer.border > 0) {
                line.color = layer.color
                line.strokeWidth = layer.border * 2 * density
                canvas.drawPath(path, line)
            }
            paint.color = if (colors.isDark) 0xFF2A2F35.toInt() else 0xFFFFFFFF.toInt()
            canvas.drawPath(path, paint)
            if (picture != null) {
                canvas.save()
                canvas.clipPath(path)
                val part = if (layer.crops) minOf(picture.width, picture.height) else 0
                if (part > 0) source.set(
                    (picture.width - part) / 2, (picture.height - part) / 2, (picture.width + part) / 2, (picture.height + part) / 2,
                ) else {
                    source.set(0, 0, picture.width, picture.height)
                    val most = maxOf(picture.width, picture.height)
                    rect.set(
                        x - radius * picture.width / most, y - radius * picture.height / most, x + radius * picture.width / most,
                        y + radius * picture.height / most,
                    )
                }
                paint.color = -0x1000000
                canvas.drawBitmap(picture, source, rect, paint)
                canvas.restore()
            } else {
                label.textSize = radius
                label.style = Paint.Style.FILL
                label.color = colors.text.toArgb().faded(0.6f)
                canvas.drawText("?", x - label.measureText("?") / 2, y + radius * 0.36f, label)
            }
        }
    }

    private fun pin(canvas: Canvas, layer: PinLayer) = eachPoint(layer.points, 0, 48 * density) { x, y ->
        val picture = layer.picture?.let(::cachedPicture)?.asAndroidBitmap()
        if (picture != null) {
            val scale = 36 * density / maxOf(picture.width, picture.height)
            rect.set(
                x - picture.width * scale / 2, y - picture.height * scale / 2, x + picture.width * scale / 2,
                y + picture.height * scale / 2,
            )
            paint.color = -0x1000000
            canvas.drawBitmap(picture, null, rect, paint)
        } else {
            val r = 11 * density
            path.rewind()
            path.moveTo(x, y)
            path.cubicTo(x - r * 0.3f, y - r * 0.9f, x - r, y - r * 1.3f, x - r, y - r * 2)
            path.arcTo(x - r, y - r * 3, x + r, y - r, 180f, 180f, false)
            path.cubicTo(x + r, y - r * 1.3f, x + r * 0.3f, y - r * 0.9f, x, y)
            path.close()
            line.color = halo
            line.strokeWidth = 2.5f * density
            canvas.drawPath(path, line)
            paint.color = PIN
            canvas.drawPath(path, paint)
            paint.color = -1
            canvas.drawCircle(x, y - r * 2, r * 0.38f, paint)
        }
    }

    /** A ring around what's picked, or its outline. */
    fun mark(canvas: Canvas, hit: Hit, color: Int, behind: Int) {
        if (hit.shape != null && !hit.shape.isPoint) return placed(canvas, hit.shape) { outline, scale ->
            line.color = color
            line.strokeWidth = 2.5f * density / scale
            canvas.drawPath(outline, line)
        }
        for (copy in camera.copies) {
            val x = camera.screenX(hit.x + copy) + hit.shiftX * density
            val y = camera.screenY(hit.y) + hit.shiftY * density
            line.color = behind
            line.strokeWidth = 5 * density
            canvas.drawCircle(x, y, (hit.radius + 4) * density, line)
            line.color = color
            line.strokeWidth = 2.25f * density
            canvas.drawCircle(x, y, (hit.radius + 4) * density, line)
        }
    }

    /** The place where a route was at the moment another chart points at. */
    fun moment(canvas: Canvas, layer: RouteLayer, time: Long, color: Int) {
        val times = layer.times ?: return
        val i = layer.points.rows.indices.filter { layer.points.rows[it] in times.indices }.minByOrNull { abs(times[layer.points.rows[it]] - time) } ?: return
        eachPoint(layer.points, i, 20 * density) { x, y ->
            line.color = color.faded(0.6f)
            line.strokeWidth = density
            line.pathEffect = DashPathEffect(floatArrayOf(3 * density, 4 * density), 0f)
            canvas.drawLine(0f, y, camera.width.toFloat(), y, line)
            canvas.drawLine(x, 0f, x, camera.height.toFloat(), line)
            line.pathEffect = null
            paint.color = layer.colors?.get(i) ?: layer.color
            canvas.drawCircle(x, y, (layer.width / 2 + 4) * density, paint)
            line.color = color
            line.strokeWidth = 2 * density
            canvas.drawCircle(x, y, (layer.width / 2 + 4) * density, line)
        }
    }

    private companion object {
        /** More markers than this are drawn as plain dots. */
        const val MANY = 1500
        const val MOST_TEXTS = 150
        const val UNIT = 65536.0
        val SUN = 0xFFFDB813.toInt()
        val PIN = 0xFFE0402F.toInt()
    }
}
