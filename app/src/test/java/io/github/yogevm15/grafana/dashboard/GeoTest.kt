package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.geo.Location
import io.github.yogevm15.grafana.dashboard.geo.Shape
import io.github.yogevm15.grafana.dashboard.geo.ShapeKind
import io.github.yogevm15.grafana.dashboard.geo.decodeGeohash
import io.github.yogevm15.grafana.dashboard.geo.distance
import io.github.yogevm15.grafana.dashboard.geo.latOf
import io.github.yogevm15.grafana.dashboard.geo.lonOf
import io.github.yogevm15.grafana.dashboard.geo.parseGazetteer
import io.github.yogevm15.grafana.dashboard.geo.parseGeoJson
import io.github.yogevm15.grafana.dashboard.geo.worldX
import io.github.yogevm15.grafana.dashboard.geo.worldY
import io.github.yogevm15.grafana.dashboard.load.parseClassic
import io.github.yogevm15.grafana.dashboard.model.Transformation
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.geomap.Credit
import io.github.yogevm15.grafana.dashboard.panels.geomap.PictureTiles
import io.github.yogevm15.grafana.dashboard.panels.geomap.contains
import io.github.yogevm15.grafana.dashboard.panels.geomap.credits
import io.github.yogevm15.grafana.dashboard.panels.geomap.sunAt
import io.github.yogevm15.grafana.dashboard.transform.TransformEnv
import io.github.yogevm15.grafana.dashboard.transform.applyTransformations
import io.github.yogevm15.grafana.dashboard.transform.applyTransformationsSafely
import io.github.yogevm15.grafana.dashboard.transform.gazetteersFor
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding out where things are, and what transformations and old maps make of it. */
class GeoTest {
    private val towns = """[{"keys": ["AA", "AAA"], "latitude": 10, "longitude": 20, "name": "Aland"}, {"key": "BB", "latitude": -5.5, "longitude": -60, "name": "Bland"}]"""
    private val square = """{"type": "Feature", "id": "sq", "properties": {"name": "Square", "code": 7}, "geometry": {"type": "Polygon",
        "coordinates": [[[0, 0], [10, 0], [10, 10], [0, 10], [0, 0]], [[4, 4], [4, 6], [6, 6], [6, 4], [4, 4]]]}}"""

    private fun place(s: Shape?) = s?.let { "%.3f %.3f".format(lonOf(it.centerX), latOf(it.centerY)) }

    @Test fun coordinatesGoToTheMapAndBack() {
        assertEquals(0.5, worldX(0.0), 1e-9)
        assertEquals(0.5, worldY(0.0), 1e-9)
        assertEquals(0.0, worldY(90.0), 1e-6)
        assertEquals(1.0, worldY(-89.0), 1e-6)
        for (lat in listOf(-80.0, -33.3, 1.0, 60.5)) assertEquals(lat, latOf(worldY(lat)), 1e-9)
        // Paris to London.
        assertEquals(343_500.0, distance(worldX(2.3522), worldY(48.8566), worldX(-0.1276), worldY(51.5072)), 1000.0)
        assertNull(Shape.point(Double.NaN, 1.0))
        assertNull(Shape.point(1.0, 91.0))
    }

    @Test fun geohashes() {
        assertEquals("-5.603 42.605", place(decodeGeohash("ezs42")))
        assertNull(decodeGeohash(""))
        assertNull(decodeGeohash("a!"))
    }

    @Test fun gazetteersOfAllKinds() {
        val g = parseGazetteer(towns)!!
        assertEquals("20.000 10.000", place(g.place("AA")))
        assertEquals("20.000 10.000", place(g.place("aland")))
        assertEquals("-60.000 -5.500", place(g.place("BB")))
        assertNull(g.place("CC"))
        assertNull(g.place(null))
        assertEquals(listOf("id", "name", "lng", "lat"), g.frame.fields.map { it.name })
        val shapes = parseGazetteer("""{"type": "FeatureCollection", "features": [$square]}""")!!
        assertEquals(0, shapes.find("SQ"))
        assertEquals(ShapeKind.POLYGON, shapes.place("sq")!!.kind)
        val table = parseGazetteer("""{"fields": [{"name": "code", "values": ["x", "y"]}, {"name": "lat", "values": [1, 2]}, {"name": "lon", "values": [3, null]}]}""")!!
        assertEquals("3.000 1.000", place(table.place("X")))
        assertNull(table.place("y"))
        assertNull(parseGazetteer("<html>"))
        assertNull(parseGazetteer("{}"))
    }

