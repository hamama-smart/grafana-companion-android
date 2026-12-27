package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONArray
import org.json.JSONObject

// Transformations that put values, rows or whole series together.

/** A calculation whose result may be a list, for "allValues" and "uniqueValues". */
private fun calculated(field: Field, calc: String): Any? = reduce(field, calc).let { if (it is Collection<*>) JSONArray(it) else it }

internal fun TransformRun.reduceFrames(data: List<Frame>, options: JSONObject): List<Frame> {
    val calcs = options.arr("reducers").let { if (it == null) listOf("max") else it.strings().distinct() }.ifEmpty { return data }
    val isInPlace = options.str("mode") == "reduceFields"
    val match = options.obj("fields")?.let { fieldMatch(it) }
        ?: if (isInPlace && options.optBoolean("includeTimeField")) { _, _, _ -> true } else { field, _, _ -> field.type != FieldType.TIME }
    if (isInPlace) return data.mapNotNull { frame ->
        val fields = frame.fields.filter { match(it, frame, data) }.flatMap { field ->
            calcs.map { calc ->
                val type = when (calc) {
                    "allValues", "uniqueValues" -> FieldType.OTHER
                    "first", "firstNotNull", "last", "lastNotNull" -> field.type
                    else -> FieldType.NUMBER
                }
                field.copy(
                    type = type, values = listOf(calculated(field, calc).fit(type)),
                    labels = if (calcs.size > 1) field.labels + ("reducer" to calcName(calc)) else field.labels,
                )
            }
        }
        if (fields.isEmpty()) null else frame.copy(fields = fields)
    }

    if (data.isEmpty()) return data
    val rows = data.flatMap { frame -> frame.fields.filter { match(it, frame, data) }.map { it to frame } }
    val withLabels = options.optBoolean("labelsToFields")
    val labels = if (withLabels) data.flatMap { it.fields }.flatMapTo(LinkedHashSet()) { it.labels.keys } else emptySet()
    val fields = listOf(textField("Field", rows.map { (field, frame) -> if (withLabels) field.name else name(field, frame, data) })) +
        labels.map { label -> textField(label, rows.map { (field, _) -> field.labels[label] }) } +
        calcs.map { calc -> fieldOf(calcName(calc), rows.map { (field, _) -> calculated(field, calc) }) }
    return listOf(Frame(refId = madeFrom("reduce", data), fields = fields, meta = data.first().meta))
}

/** Rows that have the same values in some fields. */
private class Group(val key: String, val rows: IntArray)

private fun groupRows(frame: Frame, by: List<Field>): List<Group> {
    val groups = LinkedHashMap<String, Rows>()
    for (row in 0 until frame.rows) {
        val key = if (by.size == 1) by[0].values.getOrNull(row)?.let(::jsText).orEmpty() else by.joinToString(",") { field ->
            field.values.getOrNull(row)?.let(::jsText).orEmpty().replace("\\", "\\\\").replace(",", "\\,")
        }
        groups.getOrPut(key) { Rows() }.add(row)
    }
    return groups.map { (key, rows) -> Group(key, rows.toArray()) }
}

/** The fields the rows were grouped by, with one row for each group. */
private fun firstOfEach(by: List<Field>, groups: List<Group>) = by.map { field ->
    Field(field.name, field.type, columnOf(groups.size) { field.values.getOrNull(groups[it].rows[0]) }, config = field.config)
}

/** A field for each calculation, with one row for each group. */
private fun TransformRun.aggregate(field: Field, groups: List<Group>, calcs: List<String>): List<Field> {
    val parts = groups.map { field.copy(values = field.values.pick(it.rows)) }
    return calcs.map { calc ->
        val result = fieldOf("${name(field, null)} ($calc)", parts.map { calculated(it, calc) })
        if (keepsType(calc, field, result)) result.copy(type = field.type, values = result.values.map { it.fit(field.type) }) else result
    }
}

/** The largest time is a time, although it was calculated as a number. */
private fun keepsType(calc: String, field: Field, result: Field) = when (calc) {
    "first", "firstNotNull", "last", "lastNotNull" -> true
    "min", "max", "mean", "median" -> field.type == FieldType.TIME && result.type == FieldType.NUMBER
    else -> false
}

