package io.github.yogevm15.grafana.dashboard.vars

import io.github.yogevm15.grafana.assistant.engine.parseArray
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Option
import io.github.yogevm15.grafana.dashboard.model.Variable
import io.github.yogevm15.grafana.dashboard.model.Variable.Sort
import java.text.Normalizer
import org.json.JSONObject

internal val ALL_OPTION = Option("All", Choice.ALL)

/** Turns what a query found into options: picks parts with the regular expression, drops doubles, sorts, adds the fixed ones. */
internal fun optionsOf(found: List<Option>, variable: Variable.Query, regex: JsRegex?): List<Option> {
    val picked = if (regex == null) found else found.flatMap { pickParts(it, regex, onText = variable.regexApplyTo == "text") }
    val sorted = sortOptions(picked.distinctBy { it.value }, variable.sort)
    val fixed = variable.staticOptions
    if (fixed.isEmpty()) return sorted
    val rest = sorted.filter { o -> fixed.none { it.value == o.value } }
    return if (variable.staticOptionsFirst) fixed + rest else rest + fixed
}

private fun pickParts(option: Option, regex: JsRegex, onText: Boolean): List<Option> {
    val matches = regex.find(if (onText) option.text else option.value)
    if (matches.isEmpty()) return emptyList()
    fun named(name: String) = matches.firstNotNullOfOrNull { m -> m.named[name]?.takeIf { it.isNotEmpty() } }
    val value = named("value")
    val text = named("text")
    val groups = matches.any { it.groups.isNotEmpty() }
    return when {
        value != null || text != null -> listOf(option.copy(text = text ?: value.orEmpty(), value = value ?: text.orEmpty()))
        // With several matches, each gives an option of its own.
        groups -> matches.mapNotNull { m -> m.groups[0]?.let { Option(it, it, option.properties) } }
        else -> listOf(option)
    }
}

private val FIRST_NUMBER = Regex("\\d+")

internal fun sortOptions(options: List<Option>, sort: Sort): List<Option> = when (sort) {
    Sort.NONE -> options
    Sort.ALPHA_ASC -> options.sortedBy { it.text }
    Sort.ALPHA_DESC -> options.sortedBy { it.text }.reversed()
    Sort.NUM_ASC -> options.sortedBy(::firstNumber)
    Sort.NUM_DESC -> options.sortedBy(::firstNumber).reversed()
    Sort.ALPHA_IGNORE_CASE_ASC -> options.sortedBy { it.text.lowercase() }
    Sort.ALPHA_IGNORE_CASE_DESC -> options.sortedBy { it.text.lowercase() }.reversed()
    Sort.NATURAL_ASC -> sortNaturally(options)
    Sort.NATURAL_DESC -> sortNaturally(options).reversed()
}

private fun firstNumber(option: Option): Double = FIRST_NUMBER.find(option.text)?.value?.toDoubleOrNull() ?: -1.0

private val PIECES = Regex("[0-9]+|[^0-9]+")
private val MARKS = Regex("\\p{M}+")

/** "node2" before "node10", whatever the case. */
private fun sortNaturally(options: List<Option>): List<Option> = options.map { option ->
    option to PIECES.findAll(MARKS.replace(Normalizer.normalize(option.text, Normalizer.Form.NFD), "").lowercase()).map { it.value }.toList()
}.sortedWith { (a, piecesA), (b, piecesB) -> comparePieces(piecesA, piecesB).let { if (it != 0) it else a.text.lowercase().compareTo(b.text.lowercase()) } }.map { it.first }

private fun comparePieces(a: List<String>, b: List<String>): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val x = a[i]
        val y = b[i]
        val order = if (x[0] in '0'..'9' && y[0] in '0'..'9') {
            val m = x.trimStart('0')
            val n = y.trimStart('0')
            if (m.length != n.length) m.length - n.length else m.compareTo(n)
        } else {
            x.compareTo(y)
        }
        if (order != 0) return order
    }
    return a.size - b.size
}

private val CUSTOM_PART = Regex("(?:\\\\,|[^,])+")
private val NAMED_PART = Regex("^\\s*(.+)\\s:\\s(.+)$")

/** Reads `a, b\,c, name : value`. */
internal fun parseCustom(query: String): List<Option> = CUSTOM_PART.findAll(query).map { m ->
    val part = m.value.replace("\\,", ",")
    NAMED_PART.find(part)?.let { Option(it.groupValues[1].trim(), it.groupValues[2].trim()) } ?: Option(part.trim(), part.trim())
}.toList()

/** Reads `[{"text": "Production", "value": "prod", "region": "eu"}]`; null when it's something else. */
internal fun parseCustomJson(query: String): List<Option>? {
    if (query.isBlank()) return emptyList()
    val array = parseArray(query) ?: return null
    return (0 until array.length()).map { i ->
        val properties = (array.opt(i) as? JSONObject ?: return null).toMap()
        val value = plainText(properties["value"]).trim()
        Option(plainText(properties["text"]).trim().ifEmpty { value }, value, properties)
    }
}

private val INTERVALS = Regex("\"([^\"]*)\"|'([^']*)'|[^,]+")

internal fun parseIntervals(query: String): List<String> = INTERVALS.findAll(query)
    .map { m -> m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.value } }.trim() }
    .filter { it.isNotEmpty() }.toList().ifEmpty { listOf("1m", "10m", "30m", "1h", "6h", "12h", "1d", "7d", "14d", "30d") }

/** Whatever was picked, without what can't be together: "All" is alone, and only a list with several picks has more than one. */
internal fun Variable.tidy(choice: Choice): Choice {
    if (this !is Variable.Listed) return if (this is Variable.GroupBy || choice.options.size < 2) choice else Choice(choice.options.take(1))
    val picked = choice.options.filter { it.value != Choice.ALL }
    return when {
        choice.isAll || choice.options.lastOrNull()?.value == Choice.ALL -> Choice(listOf(ALL_OPTION), true)
        isMulti -> Choice(picked.distinctBy { it.value })
        else -> Choice(picked.take(1))
    }
}

/**
 * What stays of [choice] now that there are new [options]: the values that still exist, else the first one or "All".
 * With [keepUnknown] also those that don't exist, as for values of an address.
 */
internal fun Variable.Listed.settle(choice: Choice, options: List<Option>, keepUnknown: Boolean = false): Choice {
    val offered = options.filter { it.value != Choice.ALL }
    val first = if (includeAll) Choice(listOf(ALL_OPTION), true) else Choice(offered.take(1))
    val byValue = if (choice.options.size > 8) offered.associateBy { it.value } else null
    fun find(value: String) = if (byValue != null) byValue[value] else offered.firstOrNull { it.value == value }
    val kept = when {
        choice.isAll -> return first
        isMulti -> choice.options.mapNotNull { find(it.value) ?: if (keepUnknown) it else null }
        else -> choice.options.take(1).mapNotNull { o -> find(o.value) ?: offered.firstOrNull { it.text == o.text } ?: if (keepUnknown) o else null }
    }
    return if (kept.isEmpty() || kept.all { it.value.isEmpty() && it !in offered }) first else Choice(kept)
}
