package io.github.yogevm15.grafana.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "w411dp-h891dp-xhdpi"
private const val TABLET = "w1280dp-h800dp-land-mdpi"

private const val TEMPERATURE = """"min":0,"max":100,"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"blue"},{"value":30,"color":"green"},{"value":60,"color":"orange"},{"value":85,"color":"red"}]}"""
private const val LOAD = """"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"green"},{"value":70,"color":"orange"},{"value":90,"color":"red"}]}"""

private const val MAPPED = """"mappings":[{"type":"value","options":{"1":{"text":"Healthy","color":"green","icon":"check-circle"}}}]"""

private fun defaults(json: String, unit: String = "percent") = """{"defaults":{"unit":"$unit",$json}}"""

private fun wave(seed: Int, count: Int = 90, base: Double = 60.0, swing: Double = 12.0): List<Double?> {
    val random = Random(seed)
    var drift = 0.0
    return List(count) { i -> drift = drift * 0.8 + random.nextDouble(-1.0, 1.0) * swing * 0.5; base + swing * sin(i / 14.0 + seed) + drift }
}

/** Ends at exactly [last]. */
private fun ending(last: Double, seed: Int = 1, swing: Double = 12.0): List<Double?> = wave(seed, base = last, swing = swing).dropLast(1) + last

/** As from a data source that names its series, so that the names are just these. */
private fun namedLines(vararg lines: Pair<String, List<Double?>>): List<Frame> = lines.map { (name, values) ->
    Frame(fields = listOf(times(values.size), Field("Value", FieldType.NUMBER, values, config = FieldConfig(displayNameFromDS = name))))
}

private fun several(vararg values: Double, names: List<String> = List(values.size) { "${'A' + it}-series" }): List<Frame> =
    namedLines(*values.mapIndexed { i, v -> names[i] to ending(v, i + 1) }.toTypedArray())

