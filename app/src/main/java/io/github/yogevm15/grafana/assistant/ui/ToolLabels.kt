package io.github.yogevm15.grafana.assistant.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.engine.Step
import io.github.yogevm15.grafana.assistant.engine.ToolStatus
import io.github.yogevm15.grafana.assistant.engine.parseArguments
import io.github.yogevm15.grafana.assistant.engine.str

/** Each text has three forms, separated by "|": running, done and failed. */
@StringRes
private fun labelOf(tool: String): Int = when (tool) {
    "search_dashboards" -> R.string.assistant_tool_search_dashboards
    "search_folders" -> R.string.assistant_tool_search_folders
    "get_dashboard_by_uid", "get_dashboard_summary", "get_dashboard_property", "list_dashboard_versions" -> R.string.assistant_tool_read_dashboard
    "get_dashboard_panel_queries" -> R.string.assistant_tool_panel_queries
    "get_current" -> R.string.assistant_tool_current
    "open_dashboard" -> R.string.assistant_tool_open_dashboard
    "open_explore" -> R.string.assistant_tool_open_explore
    "offer_web_version" -> R.string.assistant_tool_offer_web
    "show_chart" -> R.string.assistant_tool_chart
    "get_panel_image" -> R.string.assistant_tool_panel_image
    "list_datasources", "get_datasource" -> R.string.assistant_tool_datasources
    "check_datasources_health" -> R.string.assistant_tool_datasource_health
    "query_sql" -> R.string.assistant_tool_query_sql
    "list_sql_databases", "list_sql_tables", "describe_sql_table" -> R.string.assistant_tool_sql_schema
    "query_prometheus", "query_prometheus_histogram" -> R.string.assistant_tool_query_prometheus
    "list_prometheus_metric_names", "list_prometheus_metric_metadata" -> R.string.assistant_tool_metrics
    "list_prometheus_label_names", "list_prometheus_label_values", "list_loki_label_names", "list_loki_label_values", "analyze_loki_labels" ->
        R.string.assistant_tool_labels
    "query_loki_logs", "query_loki_stats", "query_loki_patterns", "query_cloudwatch_logs", "query_elasticsearch" -> R.string.assistant_tool_logs
    "search_tempo_traces", "get_tempo_trace", "query_tempo_metrics", "query_tempo_exceptions", "diff_tempo_traces" -> R.string.assistant_tool_traces
    "query_cloudwatch" -> R.string.assistant_tool_cloudwatch
    "query_pyroscope" -> R.string.assistant_tool_profiles
    "alerting_rules_read" -> R.string.assistant_tool_alert_rules
    "alerting_silences_read" -> R.string.assistant_tool_silences
    "alerting_manage_routing" -> R.string.assistant_tool_routing
    "get_annotations", "get_annotation_tags" -> R.string.assistant_tool_annotations
    "list_snapshots", "get_snapshot" -> R.string.assistant_tool_snapshots
    "generate_deeplink" -> R.string.assistant_tool_link
    "search_docs", "get_doc", "get_query_examples", "get_tempo_traceql_docs" -> R.string.assistant_tool_docs
    "user_info", "list_users_by_org", "list_teams" -> R.string.assistant_tool_people
    "compact_conversation" -> R.string.assistant_tool_compact
    else -> 0
}

@Composable
fun toolLabel(step: Step.Tool): String {
    val id = labelOf(step.name)
    val forms = if (id != 0) stringResource(id) else {
        // A tool added to Grafana since: its name, in words.
        val name = step.name.replace('_', ' ')
        stringResource(R.string.assistant_tool_other, name)
    }
    return forms.split('|').let { f -> f.getOrElse(step.status.ordinal) { f[0] } }.trim()
}

private val HINTS = listOf(
    "title", "expr", "logql", "queryString", "rawSql", "query", "table", "metric", "labelName", "request", "jsonPath", "uid",
    "dashboardUid", "datasourceUid", "name",
)

/** What a call was about: the query, table or search words. */
fun toolHint(step: Step.Tool): String {
    val args = parseArguments(step.args)
    return HINTS.firstNotNullOfOrNull { args.str(it)?.ifBlank { null } }?.replace(Regex("\\s+"), " ")?.trim()?.take(200).orEmpty()
}

/** Whether [toolHint] is a query or an identifier rather than words. */
fun isCodeHint(step: Step.Tool): Boolean {
    val args = parseArguments(step.args)
    return when (HINTS.firstOrNull { !args.str(it).isNullOrBlank() }) {
        "title", "name" -> false
        "query" -> step.name.startsWith("query_") || step.name == "search_tempo_traces"
        else -> true
    }
}

fun failedCount(steps: List<Step>): Int = steps.count { it is Step.Tool && it.status == ToolStatus.Error }
