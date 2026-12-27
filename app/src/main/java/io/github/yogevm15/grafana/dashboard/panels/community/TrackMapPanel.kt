package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.category.Note
import io.github.yogevm15.grafana.dashboard.panels.geomap.GeomapPanel
import org.json.JSONArray
import org.json.JSONObject

/** Where something went, on the app's map. The first numbers are latitudes and the second ones longitudes, whatever they're called. */
@Composable
fun TrackMapPanel(props: PanelProps, modifier: Modifier = Modifier) {
    val map = remember(props) {
        val track = trackOf(props.frames) ?: return@remember null
        val panel = Panel(props.panel.key, props.panel.id, "geomap", props.panel.title, options = mapOptions(props.panel.options), fieldConfig = props.panel.fieldConfig)
        props.with(panel, listOf(track))
    } ?: return Note(stringResource(R.string.dash_community_track_missing), modifier)
    GeomapPanel(map, modifier)
}

/** The same place on the screen with another panel and data. */
internal fun PanelProps.with(panel: Panel, frames: List<Frame>): PanelProps = PanelProps(
    id, panel, processFields(frames, panel.fieldConfig, FieldEnv(isDark, zone, interpolator, window.from, window.to, panel.type)), window, zone, isDark, interpolator,
    annotations, cursor, isExpanded, host,
)

/** Points where both are known, by time. Zero and zero is what trackers send before they know. */
internal fun trackOf(frames: List<DisplayFrame>): Frame? {
    fun numbers(f: DisplayFrame) = f.frame.fields.filter { it.type == FieldType.NUMBER }
    class Point(val time: Long, val lat: Double, val lon: Double)

    val points = if (frames.size == 1) {
        val time = frames[0].frame.time ?: return null
        val (lat, lon) = numbers(frames[0]).takeIf { it.size >= 2 } ?: return null
        time.times.indices.map { Point(time.times[it], lat.numbers[it], lon.numbers[it]) }
    } else {
        if (frames.size < 2) return null
        val lat = numbers(frames[0]).firstOrNull() ?: return null
        val lon = numbers(frames[1]).firstOrNull() ?: return null
        val at = frames[0].frame.time?.times ?: return null
        val others = frames[1].frame.time?.times ?: return null
        val byTime = HashMap<Long, Double>(others.size * 2)
        others.forEachIndexed { i, t -> byTime[t] = lon.numbers[i] }
        at.indices.mapNotNull { i -> byTime[at[i]]?.let { Point(at[i], lat.numbers[i], it) } }
    }.filter { !it.lat.isNaN() && !it.lon.isNaN() && (it.lat != 0.0 || it.lon != 0.0) }
    if (points.isEmpty()) return null
    return Frame(
        fields = listOf(
            Field("Time", FieldType.TIME, points.map { it.time }), Field("latitude", FieldType.NUMBER, points.map { it.lat }), Field("longitude", FieldType.NUMBER, points.map { it.lon }),
        ),
    )
}

private fun mapOptions(old: JSONObject): JSONObject {
    val location = JSONObject().put("mode", "coords").put("latitude", "latitude").put("longitude", "longitude")
    val style = JSONObject().put("color", JSONObject().put("fixed", old.text("lineColor") ?: "red")).put("size", JSONObject().put("fixed", 3).put("min", 2).put("max", 15)).put("opacity", 1).put("lineWidth", 3)
    val route = JSONObject().put("type", "route").put("name", "").put("location", location).put("config", JSONObject().put("style", style).put("arrow", 0))
    return JSONObject().put("view", JSONObject().put("id", "fit").put("allLayers", true)).put("controls", JSONObject().put("showZoom", true)).put("basemap", JSONObject().put("type", "default"))
        .put("layers", JSONArray().put(route)).put("tooltip", JSONObject().put("mode", "details"))
}