/** Draws stats, gauges and bar gauges in many shapes, for people to look at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class StatScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Card(val panel: Panel, val frames: List<Frame>, val height: Dp)

    private fun card(type: String, title: String, frames: List<Frame>, height: Int, options: String = "{}", fields: String = defaults(LOAD)) =
        Card(panel(type, options, fields, title), frames, height.dp)

    private fun draw(name: String, look: Look, vararg rows: List<Card>, isExpanded: Boolean = false) {
        rule.setContent {
            Themed(look) {
                Column(Modifier.background(MaterialTheme.colorScheme.surface).padding(8.dp), Arrangement.spacedBy(8.dp)) {
                    rows.forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { card ->
                                val type = PANEL_TYPES.getValue(card.panel.type)
                                Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Column(Modifier.height(card.height)) {
                                        if (card.panel.title.isNotBlank()) Text(
                                            card.panel.title, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp),
                                            style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        Box(Modifier.weight(1f).padding(if (type.isFullBleed) 0.dp else 12.dp)) {
                                            type.view(props(card.panel, card.frames, look.isDark, isExpanded), Modifier.fillMaxSize())
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        rule.save(name)
    }

    private fun smallStats(name: String, look: Look) = draw(
        name, look,
        listOf(
            card("stat", "CPU busy", namedLines("cpu" to ending(42.3)), 104),
            card("stat", "Memory", namedLines("mem" to ending(78.0, 2)), 104),
        ),
        listOf(
            card("stat", "Uptime", namedLines("up" to List(40) { 1_310_000.0 + it * 600 }), 104, fields = defaults("""$TEMPERATURE,"color":{"mode":"fixed","fixedColor":"blue"}""", "s")),
            card("stat", "Requests", namedLines("r" to ending(12840.0, 4, 900.0)), 104, """{"showPercentChange":true}""", defaults(""""color":{"mode":"palette-classic"}""", "reqps")),
        ),
        listOf(
            card("stat", "Errors", namedLines("e" to ending(94.2, 5)), 104, """{"colorMode":"background"}"""),
            card("stat", "Pods", namedLines("e" to ending(12.0, 6)), 104, """{"colorMode":"background_solid","graphMode":"none"}""", defaults(LOAD, "none")),
        ),
        listOf(
            card("stat", "Disk", namedLines("e" to ending(81.0, 5)), 104, """{"colorMode":"background","graphMode":"none","showPercentChange":true}"""),
            card("stat", "Centered", namedLines("e" to ending(1.94, 6, 0.2)), 104, """{"justifyMode":"center","colorMode":"none"}""", defaults(LOAD, "bytes")),
        ),
        listOf(
            card("stat", "Version", listOf(Frame(fields = listOf(texts("v", "13.4.0-pre.182")))), 104, """{"reduceOptions":{"fields":"/.*/"}}"""),
            card("stat", "Status", listOf(Frame(fields = listOf(texts("v", "Degraded: two of five replicas are not ready")))), 104, """{"reduceOptions":{"fields":"/.*/"}}"""),
        ),
        listOf(
            card("stat", "In and out", several(44.0, 82.5), 104, """{"colorMode":"value"}"""),
            card("stat", "Healthy", several(3.0, 1.0, names = listOf("up", "down")), 104, """{"colorMode":"background_solid","graphMode":"none"}""", defaults(TEMPERATURE, "none")),
        ),
        listOf(
            card("stat", "", namedLines("cpu" to ending(42.3)), 84),
            card("stat", "Only a name", namedLines("frontend-web-01" to ending(78.0, 2)), 104, """{"textMode":"name","graphMode":"none"}"""),
        ),
    )

    @Test fun smallStatsLight() = smallStats("stat-small-light", Look.LIGHT)
    @Test fun smallStatsDark() = smallStats("stat-small-dark", Look.DARK)
    @Test fun smallStatsBlueDark() = smallStats("stat-small-blue-dark", Look.BLUE_DARK)
    @Test @Config(qualifiers = "+iw-ldrtl") fun smallStatsHebrew() = smallStats("stat-small-hebrew", Look.BLUE_LIGHT)
    @Test fun smallStatsBigFont() { RuntimeEnvironment.setFontScale(1.6f); smallStats("stat-small-big-font", Look.LIGHT) }

    private val hosts = listOf("Backend-ops-01", "Backend-ops-02", "Backend-ops-03", "Backend-ops-04", "Frontend-web-01", "Frontend-web-02", "Frontend-web-03")

    private fun wideStats(name: String, look: Look) = draw(
        name, look,
        listOf(card("stat", "Load average", namedLines("load" to ending(22.8)), 150, """{"showPercentChange":true}""")),
        listOf(card("stat", "Auto grid", several(66.3, 36.7, 30.8, 29.1, 46.3, 8.22, 92.7), 220, """{"colorMode":"background","graphMode":"none","showPercentChange":true}""", defaults(TEMPERATURE, "areaM2"))),
        listOf(card("stat", "Value grid", several(66.3, 36.7, 30.8, 91.1), 190, "{}", defaults(TEMPERATURE, "celsius"))),
        listOf(card("stat", "Rows", several(47.5, 77.9, 41.0, 19.0, names = hosts.take(4)), 230, """{"orientation":"horizontal","showPercentChange":true}""", defaults(TEMPERATURE, "celsius"))),
    )

    @Test fun wideStatsLight() = wideStats("stat-wide-light", Look.LIGHT)
    @Test fun wideStatsDark() = wideStats("stat-wide-dark", Look.BLUE_DARK)
    @Test @Config(qualifiers = "+iw-ldrtl") fun wideStatsHebrew() = wideStats("stat-wide-hebrew", Look.DARK)

    @Test fun manyStats() = draw(
        "stat-many", Look.DARK,
        listOf(card("stat", "Many", several(*DoubleArray(25) { it * 4.0 }), 240, """{"colorMode":"background_solid"}""")),
        listOf(card("stat", "Many rows", several(*DoubleArray(12) { it * 8.0 }), 240, """{"orientation":"horizontal","colorMode":"background"}""")),
        listOf(card("stat", "Gaps", namedLines("a" to wave(3).mapIndexed { i, v -> v.takeIf { i !in 20..32 && i != 50 } }), 140), card("stat", "One point", namedLines("a" to listOf(4.0)), 140)),
        listOf(card("stat", "Nothing", namedLines("a" to listOf(null, null)), 104), card("stat", "Infinite", namedLines("a" to listOf(1.0, Double.POSITIVE_INFINITY)), 104, """{"showPercentChange":true}""")),
        listOf(
            card("stat", "Mapped", namedLines("a" to listOf(1.0, 1.0)), 104, """{"colorMode":"background","graphMode":"none"}""", defaults(MAPPED, "none")),
            card("gauge", "Mapped", namedLines("a" to listOf(1.0, 1.0)), 150, "{}", defaults(MAPPED, "none")),
        ),
    )

    /** As the parser hands over gauges from before Grafana 13. */
    private val old = """"sparkline":false,"effects":{"gradient":false}"""
    private val new = """"shape":"gauge","barShape":"rounded","endpointMarker":"point""""

    private fun gauges(name: String, look: Look) = draw(
        name, look,
        listOf(card("gauge", "CPU busy", namedLines("cpu" to ending(17.0)), 160, "{$old}"), card("gauge", "Memory", namedLines("cpu" to ending(94.0)), 160, "{$old}")),
        listOf(
            card("gauge", "Labels", namedLines("cpu" to ending(70.0)), 180, """{$old,"showThresholdLabels":true}""", defaults(TEMPERATURE, "none")),
            card("gauge", "New, gradient", namedLines("cpu" to ending(70.0)), 180, """{$new,"sparkline":true,"effects":{"gradient":true,"barGlow":true,"centerGlow":true}}""", defaults(TEMPERATURE, "celsius")),
        ),
        listOf(
            card("gauge", "Circle", namedLines("cpu" to ending(31.9)), 180, """{"shape":"circle","barShape":"rounded","endpointMarker":"glow","sparkline":true,"showThresholdMarkers":false}""", defaults(""""color":{"mode":"palette-classic"}""", "none")),
            card("gauge", "Segments", namedLines("cpu" to ending(72.0)), 180, """{"shape":"gauge","barShape":"flat","segmentCount":30,"barWidthFactor":0.8,$old}"""),
        ),
        listOf(card("gauge", "Several", several(20.5, 40.5, 60.5, 95.5, names = hosts), 190, "{$old}", defaults(TEMPERATURE))),
    )

    @Test fun gaugesLight() = gauges("gauge-light", Look.LIGHT)
    @Test fun gaugesDark() = gauges("gauge-dark", Look.DARK)
    @Test @Config(qualifiers = "+iw-ldrtl") fun gaugesHebrew() = gauges("gauge-hebrew", Look.BLUE_DARK)
    @Test fun gaugesBigFont() { RuntimeEnvironment.setFontScale(1.6f); gauges("gauge-big-font", Look.BLUE_LIGHT) }

    @Test fun moreGauges() = draw(
        "gauge-more", Look.DARK,
        listOf(
            card("gauge", "Neutral", namedLines("cpu" to ending(-40.0)), 160, """{$new,"neutral":0,"showThresholdLabels":true,$old}""", """{"defaults":{"min":-100,"max":100,"color":{"mode":"thresholds"},"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"blue"},{"value":0,"color":"green"}]}}}"""),
            card("gauge", "Circle labels", namedLines("cpu" to ending(66.0)), 160, """{"shape":"circle","barShape":"flat","showThresholdLabels":true,"sparkline":false,"effects":{"gradient":true}}""", defaults(TEMPERATURE)),
        ),
        listOf(
            card("gauge", "Over the top", namedLines("cpu" to ending(166.0)), 160, "{$old}", defaults(TEMPERATURE)),
            card("gauge", "Newer, all defaults", namedLines("cpu" to ending(66.0)), 160, "{}", defaults(TEMPERATURE)),
        ),
        listOf(card("gauge", "Continuous", several(72.3, 48.5, 48.6, 51.7, 37.0), 240, """{$new,"sparkline":true,"effects":{"gradient":true}}""", """{"defaults":{"unit":"percent","min":0,"max":100,"color":{"mode":"continuous-GrYlRd"}}}""")),
        listOf(card("gauge", "Many", several(*DoubleArray(16) { it * 6.5 }), 230)),
    )

    private fun bars(name: String, look: Look) = draw(
        name, look,
        listOf(card("bargauge", "Gradient", several(100.0, 75.4, 54.4, 34.5), 200, """{"orientation":"horizontal"}""", defaults(TEMPERATURE, "celsius"))),
        listOf(card("bargauge", "Retro LCD", several(95.0, 45.4, 74.4, 24.5), 180, """{"orientation":"horizontal","displayMode":"lcd"}""", defaults(TEMPERATURE, "celsius"))),
        listOf(card("bargauge", "Basic", several(100.0, 32.3, 54.4, 62.2, 80.4, names = hosts), 170, """{"orientation":"horizontal","displayMode":"basic","namePlacement":"left"}""", defaults(TEMPERATURE, "watt"))),
        listOf(
            card("bargauge", "Upright", several(95.0, 45.4, 74.4), 200, """{"orientation":"vertical"}""", defaults(TEMPERATURE, "none")),
            card("bargauge", "One", namedLines("a" to ending(64.0)), 200, """{"orientation":"horizontal"}"""),
        ),
    )

    @Test fun barsLight() = bars("bar-light", Look.LIGHT)
    @Test fun barsDark() = bars("bar-dark", Look.DARK)
    @Test @Config(qualifiers = "+iw-ldrtl") fun barsHebrew() = bars("bar-hebrew", Look.BLUE_DARK)
    @Test fun barsBigFont() { RuntimeEnvironment.setFontScale(1.6f); bars("bar-big-font", Look.BLUE_LIGHT) }

    @Test fun moreBars() = draw(
        "bar-more", Look.DARK,
        listOf(card("bargauge", "LCD upright", several(*DoubleArray(11) { 8.0 + it * 9 }, names = List(11) { "sensor-$it" }), 220, """{"orientation":"vertical","displayMode":"lcd"}""", defaults(TEMPERATURE, "watt"))),
        listOf(card("bargauge", "Auto", several(35.0, 15.4, 74.4), 180, """{"displayMode":"gradient"}""", """{"defaults":{"unit":"percent","color":{"mode":"palette-classic"}}}""")),
        listOf(card("bargauge", "Many", several(*DoubleArray(24) { 100 - it * 4.0 }, names = List(24) { "namespace-with-a-long-name-$it" }), 220, """{"displayMode":"basic"}""")),
        listOf(
            card("bargauge", "No track, no value", several(65.0, 35.4, 74.4), 160, """{"orientation":"horizontal","showUnfilled":false,"valueMode":"hidden"}""", defaults(TEMPERATURE)),
            card("bargauge", "Below min", several(-65.0, 0.0, 300.0), 160, """{"orientation":"horizontal","valueMode":"text"}""", defaults(TEMPERATURE)),
        ),
    )

    @Test @Config(qualifiers = TABLET) fun tablet() = draw(
        "stat-tablet", Look.BLUE_LIGHT,
        listOf(card("stat", "Load", namedLines("load" to ending(22.8)), 240, """{"showPercentChange":true}"""), card("gauge", "CPU", namedLines("cpu" to ending(77.0)), 240), card("bargauge", "Disks", several(95.0, 45.4, 74.4), 240, "{}", defaults(TEMPERATURE))),
        listOf(card("stat", "Fleet", several(*DoubleArray(9) { it * 11.0 }), 460, """{"colorMode":"background"}""", defaults(TEMPERATURE)), card("bargauge", "Rows", several(*DoubleArray(9) { it * 11.0 }), 460, """{"orientation":"horizontal"}""", defaults(TEMPERATURE))),
    )

    @Test fun expanded() = draw(
        "stat-expanded", Look.DARK,
        listOf(card("stat", "Load", namedLines("load" to ending(22.8)), 430, """{"showPercentChange":true}""")),
        listOf(card("gauge", "CPU", namedLines("cpu" to ending(77.0)), 430, """{"showThresholdLabels":true,"sparkline":true}""", defaults(TEMPERATURE))),
        isExpanded = true,
    )
}
