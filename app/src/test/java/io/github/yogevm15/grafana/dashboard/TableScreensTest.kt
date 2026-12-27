package io.github.yogevm15.grafana.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.dashboard.field.DisplayField
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.DisplayValue
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.panels.PanelHost
import io.github.yogevm15.grafana.dashboard.panels.PanelProps
import io.github.yogevm15.grafana.dashboard.panels.table.FilterChoices
import io.github.yogevm15.grafana.dashboard.panels.table.RowDetails
import io.github.yogevm15.grafana.dashboard.panels.table.TablePanel
import io.github.yogevm15.grafana.dashboard.panels.table.TableStyle
import io.github.yogevm15.grafana.dashboard.panels.table.TableType
import io.github.yogevm15.grafana.dashboard.panels.table.tableColumns
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val GREEN = Color(0xFF73BF69)
private val YELLOW = Color(0xFFFADE2A)
private val RED = Color(0xFFF2495C)
private val BLUE = Color(0xFF5794F2)
private val steps = { v: Double -> if (v < 50) GREEN else if (v < 80) YELLOW else RED }
private val states = mapOf("up" to GREEN, "down" to RED, "degraded" to YELLOW)

/** A field as it is after the panel's settings were applied. */
private fun column(
    field: Field, custom: String = "{}", unit: String? = null, min: Double? = null, max: Double? = null, color: Color = Color.Unspecified,
    links: Int = 0, mappings: List<ValueMapping> = emptyList(), byValue: ((Any?) -> Color?)? = null,
): DisplayField {
    val format = ValueFormat(unit, null)
    val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(UTC)
    return DisplayField(field, field.name, FieldConfig(unit = unit, min = min, max = max, mappings = mappings, custom = JSONObject(custom)), color, { v ->
        val own = byValue?.invoke(v)
        when (v) {
            null -> DisplayValue("")
            is Long -> DisplayValue(time.format(Instant.ofEpochMilli(v)), v.toDouble())
            is Double -> format.parts(v).let { (n, u) -> DisplayValue(n, v, suffix = if (u.isEmpty()) "" else " $u", color = own ?: color, isColorByValue = own != null) }
            else -> DisplayValue(v.toString(), color = own ?: color, isColorByValue = own != null)
        }
    }, { row -> List(links) { ResolvedLink(if (links == 1) "Open runbook" else "Link ${it + 1}", "https://example.com/$row/$it") } })
}

private const val LOREM = "Lorem ipsum dolor sit amet, consectetur adipiscing elit. Suspendisse tempus et augue et lacinia. " +
    "Interdum et malesuada fames ac ante ipsum primis in faucibus."

private fun frame(vararg fields: DisplayField, name: String? = null, meta: FrameMeta = FrameMeta()) =
    DisplayFrame(Frame(name, "A", fields.map { it.field }, meta), fields.toList())

private val numberColor = { v: Any? -> (v as? Double)?.let(steps) }
private val latencyColor = { v: Any? -> (v as? Double)?.let { if (it > 2) RED else if (it > 0.6) YELLOW else GREEN } }
private val stateColor = { v: Any? -> states[v] }
private val letterColor = { v: Any? -> mapOf("a" to Color(0xFFC4162A), "b" to Color(0xFFFFCB7D), "c" to GREEN, "d" to Color(0xFFC0D8FF))[v] }
private fun cell(type: String, more: String = "") = """{"cellOptions": {"type": "$type"$more}}"""

private val services = listOf("api-gateway", "checkout", "payments", "search", "recommendations", "inventory", "sessions", "mail")

private fun overview(custom: String = "{}") = frame(
    column(Field("Service", FieldType.STRING, services), custom, links = 1),
    column(texts("State", "up", "up", "degraded", "up", "down", "up", "up", "up"), """{"cellOptions": {"type": "color-text"}, "filterable": true}""", byValue = stateColor),
    column(numbers("CPU", 12.5, 48.0, 91.3, 33.0, 0.0, 78.9, 51.0, null), cell("gauge", ", \"mode\": \"gradient\""), "percent", 0.0, 100.0, byValue = numberColor),
    column(numbers("Requests", 1234567.0, 54321.0, 9876.0, 220.0, 0.0, 31234.0, 780.0, 12.0), unit = "short"),
    column(numbers("p99", 0.250, 0.812, 2.31, 0.043, null, 0.5, 0.12, 0.09), cell("color-background", ", \"mode\": \"basic\""), "s", byValue = latencyColor),
)

