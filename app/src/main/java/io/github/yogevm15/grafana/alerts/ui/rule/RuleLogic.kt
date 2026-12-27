package io.github.yogevm15.grafana.alerts.ui.rule

import io.github.yogevm15.grafana.alerts.LabelMatcher
import io.github.yogevm15.grafana.alerts.Rule
import io.github.yogevm15.grafana.alerts.RuleInstance
import io.github.yogevm15.grafana.alerts.RuleState
import io.github.yogevm15.grafana.alerts.Silence
import io.github.yogevm15.grafana.alerts.StateChange
import io.github.yogevm15.grafana.dashboard.field.formatNumber

/** Say which rule it is, not which of its instances. */
private val OF_THE_RULE = setOf("alertname", "grafana_folder", "rulename")

private fun isPrivate(label: String) = label.startsWith("__") || label in OF_THE_RULE

/** The labels of an instance that its rule doesn't have as well. */
internal fun ownLabels(instance: RuleInstance, rule: Rule): Map<String, String> = ownLabels(instance.labels, rule)

internal fun ownLabels(labels: Map<String, String>, rule: Rule): Map<String, String> =
    labels.filter { (name, value) -> !isPrivate(name) && rule.labels[name] != value }

/** The names of the labels that tell the instances of a rule apart. */
internal fun distinctLabels(rule: Rule): List<String> {
    val all = rule.instances
    if (all.isEmpty()) return emptyList()
    val names = all.flatMapTo(sortedSetOf()) { i -> i.labels.keys.filterNot(::isPrivate) }
    val differing = names.filter { name -> all.any { it.labels[name] != all[0].labels[name] } }
    return differing.ifEmpty { if (all.size == 1) ownLabels(all[0], rule).keys.filter { it != "severity" }.sorted() else emptyList() }
}

private val SAYS_NOTHING = setOf("true", "false", "yes", "no")

/** An instance by the values of its [names], such as "web-1 · /checkout". Values that say nothing alone keep their name. */
internal fun nameOf(instance: RuleInstance, names: List<String>): String = nameOf(instance.labels, names)

internal fun nameOf(labels: Map<String, String>, names: List<String>): String =
    names.mapNotNull { name -> labels[name]?.ifEmpty { null }?.let { if (it in SAYS_NOTHING || it.length < 3 && it.all(Char::isDigit)) "$name $it" else it } }
        // A path doesn't leave its first slash behind at the end of a line.
        .joinToString(" · ") { "\u2068" + (if (it.startsWith("/")) "/\u2060" + it.drop(1) else it) + "\u2069" }

/** Worst first; what nobody has silenced yet before what is taken care of; then the oldest. */
internal fun worstFirst(instances: List<RuleInstance>): List<RuleInstance> =
    instances.sortedWith(compareBy({ it.state }, { it.isSilenced }, { it.since ?: Long.MAX_VALUE }))

private val PLACEHOLDER = Regex("\\{\\{[^}]*\\}\\}")
private val LABEL = Regex("\\\$labels\\.(\\w+)|index\\s+\\\$labels\\s+\"([^\"]+)\"")

/**
 * What an annotation says. The rule itself only has the template, so the words of the worst instance count; when all is well,
 * the blanks are named.
 */
