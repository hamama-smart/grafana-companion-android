package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.frame.QueryNotice
import io.github.yogevm15.grafana.dashboard.load.Placed
import io.github.yogevm15.grafana.dashboard.load.PlacedPanel
import io.github.yogevm15.grafana.dashboard.load.PlacedSection
import io.github.yogevm15.grafana.dashboard.load.allPanels
import io.github.yogevm15.grafana.dashboard.model.AdHocFilter
import io.github.yogevm15.grafana.dashboard.model.AnnotationQuery
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.CursorSync
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.DashboardLink
import io.github.yogevm15.grafana.dashboard.model.DataLink
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.PanelQuery
import io.github.yogevm15.grafana.dashboard.model.QueryOptions
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfigSource
import io.github.yogevm15.grafana.dashboard.query.QueryProblem
import io.github.yogevm15.grafana.dashboard.query.TimeWindow
import io.github.yogevm15.grafana.dashboard.state.DashboardController
import io.github.yogevm15.grafana.dashboard.state.DashboardState
import io.github.yogevm15.grafana.dashboard.state.PanelState
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar
import io.github.yogevm15.grafana.dashboard.vars.VariableState
import io.github.yogevm15.grafana.util.TimeRange
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** A controller that keeps what it's told, without a server. */
class FakeController(initial: DashboardState, private val panels: Map<String, PanelState> = emptyMap()) : DashboardController {
    override val state = MutableStateFlow(initial)
    val calls = ArrayList<String>()
    private val flows = HashMap<String, MutableStateFlow<PanelState>>()

    /** The panels someone wanted the data of. */
    val asked: Set<String> get() = flows.keys

    override fun panel(id: String): MutableStateFlow<PanelState> = flows.getOrPut(id) { MutableStateFlow(panels[id] ?: PanelState()) }
    override fun setPanelWidth(id: String, widthPx: Int) = Unit
    override fun refresh() { calls += "refresh" }
    override fun refreshPanel(id: String) { calls += "refresh $id" }
    override fun reload() { calls += "reload" }
    override fun setRange(range: TimeRange) = state.update { it.copy(range = range) }
    override fun zoom(from: Long, to: Long) = state.update { it.copy(range = TimeRange("$from", "$to"), canZoomBack = true) }
    override fun zoomBack() = state.update { it.copy(range = TimeRange("now-6h", "now"), canZoomBack = false) }
    override fun zoomOut() { calls += "zoom out" }
    override fun shift(direction: Int) { calls += "shift $direction" }
    override fun setRefresh(interval: String?) = state.update { it.copy(refresh = interval) }
    override fun pick(variable: String, choice: Choice) = change(variable) { it.copy(choice = choice) }
    override fun setFilters(variable: String, filters: List<AdHocFilter>) = change(variable) { it.copy(filters = filters) }
    override suspend fun filterKeys(variable: String) = listOf("cluster", "instance", "job", "namespace", "pod", "route", "status").map { Option(it, it) }
    override suspend fun filterValues(variable: String, key: String) = List(12) { Option("$key-$it", "$key-$it") }
    override fun setAnnotations(name: String, isOn: Boolean) = state.update { it.copy(annotationSwitches = it.annotationSwitches + (name to isOn)) }
    override fun setCollapsed(row: String, isCollapsed: Boolean) = state.update { it.copy(collapsed = it.collapsed + (row to isCollapsed)) }
    override fun setAllCollapsed(isCollapsed: Boolean) =
        state.update { s -> s.copy(collapsed = (s.layout as? Placed.Rows)?.rows.orEmpty().associate { it.id to isCollapsed }) }
    override fun selectTab(group: String, tab: String) = state.update { it.copy(selectedTabs = it.selectedTabs + (group to tab)) }
    override fun openPanel(id: String?) = state.update { it.copy(openPanel = id) }

    fun filters(name: String) = state.value.variables.first { it.name == name }.filters
    fun picked(name: String) = state.value.variables.first { it.name == name }.choice
    private fun change(name: String, how: (VariableState) -> VariableState) =
        state.update { s -> s.copy(variables = s.variables.map { if (it.name == name) how(it) else it }) }
}

/** The dashboard of a made-up shop, with something of everything. */
object FakeDashboard {
    private var next = 0

    private fun placed(
        type: String, title: String, x: Int, y: Int, w: Int, h: Int, unit: String? = null, description: String? = null, options: QueryOptions = QueryOptions(),
        links: List<DataLink> = emptyList(), isTransparent: Boolean = false, json: String = "{}", expr: String? = "sum(rate(http_requests_total[5m]))",
        scoped: Map<String, ScopedVar> = emptyMap(), id: String = "panel-${++next}",
    ) = PlacedPanel(
        id,
        Panel(
            id, id.removePrefix("panel-").toIntOrNull() ?: 0, type, title, description, isTransparent, links, JSONObject(json),
            parseFieldConfigSource(JSONObject().put("defaults", JSONObject().put("unit", unit))), DataSourceRef("prometheus", "prom"),
            listOfNotNull(expr?.let { PanelQuery("A", false, DataSourceRef("prometheus", "prom"), JSONObject().put("expr", it)) }), queryOptions = options,
        ),
        scoped, x, y, w, h,
    )

