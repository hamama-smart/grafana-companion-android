package io.github.yogevm15.grafana.dashboard.panels.table

import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.FieldType

/** The rows to show, as indexes into the frame. */
internal fun arrange(columns: List<TableColumn>, count: Int, sort: List<SortBy>, filters: Map<String, Set<String>>): IntArray =
    sortRows(columns, filterRows(columns, count, filters), sort)

internal fun filterRows(columns: List<TableColumn>, count: Int, filters: Map<String, Set<String>>): IntArray {
    val active = filters.mapNotNull { (name, texts) -> columns.find { it.name == name }?.takeIf { texts.isNotEmpty() }?.let { it to texts } }
    val all = IntArray(count) { it }
    return if (active.isEmpty()) all
    else all.filter { row -> active.all { (column, texts) -> column.filterTexts(row).any { it in texts } } }.toIntArray()
}

/** Each pill of a cell is a value of its own. */
private fun TableColumn.filterTexts(row: Int): List<String> =
    if (look == CellLook.Pills) pills(row).map { it.text }.ifEmpty { listOf("") } else listOf(text(row))

/** The values of a column with how often they occur, in order. */
internal fun filterChoices(column: TableColumn, count: Int): List<Pair<String, Int>> {
    val counts = HashMap<String, Int>()
    for (row in 0 until count) column.filterTexts(row).forEach { counts[it] = (counts[it] ?: 0) + 1 }
    val sorted = if (column.field.type == FieldType.NUMBER || column.field.type == FieldType.TIME) {
        val numbers = HashMap<String, Double>()
        for (row in 0 until count) numbers.getOrPut(column.text(row)) { column.field.field.numbers.getOrElse(row) { Double.NaN } }
        counts.toList().sortedBy { numbers[it.first] ?: Double.NaN }
    } else counts.toList().sortedWith { a, b -> compareNaturally(a.first, b.first) }
    return sorted
}

/** Words, or a comparison such as "> 80" for numbers. */
internal fun searchChoices(choices: List<Pair<String, Int>>, query: String): List<Pair<String, Int>> {
    val text = query.trim()
    if (text.isEmpty()) return choices
    val (sign, limit) = COMPARISON.matchEntire(text)?.destructured?.let { (s, n) -> s to n.toDoubleOrNull() } ?: (null to null)
    if (sign == null || limit == null) return choices.filter { it.first.contains(text, ignoreCase = true) }
    return choices.filter { (value, _) ->
        val number = NUMBER.find(value)?.value?.toDoubleOrNull() ?: return@filter false
        when (sign) {
            ">" -> number > limit
            ">=" -> number >= limit
            "<" -> number < limit
            "<=" -> number <= limit
            "!=" -> number != limit
            else -> number == limit
        }
    }
}

private val COMPARISON = Regex("(>=|<=|!=|>|<|=)\\s*(-?\\d+(?:\\.\\d+)?)")
private val NUMBER = Regex("-?\\d+(?:\\.\\d+)?")

/** Rows without a value come last in both directions. Rows with the same value stay in their order. */
internal fun sortRows(columns: List<TableColumn>, rows: IntArray, sort: List<SortBy>): IntArray {
    val comparators = sort.mapNotNull { by -> columns.find { it.name == by.name || it.field.field.name == by.name }?.let { comparator(it, rows, by.isDescending) } }
    if (comparators.isEmpty() || rows.size < 2) return rows
    return rows.toTypedArray().apply { sortWith(comparators.reduce { a, b -> a.then(b) }) }.toIntArray()
}

private fun comparator(column: TableColumn, rows: IntArray, isDescending: Boolean): Comparator<Int> {
    val field = column.field.field
    val direction = if (isDescending) -1 else 1
    if (column.look is CellLook.Spark || field.type == FieldType.NUMBER || field.type == FieldType.TIME || field.type == FieldType.BOOLEAN) {
        val keys = if (column.look is CellLook.Spark) DoubleArray(field.size).also { k -> rows.forEach { k[it] = trendOf(field.values[it])?.value ?: Double.NaN } } else field.numbers
        return Comparator { a, b ->
            val x = keys.getOrElse(a) { Double.NaN }
            val y = keys.getOrElse(b) { Double.NaN }
            when {
                x.isNaN() || y.isNaN() -> x.isNaN().compareTo(y.isNaN())
                else -> direction * x.compareTo(y)
            }
        }
    }
    return Comparator { a, b ->
        val x = field.values.getOrNull(a)?.toString().orEmpty()
        val y = field.values.getOrNull(b)?.toString().orEmpty()
        if (x.isEmpty() || y.isEmpty()) x.isEmpty().compareTo(y.isEmpty()) else direction * compareNaturally(x, y)
    }
}

/** Without regard to case, and with "node 9" before "node 10". */
internal fun compareNaturally(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val x = a[i]
        val y = b[j]
        if (x in '0'..'9' && y in '0'..'9') {
            while (i < a.length && a[i] == '0') i++
            while (j < b.length && b[j] == '0') j++
            var m = i
            var n = j
            while (m < a.length && a[m] in '0'..'9') m++
            while (n < b.length && b[n] in '0'..'9') n++
            if (m - i != n - j) return (m - i) - (n - j)
            while (i < m) {
                if (a[i] != b[j]) return a[i] - b[j]
                i++
                j++
            }
        } else {
            val order = x.lowercaseChar().compareTo(y.lowercaseChar())
            if (order != 0) return order
            i++
            j++
        }
    }
    return (a.length - i) - (b.length - j)
}

/** A line of a footer cell. [value] is null when the calculation says nothing about the column. */
class FooterLine(val name: String, val value: String?)

/** The calculations that also make sense for texts. */
private val NOT_MATH = setOf("allValues", "changeCount", "count", "countAll", "distinctCount", "first", "firstNotNull", "last", "lastNotNull", "uniqueValues")

/** The calculations below each column, over the [rows] shown. Null when no column has any. */
internal fun footerOf(columns: List<TableColumn>, rows: IntArray, countName: String): List<List<FooterLine>>? {
    if (columns.all { it.calcs.isEmpty() }) return null
    // In the order of the data, for the first and last value.
    val ordered = rows.sortedArray()
    return columns.mapIndexed { index, column ->
        val isNumber = column.field.type == FieldType.NUMBER
        if (column.calcs.isEmpty() || !isNumber && column.calcs.none { it in NOT_MATH }) return@mapIndexed emptyList()
        val field = column.field.field.let { f -> if (ordered.size == f.size) f else f.copy(values = ordered.map { f.values.getOrNull(it) }) }
        column.calcs.map { calc ->
            when {
                calc == "countAll" -> FooterLine(countName, if (index == 0) ordered.size.toString() else null)
                !isNumber && calc !in NOT_MATH -> FooterLine(calcName(calc), null)
                else -> {
                    val result = reduce(field, calc)
                    val text = when {
                        result == null || result is Double && result.isNaN() -> null
                        calc == "count" -> (result as? Number)?.toLong()?.toString() ?: result.toString()
                        else -> column.field.display(result).full
                    }
                    FooterLine(calcName(calc), text)
                }
            }
        }
    }
}
