package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import io.github.yogevm15.grafana.dashboard.chart.foreignXml
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.content.fetchOutside
import io.github.yogevm15.grafana.dashboard.panels.content.fullAddress
import io.github.yogevm15.grafana.dashboard.panels.content.loadPicture
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/** The shape of a marker. Paths fit into a circle with a radius of 1 around 0. */
internal sealed interface Symbol {
    data object Circle : Symbol
    /** Only an outline when [isOpen]. */
    class Outline(val path: Path, val isOpen: Boolean = false) : Symbol
    /** Drawn in one color, like a letter. */
    class Icon(val path: Path) : Symbol
    class Picture(val image: ImageBitmap) : Symbol

    companion object {
        private val loaded = ConcurrentHashMap<String, Symbol>()

        /** [name] is as in a dashboard: "circle", or the path of a picture. */
        suspend fun load(name: String, rest: GrafanaRest?): Symbol {
            val file = name.substringAfterLast('/').substringBefore('.')
            if ('/' !in name || "icons/marker/" in name) SHAPES[file]?.let { return it }
            val address = fullAddress(
                if (name.startsWith("http") || name.trimStart('/').startsWith("public/")) name else "public/" + name.trimStart('/'), rest,
            ) ?: return Circle
            loaded[address]?.let { return it }
            val symbol = try {
                if (name.substringBefore('?').endsWith(".svg")) readSvg(fetchOutside(address, rest).decodeToString())?.let(::Icon) else loadPicture(address, rest)?.let(::Picture)
            } catch (_: IOException) {
                null
            }
            return symbol?.also { loaded[address] = it } ?: Circle
        }

        private fun star(points: Int, inner: Float, turn: Double = 0.0) = Path().apply {
            val count = if (inner == 1f) points else points * 2
            for (i in 0 until count) {
                val r = if (inner != 1f && i % 2 == 1) inner else 1f
                val a = 2 * PI * i / count + turn - PI / 2
                val x = (r * cos(a)).toFloat()
                val y = (r * sin(a)).toFloat()
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }

        private fun cross(turn: Double) = Path().apply {
            for (i in 0..1) {
                val a = turn + i * PI / 2
                moveTo((-sin(a)).toFloat(), (-cos(a)).toFloat())
                lineTo(sin(a).toFloat(), cos(a).toFloat())
            }
        }

        private val SHAPES: Map<String, Symbol> by lazy {
            mapOf(
                "circle" to Circle, "square" to Outline(star(4, 1f, PI / 4)), "triangle" to Outline(star(3, 1f)),
                "star" to Outline(star(5, 0.4f)),
                "cross" to Outline(cross(0.0), isOpen = true), "x" to Outline(cross(PI / 4), isOpen = true),
                "x-mark" to Outline(cross(PI / 4), isOpen = true),
            )
        }
    }
}

/** The shapes in a simple SVG picture as one, for icons. What it can't read is left out; null when nothing is left. */
internal fun readSvg(text: String): Path? {
    val path = Path()
    var box: RectF? = null
    try {
        val xml = foreignXml()
        runCatching { xml.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true) }
        xml.setInput(text.reader())
        fun number(name: String) = xml.getAttributeValue(null, name)?.trim()?.removeSuffix("px")?.toFloatOrNull()
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            if (xml.eventType != XmlPullParser.START_TAG || xml.getAttributeValue(null, "fill") == "none") continue
            when (xml.name) {
                "svg" -> {
                    val view = xml.getAttributeValue(null, "viewBox")?.split(' ', ',')?.mapNotNull { it.toFloatOrNull() }
                    box = if (view?.size == 4) RectF(view[0], view[1], view[0] + view[2], view[1] + view[3]) else RectF(0f, 0f, number("width") ?: 24f, number("height") ?: 24f)
                }
                "path" -> xml.getAttributeValue(null, "d")?.let { path.addPath(PathParser().parsePathString(it).toPath().asAndroidPath()) }
                "circle" -> path.addCircle(number("cx") ?: 0f, number("cy") ?: 0f, number("r") ?: 0f, Path.Direction.CW)
                "ellipse" -> {
                    val x = number("cx") ?: 0f
                    val y = number("cy") ?: 0f
                    val rx = number("rx") ?: 0f
                    val ry = number("ry") ?: 0f
                    path.addOval(x - rx, y - ry, x + rx, y + ry, Path.Direction.CW)
                }
                "rect" -> { val x = number("x") ?: 0f; val y = number("y") ?: 0f; path.addRect(
                    x, y, x + (number("width") ?: 0f), y + (number("height") ?: 0f), Path.Direction.CW,
                ) }
                "polygon" -> xml.getAttributeValue(null, "points")?.split(' ', ',')?.mapNotNull { it.toFloatOrNull() }?.chunked(2)?.filter { it.size == 2 }
                    ?.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }?.also { path.close() }
            }
        }
    } catch (_: XmlPullParserException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    val b = box?.takeIf { it.width() > 0 && it.height() > 0 } ?: return null
    if (path.isEmpty) return null
    val scale = 2 / maxOf(b.width(), b.height())
    path.transform(Matrix().apply { setTranslate(-b.centerX(), -b.centerY()); postScale(scale, scale) })
    return path
}
