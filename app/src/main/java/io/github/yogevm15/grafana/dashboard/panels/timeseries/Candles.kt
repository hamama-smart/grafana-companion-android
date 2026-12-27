package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.math.sign

/** Prices and volumes, by row. Values that are missing are NaN. */
internal class Candles(
    val x: DoubleArray,
    val open: DoubleArray, val high: DoubleArray?, val low: DoubleArray?, val close: DoubleArray, val volume: DoubleArray?,
    val priceAxis: String?, val volumeAxis: String?,
    /** Colored by the change since the candle before, with rising ones hollow, instead of by its own open and close. */
    val isCloseToClose: Boolean,
    val areBars: Boolean,
    val up: Color, val down: Color, val flat: Color,
) {
    val hasPrice: Boolean get() = high != null && low != null && priceAxis != null

    /** How many times higher than the highest volume the chart is, so that volumes stay below the prices. */
    val volumeRoom: Double get() = 6.0

    fun change(row: Int): Double = if (isCloseToClose) if (row == 0) 0.0 else close[row] - close[row - 1] else close[row] - open[row]

    /** Prices that didn't move count as up, as on the web; only the first one of all has nothing to compare to. */
    fun color(row: Int): Color = when (change(row).let { if (it.isNaN()) 0.0 else sign(it) }) {
        1.0 -> up
        -1.0 -> down
        else -> if (isCloseToClose && row == 0) flat else up
    }
}

internal class CandleShapes(val volumes: List<Pair<Path, Color>>, val prices: List<Pair<Path, Color>>, val space: Float)

private const val VOLUME_ALPHA = 0.45f

internal fun candleShapes(c: Candles, layout: ChartLayout, density: Density): CandleShapes = with(density) {
    val plot = layout.plot
    var step = Double.POSITIVE_INFINITY
    for (i in 1 until c.x.size) { val d = c.x[i] - c.x[i - 1]; if (d > 0 && d < step) step = d }
    if (!step.isFinite()) step = (layout.to - layout.from) / 12
    val space = (plot.width * (step / (layout.to - layout.from))).toFloat()
    // Whole pixels keep thin candles crisp and all of the same width.
    val half = (space * 0.32f).coerceAtMost(14.dp.toPx()).roundToInt().coerceAtLeast(if (space >= 3) 1 else 0)
    val stick = if (half * 2 >= 12.dp.toPx()) 1.5f.dp.toPx() else 1.dp.toPx().coerceAtMost(maxOf(space * 0.4f, 1f))
    val volumes = LinkedHashMap<Color, Path>()
    val prices = LinkedHashMap<Color, Path>()
    for (i in c.x.indices) {
        val t = c.x[i]
        if (t.isNaN() || t < layout.from - step || t > layout.to + step) continue
        val x = layout.x(t).roundToInt().toFloat()
        // The one after the last would peek in.
        if (x - half >= plot.right || x + half <= plot.left) continue
        val color = c.color(i)
        val volume = c.volume?.get(i)
        if (volume != null && volume.isFinite() && c.volumeAxis != null) {
            val top = layout.y(c.volumeAxis, volume)
            volumes.getOrPut(color) { Path() }.addRect(Rect(x - half, top, x + maxOf(half, 1), layout.y(c.volumeAxis, 0.0)))
        }
        if (!c.hasPrice) continue
        val high = c.high!![i]
        val low = c.low!![i]
        val open = c.open[i]
        val close = c.close[i]
        if (!high.isFinite() || !low.isFinite()) continue
        val axis = c.priceAxis!!
        val path = prices.getOrPut(color) { Path() }
        val highY = layout.y(axis, high)
        val lowY = layout.y(axis, low)
        val openY = if (open.isFinite()) layout.y(axis, open) else highY
        val closeY = if (close.isFinite()) layout.y(axis, close) else openY
        if (!open.isFinite() || !close.isFinite() || half == 0) {
            // Too many for bodies. The next price may lie outside of this one's range, when it stands in for the close.
            val top = minOf(highY, openY, closeY)
            path.addRect(Rect(x - stick / 2, top, x + stick / 2, maxOf(lowY, openY, closeY, top + 1)))
            continue
        }
        if (c.areBars) {
            path.addRect(Rect(x - stick / 2, highY, x + stick / 2, maxOf(lowY, highY + 1)))
            path.addRect(Rect(x - half, openY - stick / 2, x - stick / 2, openY + stick / 2))
            path.addRect(Rect(x + stick / 2, closeY - stick / 2, x + half, closeY + stick / 2))
            continue
        }
        val top = minOf(openY, closeY)
        // One that ended where it began is a line as thick as its wicks.
        val bottom = maxOf(openY, closeY).coerceAtLeast(top + stick)
        // The wicks stop at the body, which may be hollow.
        if (highY < top) path.addRect(Rect(x - stick / 2, highY, x + stick / 2, top))
        if (lowY > bottom) path.addRect(Rect(x - stick / 2, bottom, x + stick / 2, lowY))
        val body = Rect(x - half, top, x + half, bottom)
        val edge = (if (body.width < 8.dp.toPx()) 1.dp else 1.5f.dp).toPx()
        if (c.isCloseToClose && close >= open && body.width >= edge * 2.9f && body.height > edge * 2.5f) {
            path.addRect(Rect(body.left, body.top, body.right, body.top + edge))
            path.addRect(Rect(body.left, body.bottom - edge, body.right, body.bottom))
            path.addRect(Rect(body.left, body.top + edge, body.left + edge, body.bottom - edge))
            path.addRect(Rect(body.right - edge, body.top + edge, body.right, body.bottom - edge))
        } else path.addRect(body)
    }
    CandleShapes(volumes.map { it.value to it.key.copy(alpha = if (c.hasPrice) VOLUME_ALPHA else 0.85f) }, prices.map { it.value to it.key }, space)
}

internal fun DrawScope.draw(shapes: CandleShapes) {
    for ((path, color) in shapes.volumes) drawPath(path, color)
    for ((path, color) in shapes.prices) drawPath(path, color)
}
