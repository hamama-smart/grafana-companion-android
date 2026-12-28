package io.github.yogevm15.grafana.hostile

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.LeaveNothingBehind
import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.Look
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.Themed
import io.github.yogevm15.grafana.dashboard.UTC
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.parseAnswers
import io.github.yogevm15.grafana.dashboard.load.parseClassic
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import io.github.yogevm15.grafana.dashboard.props
import io.github.yogevm15.grafana.dashboard.transform.TransformEnv
import io.github.yogevm15.grafana.dashboard.transform.applyTransformationsSafely
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Draws panels whose options, field settings and data have something wrong in them. Each must show something, or nothing, but not end the app.
 * With HOSTILE_PANELS, a file with `{"panel": …, "data": answer}` on each line, it takes those instead, and HOSTILE_COUNT variants of each.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-mdpi")
class HostilePanelsTest {
    private class Case(val name: String, val panel: Panel, val frames: List<Frame>, val source: String)

    private val problems = LinkedHashMap<String, String>()

    @Test
    fun `odd panels draw or don't, but never crash`() {
        val given = System.getenv("HOSTILE_PANELS")?.let { File(it).readLines() }
        val count = System.getenv("HOSTILE_COUNT")?.toInt() ?: 6
        val all = given?.map(::JSONObject)?.map { it.getJSONObject("panel") to it.getString("data") }
            ?: PANEL_TYPES.keys.map { JSONObject(PANEL).put("type", it) to ANSWER }
        val only = System.getenv("HOSTILE_ONLY")?.split(',')
        val cases = all.filter { (panel, _) -> only == null || panel.optString("type") in only }.flatMapIndexed { i, (panel, data) -> cases(panel, data, i, count) }
        var next = 0
        // What crashed the composition ended it, so the rest goes on in a new one.
        while (next < cases.size) next = draw(cases, next)
        assertEquals("", problems.values.joinToString("\n\n"))
    }

    private fun cases(json: JSONObject, data: String, seed: Int, count: Int): List<Case> {
        val mutations = Mutations(seed)
        return (0..count).mapNotNull { n ->
            val panel = if (n == 0 || n % 3 == 1) json else mutations.of(json)
            val answer = if (n == 0 || n % 3 == 2 || data.isEmpty()) data else mutations.of(JSONObject(data)).toString()
            val parsed = parseClassic("u", JSONObject().put("schemaVersion", 42).put("panels", JSONArray().put(panel))).panels.values.firstOrNull() ?: return@mapNotNull null
            if (parsed.type !in PANEL_TYPES) return@mapNotNull null
            val frames = if (answer.isEmpty()) emptyList() else runCatching { parseAnswers(answer.byteInputStream()) }.getOrNull()?.byRefId?.values.orEmpty().flatMap { it.frames }
            Case("${parsed.type} $n", parsed, applyTransformationsSafely(frames, parsed.transformations, TransformEnv(zone = UTC, from = NOW - HOUR, to = NOW)).first, "$panel\n    $answer")
        }
    }

    private fun draw(cases: List<Case>, from: Int): Int {
        val rule = createAndroidComposeRule<ComponentActivity>()
        var at = from
        val body = object : Statement() {
            override fun evaluate() {
                var case by mutableStateOf(cases[from])
                rule.setContent {
                    Themed(Look.DARK) {
                        key(case) {
                            Box(Modifier.size(if (case.name.endsWith("2")) 120.dp else 380.dp, 260.dp)) {
                                PANEL_TYPES.getValue(case.panel.type).view(props(case.panel, case.frames, isDark = true, isExpanded = case.name.endsWith("4")), Modifier.fillMaxSize())
                            }
                        }
                    }
                }
                while (at < cases.size) {
                    case = cases[at]
                    val started = System.nanoTime()
                    repeat(3) {
                        Thread.sleep(2)
                        ShadowLooper.idleMainLooper()
                        rule.waitForIdle()
                    }
                    rule.onRoot().captureToImage()
                    val seconds = (System.nanoTime() - started) / 1e9
                    if (seconds > 8) problems.putIfAbsent("${case.panel.type} slow", "${case.name} takes $seconds s\n    ${case.source.take(1500)}")
                    at++
                }
            }
        }
        try {
            RuleChain.outerRule(LeaveNothingBehind()).around(rule).apply(body, Description.EMPTY).evaluate()
        } catch (e: Throwable) {
            val cause = generateSequence(e) { it.cause }.last()
            val place = cause.stackTrace.filter { "yogevm15" in it.className && "hostile" !in it.className }.take(8)
            val case = cases.getOrNull(at) ?: return cases.size
            problems.putIfAbsent("${case.panel.type} ${cause.javaClass} ${place.firstOrNull()}", "${case.name}: $cause\n" + place.joinToString("\n") { "    at $it" } + "\n    ${case.source.take(1500)}")
            return at + 1
        }
        return at
    }

