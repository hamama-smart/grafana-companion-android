package io.github.yogevm15.grafana.alerts.data

import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.RuleSource
import io.github.yogevm15.grafana.dashboard.vars.percentEncode
import java.net.URLDecoder

// Where Grafana's web page shows rules, below the server's address.

/** The rule that an address such as "alerting/grafana/abc/view?tab=history" shows. [RuleId.source] is a name when it's a data source. */
fun ruleOfPath(path: String): RuleId? {
    val parts = segments(path)
    if (parts.size != 4 || parts[0] != "alerting" || parts.any { it.isEmpty() }) return null
    val (_, source, name, page) = parts
    return when (page) {
        "view" -> if (source == RuleSource.GRAFANA) RuleId(RuleSource.GRAFANA, name) else identifier(name) ?: RuleId(RuleSource.GRAFANA, name).takeIf { '$' !in name }
        "find" -> {
            val query = parameters(path)
            RuleId(source, null, query["namespace"].orEmpty(), query["group"].orEmpty(), name, query["variant"].orEmpty())
        }
        else -> null
    }
}

/**
 * Where the web shows this rule. Those of data sources go by "find", which looks them up by name: the identifiers in the
 * addresses of their pages end in a hash that every version of Grafana makes in another way.
 */
fun RuleId.toPath(/** The page knows data sources by their names. */ sourceName: String = source): String {
    if (uid != null) return "alerting/${RuleSource.GRAFANA}/${percentEncode(uid)}/view"
    if (source == RuleSource.GRAFANA) return "alerting/list?search=" + percentEncode("rule:\"$name\"")
    val place = listOf("namespace" to namespace, "group" to group, "variant" to variant).filter { it.second.isNotEmpty() }
    return "alerting/${percentEncode(sourceName)}/${percentEncode(name)}/find" +
        place.joinToString("&", "?") { (key, value) -> "$key=${percentEncode(value)}" }.takeIf { place.isNotEmpty() }.orEmpty()
}

fun Rule.toPath(): String = id.toPath(source.name)

fun isRuleList(path: String): Boolean = segments(path).let { it == listOf("alerting") || it == listOf("alerting", "list") }

/** What the list is asked to show, such as "state:firing". */
fun searchOfPath(path: String): String = parameters(path).let { it["search"] ?: it["queryString"] ?: it["dataSource"]?.let { name -> "datasource:\"$name\"" } }.orEmpty()

private fun segments(path: String): List<String> = path.substringBefore('#').substringBefore('?').trim('/').split('/').map { decode(it, isQuery = false) }

private fun parameters(path: String): Map<String, String> = path.substringBefore('#').substringAfter('?', "").split('&').filter { it.isNotEmpty() }
    .associate { decode(it.substringBefore('='), isQuery = true) to decode(it.substringAfter('=', ""), isQuery = true) }

private fun decode(text: String, isQuery: Boolean): String =
    runCatching { URLDecoder.decode(if (isQuery) text else text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text)

/** "cri$source$namespace$group$name$hash", also "pri", and without the name before Grafana 10. */
private fun identifier(text: String): RuleId? {
    val parts = text.split('$').map { it.replace("_DOLLAR_", "$").replace('\u001f', '/').replace('\u001e', '\\') }
    if (parts[0] != "cri" && parts[0] != "pri" || parts.size !in 5..6) return null
    return RuleId(parts[1], null, parts[2], parts[3], if (parts.size == 6) parts[4] else "")
}
