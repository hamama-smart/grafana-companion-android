package io.github.yogevm15.grafana.dashboard.panels.geomap

import android.graphics.Path
import java.util.EnumMap

// Reads vector tiles (Mapbox's format, version 2) with the layers of the "Shortbread" schema, as OpenStreetMap serves them.

/** What is drawn alike on the map. In the order it's painted. */
internal enum class Ground { GREEN, WATER, RIVER, BUILDING, RAIL, PATH, STREET, ROAD, MAIN_ROAD, MOTORWAY, STATE_BORDER, BORDER }

/** Something with a name. At [x] and [y] on the tile, from 0 to [TileMap.SIZE]. Lower [rank]s matter more. */
internal class PlaceName(
    val text: String, val kind: Kind, val rank: Double, val x: Float, val y: Float, /** Of a street, in degrees. */ val angle: Float = 0f,
    /** How long the straight part of the street is. */ val length: Float = 0f,
) {
    enum class Kind { COUNTRY, STATE, CAPITAL, CITY, TOWN, QUARTER, STREET }
}

/** One tile, ready to paint at any size. */
internal class TileMap(val ground: Map<Ground, Path>, val names: List<PlaceName>, /** About how much memory it takes. */ val bytes: Int) {
    companion object {
        const val SIZE = 4096f

        /** [language] is that of the names, such as "he". Throws when the bytes aren't a tile. */
        fun read(bytes: ByteArray, language: String): TileMap {
            val ground = EnumMap<Ground, Path>(Ground::class.java)
            val names = ArrayList<PlaceName>()
            val tile = Proto(bytes)
            while (tile.next()) if (tile.field == 3) readLayer(Proto(bytes, tile.start, tile.end), ground, names, language)
            return TileMap(ground, names, bytes.size * 3)
        }
    }
}

private val GREENS = setOf(
    "forest", "park", "grass", "meadow", "wood", "nature_reserve", "scrub", "heath", "golf_course", "garden", "village_green",
    "recreation_ground", "cemetery", "orchard", "vineyard", "national_park", "grassland",
)

private fun roadOf(tags: Map<String, Any>): Ground? = when (tags["kind"]) {
    "motorway" -> Ground.MOTORWAY
    "trunk", "primary" -> Ground.MAIN_ROAD
    "secondary", "tertiary" -> Ground.ROAD
    "residential", "unclassified", "living_street", "busway" -> Ground.STREET
    "service", "track", "pedestrian", "footway", "path", "cycleway", "steps", "bridleway" -> Ground.PATH
    "rail", "light_rail", "narrow_gauge" -> Ground.RAIL.takeIf { tags["tunnel"] != 1L }
    else -> null
}

private fun readLayer(layer: Proto, ground: MutableMap<Ground, Path>, names: MutableList<PlaceName>, language: String) {
    var name = ""
    var size = TileMap.SIZE
    val keys = ArrayList<String>()
    val values = ArrayList<Any>()
    val features = ArrayList<Proto>()
    // Names and values can come after the features that use them.
    while (layer.next()) when (layer.field) {
        1 -> name = layer.text()
        2 -> features += layer.inner()
        3 -> keys += layer.text()
        4 -> values += readValue(layer.inner())
        5 -> size = layer.number.toFloat().coerceAtLeast(1f)
    }
    val scale = TileMap.SIZE / size
    val isPlaces = name == "place_labels" || name == "boundary_labels" || name == "street_labels"
    if (!isPlaces && name !in setOf("ocean", "water_polygons", "water_lines", "land", "sites", "buildings", "streets", "boundaries")) return
    val pen = Pen(scale)
    for (feature in features) {
        val tags = HashMap<String, Any>()
        var geometry: Proto? = null
        while (feature.next()) when (feature.field) {
            2 -> {
                val all = feature.inner()
                while (all.at < all.end) {
                    val key = all.varint().toInt()
                    if (all.at >= all.end) break
                    val value = all.varint().toInt()
                    if (key in keys.indices && value in values.indices) tags[keys[key]] = values[value]
                }
            }
            4 -> geometry = feature.inner()
        }
        geometry ?: continue
        if (isPlaces) {
            placeName(name, tags, geometry, pen, language)?.let(names::add)
            continue
        }
        val kind = when (name) {
            "ocean", "water_polygons" -> if (tags["kind"] == "glacier") null else Ground.WATER
            "water_lines" -> Ground.RIVER.takeIf { tags["tunnel"] != 1L }
            "land", "sites" -> Ground.GREEN.takeIf { tags["kind"] in GREENS }
            "buildings" -> Ground.BUILDING
            "streets" -> roadOf(tags)
            else -> if (tags["maritime"] == 1L) null else when (tags["admin_level"]) { 2L -> Ground.BORDER; 4L -> Ground.STATE_BORDER; else -> null }
        } ?: continue
        pen.draw(geometry, ground.getOrPut(kind) { Path() })
    }
}

private fun readValue(value: Proto): Any {
    var result: Any = ""
    while (value.next()) result = when (value.field) {
        1 -> value.text()
        2 -> Float.fromBits(value.number.toInt()).toDouble()
        3 -> Double.fromBits(value.number)
        6 -> (value.number ushr 1) xor -(value.number and 1)
        else -> value.number
    }
    return result
}