    val requests = placed("timeseries", "Requests by service", 0, 0, 12, 8, "reqps", "Counts what the **load balancer** saw. See the [runbook](https://example.com/runbook).")
    val latency = placed("timeseries", "Latency at the 95th percentile, compared with a day ago", 12, 0, 12, 8, "s", options = QueryOptions(timeFrom = "1h", timeShift = "1d"))
    val orders = placed("stat", "Orders", 0, 0, 6, 4, "short")
    val errors = placed("stat", "Error rate", 6, 0, 6, 4, "percent")
    private val overview = listOf(
        placed("text", "", 0, 0, 24, 3, isTransparent = true, expr = null, json = """{"mode":"markdown","content":"**On call this week:** Dana. Problems with payments go to the [payments channel](https://example.com/chat) first."}"""),
        orders.copy(y = 3), errors.copy(y = 3), placed("stat", "Slowest page", 12, 3, 6, 4, "ms"), placed("stat", "Active carts", 18, 3, 6, 4, "short"),
    )
    private val traffic = listOf(
        requests, latency,
        placed("gauge", "CPU", 0, 8, 4, 5, "percent"), placed("gauge", "Memory", 4, 8, 4, 5, "percent"), placed("gauge", "Disk", 8, 8, 4, 5, "percent"),
        placed("bargauge", "Queue length", 12, 8, 12, 5, "short"),
        placed("table", "Top pages", 0, 13, 12, 9), placed("piechart", "Payments", 12, 13, 12, 9, "short"),
        placed("acme-floor-plan-panel", "Orders on the map", 0, 22, 12, 6), placed("logs", "Errors in the log", 12, 22, 12, 6),
    )

    private fun section(id: String, title: String, panels: List<PlacedPanel>, isCollapsed: Boolean = false, hideHeader: Boolean = false) =
        PlacedSection(id, title, Placed.Grid(panels), isCollapsed, hideHeader)

    fun charts(name: String, count: Int) = List(count) { placed("timeseries", "$name ${it + 1}", it % 2 * 12, it / 2 * 8, 12, 8, "short") }

    val database = section("db", "Database on \$job", charts("Queries", 6), isCollapsed = true)
    val rows = Placed.Rows(
        listOf(
            section("top", "", overview, hideHeader = true), section("traffic", "Traffic", traffic), database,
            section("cache", "Cache", charts("Cache", 4), isCollapsed = true), section("queues", "Queues and background jobs", charts("Queue", 8), isCollapsed = true),
            section("nodes", "Nodes", charts("Node", 1), isCollapsed = true),
        ),
    )
    val closed = Placed.Rows(rows.rows.filter { !it.hideHeader }.map { it.copy(isCollapsed = true) })
    val tabs = Placed.Tabs(listOf("Overview" to rows, "Payments" to closed, "Shipping" to Placed.Grid(charts("Parcels", 3)), "Warehouse" to rows, "Costs" to rows).mapIndexed { i, (t, c) -> PlacedSection("tab-$i", t, c) })

    private val hosts = List(3000) { Option("web-%04d.eu-west".format(it), "web-%04d.eu-west:9090".format(it)) }
    private val all = Option("All", Choice.ALL)
    val variables = listOf(
        VariableState(
            Variable.Query("job", "Job", null, Variable.Hide.NO, Choice.of("shop"), false, false, null, true, emptyList(), null, JSONObject(), null),
            listOf("cart", "checkout", "mail", "payments", "search", "shop").map { Option(it, it) }, Choice.of("shop"),
        ),
        VariableState(
            Variable.Query("instance", "Instance", "The servers the panels are about", Variable.Hide.NO, Choice.of(Choice.ALL), true, true, null, true, emptyList(), null, JSONObject(), null),
            listOf(all) + hosts, Choice(listOf(hosts[7], hosts[12], hosts[40], hosts[41])),
        ),
        VariableState(Variable.Interval("step", null, null, Variable.Hide.LABEL, Choice.of("5m"), "1m,5m,1h", false, 10, "10s"), listOf("1m", "5m", "1h").map { Option(it, it) }, Choice.of("5m")),
        VariableState(Variable.Switch("compare", "Compare", null, Variable.Hide.NO, Choice.of("on"), "on", "off"), choice = Choice.of("on")),
        VariableState(Variable.Text("search", "Search", null, Variable.Hide.NO, Choice.of("")), choice = Choice.of("")),
        VariableState(
            Variable.AdHoc("filters", "Filters", null, Variable.Hide.NO, Choice(), DataSourceRef("prometheus", "prom"), emptyList(), emptyList()),
            filters = listOf(AdHocFilter("cluster", "=", "eu-west"), AdHocFilter("status", "=|", "500", listOf("500", "503"))),
        ),
        VariableState(Variable.Constant("secret", "Secret", null, Variable.Hide.NO, Choice.of("x")), choice = Choice.of("x")),
        VariableState(Variable.Text("hidden", "Hidden", null, Variable.Hide.YES, Choice.of("x")), choice = Choice.of("x")),
    )

