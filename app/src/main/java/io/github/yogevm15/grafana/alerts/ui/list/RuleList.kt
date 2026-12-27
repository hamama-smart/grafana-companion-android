package io.github.yogevm15.grafana.alerts.ui.list

import androidx.compose.runtime.Immutable
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.RuleSource
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.data.GrafanaApiClient
import org.json.JSONArray
import org.json.JSONObject

enum class RuleSort { WORST, NAME, CHANGED }

enum class RuleType { ALERTING, RECORDING }

/** What is chosen by tapping. What is typed is a [RuleSearch]. */
@Immutable
data class RuleFilter(
    val statuses: Set<RuleStatus> = emptySet(),
    val folders: Set<String> = emptySet(),
    /** UIDs of data sources. */
    val sources: Set<String> = emptySet(),
    /** Several values of one label widen the choice, different labels narrow it down. */
    val labels: Set<Pair<String, String>> = emptySet(),
    val type: RuleType? = null,
    val sort: RuleSort = RuleSort.WORST,
) {
    /** How many choices of the filter sheet are in effect. */
    val sheetCount: Int get() = folders.size + sources.size + labels.size + (if (type == null) 0 else 1)
    val isActive: Boolean get() = statuses.isNotEmpty() || sheetCount > 0

    fun cleared() = RuleFilter(sort = sort)

    /** Everything but the state, which the chips count. */
    internal fun matches(rule: Rule): Boolean =
        (folders.isEmpty() || rule.folder in folders) && (sources.isEmpty() || rule.source.uid in sources) &&
            (type == null || rule.isRecording == (type == RuleType.RECORDING)) &&
            (labels.isEmpty() || labels.groupBy({ it.first }, { it.second }).all { (name, values) ->
                rule.labels[name] in values || rule.instances.any { it.labels[name] in values }
            })

    fun toJson(): String = JSONObject()
        .put("statuses", JSONArray(statuses.map { it.name })).put("folders", JSONArray(folders.toList())).put("sources", JSONArray(sources.toList()))
        .put("labels", JSONArray(labels.map { JSONArray(listOf(it.first, it.second)) })).put("type", type?.name).put("sort", sort.name)
        .toString()

    companion object {
        fun fromJson(text: String): RuleFilter = try {
            val json = JSONObject(text)
            fun strings(name: String) = json.getJSONArray(name).let { list -> (0 until list.length()).map { list.getString(it) } }.toSet()
            RuleFilter(
                strings("statuses").map { RuleStatus.valueOf(it) }.toSet(), strings("folders"), strings("sources"),
                json.getJSONArray("labels").let { all -> (0 until all.length()).map { all.getJSONArray(it) } }
                    .map { it.getString(0) to it.getString(1) }.toSet(),
                json.optString("type").ifEmpty { null }?.let { RuleType.valueOf(it) }, RuleSort.valueOf(json.getString("sort")),
            )
        } catch (_: Exception) {
            RuleFilter()
        }

        /** The search of a link: what has a chip or a switch here is chosen there, the rest goes into the search box. */
        fun ofSearch(search: String): Pair<RuleFilter, String> {
            var filter = RuleFilter()
            val rest = RuleSearch.termsOf(search).filter { term ->
                val statuses = if (term.key == "state") RuleSearch.statesOf(term.value) else emptySet()
                val type = if (term.key == "type") RuleType.entries.firstOrNull { it.name.equals(term.value, true) } else null
                filter = filter.copy(statuses = filter.statuses + statuses, type = type ?: filter.type)
                statuses.isEmpty() && type == null
            }
            return filter to rest.joinToString(" ") { it.raw }
        }
    }
}

@Immutable
class RuleItem(val key: String, val rule: Rule, val status: RuleStatus) {
    val firing = rule.instances.count { it.state == RuleState.FIRING }
    val tags: List<Pair<String, String>> = rule.labels.filterKeys { it != "severity" && !isTechnical(it) }.toList().sortedBy { it.first }
    val summary: String? = rule.annotations["summary"]?.ifBlank { null } ?: rule.annotations["description"]?.ifBlank { null }
        ?: rule.instances.firstNotNullOfOrNull { it.annotations["summary"]?.ifBlank { null } }
    val dashboard: Pair<String, Int?>? = rule.annotations["__dashboardUid__"]?.ifBlank { null }?.let { it to rule.annotations["__panelId__"]?.toIntOrNull() }
}

@Immutable
class RuleGroup(val key: String, val name: String, val items: List<RuleItem>)

/** [folder] is null for the rules that need attention, and for a list that isn't arranged by folder. */
@Immutable
class RuleSection(val key: String, val folder: String?, val source: RuleSource?, val groups: List<RuleGroup>) {
    val count = groups.sumOf { it.items.size }
}

class Choice<T>(val value: T, val label: String, val count: Int)