private fun placeName(layer: String, tags: Map<String, Any>, geometry: Proto, pen: Pen, language: String): PlaceName? {
    val text = (tags["name_$language"] ?: tags["name_en"].takeIf { layer != "street_labels" } ?: tags["name"]) as? String ?: return null
    if (text.isEmpty() || text.length > 60) return null
    val points = pen.points(geometry)
    if (points.size < 2) return null
    val area = (tags["way_area"] as? Number)?.toDouble() ?: 0.0
    val people = (tags["population"] as? Number)?.toDouble() ?: 0.0
    fun at(kind: PlaceName.Kind, rank: Double) = PlaceName(text, kind, rank, points[0], points[1])
    if (layer == "boundary_labels") return when (tags["admin_level"]) {
        2L -> at(PlaceName.Kind.COUNTRY, 1 / (1 + area))
        4L -> at(PlaceName.Kind.STATE, 6 + 1 / (1 + area))
        else -> null
    }
    if (layer == "street_labels") {
        if (points.size < 4 || roadOf(tags).let { it == null || it == Ground.RAIL || it == Ground.PATH }) return null
        return straightest(points)?.let { (x, y, angle, length) -> PlaceName(
            text, PlaceName.Kind.STREET, 20 - length / TileMap.SIZE.toDouble(), x, y, angle, length,
        ) }
    }
    val fewer = 1 / (1 + people)
    return when (tags["kind"]) {
        "capital" -> at(PlaceName.Kind.CAPITAL, 2 + fewer)
        "state_capital" -> at(PlaceName.Kind.CITY, 3 + 1e4 * fewer)
        "city" -> at(PlaceName.Kind.CITY, 3 + 1e4 * fewer)
        "town" -> at(PlaceName.Kind.TOWN, 7 + fewer)
        "village" -> at(PlaceName.Kind.TOWN, 9 + fewer)
        "suburb", "quarter", "neighbourhood" -> at(PlaceName.Kind.QUARTER, 11 + fewer)
        else -> null
    }
}

/** The longest part of a line that is about straight: its middle, direction and length. */
private fun straightest(p: FloatArray): List<Float>? {
    var best = 0f
    var result: List<Float>? = null
    var from = 0
    fun angle(a: Int, b: Int) = kotlin.math.atan2(p[b + 1] - p[a + 1], p[b] - p[a])
    for (i in 2 until p.size step 2) {
        val turn = if (from == i - 2) 0f else kotlin.math.abs(angle(from, i) - angle(i - 2, i))
        if (turn > 0.12f && turn < 6.1f) from = i - 2
        val length = kotlin.math.hypot(p[i] - p[from], p[i + 1] - p[from + 1])
        if (length > best) {
            best = length
            var degrees = Math.toDegrees(angle(from, i).toDouble()).toFloat()
            if (degrees > 90) degrees -= 180 else if (degrees < -90) degrees += 180
            result = listOf((p[from] + p[i]) / 2, (p[from + 1] + p[i + 1]) / 2, degrees, length)
        }
    }
    return result
}

/** Follows the drawing commands of a tile. */
private class Pen(private val scale: Float) {
    private inline fun follow(commands: Proto, move: (Float, Float) -> Unit, line: (Float, Float) -> Unit, close: () -> Unit) {
        var x = 0
        var y = 0
        while (commands.at < commands.end) {
            val command = commands.varint().toInt()
            when (val id = command and 7) {
                1, 2 -> for (i in 0 until (command ushr 3)) {
                    if (commands.at >= commands.end) return
                    x += commands.zigzag()
                    y += commands.zigzag()
                    if (id == 1) move(x * scale, y * scale) else line(x * scale, y * scale)
                }
                7 -> close()
                else -> return
            }
        }
    }

    fun draw(commands: Proto, path: Path) = follow(commands, path::moveTo, path::lineTo, path::close)

    fun points(commands: Proto): FloatArray {
        val all = ArrayList<Float>()
        follow(commands, { x, y -> all += x; all += y }, { x, y -> all += x; all += y }, {})
        return all.toFloatArray()
    }
}

/** A message in the format of protocol buffers. [next] steps to a field, which is then in [number], or from [start] to [end]. */
private class Proto(private val bytes: ByteArray, var at: Int = 0, val until: Int = bytes.size) {
    var field = 0
        private set
    var number = 0L
        private set
    var start = at
        private set
    var end = until
        private set

    fun next(): Boolean {
        if (at >= until) return false
        val tag = varint().toInt()
        field = tag ushr 3
        when (tag and 7) {
            0 -> number = varint()
            1 -> number = fixed(8)
            5 -> number = fixed(4)
            2 -> {
                val size = varint().toInt()
                require(size >= 0 && size <= until - at)
                start = at
                end = at + size
                at = end
            }
            else -> throw IllegalArgumentException("Not a tile")
        }
        return true
    }

    fun inner() = Proto(bytes, start, end)
    fun text() = String(bytes, start, end - start, Charsets.UTF_8)

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(at < bytes.size && shift < 64)
            val b = bytes[at++].toInt()
            result = result or ((b and 127).toLong() shl shift)
            if (b >= 0) return result
            shift += 7
        }
    }

    fun zigzag(): Int = varint().toInt().let { (it ushr 1) xor -(it and 1) }

    private fun fixed(count: Int): Long {
        require(at + count <= bytes.size)
        var result = 0L
        for (i in 0 until count) result = result or ((bytes[at++].toLong() and 255) shl (8 * i))
        return result
    }
}
