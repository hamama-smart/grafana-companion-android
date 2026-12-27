package io.github.yogevm15.grafana.dashboard.geo

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.json.JSONArray
import org.json.JSONObject

// Places are kept as they are drawn: on a square world map in Web Mercator, from 0 to 1 to the right and down.

/** Where the square map ends: further north and south it would go on forever. */
internal const val MAX_LATITUDE = 85.05112878

internal fun worldX(lon: Double): Double = (lon + 180) / 360

internal fun worldY(lat: Double): Double {
    val phi = lat.coerceIn(-MAX_LATITUDE, MAX_LATITUDE) * PI / 180
    return 0.5 - ln(tan(PI / 4 + phi / 2)) / (2 * PI)
}

internal fun lonOf(x: Double): Double = x * 360 - 180
internal fun latOf(y: Double): Double = (2 * atan(exp((0.5 - y) * 2 * PI)) - PI / 2) * 180 / PI

/** In m, between two places on the world map. */
internal fun distance(x1: Double, y1: Double, x2: Double, y2: Double): Double {
    val a = latOf(y1) * PI / 180
    val b = latOf(y2) * PI / 180
    val h = sin((b - a) / 2).let { it * it } + cos(a) * cos(b) * sin((x2 - x1) * PI).let { it * it }
    return 2 * EARTH_RADIUS * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

private const val EARTH_RADIUS = 6371008.8

enum class ShapeKind { POINTS, LINES, POLYGON }

/** A place or an area. [parts] are its points, lines or rings, each as x and y after each other. Holes are rings, too. */
class Shape(val kind: ShapeKind, val parts: List<DoubleArray>) {
    val bounds: Bounds by lazy(LazyThreadSafetyMode.PUBLICATION) { Bounds().also { b -> parts.forEach { p -> for (i in 0 until p.size - 1 step 2) b.add(p[i], p[i + 1]) } } }

    val isPoint: Boolean get() = kind == ShapeKind.POINTS && parts.size == 1 && parts[0].size == 2

    /** Its only point, or the middle of all of it. */
    val centerX: Double get() = if (isPoint) parts[0][0] else (bounds.left + bounds.right) / 2
    val centerY: Double get() = if (isPoint) parts[0][1] else (bounds.top + bounds.bottom) / 2

    /** In m, along all lines. */
    val length: Double get() = if (kind == ShapeKind.POINTS) 0.0 else parts.sumOf { p -> (2 until p.size - 1 step 2).sumOf { distance(p[it - 2], p[it - 1], p[it], p[it + 1]) } }

    /** In m². */
    val area: Double get() = if (kind != ShapeKind.POLYGON) 0.0 else kotlin.math.abs(parts.sumOf(::ringArea))

    /** Shows up in tables. */
    override fun toString(): String {
        fun text(p: DoubleArray) = (0 until p.size - 1 step 2).joinToString(", ") { "%.4f %.4f".format(java.util.Locale.ROOT, lonOf(p[it]), latOf(p[it + 1])) }
        return when (kind) {
            ShapeKind.POINTS -> "POINT(${parts.joinToString(transform = ::text)})"
            ShapeKind.LINES -> "LINESTRING(${parts.joinToString("), (", transform = ::text)})"
            ShapeKind.POLYGON -> "POLYGON((${parts.joinToString("), (", transform = ::text)}))"
        }
    }

    companion object {
        /** Null for places that aren't on earth. */
        fun point(lon: Double, lat: Double): Shape? =
            if (!lon.isFinite() || !lat.isFinite() || lat < -90 || lat > 90) null else Shape(ShapeKind.POINTS, listOf(doubleArrayOf(worldX(lon), worldY(lat))))
    }
}

/** Signed by which way round the ring goes, so that holes, which go the other way, are taken off. */
private fun ringArea(p: DoubleArray): Double {
    var sum = 0.0
    for (i in 0 until p.size - 3 step 2) {
        val lon = (p[i + 2] - p[i]) * 2 * PI
        sum += lon * (2 + sin(latOf(p[i + 1]) * PI / 180) + sin(latOf(p[i + 3]) * PI / 180))
    }
    return sum * EARTH_RADIUS * EARTH_RADIUS / 2
}

/** The part of the world that things take up. Starts empty. */
class Bounds(
    var left: Double = Double.MAX_VALUE, var top: Double = Double.MAX_VALUE, var right: Double = -Double.MAX_VALUE,
    var bottom: Double = -Double.MAX_VALUE,
) {
    val isEmpty: Boolean get() = left > right

    fun add(x: Double, y: Double) {
        if (x.isNaN() || y.isNaN()) return
        left = minOf(left, x)
        right = maxOf(right, x)
        top = minOf(top, y)
        bottom = maxOf(bottom, y)
    }

    fun add(other: Bounds) {
        if (other.isEmpty) return
        add(other.left, other.top)
        add(other.right, other.bottom)
    }
}

/** Something on a map from a GeoJSON file, with what's known about it. */
class Feature(val id: String?, val shapes: List<Shape>, val properties: Map<String, Any?>)

/** The features of a GeoJSON object of any kind. What can't be read is left out. */
fun parseGeoJson(json: JSONObject): List<Feature> = when (json.optString("type")) {
    "FeatureCollection" -> json.arr("features")?.objects().orEmpty().flatMap(::parseGeoJson)
    "Feature" -> {
        val properties = json.obj("properties")
        listOf(
            Feature(
                json.opt("id")?.takeIf { it != JSONObject.NULL }?.toString(), json.obj("geometry")?.let(::parseGeometry).orEmpty(),
                properties?.keys()?.asSequence()?.associateWith { k -> properties.opt(k).takeIf { it != JSONObject.NULL } }.orEmpty(),
            ),
        )
    }
    else -> parseGeometry(json).takeIf { it.isNotEmpty() }?.let { listOf(Feature(null, it, emptyMap())) }.orEmpty()
}

fun parseGeometry(json: JSONObject): List<Shape> {
    val at = json.arr("coordinates")
    fun lines(all: JSONArray?) = (0 until (all?.length() ?: 0)).mapNotNull { positions(all?.optJSONArray(it)) }
    fun shape(kind: ShapeKind, parts: List<DoubleArray>) = if (parts.isEmpty()) emptyList() else listOf(Shape(kind, parts))
    return when (json.optString("type")) {
        "Point" -> listOfNotNull(at?.let { Shape.point(it.optDouble(0), it.optDouble(1)) })
        "MultiPoint" -> shape(ShapeKind.POINTS, listOfNotNull(positions(at)))
        "LineString" -> shape(ShapeKind.LINES, listOfNotNull(positions(at)))
        "MultiLineString" -> shape(ShapeKind.LINES, lines(at))
        "Polygon" -> shape(ShapeKind.POLYGON, lines(at))
        "MultiPolygon" -> shape(ShapeKind.POLYGON, (0 until (at?.length() ?: 0)).flatMap { lines(at?.optJSONArray(it)) })
        "GeometryCollection" -> json.arr("geometries")?.objects().orEmpty().flatMap(::parseGeometry)
        else -> emptyList()
    }
}

private fun positions(all: JSONArray?): DoubleArray? {
    if (all == null || all.length() == 0) return null
    val result = DoubleArray(all.length() * 2)
    for (i in 0 until all.length()) {
        val p = all.optJSONArray(i) ?: return null
        result[i * 2] = worldX(p.optDouble(0))
        result[i * 2 + 1] = worldY(p.optDouble(1))
    }
    return result.takeIf { r -> r.all { it.isFinite() } }
}

/** The middle of the box a geohash stands for. */
fun decodeGeohash(hash: String): Shape? {
    if (hash.isEmpty()) return null
    val lon = doubleArrayOf(-180.0, 180.0)
    val lat = doubleArrayOf(-90.0, 90.0)
    var isLon = true
    for (c in hash) {
        val n = "0123456789bcdefghjkmnpqrstuvwxyz".indexOf(c.lowercaseChar())
        if (n < 0) return null
        for (bit in 4 downTo 0) {
            val range = if (isLon) lon else lat
            range[if (n shr bit and 1 == 1) 0 else 1] = (range[0] + range[1]) / 2
            isLon = !isLon
        }
    }
    return Shape.point((lon[0] + lon[1]) / 2, (lat[0] + lat[1]) / 2)
}

/** The direction from one place to the next in degrees, 0 to 360, as Grafana works it out: on a flat map of longitudes and latitudes. */
internal fun heading(from: Shape, to: Shape): Double {
    val degrees = atan2(lonOf(to.centerX) - lonOf(from.centerX), latOf(to.centerY) - latOf(from.centerY)) * 180 / PI
    return if (degrees < 0) degrees + 360 else degrees
}