internal fun TransformRun.groupBy(data: List<Frame>, options: JSONObject): List<Frame> {
    val rules = options.obj("fields") ?: return data
    fun calcsOf(rule: JSONObject?) = rule?.arr("aggregations")?.strings().orEmpty()
    val names = rules.keys().asSequence().filter { rules.obj(it)?.str("operation") == "groupby" }.toSet().ifEmpty { return data }
    val match = byNames(names)
    return data.mapNotNull { frame ->
        val by = frame.fields.filter { match(it, frame, data) }.ifEmpty { return@mapNotNull null }
        val groups = groupRows(frame, by)
        val calculated = frame.fields.flatMap { field ->
            val rule = rules.obj(name(field, null)) ?: rules.obj(field.name)
            val calcs = when (rule?.str("operation")) {
                "aggregate" -> calcsOf(rule)
                "groupby" -> calcsOf(rule).takeIf { it == listOf("count") }.orEmpty()
                else -> emptyList()
            }
            aggregate(field, groups, calcs)
        }
        Frame(refId = frame.refId, fields = firstOfEach(by, groups) + calculated)
    }
}

/** One row for each group, with a last field that holds a table of the group's rows. */
internal fun TransformRun.groupToNestedTable(data: List<Frame>, options: JSONObject): List<Frame> {
    class Rule(val match: FieldMatch, val operation: String?, val calcs: List<String>?, val keepNested: Boolean) {
        val isAggregate get() = operation == "aggregate" && !calcs.isNullOrEmpty()
        val isGroup get() = operation == "groupby"
    }

    fun rule(json: JSONObject, match: FieldMatch) =
        Rule(match, json.text("operation"), json.arr("aggregations")?.strings(), json.optBoolean("keepNestedField"))
    val fields = options.obj("fields") ?: JSONObject()
    val rules = options.arr("rules")?.objects()?.mapNotNull { json -> json.obj("matcher")?.let { rule(json, fieldMatch(it)) } }
        ?: fields.keys().asSequence().mapNotNull { name -> fields.obj(name)?.let { rule(it, byNames(setOf(name))) } }.toList()
    if (rules.none { it.isGroup }) return data
    val hidesHeader = options.opt("showSubframeHeaders") == false

    return data.mapNotNull { frame ->
        val ruleOf = frame.fields.associateWith { field -> rules.firstOrNull { it.match(field, frame, data) } }
        val by = frame.fields.filter { ruleOf[it]?.isGroup == true }.ifEmpty { return@mapNotNull null }
        val groups = groupRows(frame, by)
        val nested = frame.fields.filter { field -> ruleOf[field].let { it == null || !it.isGroup && (!it.isAggregate || it.keepNested) } }
            .map { it.copy(labels = emptyMap(), config = it.config.copy(displayName = name(it, null))) }
        val tables = columnOf(groups.size) { i ->
            val meta = FrameMeta(custom = JSONObject().put("noHeader", hidesHeader).put("stableRowKey", groups[i].key))
            listOf(Frame(refId = frame.refId, fields = nested.map { it.copy(values = it.values.pick(groups[i].rows)) }, meta = meta))
        }
        val calculated = frame.fields.flatMap { field -> aggregate(field, groups, ruleOf[field]?.takeIf { it.isAggregate }?.calcs.orEmpty()) }
        val custom = JSONObject()
        if (options.optBoolean("expandAllRows")) custom.put("expandAllRows", true)
        Frame(
            refId = frame.refId, fields = firstOfEach(by, groups) + calculated + Field("__nestedFrames", FieldType.FRAMES, tables),
            meta = FrameMeta(custom = custom),
        )
    }
}

/** Turns three fields into a table: one gives the rows, one the columns and one the cells. */
internal fun TransformRun.groupingToMatrix(data: List<Frame>, options: JSONObject): List<Frame> {
    val frame = data.singleOrNull() ?: return data
    val columnName = options.text("columnField") ?: "Time"
    val rowName = options.text("rowField") ?: "Time"
    fun find(name: String) = byNames(setOf(name)).let { match -> frame.fields.firstOrNull { match(it, frame, data) } }
    val columnField = find(columnName) ?: return data
    val rowField = find(rowName) ?: return data
    val valueField = find(options.text("valueField") ?: "Value") ?: return data

    fun placesOf(field: Field) = LinkedHashMap<Any?, Int>().also { places -> field.values.forEach { places.getOrPut(it) { places.size } } }
    val rows = placesOf(rowField)
    val columns = placesOf(columnField)
    checkSize(rows.size.toLong(), columns.size)
    val cells = Array(columns.size) { arrayOfNulls<Any?>(rows.size) }
    for (i in 0 until minOf(valueField.size, columnField.size, rowField.size)) {
        cells[columns.getValue(columnField.values[i])][rows.getValue(rowField.values[i])] = valueField.values[i]
    }
    val empty = if (valueField.type == FieldType.FRAMES) null else specialValue(options.text("emptyValue")).fit(valueField.type)
    // Names given by the data source would hide the names of the columns.
    val config = valueField.config.copy(displayName = null, displayNameFromDS = null)
    val fields = listOf(Field("$rowName\\$columnName", rowField.type, rows.keys.toList(), config = rowField.config)) +
        columns.map { (value, i) ->
            Field(value?.let(::jsText).orEmpty(), valueField.type, columnOf(rows.size) { cells[i][it] ?: empty }, config = config)
        }
    return listOf(Frame(fields = fields))
}

