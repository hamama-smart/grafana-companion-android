package io.github.yogevm15.grafana.dashboard.geo

import io.github.yogevm15.grafana.dashboard.field.fieldName
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

/** How to find out where the rows of a frame are: `location` of a layer, `source` of a transformation. */
class Location(
    /** auto, coords, geohash or lookup. */
    val mode: String = "auto",
    val latitude: String? = null, val longitude: String? = null, val geohash: String? = null, val lookup: String? = null,
    private val gazetteerPath: String? = null,
) {
    /** Which gazetteer it takes to find places in [frames]; null when none does. */
    fun gazetteer(frames: List<Frame>): String? =
        if (mode == "lookup" || mode == "auto" && frames.any { finder(it) == null && byName(it, "lookup") != null }) gazetteerPath ?: COUNTRIES else null

    /** The places of the rows, null for those without one. Null when nothing in [frame] says where they are. */
    fun places(frame: Frame, gazetteer: Gazetteer?): List<Shape?>? {
        val find = finder(frame) ?: lookupField(frame)?.let { f -> { i: Int -> gazetteer?.place(f.values.getOrNull(i)) } } ?: return null
        return List(frame.rows, find)
    }

    private fun lookupField(frame: Frame): Field? = when (mode) {
        "lookup" -> if (lookup != null) named(frame, lookup) else frame.fields.firstOrNull { it.type == FieldType.STRING }
        "auto" -> byName(frame, "lookup")
        else -> null
    }

    private fun coords(frame: Frame): Pair<Field, Field>? {
        val lat = if (mode == "auto") byName(frame, "latitude", "lat") else if (mode == "coords") named(frame, latitude) else null
        val lon = if (mode == "auto") byName(frame, "longitude", "lon", "lng") else if (mode == "coords") named(frame, longitude) else null
        return if (lat == null || lon == null) null else lat to lon
    }

    private fun hashField(frame: Frame): Field? = if (mode == "auto") byName(frame, "geohash") else if (mode == "geohash") named(frame, geohash) else null

    private fun finder(frame: Frame): ((Int) -> Shape?)? {
        if (mode == "auto") frame.fields.firstOrNull(::isGeo)?.let { f -> return { f.values.getOrNull(it) as? Shape } }
        coords(frame)?.let { (lat, lon) ->
            val y = degrees(lat)
            val x = degrees(lon)
            return { i -> Shape.point(x.getOrElse(i) { Double.NaN }, y.getOrElse(i) { Double.NaN }) }
        }
        return hashField(frame)?.let { f -> { i -> f.values.getOrNull(i)?.let { decodeGeohash(textOf(it)) } } }
    }

    companion object {
        fun of(json: JSONObject?): Location = if (json == null) Location() else Location(
            json.text("mode") ?: "auto", json.text("latitude"), json.text("longitude"), json.text("geohash"), json.text("lookup"),
            json.text("gazetteer"),
        )

        internal fun isGeo(field: Field): Boolean = field.type == FieldType.OTHER && field.values.firstOrNull { it != null } is Shape

        private fun named(frame: Frame, name: String?): Field? =
            name?.let { n -> frame.fields.firstOrNull { it.name == n } ?: frame.fields.firstOrNull { fieldName(it, frame, listOf(frame)) == n } }

        private fun byName(frame: Frame, vararg names: String): Field? =
            frame.fields.firstOrNull { it.name.lowercase() in names || fieldName(it, frame, listOf(frame)) in names }

        /** Labels turned into columns are texts. */
        private fun degrees(field: Field): DoubleArray =
            if (field.type == FieldType.STRING) DoubleArray(field.size) { textOf(field.values[it]).trim().toDoubleOrNull() ?: Double.NaN } else field.numbers
    }
}
