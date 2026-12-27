package io.github.yogevm15.grafana.dashboard.panels.community

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.Look
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.drawPanels
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.numbers
import io.github.yogevm15.grafana.dashboard.panel
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.texts
import io.github.yogevm15.grafana.dashboard.times
import java.util.Base64
import kotlin.math.sin
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class CommunityScreensTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    /** One frame for each, with nothing but its name. */
    private fun series(vararg lines: Pair<String, List<Double?>>) = lines.map { (name, values) -> Frame(name, "A", listOf(times(values.size), Field("Value", FieldType.NUMBER, values))) }

    private fun sensors(count: Int, name: (Int) -> String = { "node-${it + 1}" }) =
        series(*Array(count) { i -> name(i) to listOf(20.0 + 7 * i % 90, 30.0 + (i * 37) % 70) })

    private val steps = """"globalThresholdsConfig":[{"value":0,"state":0,"color":"#299c46"},{"value":60,"state":1,"color":"#ed8128"},{"value":85,"state":2,"color":"#f53636"}],"globalUnitFormat":"percent","globalDecimals":0,"globalOperator":"last""""

    private val polystats: Array<Triple<Panel, List<Frame>, Dp>> get() = arrayOf(
        Triple(panel("grafana-polystat-panel", "{$steps}", title = "Hosts"), sensors(14), 230.dp),
        Triple(
            panel(
                "grafana-polystat-panel",
                """{$steps,"globalShape":"square","compositeConfig":{"enabled":true,"animationSpeed":"2500","composites":[
                {"name":"Payments","showComposite":true,"showMembers":false,"showName":true,"showValue":true,"displayMode":"all","metrics":[{"seriesMatch":"/node-[1-4]$/"}]},
                {"name":"Search","showComposite":true,"showMembers":false,"showName":true,"showValue":true,"displayMode":"triggered","metrics":[{"seriesMatch":"/node-[56]$/"}]}]}}""",
                title = "Services",
            ), sensors(8), 200.dp,
        ),
        Triple(panel("grafana-polystat-panel", """{$steps,"globalShape":"circle","globalGradientsEnabled":false}""", title = "A hundred"), sensors(100), 230.dp),
    )

    @Test fun polystatsLight() = rule.drawPanels("community-polystat-light", Look.LIGHT, *polystats)
    @Test fun polystatsDark() = rule.drawPanels("community-polystat-dark", Look.BLUE_DARK, *polystats)
    @Test @Config(qualifiers = "iw-w411dp-h891dp-420dpi", fontScale = 1.6f) fun polystatsHebrew() = rule.drawPanels("community-polystat-hebrew", Look.LIGHT, *polystats)

    private val clocks: Array<Triple<Panel, List<Frame>, Dp>> get() {
        val soon = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 40 * 24 * HOUR + 5 * HOUR).toString()
        return arrayOf(
            Triple(panel("grafana-clock-panel", """{"mode":"time","clockType":"24 hour","timezone":"Asia/Tokyo","timeSettings":{"fontSize":"60px","fontWeight":"normal"},"dateSettings":{"showDate":true,"dateFormat":"dddd, D MMMM","fontSize":"20px"},"timezoneSettings":{"showTimezone":true,"zoneFormat":"nameOffset","fontSize":"14px"}}""", title = "Tokyo"), emptyList(), 170.dp),
            Triple(panel("grafana-clock-panel", """{"mode":"countdown","countdownSettings":{"source":"input","endCountdownTime":"$soon","endText":"Done"},"timeSettings":{"fontSize":"40px","fontWeight":"bold"},"descriptionSettings":{"source":"input","descriptionText":"Until the release","fontSize":"16px"}}""", title = "Release"), emptyList(), 150.dp),
            Triple(panel("grafana-clock-panel", """{"mode":"countup","bgColor":"dark-blue","countupSettings":{"source":"input","beginCountupTime":"2026-01-01T00:00:00Z","customFormat":"d [days] hh:mm:ss"},"timeSettings":{"fontSize":"40px"}}""", title = "Since"), emptyList(), 110.dp),
            Triple(panel("grafana-clock-panel", """{"mode":"countdown","countdownSettings":{"source":"query","queryField":"none"}}""", title = "Missing"), emptyList(), 80.dp),
        )
    }

    @Test fun clocksLight() = rule.drawPanels("community-clock-light", Look.LIGHT, *clocks)
    @Test @Config(qualifiers = "iw-w411dp-h891dp-420dpi", fontScale = 1.6f) fun clocksHebrew() = rule.drawPanels("community-clock-hebrew", Look.BLUE_DARK, *clocks)

    private val shares: List<Frame> get() = listOf(
        Frame(
            fields = listOf(
                texts("metric", "http_requests_total", "container_cpu", "node_filesystem_avail", "go_gc", "up", "kube_pod_status", "process_open_fds", "etcd_request"),
                numbers("series", 5400, 3300, 2100, 800, 120, 1900, 420, 260),
                texts("team", "web", "infra", "infra", "web", "infra", "platform", "web", "platform"),
            ),
        ),
    )

    private val tiles: Array<Triple<Panel, List<Frame>, Dp>> get() {
        val fields = """{"defaults":{"color":{"mode":"thresholds"},"thresholds":{"mode":"absolute","steps":[{"color":"green","value":null},{"color":"#EAB839","value":1000},{"color":"red","value":3000}]}}}"""
        return arrayOf(
            Triple(panel("marcusolsson-treemap-panel", "{}", fields, "Series by metric"), shares, 240.dp),
            Triple(panel("marcusolsson-treemap-panel", """{"groupByField":"team"}""", """{"defaults":{"color":{"mode":"continuous-BlPu"}}}""", "By team"), shares, 260.dp),
            Triple(panel("isaozler-paretochart-panel", """{"vitalBreakpointVal":80,"showBarValue":true}""", """{"defaults":{"unit":"short"}}""", "Pareto"), shares, 220.dp),
        )
    }

    @Test fun tilesLight() = rule.drawPanels("community-tiles-light", Look.LIGHT, *tiles)
    @Test fun tilesDark() = rule.drawPanels("community-tiles-dark", Look.DARK, *tiles)

    private val words = listOf(
        Frame(
            fields = listOf(
                texts("tag", "kubernetes", "grafana", "prometheus", "loki", "tempo", "docker", "postgres", "redis", "nginx", "kafka", "mimir", "pyroscope", "alloy", "etcd", "envoy", "vault"),
                numbers("count", 90, 80, 62, 50, 44, 40, 33, 30, 28, 22, 20, 14, 12, 9, 7, 3),
            ),
        ),
    )

    private val bubbles: Array<Triple<Panel, List<Frame>, Dp>> get() = arrayOf(
        Triple(
            panel("digrich-bubblechart-panel", """{"displayLabels":["name","value"],"unit":"watt","decimals":0,"stat":"current","colorSchemeParams":{"colorScheme":"Unique"}}""", title = "Power"),
            series("Oven" to listOf(2100.0), "Fridge" to listOf(140.0), "Washer" to listOf(900.0), "Lights" to listOf(220.0), "Computer" to listOf(350.0), "TV" to listOf(120.0), "Heating" to listOf(1300.0), "Router" to listOf(14.0)), 280.dp,
        ),
        Triple(
            panel("digrich-bubblechart-panel", """{"displayLabels":["name"],"groupSeparator":",","colorSchemeParams":{"colorScheme":"Group"}}""", title = "Groups"),
            series("eu,web" to listOf(40.0), "eu,db" to listOf(20.0), "eu,cache" to listOf(12.0), "us,web" to listOf(60.0), "us,db" to listOf(15.0), "asia,web" to listOf(18.0)), 230.dp,
        ),
        Triple(panel("magnesium-wordcloud-panel", """{"series_index":0,"wordCloudOptions":{"fontSizes":[15,80],"scale":"sqrt"}}""", title = "Tags"), words, 220.dp),
    )

    @Test fun bubblesLight() = rule.drawPanels("community-bubbles-light", Look.LIGHT, *bubbles)
    @Test fun bubblesDark() = rule.drawPanels("community-bubbles-dark", Look.DARK, *bubbles)

    private fun times(name: String, vararg hoursAgo: Double?) = Field(name, FieldType.TIME, hoursAgo.map { h -> h?.let { NOW - (it * HOUR).toLong() } })

    private val days: List<Triple<Panel, List<Frame>, Dp>> get() {
        val count = 14 * 24 * 2
        val load = Frame(
            fields = listOf(
                Field("Time", FieldType.TIME, List(count) { NOW - (count - it) * HOUR / 2 }),
                Field("Requests", FieldType.NUMBER, List(count) { i -> 50 + 40 * sin((i / 2 % 24 - 6) / 24.0 * 2 * Math.PI) + i % 7 }),
            ),
        )
        val tasks = Frame(
            fields = listOf(
                texts("task", "Backup", "Migration", "Index rebuild", "Deploy web", "Smoke tests", "Deploy web"),
                times("start", 5.5, 4.0, 3.2, 2.0, 1.2, 5.0), times("end", 4.8, 3.0, null, 1.4, 0.9, 4.6),
            ),
        )
        return listOf(
            Triple(panel("marcusolsson-hourly-heatmap-panel", """{"from":"0","to":"0","regions":[{"start":{"hour":9,"minute":0},"end":{"hour":17,"minute":0},"color":"red"}]}""", """{"defaults":{"custom":{"groupBy":60,"calculation":"mean","colorPalette":"interpolateSpectral","invertPalette":true}}}""", "Requests by hour"), listOf(load), 300.dp),
            Triple(panel("marcusolsson-gantt-panel", """{"sortBy":"startTime","sortOrder":"asc","showYAxis":true,"colors":[{"text":"Migration","color":"orange"},{"text":"Deploy web","color":"blue"}]}""", title = "Jobs"), listOf(tasks), 250.dp),
        )
    }

    @Test fun hoursLight() = rule.drawPanels("community-hours-light", Look.LIGHT, days[0], window = TimeWindow(NOW - 14 * 24 * HOUR, NOW))
    @Test fun hoursDark() = rule.drawPanels("community-hours-dark", Look.BLUE_DARK, days[0], window = TimeWindow(NOW - 6 * 24 * HOUR, NOW))
    @Test fun tasksDark() = rule.drawPanels("community-tasks-dark", Look.BLUE_DARK, days[1])

    private val states: Array<Triple<Panel, List<Frame>, Dp>> get() {
        fun state(name: String, warn: Int, crit: Int) = """{"matcher":{"id":"byName","options":"$name"},"properties":[{"id":"custom.thresholds","value":{"valueHandler":"Number Threshold","warn":$warn,"crit":$crit}},{"id":"unit","value":"percent"},{"id":"displayName","value":"$name"}]}"""
        val fields = """{"defaults":{"custom":{"aggregation":"last"}},"overrides":[${state("CPU", 50, 80)},${state("Memory", 60, 90)},${state("Disk", 70, 95)}]}"""
        fun data(a: Double, b: Double, c: Double) = series("CPU" to listOf(a), "Memory" to listOf(b), "Disk" to listOf(c))
        return arrayOf(
            Triple(panel("vonage-status-panel", """{"clusterName":"Production"}""", fields, "Bad"), data(91.0, 70.0, 20.0), 140.dp),
            Triple(panel("vonage-status-panel", """{"clusterName":"Staging","colorMode":"Metric"}""", fields, "Metric colors"), data(20.0, 70.0, 99.0), 150.dp),
            Triple(panel("vonage-status-panel", """{"clusterName":"Test"}""", fields, "Fine"), data(20.0, 10.0, 20.0), 110.dp),
        )
    }

    @Test fun statesLight() = rule.drawPanels("community-status-light", Look.LIGHT, *states)
    @Test fun statesDark() = rule.drawPanels("community-status-dark", Look.DARK, *states)

    private val writing: Array<Triple<Panel, List<Frame>, Dp>> get() {
        val hosts = listOf(Frame(fields = listOf(texts("host", "web-1", "web-2", "db-1"), numbers("load", 12, 71, 96), texts("owner", "Ada", "Grace", "Linus"))))
        return arrayOf(
            Triple(
                panel(
                    "marcusolsson-dynamictext-panel",
                    """{"renderMode":"allRows","content":"### Hosts\n\n| Host | Load | Owner |\n|---|---|---|\n{{#each data}}\n| **{{host}}** | {{#if (gt load 90)}}🔥 {{/if}}{{toFixed load 1}}% | {{owner}} |\n{{/each}}\n\n{{data.length}} hosts"}""",
                    title = "A table",
                ), hosts, 230.dp,
            ),
            Triple(
                panel(
                    "marcusolsson-dynamictext-panel",
                    """{"renderMode":"everyRow","status":"load","content":"<div class=\"card\"><span class=\"name\">{{host}}</span><span class=\"load {{#if (gte load 70)}}high{{/if}}\">{{load}}%</span></div>",
                    "styles":".card { display:flex; justify-content:space-between; align-items:center; background: linear-gradient(90deg, #0b3d91, #1976d2); border-radius:12px; padding:10px 14px; margin-bottom:8px; .name { color:white; font-weight:bold; } .load { color:#c8e6c9; font-size:20px; &.high { color:#ffab91; } } }"}""",
                    title = "Cards",
                ), hosts, 210.dp,
            ),
        )
    }

    @Test fun writingLight() = rule.drawPanels("community-text-light", Look.LIGHT, *writing)
    @Test fun writingDark() = rule.drawPanels("community-text-dark", Look.DARK, *writing)

    private val boom: Array<Triple<Panel, List<Frame>, Dp>> get() {
        val options = """{"default_title_for_rows":"Host","defaultPattern":{"pattern":"*","row_name":"_series_"},"patterns":[
            {"pattern":"cpu","delimiter":":","row_name":"_1_","col_name":"CPU","valueName":"current","format":"percent","decimals":0,"thresholds":"50,80","bgColors":"green|orange|red","enable_bgColor":true},
            {"pattern":"state","delimiter":":","row_name":"_1_","col_name":"State","valueName":"current","enable_transform_overrides":true,"transform_values_overrides":"0->down|1->up","enable_textColor_overrides":true,"textColors_overrides":"0->red|1->green"}]}"""
        return arrayOf(
            Triple(panel("yesoreyeram-boomtable-panel", options, title = "Hosts"), series("cpu:web-1" to listOf(12.0), "cpu:web-2" to listOf(66.0), "cpu:db-1" to listOf(93.0), "state:web-1" to listOf(1.0), "state:db-1" to listOf(0.0)), 260.dp),
        )
    }

    @Test fun boomLight() = rule.drawPanels("community-boom-light", Look.LIGHT, *boom)

    private val diagrams: Array<Triple<Panel, List<Frame>, Dp>> get() {
        val fields = """{"defaults":{"unit":"short","color":{"mode":"thresholds"},"thresholds":{"mode":"absolute","steps":[{"color":"green","value":null},{"color":"orange","value":50},{"color":"red","value":80}]}}}"""
        fun options(content: String, ground: Boolean) = JSONObject().put("content", content).put("valueName", "last").put("useBackground", ground).toString()
        val mail = """
            flowchart LR
                emails{"Total mails"} --> before(("Before queue"))
                before --> queue(("In queue"))
                queue --> unsigned["Unsigned"] & signed["Signed"] & failed["DKIM error"]
                unsigned --> sent((("Sent")))
                signed --> sent & deferred{{"Deferred"}}
                deferred --> |again| queue
        """
        val services = """
            graph TB
            %% who calls whom
            subgraph Edge
              lb([Load balancer]) --> web[Web]
            end
            web -- https --> api(API)
            subgraph Data
              api --> db[(Postgres)]
              api -.-> cache[(Redis)]
            end
        """
        return arrayOf(
            Triple(panel("jdbranham-diagram-panel", options(mail, true), fields, "Mail"), series("emails" to listOf(1200.0), "before" to listOf(12.0), "queue" to listOf(64.0), "signed" to listOf(30.0), "sent" to listOf(95.0), "deferred" to listOf(4.0)), 330.dp),
            Triple(panel("jdbranham-diagram-panel", options(services, false), fields, "Services"), series("web" to listOf(20.0), "api" to listOf(66.0), "db" to listOf(91.0), "https" to listOf(33.0)), 340.dp),
        )
    }

    @Test fun diagramsLight() = rule.drawPanels("community-diagram-light", Look.LIGHT, *diagrams)
    @Test fun diagramsDark() = rule.drawPanels("community-diagram-dark", Look.BLUE_DARK, *diagrams)

    private val pictures: Array<Triple<Panel, List<Frame>, Dp>> get() {
        fun svg(color: String) = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><rect width="24" height="24" rx="6" fill="$color"/><circle cx="12" cy="12" r="5" fill="white"/></svg>"""
        val uris = listOf("teal", "crimson", "navy", "orange", "purple").map { "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg(it).encodeToByteArray()) }
        val apps = Frame(fields = listOf(texts("icon", *uris.toTypedArray(), "nowhere:x"), texts("name", "proxy", "database", "media server", "home", "photos", "gone"), numbers("state", 1, 0, 1, 1, 0, 0)))
        val options = """{"icon_field":"icon","alt_field":"name","width":"72","height":"72","singleFill":true,"tooltip":true,"overlay":{"field":"state","bindings":{"unbounded":"gray","has_text":false,"bindings":[{"value":"0","color":"red"},{"value":"1","color":"green"}]}}}"""
        return arrayOf(
            Triple(panel("dalvany-image-panel", options, title = "Containers"), listOf(apps), 240.dp),
            Triple(panel("volkovlabs-image-panel", title = "One of several"), listOf(Frame(fields = listOf(texts("image", *uris.toTypedArray())))), 180.dp),
        )
    }

    @Test fun picturesLight() = rule.drawPanels("community-pictures-light", Look.LIGHT, *pictures)

    /** On the app's own map; the tiles aren't there in a test. */
    @Test fun trackLight() {
        fun line(value: (Int) -> Double) = Frame(fields = listOf(times(40), Field("Value", FieldType.NUMBER, List(40, value))))
        val ways = listOf(line { 52.5 + it * 0.002 }, line { 13.3 + it * 0.004 + 0.02 * sin(it / 5.0) })
        rule.drawPanels("community-track-light", Look.LIGHT, Triple(panel("pr0ps-trackmap-panel", """{"lineColor":"red"}""", title = "Trip"), ways, 300.dp))
    }
}