internal fun annotationOf(rule: Rule, name: String): String? {
    val template = rule.annotations[name]?.trim().orEmpty()
    if (template.isNotEmpty() && !template.contains("{{")) return template
    val worst = rule.instances.filter { it.state != RuleState.NORMAL }.minByOrNull { it.state } ?: rule.instances.firstOrNull().takeIf { template.isEmpty() }
    worst?.annotations?.get(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return template.replace(PLACEHOLDER) { blank ->
        LABEL.find(blank.value)?.let { m -> "‹${m.groupValues[1].ifEmpty { m.groupValues[2] }}›" } ?: "…"
    }.ifEmpty { null }
}

/** A plain number is written in the unit of the chart; anything else stays as it came. */
internal fun valueText(value: String?, unit: String?, decimals: Int? = null): String? {
    val text = value?.trim()?.ifEmpty { null } ?: return null
    val number = text.toDoubleOrNull() ?: return text
    return numberText(number, unit, decimals)
}

/** The unit stays behind the number in every language, and on the same line. */
internal fun numberText(value: Double, unit: String?, decimals: Int? = null): String = "\u2066${formatNumber(value, unit, decimals).full.replace(' ', '\u00A0')}\u2069"

/** What was measured at a change. The answer of the condition itself is only yes or no. */
internal fun measured(change: StateChange, condition: String?): Double? =
    (change.values.filterKeys { it != condition }.ifEmpty { change.values }).entries.minByOrNull { it.key }?.value

// Silences

internal const val RULE_UID = "__alert_rule_uid__"

/** Whether matchers mean an instance. Regular expressions are worked out once for all of them. */
internal class Coverage(matchers: List<LabelMatcher>) {
    private val tests = matchers.map { m ->
        val regex = if (m.isRegex) runCatching { Regex(m.value) }.getOrNull() else null
        val test = { value: String -> (if (m.isRegex) regex?.matches(value) == true else m.value == value) == m.isEqual }
        m.name to test
    }

    fun covers(rule: Rule, instance: RuleInstance): Boolean = tests.isNotEmpty() && tests.all { (name, test) ->
        val value = instance.labels[name] ?: when (name) {
            RULE_UID -> rule.id.uid
            "alertname" -> rule.name
            "grafana_folder" -> rule.folder
            else -> rule.labels[name]
        }
        test(value.orEmpty())
    }
}

/** What would go quiet right now. */
internal data class Quiet(val firing: Int, val total: Int, /** Of the rule. */ val firingOf: Int, /** Firing instances of other rules, which a wide silence also catches. */ val elsewhere: Int)

internal fun quietBy(matchers: List<LabelMatcher>, rule: Rule, all: List<Rule>): Quiet {
    val coverage = Coverage(matchers)
    fun firing(r: Rule) = r.instances.filter { it.state == RuleState.FIRING }
    // Nothing else has the UID of this rule.
    val others = if (matchers.any { it.name == RULE_UID && it.isEqual && !it.isRegex }) emptyList() else all.filter { it.id != rule.id }
    return Quiet(
        firing(rule).count { coverage.covers(rule, it) }, rule.instances.count { coverage.covers(rule, it) }, firing(rule).size,
        others.sumOf { r -> firing(r).count { coverage.covers(r, it) } },
    )
}

/** Means a rule and nothing else. */
internal fun matchersOf(rule: Rule): List<LabelMatcher> =
    rule.id.uid?.takeIf { rule.source.isGrafana }?.let { listOf(LabelMatcher(RULE_UID, it)) }
        ?: (listOf(LabelMatcher("alertname", rule.name)) + rule.labels.map { LabelMatcher(it.key, it.value) })

internal fun matchersOf(rule: Rule, instance: RuleInstance): List<LabelMatcher> =
    matchersOf(rule) + ownLabels(instance, rule).toSortedMap().map { LabelMatcher(it.key, it.value) }

/** Whether a matcher is about the rule itself, which people know by its name. */
internal fun LabelMatcher.isOfRule(rule: Rule): Boolean =
    isEqual && !isRegex && (name == RULE_UID && value == rule.id.uid || name == "alertname" && value == rule.name)

/** The silences that keep anything of a rule quiet or will, the longest first. */
internal fun silencesOf(rule: Rule, silences: List<Silence>, now: Long): List<Silence> {
    val used = rule.instances.flatMapTo(HashSet()) { it.silencedBy }
    return silences.filter { s ->
        (s.isActive || s.isPending) && s.endsAt > now && (s.id in used || rule.id.uid != null && s.ruleUid == rule.id.uid)
    }.sortedByDescending { it.endsAt }
}

// History

/** The states of a rule's history as Grafana writes them, such as "Normal (MissingSeries)". */
internal fun stateOf(text: String): RuleState = when (text.substringBefore('(').trim().lowercase()) {
    "alerting", "firing" -> RuleState.FIRING
    "error" -> RuleState.ERROR
    "pending" -> RuleState.PENDING
    "nodata", "no data" -> RuleState.NO_DATA
    "recovering" -> RuleState.RECOVERING
    "paused" -> RuleState.PAUSED
    else -> RuleState.NORMAL
}

internal fun reasonOf(text: String): String? = text.substringAfter('(', "").substringBefore(')').trim().ifEmpty { null }

/** Some time in one state. */
internal data class Stretch(val state: RuleState, val from: Long, val to: Long) {
    val length: Long get() = to - from
}

/**
 * The state of the whole rule from [from] to [to], that is the worst of its instances. [history] is newest first and may not
 * know all instances: the others are taken as they are now.
 */
internal fun stretches(rule: Rule, history: List<StateChange>, from: Long, to: Long): List<Stretch> {
    fun key(labels: Map<String, String>) = labels.filterKeys { !isPrivate(it) }
    val changes = history.filter { it.time <= to }.sortedBy { it.time }
    val byInstance = changes.groupBy { key(it.labels) }
    val counts = IntArray(RuleState.entries.size)
    val now = HashMap<Map<String, String>, RuleState>()
    byInstance.forEach { (labels, own) -> now[labels] = own.lastOrNull { it.time <= from }?.state ?: stateOf(own.first().from) }
    val current = rule.instances.associateBy { key(it.labels) }
    // Those whose labels history writes differently would count twice, so without a match only what lasts that long counts.
    val starts = ArrayList<Pair<Long, Pair<Map<String, String>, RuleState>>>()
    current.forEach { (labels, i) ->
        if (labels !in now && i.state != RuleState.NORMAL) {
            val since = i.since ?: return@forEach
            now[labels] = if (since <= from) i.state else RuleState.NORMAL
            if (since > from) starts += since to (labels to i.state)
        }
    }
    now.values.forEach { counts[it.ordinal]++ }
    fun worst() = RuleState.entries.firstOrNull { counts[it.ordinal] > 0 } ?: rule.state.takeIf { changes.isEmpty() } ?: RuleState.NORMAL
    val steps = (changes.filter { it.time > from }.map { it.time to (key(it.labels) to it.state) } + starts).sortedBy { it.first }
    val found = ArrayList<Stretch>()
    fun add(state: RuleState, start: Long, end: Long) {
        if (end <= start) return
        val last = found.lastOrNull()
        if (last?.state == state) found[found.lastIndex] = last.copy(to = end) else found += Stretch(state, start, end)
    }
    var at = from
    for ((time, change) in steps) {
        add(worst(), at, time)
        at = maxOf(at, time)
        val (labels, state) = change
        now.put(labels, state)?.let { counts[it.ordinal]-- }
        counts[state.ordinal]++
    }
    add(worst(), at, to)
    return found
}

/** Several instances often change together: they are one line. */
internal class Turn(val time: Long, val from: String, val to: String, val state: RuleState, val changes: List<StateChange>)

internal fun turnsOf(history: List<StateChange>): List<Turn> {
    val turns = ArrayList<Turn>()
    for (c in history.sortedByDescending { it.time }) {
        val last = turns.lastOrNull()
        if (last != null && last.time - c.time < 1000 && last.from == c.from && last.to == c.to) {
            turns[turns.lastIndex] = Turn(last.time, last.from, last.to, last.state, last.changes + c)
        } else {
            turns += Turn(c.time, c.from, c.to, c.state, listOf(c))
        }
    }
    return turns
}
