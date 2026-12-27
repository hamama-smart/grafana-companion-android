package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONObject

/** A tool of Grafana's MCP server. */
data class McpTool(val name: String, val description: String, val inputSchema: JSONObject, val readOnlyHint: Boolean?)

/** Grafana marks these as writing, but nothing they do is saved. */
private val WRITE_TOOLS_ALLOWED = setOf("query_sql", "generate_deeplink")
private val READ_NAME = Regex("^(get|list|search|query|find|describe|check|analyze|validate|fetch|read)_|_read$")

/** The assistant never saves anything: Grafana's tools that write are not offered. */
fun isReadOnlyTool(tool: McpTool): Boolean =
    tool.name in WRITE_TOOLS_ALLOWED || (tool.readOnlyHint ?: READ_NAME.containsMatchIn(tool.name))

/** Prometheus itself and those of cloud providers, which have data sources of their own. */
val PROMETHEUS_TYPES = setOf("prometheus", "grafana-amazonprometheus-datasource", "grafana-azureprometheus-datasource")

private val NEEDS = listOf(
    Regex("prometheus") to PROMETHEUS_TYPES,
    Regex("loki") to setOf("loki"),
    Regex("tempo") to setOf("tempo"),
    Regex("pyroscope") to setOf("grafana-pyroscope-datasource"),
    Regex("cloudwatch") to setOf("cloudwatch"),
    Regex("elasticsearch") to setOf("elasticsearch", "grafana-opensearch-datasource"),
    Regex("clickhouse") to setOf("grafana-clickhouse-datasource"),
    Regex("(^|_)sql(_|$)") to setOf(
        "grafana-postgresql-datasource", "postgres", "mysql", "grafana-mysql-datasource", "mssql", "grafana-mssql-datasource",
    ),
)
private val NEEDS_APP = listOf(Regex("oncall|alert_group|incident") to "grafana-irm-app")

/** Whether this Grafana has the data source or app a tool is for; the others only distract the model. */
fun isAvailable(tool: String, datasourceTypes: Set<String>, apps: Set<String>): Boolean =
    NEEDS.all { (match, types) -> !match.containsMatchIn(tool) || types.any { it in datasourceTypes } } &&
        NEEDS_APP.all { (match, app) -> !match.containsMatchIn(tool) || app in apps }

fun toolDefinition(name: String, description: String, parameters: JSONObject): JSONObject = JSONObject()
    .put("type", "function")
    .put("function", JSONObject().put("name", name).put("description", description).put("parameters", parameters))

fun McpTool.definition(): JSONObject = toolDefinition(
    name,
    description,
    JSONObject().put("type", "object").put("properties", inputSchema.obj("properties") ?: JSONObject()).also { p ->
        inputSchema.arr("required")?.takeIf { it.length() > 0 }?.let { p.put("required", it) }
        // Shared definitions some schemas point to.
        inputSchema.obj("\$defs")?.let { p.put("\$defs", it) }
    },
)