    private companion object {
        /** Has something for every type of panel. */
        const val PANEL = """{"id":1,"title":"A","gridPos":{"x":0,"y":0,"w":12,"h":8},"options":{"legend":{"displayMode":"table","calcs":["mean","max"],"placement":"bottom","showLegend":true},"tooltip":{"mode":"multi"},
            "orientation":"horizontal","reduceOptions":{"calcs":["lastNotNull"],"values":true,"limit":5},"textMode":"value_and_name","graphMode":"area","colorMode":"background","text":{"valueSize":20},"showThresholdLabels":true,
            "displayMode":"lcd","showHeader":true,"footer":{"show":true,"reducer":["sum"]},"sortBy":[{"displayName":"value","desc":true}],"pieType":"donut","displayLabels":["name","percent"],"bucketSize":1,"combine":true,
            "calculate":true,"calculation":{"xBuckets":{"mode":"count","value":"5"},"yBuckets":{"mode":"size","value":"2"}},"color":{"mode":"scheme","scheme":"Oranges","steps":20,"min":0,"max":5},"yAxis":{"unit":"s","min":"0"},"cellGap":2,
            "mergeValues":true,"rowHeight":0.9,"alignValue":"left","mapping":"auto","series":[{"x":{"matcher":{"id":"byName","options":"value"}},"y":{"matcher":{"id":"byType","options":"number"}}}],
            "showLabels":true,"wrapLogMessage":true,"dedupStrategy":"exact","sortOrder":"Descending","content":"# A {{value}} <b style=\"color:red\">b</b>\n- x\n|a|b|\n|-|-|\n|1|2|","mode":"markdown",
            "view":{"id":"coords","lat":10,"lon":20,"zoom":4},"basemap":{"type":"xyz","config":{"url":"http://127.0.0.1:1/{z}/{x}/{y}"}},"layers":[{"type":"markers","name":"m","location":{"mode":"coords","latitude":"lat","longitude":"lon"},"config":{"showLegend":true,"style":{"size":{"fixed":5,"field":"value","min":2,"max":15},"color":{"fixed":"red"},"text":{"mode":"field","field":"name"}}}}],
            "root":{"type":"frame","elements":[{"type":"metric-value","name":"e","config":{"text":{"mode":"field","field":"value"},"size":20},"placement":{"left":10,"top":10,"width":90,"height":40},"constraint":{"horizontal":"left","vertical":"top"},"background":{"color":{"fixed":"red"}},"border":{"width":2},
            "connections":[{"source":{"x":1,"y":0},"target":{"x":-1,"y":0},"targetName":"f","color":{"fixed":"blue"},"size":{"fixed":2},"path":"straight"}]},{"type":"ellipse","name":"f","placement":{"left":150,"top":60,"width":50,"height":50}}]},
            "clockType":"24 hour","timezone":"UTC","countdownSettings":{"endCountdownTime":"2027-01-01T00:00:00Z"},"dateSettings":{"showDate":true},"composite":"graph LR\nA-->B","textField":"name","labelFields":["name"],"sizeField":"value","colorByField":"value","startField":"time","endField":"time","regionField":"ok"},
            "fieldConfig":{"defaults":{"unit":"bytes","decimals":1,"min":0,"max":10,"color":{"mode":"continuous-GrYlRd"},"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"green"},{"value":2,"color":"red"}]},"mappings":[{"type":"value","options":{"3":{"text":"three","color":"blue"}}}],
            "links":[{"title":"l","url":"http://x/${'$'}{__value.raw}"}],"custom":{"drawStyle":"line","lineInterpolation":"smooth","lineWidth":2,"fillOpacity":20,"gradientMode":"opacity","showPoints":"always","pointSize":5,"stacking":{"mode":"normal","group":"A"},"axisPlacement":"left","axisLabel":"x","axisSoftMin":0,
            "scaleDistribution":{"type":"log","log":2},"thresholdsStyle":{"mode":"line+area"},"spanNulls":60000,"lineStyle":{"fill":"dash","dash":[10,5]},"cellOptions":{"type":"gauge","mode":"gradient"},"align":"center","filterable":true,"width":120}},
            "overrides":[{"matcher":{"id":"byName","options":"value"},"properties":[{"id":"custom.barAlignment","value":1},{"id":"displayName","value":"V"}]}]},"targets":[{"refId":"A"}]}"""
        const val ANSWER = """{"results":{"A":{"status":200,"frames":[{"schema":{"refId":"A","fields":[{"name":"time","type":"time"},{"name":"value","type":"number","labels":{"a":"b"},"config":{"interval":60000}},{"name":"other","type":"number"},{"name":"name","type":"string"},{"name":"ok","type":"boolean"},
            {"name":"lat","type":"number"},{"name":"lon","type":"number"},{"name":"open","type":"number"},{"name":"high","type":"number"},{"name":"low","type":"number"},{"name":"close","type":"number"},{"name":"id","type":"string"},{"name":"source","type":"string"},{"name":"target","type":"string"},
            {"name":"level","type":"number"},{"name":"label","type":"string"},{"name":"self","type":"number"},{"name":"traceID","type":"string"},{"name":"spanID","type":"string"},{"name":"parentSpanID","type":"string"},{"name":"operationName","type":"string"},{"name":"serviceName","type":"string"},{"name":"startTime","type":"number"},{"name":"duration","type":"number"},{"name":"tags","type":"other"}]},
            "data":{"values":[[1798369200000,1798370400000,1798371600000,1798372800000],[1,3,null,2.5],[4,2,8,1],["a","b","c","level=error x"],[true,false,null,true],[10,20,30,85],[5,15,25,179],[1,2,3,4],[5,6,7,8],[0,1,2,3],[2,1,4,3],["1","2","3","4"],["1","2","3","1"],["2","3","1","4"],
            [0,1,2,1],["r","f","g","h"],[1,1,1,1],["t","t","t","t"],["1","2","3","4"],["","1","2","1"],["o","p","q","r"],["s","s","u","v"],[1798369200000,1798369200010,1798369200020,1798369200030],[100,50,20,10],[[{"key":"error","value":true}],[],null,[]]]}}]}}}"""
    }
}