    @Test fun shapesWithHoles() {
        val shape = parseGeoJson(JSONObject(square)).single().shapes.single()
        assertTrue(contains(shape, worldX(2.0), worldY(2.0)))
        assertFalse(contains(shape, worldX(5.0), worldY(5.0)))
        assertFalse(contains(shape, worldX(12.0), worldY(2.0)))
        assertEquals(1.18e12, shape.area, 0.04e12)
        assertTrue(shape.toString().startsWith("POLYGON((0.0000 0.0000, 10.0000"))
        assertTrue(parseGeoJson(JSONObject("""{"type": "Polygon", "coordinates": [["odd"]]}""")).isEmpty())
        assertTrue(parseGeoJson(JSONObject("""{"type": "Feature", "geometry": null}""")).single().shapes.isEmpty())
    }

    @Test fun placesInFrames() {
        val g = parseGazetteer(towns)
        fun places(mode: String, vararg fields: Field) = Location.of(JSONObject(mode)).places(Frame(fields = fields.toList()), g)?.map(::place)
        assertEquals(listOf("2.000 1.000", null), places("{}", numbers("Lat", 1, null), numbers("lng", 2, 3)))
        assertEquals(listOf("2.000 1.000"), places("{}", texts("latitude", "1"), texts("longitude", " 2")))
        assertEquals(listOf("-5.603 42.605"), places("{}", texts("geohash", "ezs42")))
        assertNull(places("{}", texts("where", "AA")))
        assertEquals(listOf("20.000 10.000", null), places("""{"mode": "lookup"}""", numbers("n", 1, 2), texts("where", "AA", "?")))
        assertEquals(listOf("20.000 10.000"), places("""{"mode": "lookup", "lookup": "b"}""", texts("a", "BB"), texts("b", "AA")))
        assertEquals(listOf("4.000 3.000"), places("""{"mode": "coords", "latitude": "a", "longitude": "b"}""", numbers("a", 3), numbers("b", 4)))
        assertNull(places("""{"mode": "coords"}""", numbers("lat", 3), numbers("lon", 4)))
        assertEquals("public/gazetteer/countries.json", Location(mode = "lookup").gazetteer(emptyList()))
        assertNull(Location().gazetteer(listOf(Frame(fields = listOf(numbers("lat", 1), numbers("lon", 1))))))
    }

    private fun run(id: String, options: String, vararg fields: Field): Frame {
        val steps = listOf(Transformation(id, JSONObject(options)))
        val env = TransformEnv(zone = UTC, gazetteers = gazetteersFor(steps).associateWith { parseGazetteer(towns)!! })
        return applyTransformations(listOf(Frame(fields = fields.toList())), steps, env).single()
    }

    @Test fun lookingUpFields() {
        val result = run("fieldLookup", """{"lookupField": "code", "gazetteer": "public/gazetteer/x.json"}""", texts("code", "BB", "?"), numbers("n", 1, 2))
        assertEquals(listOf("code", "id", "name", "lng", "lat", "n"), result.fields.map { it.name })
        assertEquals(listOf("Bland", null), result.fields[2].values)
        val steps = listOf(Transformation("fieldLookup", JSONObject("""{"lookupField": "code"}""")))
        assertEquals(setOf("public/gazetteer/countries.json"), gazetteersFor(steps))
        // Without the list, the data stays and the step is named as missing.
        val frames = listOf(Frame(fields = listOf(texts("code", "BB"))))
        assertEquals(frames to listOf("fieldLookup"), applyTransformationsSafely(frames, steps, TransformEnv()))
    }

