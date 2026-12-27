package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.field.fieldMatcher
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.geo.COUNTRIES
import io.github.yogevm15.grafana.dashboard.geo.Gazetteer
import io.github.yogevm15.grafana.dashboard.geo.Location
import io.github.yogevm15.grafana.dashboard.geo.Shape
import io.github.yogevm15.grafana.dashboard.geo.ShapeKind
import io.github.yogevm15.grafana.dashboard.geo.heading
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.Matcher
import io.github.yogevm15.grafana.dashboard.model.Transformation
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

/** Lists of places that [transformations] look something up in. They have to be loaded before, for transformations don't wait. */
fun gazetteersFor(transformations: List<Transformation>): Set<String> = transformations.filter { !it.isDisabled }.flatMapTo(LinkedHashSet()) { t ->
    when (t.id) {
        "fieldLookup" -> listOf(t.options.text("gazetteer") ?: COUNTRIES)
        "spatial" -> listOfNotNull(t.options.obj("source"), t.options.obj("modify")?.obj("target")).filter { it.text("mode") == "lookup" }.map { it.text("gazetteer") ?: COUNTRIES }
        else -> emptyList()
    }
}

private fun TransformRun.gazetteer(path: String?): Gazetteer =
    requireNotNull(env.gazetteers[path ?: COUNTRIES]) { "There's no list of places at ${path ?: COUNTRIES}" }

/** Adds what a gazetteer knows about the place named in a field. */
internal fun TransformRun.fieldLookup(data: List<Frame>, options: JSONObject): List<Frame> {
    val wanted = options.text("lookupField") ?: return data
    val gazetteer = gazetteer(options.text("gazetteer"))
    val matcher = fieldMatcher(Matcher("byName", wanted), ::name)
    return data.map { frame ->
        frame.copy(fields = frame.fields.flatMap { field ->
            if (!matcher(field, frame, data)) return@flatMap listOf(field)
            val rows = IntArray(frame.rows) { gazetteer.find(field.values.getOrNull(it)) }
            listOf(field) + gazetteer.frame.fields.map { f -> f.copy(values = rows.map { f.values.getOrNull(it) }) }
        })
    }
}

/** Turns coordinates, geohashes or names into places, and draws lines through them or measures them. */
internal fun TransformRun.spatial(data: List<Frame>, options: JSONObject): List<Frame> {
    val action = options.text("action") ?: "prepare"
    val modify = options.obj("modify")
    return data.map { frame ->
        val places = places(frame, options.obj("source")) ?: return@map frame
        val isDerived = frame.fields.none(Location::isGeo)
        val place = Field(if (options.obj("source")?.text("mode") == "lookup") "Geometry" else "Point", FieldType.OTHER, places, config = HIDDEN)
        val all = if (isDerived) listOf(place) + frame.fields else frame.fields
        when (action) {
            "calculate" -> frame.copy(fields = all + measure(places, options.obj("calculate")))
            "modify" -> when (modify?.text("op")) {
                "asLine" -> frame.copy(fields = listOf(Field("Line", FieldType.OTHER, listOf(line(places.filterNotNull())))))
                "lineBuilder" -> {
                    val ends = places(frame, modify.obj("target")) ?: return@map frame
                    val lines = places.mapIndexed { i, from -> ends[i]?.let { to -> from?.let { line(listOf(it, to)) } } }
                    frame.copy(fields = listOf(Field("Line", FieldType.OTHER, lines, config = HIDDEN)) + frame.fields.filterNot(Location::isGeo))
                }
                else -> frame
            }
            else -> if (isDerived) frame.copy(fields = all) else frame
        }
    }
}

private fun TransformRun.places(frame: Frame, source: JSONObject?): List<Shape?>? {
    val location = Location.of(source)
    return location.places(frame, if (location.mode == "lookup") gazetteer(source?.text("gazetteer")) else null)
}

private fun line(places: List<Shape>) =
    Shape(ShapeKind.LINES, listOf(DoubleArray(places.size * 2) { if (it % 2 == 0) places[it / 2].centerX else places[it / 2].centerY }))

private fun measure(places: List<Shape?>, options: JSONObject?): Field {
    val what = options?.text("calc") ?: "heading"
    val name = options?.text("field") ?: what
    return when (what) {
        "distance" -> Field(name, FieldType.NUMBER, places.map { it?.length }, config = FieldConfig(unit = "lengthm"))
        "area" -> Field(name, FieldType.NUMBER, places.map { it?.area }, config = FieldConfig(unit = "areaM2"))
        // The last one keeps going where the one before it went.
        else -> Field(name, FieldType.NUMBER, places.indices.map { i ->
            val from = if (i < places.lastIndex) i else i - 1
            val a = places.getOrNull(from)
            val b = places.getOrNull(from + 1)
            if (a == null || b == null) null else heading(a, b)
        }, config = FieldConfig(unit = "degree"))
    }
}

/** Where something is can be seen on the map. */
private val HIDDEN = FieldConfig(custom = JSONObject().put("hideFrom", JSONObject().put("tooltip", true)))