private fun trend(seed: Int, value: Double, count: Int = 40) = listOf(
    Frame(
        null, "A", listOf(times(count), Field("Value", FieldType.NUMBER, List(count) { 50 + 30 * sin((it + seed * 7) / (3.0 + seed)) + seed })),
        FrameMeta(custom = JSONObject("""{"value": $value}""")),
    ),
)

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class TableScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Shown(val title: String, val height: Dp, val options: String, val frames: List<DisplayFrame>)

    private fun one(title: String, height: Int, frame: DisplayFrame, options: String = "{}") = Shown(title, height.dp, options, listOf(frame))

    private var opened: List<ResolvedLink>? = null
    private val host = object : PanelHost {
        override val rest: GrafanaRest? = null
        override fun openLinks(title: String, links: List<ResolvedLink>) { opened = links }
        override fun openUrl(url: String) = Unit
        override fun openDashboard(uid: String, title: String?) = Unit
        override fun zoom(from: Long, to: Long) = Unit
    }

    private fun show(look: Look, vararg tables: Shown, isExpanded: Boolean = false, isRtl: Boolean = false, fontScale: Float = 1f) = rule.setContent {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
            Themed(look) {
                Column(Modifier.background(MaterialTheme.colorScheme.surface).padding(8.dp)) {
                    tables.forEach { table ->
                        Surface(Modifier.padding(4.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Column {
                                Text(table.title, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
                                Box(Modifier.fillMaxWidth().height(table.height)) { TablePanel(propsOf(table, look, isExpanded), Modifier.fillMaxSize()) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun propsOf(table: Shown, look: Look, isExpanded: Boolean = false) = PanelProps(
        "panel-1", panel("table", table.options, title = table.title), table.frames, TimeWindow(NOW - 6 * HOUR, NOW), UTC, look.isDark,
        isExpanded = isExpanded, host = host,
    )

    private val simple = frame(column(texts("Region", "eu-west-1", "us-east-1", "ap-south-1")), column(numbers("Instances", 12, 48, 7), unit = "short"))

    private val actors = listOf("Antoine King, Laurent Ferrari, David Smith", "[\"Katya Smith\", \"Amelia Kumar\"]", "Akira Pedersen")

    private val people = frame(
        column(times(30)),
        column(Field("Title", FieldType.STRING, List(30) { "Bitter Islands ${it + 1}" })),
        column(Field("Actors", FieldType.STRING, List(30) { actors[it % 3] }), cell("pill")),
        column(numbers("Year", *Array(30) { 1931 + it }), """{"footer": {"reducers": ["max"]}}"""),
        column(Field("Notes", FieldType.STRING, List(30) { "Lorem ipsum dolor sit amet, consectetur adipiscing elit. Suspendisse tempus et augue et lacinia, number $it." })),
    )

    private val colors = frame(
        column(texts("bg", "a", "b", "c", "d"), cell("color-background"), byValue = letterColor),
        column(texts("bg link", "a", "b", "c", "d"), cell("color-background", ", \"mode\": \"basic\""), links = 2, byValue = letterColor),
        column(numbers("text", 10, 60, 90, 20), cell("color-text"), byValue = numberColor),
        column(numbers("text link", 10, 60, 90, 20), cell("color-text"), links = 1, byValue = numberColor),
        column(texts("links", "x", "x", "x", "x"), cell("data-links"), links = 2),
    )

    private fun wholeRow(isGradient: Boolean) = frame(
        column(numbers("Value", 10, 60, 90, 20), cell("color-background", ", \"applyToRow\": true, \"mode\": \"${if (isGradient) "gradient" else "basic"}\""), byValue = numberColor),
        column(texts("Host", "web-1", "web-2", "db-1", "db-2")),
        column(texts("Plain link", "one", "two", "three", "four"), links = 1),
    )

    private val gauges = frame(
        column(texts("Disk", "/", "/home", "/var/log", "/mnt/data")),
        column(numbers("Basic", 10, 60, 90, 20), cell("gauge", ", \"mode\": \"basic\""), "percent", 0.0, 100.0, byValue = numberColor),
        column(numbers("Gradient", 10, 60, 90, 20), cell("gauge", ", \"mode\": \"gradient\", \"valueDisplayMode\": \"color\""), "percent", 0.0, 100.0, byValue = numberColor),
        column(numbers("Lcd", 10, 60, 90, 20), cell("gauge", ", \"mode\": \"lcd\""), "percent", 0.0, 100.0, byValue = numberColor),
    )

    private fun sparks(style: String) = frame(
        column(texts("Series", "cpu", "memory", "network")),
        column(Field("Trend", FieldType.FRAMES, List(3) { trend(it, 42.5 * (it + 1)) }), cell("sparkline", ", \"drawStyle\": \"$style\""), "short", color = BLUE),
    )

    private val other = frame(
        column(Field("Labels", FieldType.OTHER, listOf(JSONObject("""{"app": "web", "zone": 2}"""), JSONObject("""{"app": "db"}""")))),
        column(texts("Icon", "https://grafana.com/media/menu-icon.svg", "https://grafana.com/media/logs.svg"), cell("image")),
        column(texts("Text", "**Bold** and `code` with a [link](https://a.b)", "Plain words"), cell("markdown")),
        column(Field("Up", FieldType.BOOLEAN, listOf(true, false))),
    )

    private val nested = processFields(listOf(Frame(fields = listOf(
        texts("State", "Down", "Up"), numbers("Hosts", 2, 3),
        Field("__nestedFrames", FieldType.FRAMES, listOf(
            listOf(Frame(fields = listOf(texts("Host", "web-1", "web-2"), numbers("Load", 0.5, 0.7), texts("Where", "Rack 12, second floor on the left", "Rack 1")))),
            listOf(Frame(fields = listOf(texts("Host", "db-1", "db-2", "db-3"), numbers("Load", 0.5, 0.7, 3.0)))),
        )),
    ))), FieldConfigSource(), FieldEnv(false, UTC)).single()

    private val footers = frame(
        column(texts("Host", *Array(20) { "node-$it" })),
        column(numbers("Memory", *Array(20) { it * 1.5e9 }), """{"footer": {"reducers": ["mean", "max"]}}""", "bytes"),
        column(numbers("Load", *Array(20) { it / 3.0 }), """{"footer": {"reducers": ["mean", "max"]}}"""),
    )

    @Test fun overviewLight() {
        show(Look.LIGHT, one("Services", 340, overview()), one("Regions", 220, simple), one("Films", 200, people, """{"enablePagination": true}"""))
        rule.save("table-overview-light")
    }

    @Test fun overviewDark() {
        val sorted = """{"sortBy": [{"displayName": "CPU", "desc": true}]}"""
        show(Look.DARK, one("Services", 340, overview(), sorted), one("Colors", 260, colors), one("Films", 160, people, """{"showHeader": false}"""))
        rule.save("table-overview-dark")
    }

    @Test fun gaugesAndSparks() {
        show(Look.BLUE_DARK, one("Gauges", 240, gauges), one("Lines", 150, sparks("line")), one("Bars", 150, sparks("bars")), one("Points", 150, sparks("points")))
        rule.save("table-gauges-blue-dark")
    }

    @Test fun gaugesLight() {
        show(Look.BLUE_LIGHT, one("Gauges", 240, gauges), one("Lines", 150, sparks("line")), one("Whole rows", 240, wholeRow(true)))
        rule.save("table-gauges-blue-light")
    }

    @Test fun wholeRows() {
        show(Look.DARK, one("Gradient", 240, wholeRow(true)), one("Solid", 240, wholeRow(false)), one("Others", 150, other))
        rule.save("table-rows-dark")
    }

    @Test fun nestedTables() {
        val open = DisplayFrame(nested.frame.copy(meta = FrameMeta(custom = JSONObject("""{"expandAllRows": true}"""))), nested.fields)
        show(Look.LIGHT, one("Nested", 420, open), one("Closed", 160, nested))
        rule.save("table-nested-light")
        rule.onAllNodes(hasContentDescription("Hide the table in this row")).onFirst().performClick()
        rule.onNodeWithText("web-1").assertDoesNotExist()
    }

    @Test fun footer() {
        val sum = """{"footer": {"reducers": ["sum"]}}"""
        val single = frame(column(texts("Host", "a", "b", "c"), sum), column(numbers("Cost", 5.5, 7.25, 12), sum, "currencyUSD"), column(numbers("Hours", 10, 12, 60), sum))
        show(
            Look.LIGHT, one("Two calculations", 300, footers), one("One calculation", 240, single),
            Shown("Several", 200.dp, "{}", listOf(DisplayFrame(Frame("Orders", "A", simple.frame.fields), simple.fields), overview())),
        )
        rule.save("table-footer-light")
    }

    @Test @Config(qualifiers = "iw-ldrtl-w411dp-h891dp-xhdpi") fun wrappedRightToLeft() {
        show(Look.BLUE_LIGHT, one("Wrapped", 460, wrapping), isRtl = true)
        rule.save("table-wrapped-rtl")
    }

    @Test @Config(qualifiers = "iw-ldrtl-w891dp-h411dp-land-xhdpi") fun expandedRightToLeft() {
        show(Look.DARK, one("Films", 340, people), isExpanded = true, isRtl = true)
        rule.save("table-expanded-rtl")
    }

    @Test fun wrapped() {
        show(Look.DARK, one("Wrapped", 460, wrapping), one("Large rows", 260, simple, """{"cellHeight": "lg"}"""))
        rule.save("table-wrapped-dark")
    }

    private val wrapping = """{"wrapText": true}""".let { wrap ->
        frame(
            column(times(4)),
            column(texts("Message", "Short", LOREM, "Two\nlines", "End"), wrap),
            column(texts("People", "Antoine King, Laurent Ferrari, David Smith, Katya Smith", "One", "", "Two, Three"), """{"wrapText": true, "cellOptions": {"type": "pill"}}"""),
            column(numbers("Some really long title that requires wrapping", 1, 2, 3, 4), """{"wrapHeaderText": true, "filterable": true}"""),
        )
    }

    @Test @Config(qualifiers = "iw-ldrtl-w411dp-h891dp-xhdpi") fun rightToLeft() {
        show(Look.LIGHT, one("שירותים", 340, overview()), one("Films", 280, people, """{"enablePagination": true, "frozenColumns": {"left": 1}}"""), isRtl = true)
        rule.save("table-rtl-light")
        rule.onRoot().performTouchInput { swipeRight(startX = right * 0.1f, endX = right * 0.6f) }
        rule.save("table-rtl-scrolled-light")
    }

    @Test fun largeFont() {
        show(Look.LIGHT, one("Services", 400, overview()), one("Footers", 330, footers), fontScale = 1.8f)
        rule.save("table-large-font")
    }

    @Test fun halfWidth() {
        rule.setContent {
            Themed(Look.LIGHT) {
                Row {
                    listOf(simple, overview()).forEach { frame ->
                        Surface(Modifier.weight(1f).padding(4.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Box(Modifier.height(260.dp)) { TablePanel(propsOf(one("", 260, frame), Look.LIGHT), Modifier.fillMaxSize()) }
                        }
                    }
                }
            }
        }
        rule.save("table-half-light")
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-xhdpi") fun expandedSideways() {
        show(Look.DARK, one("Films", 340, people, """{"frozenColumns": {"left": 1}}"""), isExpanded = true)
        rule.save("table-expanded-dark")
    }

    @Composable
    private fun sheetStyle(look: Look) = TableStyle(
        MaterialTheme.typography.let { t ->
            val measurer = TextMeasurer(LocalFontFamilyResolver.current, LocalDensity.current, LayoutDirection.Ltr)
            TableType(measurer, LocalDensity.current, t.bodyMedium, t.bodySmall, t.labelMedium, t.labelMedium)
        },
        MaterialTheme.colorScheme, look.isDark, TimeWindow(NOW - 6 * HOUR, NOW), host,
    )

    @Test fun details() {
        val labels = column(Field("Labels", FieldType.OTHER, List(8) { JSONObject("""{"app": "web", "zone": 2}""") }))
        val names = column(texts("People", *Array(8) { "Ann, Bob" }), cell("pill"))
        val all = frame(*(overview().fields + sparksField + labels + names).toTypedArray())
        rule.setContent {
            Themed(Look.LIGHT) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    RowDetails(tableColumns(all), IntArray(8) { it }, 2, sheetStyle(Look.LIGHT), {}, Modifier.padding(top = 24.dp))
                }
            }
        }
        rule.save("table-details-light")
    }

    private val sparksField = column(Field("Trend", FieldType.FRAMES, List(8) { trend(it, 42.5) }), cell("sparkline"), "short", color = BLUE)

    @Test fun filters() {
        val statuses = listOf("running", "pending", "failed", null, "succeeded", "unknown")
        val column = tableColumns(frame(column(Field("Status", FieldType.STRING, List(400) { statuses[(it * it + it / 7) % 6] })))).single()
        rule.setContent {
            Themed(Look.DARK) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    FilterChoices(column, 400, setOf("running", "failed"), {}, Modifier.padding(top = 24.dp))
                }
            }
        }
        rule.save("table-filter-dark")
    }

    /** Laying out all of it for each row took a second. */
    @Test(timeout = 60_000) fun cellsWithWholeFilesOnlyShowTheirStart() {
        val files = arrayOf("line ".repeat(20_000), "x".repeat(100_000), "**b** ".repeat(20_000))
        show(Look.LIGHT, one("Files", 500, frame(column(texts("Log", *files), """{"wrapText": true}"""), column(texts("Tags", *Array(3) { List(5000) { i -> "t$i" }.joinToString() }), cell("pill")))))
        val row = rule.onNodeWithContentDescription("Log: line", substring = true).assertIsDisplayed().fetchSemanticsNode()
        assertTrue(row.config[SemanticsProperties.ContentDescription].single().length < 1000)
    }

    @Test fun filtersFollowTheData() {
        fun of(vararg texts: String) = tableColumns(frame(column(texts("Status", *texts)))).single()
        var column by mutableStateOf(of("up", "down"))
        rule.setContent { Themed(Look.LIGHT) { FilterChoices(column, column.field.field.size, emptySet(), {}) } }
        rule.onNodeWithText("down").assertExists()
        column = of("up", "gone", "gone")
        rule.waitForIdle()
        rule.onNodeWithText("down").assertDoesNotExist()
        rule.onNodeWithText("gone").assertExists()
    }

    @Test fun sortsAndOpensLinks() {
        show(Look.LIGHT, one("Services", 500, overview()))
        rule.onNode(hasText("Service") and isHeading()).performClick()
        rule.onNode(hasStateDescription("Sorted, lowest first")).assertIsDisplayed().performClick()
        rule.onNode(hasStateDescription("Sorted, highest first")).assertIsDisplayed()
        // The first column is a link, the last one opens the row.
        rule.onRoot().performTouchInput { click(Offset(60.dp.toPx(), 130.dp.toPx())) }
        assertEquals("https://example.com/6/0", opened?.single()?.url)
    }

    @Test fun opensRowWithTheSheet() {
        show(Look.LIGHT, one("Regions", 300, simple))
        rule.onNodeWithContentDescription("Region: us-east-1, Instances: 48").performClick()
        rule.onNodeWithText("Row 2 of 3").assertIsDisplayed()
        rule.onNodeWithContentDescription("Next row").performClick()
        rule.onNodeWithText("Row 3 of 3").assertIsDisplayed()
        rule.onNodeWithContentDescription("Copy Region").performClick()
    }

    @Test fun scrollsBothWaysAndKeepsCellsWorking() {
        val wide = frame(*Array(60) { c -> column(Field("Column $c", FieldType.NUMBER, List(100_000) { r -> (r * 60 + c).toDouble() })) })
        show(Look.LIGHT, one("Wide", 500, wide, """{"enablePagination": true}"""))
        // Prepared in the background.
        rule.waitUntil(20_000) { rule.onAllNodes(hasText("Column 0")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Column 30").assertDoesNotExist()
        repeat(6) { rule.onRoot().performTouchInput { swipeLeft(startX = right * 0.9f, endX = right * 0.1f) } }
        rule.save("table-wide-light")
        rule.onNodeWithText("Column 0").assertDoesNotExist()
        rule.onRoot().performTouchInput { swipeUp() }
        rule.onNodeWithText("100,000 rows").assertIsDisplayed()
    }

    @Test fun scrollsSideways() {
        show(Look.LIGHT, one("Services", 500, overview()))
        rule.onRoot().performTouchInput { swipeLeft(startX = right * 0.9f, endX = right * 0.1f) }
        rule.waitForIdle()
        rule.save("table-scrolled-light")
    }

    @Test fun opensLinksOfScrolledColumns() {
        val many = frame(*Array(12) { c -> column(numbers("Column $c", c, c), """{"width": 100}""", links = if (c == 11) 1 else 0) })
        show(Look.LIGHT, one("Many", 300, many, """{"frozenColumns": {"left": 1}}"""))
        repeat(5) {
            rule.onAllNodes(hasContentDescription("Column 0: 0", substring = true)).onFirst()
                .performTouchInput { swipeLeft(startX = right * 0.9f, endX = right * 0.3f) }
        }
        rule.onNodeWithText("Column 11").assertIsDisplayed()
        rule.onNodeWithText("Column 0").assertIsDisplayed()
        rule.onNodeWithText("Column 5").assertDoesNotExist()
        rule.onRoot().performTouchInput { click(Offset(370.dp.toPx(), 110.dp.toPx())) }
        assertEquals("https://example.com/0/0", opened?.single()?.url)
    }

    @Test fun leavesScrollingToThePageAtItsEnds() {
        val page = ScrollState(0)
        rule.setContent {
            Themed(Look.LIGHT) {
                Column(Modifier.verticalScroll(page)) {
                    listOf(simple, people).forEach { TablePanel(propsOf(one("", 300, it), Look.LIGHT), Modifier.fillMaxWidth().height(300.dp)) }
                    Box(Modifier.height(2000.dp))
                }
            }
        }
        val firstFilm = hasContentDescription("Bitter Islands 1,", substring = true)
        // It fits, so the page moves.
        rule.onNodeWithContentDescription("Region: us-east-1, Instances: 48").performTouchInput { swipeUp(startY = bottom, endY = top - 40.dp.toPx(), durationMillis = 600) }
        rule.waitForIdle()
        val before = page.value
        assertTrue(before > 0)
        rule.onNode(firstFilm).performTouchInput { swipeUp(startY = bottom, endY = top - 60.dp.toPx(), durationMillis = 600) }
        rule.waitForIdle()
        assertEquals(before, page.value)
        rule.onNode(firstFilm).assertDoesNotExist()
        repeat(8) { rule.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasContentDescription("Bitter Islands", substring = true))).performTouchInput { swipeUp() } }
        assertTrue(page.value > before)
    }

    @Test fun filtersByAColumn() {
        show(Look.LIGHT, one("Services", 500, overview()))
        rule.onNode(hasText("State") and isHeading()).performClick()
        rule.onNodeWithText("Filter").performClick()
        rule.onNode(isToggleable() and hasAnyDescendant(hasText("down")) or isToggleable() and hasText("down")).performClick()
        rule.onNodeWithText("1 of 8 rows").assertExists()
        rule.onNodeWithText("Clear").performClick()
        rule.onNodeWithText("1 of 8 rows").assertDoesNotExist()
    }

    @Test fun picksAFrame() {
        val frames = listOf(DisplayFrame(simple.frame.copy(name = "Orders"), simple.fields), DisplayFrame(overview().frame.copy(name = "Services"), overview().fields))
        show(Look.LIGHT, Shown("Several", 300.dp, """{"frameIndex": 1}""", frames))
        rule.onNodeWithText("8 rows").assertIsDisplayed()
        rule.onNodeWithContentDescription("Choose a table").performClick()
        rule.onNodeWithText("Orders").performClick()
        rule.onNodeWithText("Region").assertIsDisplayed()
        rule.onNodeWithText("3 rows").assertIsDisplayed()
    }

    @Test fun oddData() {
        show(
            Look.LIGHT,
            one("Nothing", 60, frame()),
            one("No rows", 120, frame(column(texts("Name")), column(numbers("Value")))),
            one("Nulls", 160, frame(
                column(texts("Name", null, null)),
                column(numbers("Value", null, Double.NaN), cell("gauge")),
                column(numbers("Inf", Double.POSITIVE_INFINITY, 1), cell("gauge")),
                column(Field("Trend", FieldType.FRAMES, listOf(null, trend(0, 1.0, 1))), cell("sparkline")),
            )),
            one("Broken options", 120, simple, """{"frameIndex": "x", "sortBy": 3, "frozenColumns": {"left": 99}, "footer": 1}"""),
            one("Array", 120, frame(column(Field("List", FieldType.OTHER, listOf(JSONArray("[1, 2]"), null)), cell("pill")))),
        )
        rule.save("table-odd-light")
        assertTrue(opened == null)
    }
}