    @Test fun spatialSteps() {
        val lat = numbers("lat", 0, 10, 10)
        val lon = numbers("lon", 0, 0, 10)
        val prepared = run("spatial", "{}", lat, lon)
        assertEquals(listOf("Point", "lat", "lon"), prepared.fields.map { it.name })
        assertEquals("POINT(0.0000 10.0000)", textOf(prepared.fields[0].values[1]))
        val headings = run("spatial", """{"action": "calculate", "calculate": {"calc": "heading"}}""", lat, lon).fields.last()
        assertEquals(listOf(0.0, 90.0, 90.0), headings.values.map { Math.round(it as Double).toDouble() })
        val line = run("spatial", """{"action": "modify", "modify": {"op": "asLine"}}""", lat, lon).fields.single().values.single() as Shape
        assertEquals(ShapeKind.LINES, line.kind)
        assertEquals(2_207_000.0, line.length, 10_000.0)
        val built = run(
            "spatial", """{"action": "modify", "source": {"mode": "coords", "latitude": "lat", "longitude": "lon"}, "modify": {"op": "lineBuilder", "target": {"mode": "lookup", "lookup": "to"}}}""",
            lat, lon, texts("to", "AA", "?", "BB"),
        )
        assertEquals("LINESTRING(0.0000 0.0000, 20.0000 10.0000)", textOf(built.fields[0].values[0]))
        assertNull(built.fields[0].values[1])
        assertEquals(listOf(FieldType.NUMBER), run("spatial", "{}", numbers("n", 1)).fields.map { it.type })
    }

    private fun worldmap(settings: String) = parseClassic("u", JSONObject("""{"panels": [{"id": 1, "type": "grafana-worldmap-panel", "title": "Old", $settings}]}""")).panels.values.single()

    @Test fun oldWorldmaps() {
        val byCountry = worldmap(""""locationData": "countries", "valueName": "total", "thresholds": "0,10", "colors": ["red", "orange", "green"], "circleMinSize": 2, "circleMaxSize": 30, "decimals": 0, "initialZoom": "4", "mapCenter": "Europe"""")
        assertEquals("geomap", byCountry.type)
        assertEquals("reduce", byCountry.transformations.single().id)
        val layer = byCountry.options.getJSONArray("layers").objects().single()
        assertEquals("lookup", layer.obj("location")?.text("mode"))
        assertEquals("Total", layer.obj("config")?.obj("style")?.obj("size")?.text("field"))
        assertEquals("30.0", layer.obj("config")?.obj("style")?.obj("size")?.text("max"))
        assertEquals("europe", byCountry.options.obj("view")?.text("id"))
        assertEquals(listOf("red", "orange", "green"), byCountry.fieldConfig.defaults.thresholds!!.steps.map { it.color })
        val byHash = worldmap(""""locationData": "geohash", "esGeoPoint": "spot", "esMetric": "Count"""")
        assertEquals("""geohash spot""", byHash.options.getJSONArray("layers").objects().single().obj("location")!!.let { "${it.text("mode")} ${it.text("geohash")}" })
        val byTable = worldmap(""""locationData": "table", "tableQueryOptions": {"queryType": "coordinates", "latitudeField": "a", "longitudeField": "b", "metricField": "m"}""")
        assertEquals("coords a b", byTable.options.getJSONArray("layers").objects().single().obj("location")!!.let { "${it.text("mode")} ${it.text("latitude")} ${it.text("longitude")}" })
    }

    @Test fun theSunAtMidsummer() {
        val (lon, lat) = sunAt(Instant.parse("2024-06-20T12:00:00Z").toEpochMilli())
        assertEquals(23.44, lat, 0.02)
        assertEquals(0.4, lon, 0.3)
        assertEquals(0.0, sunAt(Instant.parse("2024-03-20T03:06:00Z").toEpochMilli()).second, 0.02)
    }

    @Test fun addressesAndCreditsOfTiles() {
        val tiles = PictureTiles("https://{a-c}.example.com/{z}/{x}/{-y}{r}.png", emptyList(), isRetina = true)
        assertEquals("https://a.example.com/3/2/6@2x.png", tiles.address(3, 2, 1).toString())
        assertNull(PictureTiles("nowhere", emptyList()).address(1, 0, 0))
        assertEquals(listOf(Credit("©CARTO", "https://carto.com/"), Credit("OSM & co", null)), credits("""<a target=x href="https://carto.com/">©CARTO</a> <a href='javascript:x'>OSM &amp; <b>co</b></a>"""))
        assertEquals(listOf(Credit("Just me", null)), credits("Just  me"))
        assertTrue(credits("").isEmpty())
    }
}