/** Splits a table into one frame for each combination of values in some fields. */
internal fun TransformRun.partitionByValues(data: List<Frame>, options: JSONObject): List<Frame> {
    val names = options.arr("fields")?.strings().orEmpty()
    if (data.isEmpty() || names.isEmpty()) return data
    return partition(data.first(), byNames(names.toSet()), options.obj("naming") ?: JSONObject(), options.optBoolean("keepFields"))
}

internal fun TransformRun.partition(
    source: Frame, match: FieldMatch, naming: JSONObject = JSONObject(), keepFields: Boolean = false,
): List<Frame> {
    // A name that was set would be the same in every part, so it takes part in making the new names.
    val frame = source.copy(fields = source.fields.map { field ->
        val name = field.config.displayNameFromDS ?: field.config.displayName ?: return@map field
        field.copy(name = name, config = field.config.copy(displayName = null, displayNameFromDS = null))
    })
    val by = frame.fields.filter { match(it, frame, listOf(frame)) }.ifEmpty { return listOf(source) }
    val asLabels = naming.opt("asLabels") != false
    val byNames = by.mapTo(HashSet()) { it.name }
    val equals = (naming.str("separator1") ?: "=").takeIf { naming.optBoolean("withNames") }
    val kept = frame.fields.indices.filter { keepFields || frame.fields[it].name !in byNames }

    val parts = split(by, IntArray(frame.rows) { it }, 0).map { rows ->
        val values = by.map { field -> field.values.getOrNull(rows[0]).let { if (it == null) "null" else jsText(it) } }
        val name = if (asLabels) frame.name else {
            val parts = values.mapIndexed { i, value -> if (equals == null) value else by[i].name + equals + value }
            val text = parts.joinToString(naming.str("separator2") ?: " ")
            if (naming.optBoolean("append") && !frame.name.isNullOrEmpty()) "${frame.name} $text" else text
        }
        val labels = if (asLabels) by.indices.associate { by[it].name to values[it] } else emptyMap()
        val fields = kept.map { frame.fields[it] }.map { it.copy(values = it.values.pick(rows), labels = it.labels + labels) }
        Frame(name, "${frame.refId}-$name", fields, frame.meta)
    }
    if (frame.fields.indices.all { frame.fields[it] === source.fields[it] }) return parts
    return parts.map { part ->
        part.copy(fields = part.fields.mapIndexed { i, field ->
            val old = source.fields[kept[i]]
            if (old === frame.fields[kept[i]]) field
            else field.copy(name = old.name, config = field.config.copy(displayName = name(field, part, parts)))
        })
    }
}

/** Groups by the first field, then each group by the next. */
private fun split(by: List<Field>, rows: IntArray, depth: Int): List<IntArray> {
    if (depth == by.size) return listOf(rows)
    val groups = LinkedHashMap<Any?, Rows>()
    for (row in rows) groups.getOrPut(by[depth].values.getOrNull(row)) { Rows() }.add(row)
    return groups.values.flatMap { split(by, it.toArray(), depth + 1) }
}

/** One row for each series, with its labels and a field that holds the series itself for a sparkline. */
internal fun timeSeriesTable(data: List<Frame>, options: JSONObject): List<Frame> {
    val (series, others) = data.partition { it.isTimeSeries }
    return others + series.groupBy { it.refId }.map { (refId, frames) ->
        val settings = refId?.let { options.obj(it) }
        val calc = settings?.text("stat") ?: "lastNotNull"
        val timeName = settings?.text("timeField")
        val rows = frames.flatMap { frame -> frame.fields.filter { it.type == FieldType.NUMBER }.map { it to frame } }
        val labels = rows.flatMapTo(LinkedHashSet()) { (field, _) -> field.labels.keys }
        val trends = columnOf(rows.size) { i ->
            val (field, frame) = rows[i]
            val time = frame.fields.firstOrNull { it.name == timeName } ?: frame.fields.first { it.isSeriesTime }
            val custom = JSONObject()
            (reduce(field, calc) as? Number)?.toDouble()?.takeIf { it.isFinite() }?.let { custom.put("value", it) }
            listOf(Frame(refId = refId, fields = listOf(time, field), meta = FrameMeta(custom = custom)))
        }
        val fields = labels.map { label -> textField(label, rows.map { (field, _) -> field.labels[label].orEmpty() }) }
        Frame(refId = refId, fields = fields + Field(if (refId == null) "Trend" else "Trend #$refId", FieldType.FRAMES, trends))
    }
}
