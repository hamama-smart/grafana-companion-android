package io.github.yogevm15.grafana.dashboard.panels.geomap

import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import org.json.JSONObject
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BaseMapsTest {
    private fun base(options: String, settings: MapSettings = MapSettings()) =
        baseMap(JSONObject(options), settings, MapLook(false, "en") { error("only asked for when painted") }, Interpolator.None)

    @Test fun `maps on a server of one's own aren't replaced by those of others`() {
        val own = """{"type":"protomaps","config":{"url":"https://maps.example.com/world.pmtiles"}}"""
        assertNull(base(own))
        assertNull(base("""{"type":"protomaps","config":{"url":"/public/world.pmtiles"}}"""))
        assertNull(base("""{"type":"default"}""", MapSettings(JSONObject(own))))
    }

    @Test fun `other maps are pictures from their servers`() {
        assertTrue(base("""{"type":"osm-standard"}""") is PictureTiles)
        assertTrue(base("""{"type":"esri-xyz","config":{"server":"topo"}}""") is PictureTiles)
    }
}