/** What there is to filter by, the most common first. */
@Immutable
class RuleChoices(
    val folders: List<Choice<String>>, val sources: List<Choice<String>>,
    val labels: List<Pair<String, List<Choice<String>>>>, val recording: Int,
)

/** The rules as the list shows them. */
@Immutable
class RuleList(
    /** Without any filter. */
    val total: Int,
    /** How many there are in each state, among those that match everything else. */
    val counts: Map<RuleStatus, Int>,
    val sections: List<RuleSection>, val choices: RuleChoices,
) {
    val shown = sections.sumOf { it.count }

    companion object {
        const val PROBLEMS = "problems"
        const val ALL = "all"

        /** Not for the main thread when there are many. */
        fun of(rules: List<Rule>, filter: RuleFilter, search: RuleSearch): RuleList {
            val matching = rules.filter { filter.matches(it) && search.matches(it) }
            // Prometheus allows two rules of the same name in one group.
            val seen = mutableMapOf<String, Int>()
            val items = matching.filter { filter.statuses.isEmpty() || it.status in filter.statuses }.map { rule ->
                val key = rule.id.key()
                val number = seen.merge(key, 1, Int::plus)!!
                RuleItem(if (number == 1) key else "$key#$number", rule, rule.status)
            }
            return RuleList(rules.size, matching.groupingBy { it.status }.eachCount(), arrange(items, filter.sort), choicesOf(rules))
        }

        private val byName = compareBy<RuleItem, String>(String.CASE_INSENSITIVE_ORDER) { it.rule.name }
        private val worstFirst = compareBy<RuleItem>({ it.status }, { GrafanaApiClient.severityRank(it.rule.severity) })
            .thenByDescending { it.rule.since ?: 0L }.then(byName)

        private fun arrange(items: List<RuleItem>, sort: RuleSort): List<RuleSection> {
            fun flat(key: String, items: List<RuleItem>) =
                if (items.isEmpty()) emptyList() else listOf(RuleSection(key, null, null, listOf(RuleGroup(key, "", items))))
            return when (sort) {
                RuleSort.NAME -> flat(ALL, items.sortedWith(byName))
                RuleSort.CHANGED -> flat(ALL, items.sortedWith(compareByDescending<RuleItem> { it.rule.since ?: 0L }.then(byName)))
                RuleSort.WORST -> {
                    val (problems, others) = items.partition { it.status.isProblem }
                    flat(PROBLEMS, problems.sortedWith(worstFirst)) + others.groupBy { it.rule.source to it.rule.folder }
                        .map { (place, inFolder) ->
                            val (source, folder) = place
                            val key = "folder:${source.uid}:${folder.replace(":", "::")}"
                            val groups = inFolder.groupBy { it.rule.group }.map { (name, list) ->
                                RuleGroup("$key: $name", name, list.sortedWith(worstFirst))
                            }
                            RuleSection(key, folder, source, groups.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }))
                        }
                        .sortedWith(compareByDescending<RuleSection> { it.source!!.isGrafana }
                            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.source!!.name }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.folder!! })
                }
            }
        }

        private const val MAX_LABELS = 8
        private const val MAX_VALUES = 40

        private fun choicesOf(rules: List<Rule>): RuleChoices {
            val byCount = compareByDescending<Choice<String>> { it.count }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
            val labels = mutableMapOf<String, MutableMap<String, Int>>()
            rules.forEach { rule ->
                val own = rule.labels + listOfNotNull(rule.severity?.let { "severity" to it })
                own.forEach { (name, value) -> if (!isTechnical(name)) labels.getOrPut(name, ::mutableMapOf).merge(value, 1, Int::plus) }
            }
            return RuleChoices(
                rules.groupingBy { it.folder }.eachCount().map { (name, count) -> Choice(name, name, count) }.sortedWith(byCount),
                rules.groupBy { it.source }.map { (source, list) -> Choice(source.uid, source.name, list.size) }.sortedWith(byCount),
                // A label that is different everywhere, such as an id, is something to search for instead.
                labels.filterValues { it.size <= MAX_VALUES }.toList()
                    .sortedWith(
                        compareByDescending<Pair<String, Map<String, Int>>> { it.first == "severity" }
                            .thenByDescending { it.second.values.sum() }.thenBy { it.first },
                    )
                    .take(MAX_LABELS).map { (name, values) ->
                        val sorted = values.map { (value, count) -> Choice(value, value, count) }.sortedWith(byCount)
                        name to if (name == "severity") sorted.sortedBy { GrafanaApiClient.severityRank(it.value) } else sorted
                    },
                rules.count { it.isRecording },
            )
        }
    }
}

/** Labels that Grafana adds for itself. */
private fun isTechnical(label: String) = label.startsWith("__") || label == "alertname" || label == "grafana_folder"

/** Unique text for a rule, for lists and the back stack. */
fun RuleId.key(): String = uid?.let { "$source/$it" } ?: listOf(source, namespace, group, name, variant).joinToString("/") { it.replace("/", "//") }