    fun dashboard(title: String = "Shop overview") = Dashboard(
        "shop", title, "What to look at **first** when the shop is slow.", listOf("shop", "production"), cursorSync = CursorSync.CROSSHAIR,
        annotations = listOf(
            AnnotationQuery("Deployments", true, false, "blue", false, null, JSONObject()), AnnotationQuery("Incidents", false, false, "red", false, null, JSONObject()),
        ),
        links = listOf(
            DashboardLink("Runbook", "link", "https://example.com/runbook", keepTime = true), DashboardLink("Shop dashboards", "dashboards", null, listOf("shop")),
        ),
    )

    fun state(layout: Placed = rows, title: String = "Shop overview") = DashboardState(
        dashboard(title), layout = layout, variables = variables, window = TimeWindow(NOW - 6 * HOUR, NOW), zone = UTC,
        interpolator = object : Interpolator {
            override fun replace(text: String, scoped: Map<String, ScopedVar>, format: String?) =
                scoped.entries.fold(text.replace("\$job", "shop")) { t, (name, value) -> t.replace("\$$name", value.text) }
        },
    )

    private fun line(seed: Int, base: Double, count: Int = 120): List<Double?> {
        val noise = Random(seed)
        return List(count) { base * (1 + 0.35 * sin(it / 18.0 + seed) + 0.12 * sin(it / 5.0 * PI / 2 + seed) + noise.nextDouble(-0.06, 0.06)) }
    }

    /** As from Prometheus, with a legend. */
    private fun series(vararg lines: Pair<String, List<Double?>>) = lines.map { (name, values) ->
        Frame(name, "A", listOf(times(values.size), Field("Value", FieldType.NUMBER, values, mapOf("service" to name), FieldConfig(displayNameFromDS = name))))
    }

    private fun one(name: String, seed: Int, base: Double) = series(name to line(seed, base))

    fun data(placed: PlacedPanel): PanelState {
        val seed = placed.id.hashCode()
        val frames = when (placed.panel.type) {
            "text" -> emptyList()
            "timeseries" -> series("cart" to line(seed, 420.0), "checkout" to line(seed + 1, 260.0), "search" to line(seed + 2, 610.0), "payments" to line(seed + 3, 120.0))
            "gauge" -> one(placed.panel.title, seed, 62.0)
            "stat" -> one(placed.panel.title, seed, if (placed.panel.title == "Error rate") 0.8 else 1240.0)
            "bargauge" -> series("mail" to line(1, 40.0), "invoices" to line(2, 75.0), "search index" to line(3, 22.0), "thumbnails" to line(4, 55.0))
            "piechart" -> series("Card" to line(1, 640.0), "Wallet" to line(2, 310.0), "Invoice" to line(3, 90.0))
            "logs" -> listOf(Frame("logs", "A", listOf(times(30), texts("Line", *Array(30) { "level=error msg=\"payment ${1000 + it} was refused\" gateway=blue" }))))
            else -> listOf(
                Frame(
                    "pages", "A",
                    listOf(
                        texts("Page", *Array(40) { listOf("/", "/cart", "/search", "/item/1201", "/checkout", "/account")[it % 6] + if (it > 5) "?p=$it" else "" }),
                        numbers("Views", *Array(40) { 98000 / (it + 1) }), numbers("Seconds", *Array(40) { 0.12 + it * 0.013 }),
                    ),
                ),
            )
        }
        return PanelState(frames.map { it.copy(meta = FrameMeta(executedQuery = "sum by (service) (\n  rate(http_requests_total{job=\"shop\"}[5m])\n)")) }, TimeWindow(NOW - 6 * HOUR, NOW), loadedAt = NOW)
    }

    fun panels(layout: Placed = rows): Map<String, PanelState> = layout.allPanels().associate { it.id to data(it) }

    /** Panels in every state there is, by what is wrong with them. */
    fun troubled(): Map<String, PanelState> = panels() + mapOf(
        orders.id to data(orders).copy(alertState = "alerting"),
        errors.id to PanelState(problem = QueryProblem.Failed("bad_data: 1:14: parse error: unclosed left parenthesis", "A")),
        overview[3].id to PanelState(emptyList()), overview[4].id to PanelState(isLoading = true),
        requests.id to data(requests).copy(problem = QueryProblem.Offline, alertState = "pending", notices = listOf(QueryNotice("warning", "The data source cut the answer at 10,000 series."))),
        latency.id to PanelState(problem = QueryProblem.Failed("bad_data: invalid parameter \"query\": 1:14: parse error: unclosed left parenthesis in the middle of a long query", "A")),
        traffic[2].id to PanelState(problem = QueryProblem.DataSourceMissing("prom-old")), traffic[3].id to PanelState(isLoading = true),
        traffic[5].id to PanelState(emptyList()), traffic[6].id to PanelState(isLoading = true), traffic[7].id to PanelState(problem = QueryProblem.NeedsBrowser("Google Sheets")),
    )

    fun controller(layout: Placed = rows, state: DashboardState = state(layout), panels: Map<String, PanelState> = panels(layout)) = FakeController(state, panels)
}
