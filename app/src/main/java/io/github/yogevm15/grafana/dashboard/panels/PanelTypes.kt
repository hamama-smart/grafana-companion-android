package io.github.yogevm15.grafana.dashboard.panels

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.dashboard.panels.canvas.CanvasPanel
import io.github.yogevm15.grafana.dashboard.panels.canvas.canvasRatio
import io.github.yogevm15.grafana.dashboard.panels.category.BarChartPanel
import io.github.yogevm15.grafana.dashboard.panels.category.HistogramPanel
import io.github.yogevm15.grafana.dashboard.panels.category.PieChartPanel
import io.github.yogevm15.grafana.dashboard.panels.community.ClockPanel
import io.github.yogevm15.grafana.dashboard.panels.community.PolystatPanel
import io.github.yogevm15.grafana.dashboard.panels.content.AlertListPanel
import io.github.yogevm15.grafana.dashboard.panels.content.AnnotationListPanel
import io.github.yogevm15.grafana.dashboard.panels.content.DashboardListPanel
import io.github.yogevm15.grafana.dashboard.panels.content.LogsPanel
import io.github.yogevm15.grafana.dashboard.panels.content.NewsPanel
import io.github.yogevm15.grafana.dashboard.panels.content.TextPanel
import io.github.yogevm15.grafana.dashboard.panels.geomap.GeomapPanel
import io.github.yogevm15.grafana.dashboard.panels.live.DebugPanel
import io.github.yogevm15.grafana.dashboard.panels.live.LivePanel
import io.github.yogevm15.grafana.dashboard.panels.matrix.HeatmapPanel
import io.github.yogevm15.grafana.dashboard.panels.matrix.StateTimelinePanel
import io.github.yogevm15.grafana.dashboard.panels.matrix.StatusHistoryPanel
import io.github.yogevm15.grafana.dashboard.panels.matrix.XYChartPanel
import io.github.yogevm15.grafana.dashboard.panels.nodegraph.NodeGraphPanel
import io.github.yogevm15.grafana.dashboard.panels.stat.BarGaugePanel
import io.github.yogevm15.grafana.dashboard.panels.stat.GaugePanel
import io.github.yogevm15.grafana.dashboard.panels.stat.StatPanel
import io.github.yogevm15.grafana.dashboard.panels.table.TablePanel
import io.github.yogevm15.grafana.dashboard.panels.timeseries.CandlestickPanel
import io.github.yogevm15.grafana.dashboard.panels.timeseries.TimeSeriesPanel
import io.github.yogevm15.grafana.dashboard.panels.timeseries.TrendPanel
import io.github.yogevm15.grafana.dashboard.panels.trace.FlameGraphPanel
import io.github.yogevm15.grafana.dashboard.panels.trace.TracePanel

/** The panel types drawn here, by the id of their plugin. For any other, the app offers Grafana's own page. */
val PANEL_TYPES: Map<String, PanelType> = mapOf(
    "timeseries" to PanelType(minHeight = 240.dp, maxHeight = 400.dp) { p, m -> TimeSeriesPanel(p, m) },
    "trend" to PanelType(minHeight = 240.dp, maxHeight = 400.dp) { p, m -> TrendPanel(p, m) },
    "candlestick" to PanelType(minHeight = 260.dp) { p, m -> CandlestickPanel(p, m) },
    "stat" to PanelType(canShareRow = true, minHeight = 104.dp, maxHeight = 200.dp, isFullBleed = true) { p, m -> StatPanel(p, m) },
    "gauge" to PanelType(canShareRow = true, minHeight = 148.dp, maxHeight = 280.dp) { p, m -> GaugePanel(p, m) },
    "bargauge" to PanelType(minHeight = 120.dp) { p, m -> BarGaugePanel(p, m) },
    "table" to PanelType(minHeight = 360.dp, maxHeight = 560.dp, isFullBleed = true, hugsContent = true) { p, m -> TablePanel(p, m) },
    "barchart" to PanelType(minHeight = 240.dp, maxHeight = 400.dp) { p, m -> BarChartPanel(p, m) },
    "piechart" to PanelType(minHeight = 240.dp) { p, m -> PieChartPanel(p, m) },
    "histogram" to PanelType(minHeight = 240.dp, maxHeight = 400.dp) { p, m -> HistogramPanel(p, m) },
    "heatmap" to PanelType(minHeight = 260.dp) { p, m -> HeatmapPanel(p, m) },
    "state-timeline" to PanelType(minHeight = 180.dp) { p, m -> StateTimelinePanel(p, m) },
    "status-history" to PanelType(minHeight = 180.dp) { p, m -> StatusHistoryPanel(p, m) },
    "xychart" to PanelType(minHeight = 260.dp) { p, m -> XYChartPanel(p, m) },
    "logs" to PanelType(minHeight = 320.dp, maxHeight = 560.dp, isFullBleed = true) { p, m -> LogsPanel(p, m) },
    "logstable" to PanelType(minHeight = 320.dp, maxHeight = 560.dp, isFullBleed = true) { p, m -> LogsPanel(p, m) },
    "text" to PanelType(minHeight = 56.dp, maxHeight = Dp.Infinity, needsNoData = true, hugsContent = true) { p, m -> TextPanel(p, m) },
    "dashlist" to PanelType(minHeight = 200.dp, needsNoData = true, isFullBleed = true, hugsContent = true) { p, m -> DashboardListPanel(p, m) },
    "alertlist" to PanelType(minHeight = 200.dp, needsNoData = true, isFullBleed = true, hugsContent = true) { p, m -> AlertListPanel(p, m) },
    "annolist" to PanelType(minHeight = 200.dp, needsNoData = true, isFullBleed = true, hugsContent = true) { p, m -> AnnotationListPanel(p, m) },
    "news" to PanelType(minHeight = 240.dp, needsNoData = true, isFullBleed = true, hugsContent = true) { p, m -> NewsPanel(p, m) },
    "geomap" to PanelType(minHeight = 300.dp, drawsEmpty = true, isFullBleed = true) { p, m -> GeomapPanel(p, m) },
    "canvas" to PanelType(
        minHeight = 140.dp, maxHeight = 560.dp, needsNoData = true, isFullBleed = true, ratio = { p, columns, rows -> canvasRatio(p.options, columns, rows) },
    ) { p, m -> CanvasPanel(p, m) },
    "nodeGraph" to PanelType(minHeight = 320.dp, isFullBleed = true) { p, m -> NodeGraphPanel(p, m) },
    "flamegraph" to PanelType(minHeight = 320.dp, maxHeight = 560.dp, isFullBleed = true) { p, m -> FlameGraphPanel(p, m) },
    "traces" to PanelType(minHeight = 320.dp, maxHeight = 560.dp, isFullBleed = true) { p, m -> TracePanel(p, m) },
    "live" to PanelType(minHeight = 200.dp, maxHeight = 400.dp, needsNoData = true) { p, m -> LivePanel(p, m) },
    "debug" to PanelType(minHeight = 120.dp, maxHeight = 260.dp, needsNoData = true) { p, m -> DebugPanel(p, m) },
    "grafana-polystat-panel" to PanelType(minHeight = 220.dp) { p, m -> PolystatPanel(p, m) },
    "grafana-clock-panel" to PanelType(canShareRow = true, minHeight = 104.dp, needsNoData = true) { p, m -> ClockPanel(p, m) },
)
