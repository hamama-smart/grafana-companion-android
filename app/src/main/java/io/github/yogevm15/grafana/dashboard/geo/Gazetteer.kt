package io.github.yogevm15.grafana.dashboard.geo

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.content.fetchOutside
import io.github.yogevm15.grafana.dashboard.panels.content.fullAddress
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

const val COUNTRIES = "public/gazetteer/countries.json"

/** Finds places by their names and codes. */
class Gazetteer(
    /** All that's known about the places, for the transformation that adds it to the data. */
    val frame: Frame,
    private val places: List<Shape?>,
    private val rows: Map<String, Int>,
) {
    /** The row of a place in [frame], or -1. */
    fun find(name: Any?): Int {
        val key = textOf(name)
        return rows[key] ?: rows[key.uppercase()] ?: -1
    }

    fun place(name: Any?): Shape? = places.getOrNull(find(name))
}

/** Reads a list of places as Grafana has them: its own old format, GeoJSON, or a table as JSON. Null when it's none of these. */
fun parseGazetteer(text: String): Gazetteer? = try {
    if (text.trimStart().startsWith("[")) parsePlaces(JSONArray(text).objects())
    else JSONObject(text).let { json -> if (json.has("features")) parseFeatures(parseGeoJson(json)) else parseTable(json) }
} catch (_: JSONException) {
    null
}

private fun parsePlaces(all: List<JSONObject>): Gazetteer {
    val rows = HashMap<String, Int>()
    all.forEachIndexed { i, p ->
        val keys = listOfNotNull(p.text("name"), p.text("key")) + p.arr("keys").let { k -> (0 until (k?.length() ?: 0)).map { k!!.optString(it) } }
        for (key in keys) { rows[key] = i; rows[key.uppercase()] = i }
    }
    val frame = Frame(
        fields = listOf(
            Field("id", FieldType.STRING, all.map { it.text("key") ?: it.arr("keys")?.optString(0) }),
            Field("name", FieldType.STRING, all.map { it.text("name") }),
            Field("lng", FieldType.NUMBER, all.map { it.opt("longitude").asDouble() }),
            Field("lat", FieldType.NUMBER, all.map { it.opt("latitude").asDouble() }),
        ),
    )
    val places = all.map { p -> Shape.point(p.opt("longitude").asDouble() ?: Double.NaN, p.opt("latitude").asDouble() ?: Double.NaN) }
    return Gazetteer(frame, places, rows)
}

private fun parseFeatures(all: List<Feature>): Gazetteer {
    val names = all.flatMapTo(LinkedHashSet()) { it.properties.keys }
    val fields = buildList {
        if (all.any { it.id != null }) add(Field(if ("id" in names) "_id" else "id", FieldType.STRING, all.map { it.id }))
        add(Field(if ("geo" in names) "geometry" else "geo", FieldType.OTHER, all.map { it.shapes.firstOrNull() }))
        for (name in names) column(name, all.map { it.properties[name] })?.let(::add)
    }
    return of(Frame(fields = fields), all.map { it.shapes.firstOrNull() })
}

private fun column(name: String, values: List<Any?>): Field? = when {
    values.all { it == null } -> null
    values.all { it == null || it is Number } -> Field(name, FieldType.NUMBER, values.map { (it as Number?)?.toDouble() })
    values.all { it == null || it is Boolean } -> Field(name, FieldType.BOOLEAN, values)
    else -> Field(name, FieldType.STRING, values.map { it?.let(::textOf) })
}

/** `{fields: [{name, values: […]}]}` */
private fun parseTable(json: JSONObject): Gazetteer? {
    val fields = json.arr("fields")?.objects()?.mapNotNull { f ->
        val values = f.arr("values") ?: return@mapNotNull null
        column(f.text("name").orEmpty(), (0 until values.length()).map { i -> values.opt(i).takeIf { it != JSONObject.NULL } })
    } ?: return null
    fun find(vararg names: String) = fields.firstOrNull { it.name.uppercase() in names }
    val hashes = find("GEOHASH")
    val lat = find("LAT", "LATITUDE")
    val lon = find("LON", "LNG", "LONG", "LONGITUDE")
    val frame = Frame(fields = fields)
    return of(
        frame,
        List(frame.rows) { i ->
            if (hashes != null) decodeGeohash(textOf(hashes.values.getOrNull(i)))
            else Shape.point(lon?.numbers?.getOrNull(i) ?: Double.NaN, lat?.numbers?.getOrNull(i) ?: Double.NaN)
        },
    )
}

private fun of(frame: Frame, places: List<Shape?>): Gazetteer {
    val isKey = { f: Field -> f.name.uppercase().let { it in KEYS || it.endsWith("_ID") || it.endsWith("_CODE") } }
    val keys = frame.fields.filter(isKey).ifEmpty { listOfNotNull(frame.fields.firstOrNull { it.type == FieldType.STRING }) }
    val rows = HashMap<String, Int>()
    for (field in keys) field.values.forEachIndexed { i, v -> if (v != null) textOf(v).let { rows[it.uppercase()] = i; rows[it] = i } }
    return Gazetteer(frame, places, rows)
}

private val KEYS = setOf("ID", "UID", "KEY", "CODE")

/** The ones that were already read, by address. They don't change while the app runs. */
private val known = ConcurrentHashMap<String, Gazetteer>()

/** Loads a gazetteer as named in a dashboard. Null when it can't be had. */
suspend fun loadGazetteer(path: String?, rest: GrafanaRest?): Gazetteer? {
    // Newer versions write the path of the web page's own build into the dashboard.
    val file = (path ?: COUNTRIES).let { p -> if ("gazetteer/" in p && !p.startsWith("http")) "public/gazetteer/" + p.substringAfterLast("gazetteer/") else p }
    val address = fullAddress(file, rest) ?: return null
    known[address]?.let { return it }
    return try {
        val text = fetchOutside(address, rest).decodeToString()
        withContext(Dispatchers.Default) { parseGazetteer(text) }?.also { known[address] = it }
    } catch (_: IOException) {
        null
    }
}
