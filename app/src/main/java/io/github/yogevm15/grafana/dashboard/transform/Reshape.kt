package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

// Transformations that show the same data in another form.

internal fun TransformRun.labelsToFields(data: List<Frame>, options: JSONObject): List<Frame> {
    val keep = options.arr("keepLabels")?.strings()?.takeIf { it.isNotEmpty() }
    if (options.str("mode") == "rows") return data.flatMap { frame ->
        frame.fields.filter { it.labels.isNotEmpty() }.map { field ->
            val labels = keep ?: field.labels.keys.toList()
            val fields = listOf(textField("label", labels), textField("value", labels.map { field.labels[it] }))
            frame.copy(name = name(field, frame, data), fields = fields)
        }
    }
    val valueLabel = options.text("valueLabel")
    return data.map { frame ->
        val columns = LinkedHashMap<String, LinkedHashSet<String>>()
        val fields = frame.fields.map { field ->
            if (field.labels.isEmpty()) return@map field
            for ((label, value) in field.labels) {
                if (label != valueLabel && (keep == null || label in keep)) columns.getOrPut(label) { LinkedHashSet() } += value
            }
            val name = field.labels[valueLabel]?.takeIf { keep == null || valueLabel in keep } ?: field.name
            // The old names were made of the labels.
            val config = field.config.copy(displayName = null, displayNameFromDS = null)
            field.copy(name = name, labels = emptyMap(), config = config).keepGaps(field)
        }
        val rows = frame.rows
        frame.copy(fields = fields + columns.flatMap { (label, values) -> values.map { value -> textField(label, List(rows) { value }) } })
    }
}

internal fun TransformRun.prepareTimeSeries(data: List<Frame>, options: JSONObject): List<Frame> = when (options.str("format")) {
    "multi", "many" -> data.flatMap { frame -> longTable(frame)?.let(::multi).orEmpty() }
    "long" -> data.mapNotNull { frame ->
        longTable(frame)?.let { frame.copy(fields = it.toFields(), meta = frame.meta.withType("timeseries-long")) }
    }
    else -> {
        val isText: FieldMatch = { field, _, _ -> field.type == FieldType.STRING }
        val frames = data.flatMap { if (it.meta.type == "timeseries-long") partition(it, isText) else listOf(it) }
        if (frames.isEmpty()) frames else {
            val joined = join(frames, fieldMatch("firstTimeField", null), "outer")
            val (time, others) = joined.fields.partition { it === joined.time }
            listOf(joined.copy(fields = time + others, meta = joined.meta.withType("timeseries-wide")))
        }
    }
}

private fun FrameMeta.withType(type: String) = FrameMeta(type, preferredVisualization, notices, executedQuery, dataSourceType, custom)

/** One row for each time and set of labels. The time comes first, then the values, then the labels. */
private class LongTable(
    val source: Frame, val names: List<String>, val types: List<FieldType>, val valueCount: Int, val rows: List<Array<Any?>>,
) {
    fun toFields() = names.indices.map { i -> Field(names[i], types[i], columnOf(rows.size) { rows[it][i].orNull().fit(types[i]) }) }
}

private fun TransformRun.longTable(frame: Frame): LongTable? {
    val time = frame.time ?: return null
    val factors = LinkedHashMap<String, Field>()
    val types = LinkedHashMap<String, FieldType>()
    val byLabels = LinkedHashMap<String, MutableList<Field>>()
    for (field in frame.fields) {
        if (field.type == FieldType.STRING || field.type == FieldType.BOOLEAN) {
            if (field.name !in factors) factors[field.name] = field
        } else if (field !== time) {
            if (types.getOrPut(field.name) { field.type } != field.type) continue
            byLabels.getOrPut(field.labels.entries.joinToString(",") { (k, v) -> "\"$k\":\"$v\"" }.ifEmpty { "~" }) { ArrayList() } += field
        }
    }
    val values = types.keys.sorted()
    val labels = (factors.keys + byLabels.values.flatMap { fields -> fields.flatMap { it.labels.keys } }).toSortedSet().toList()
    val names = listOf(time.name) + values + labels
    val groups = byLabels.toSortedMap().values.toList()
    checkSize(frame.rows.toLong() * groups.size, names.size)
    val order = (0 until frame.rows).sortedBy { time.times.getOrElse(it) { 0L } }
    val rows = order.flatMap { row ->
        groups.map { fields ->
            val cells = Array<Any?>(names.size) { ABSENT }
            cells[0] = time.values.getOrNull(row)
            fun set(name: String, value: Any?) = names.lastIndexOf(name).let { if (it >= 0) cells[it] = value }
            factors.forEach { (name, field) -> set(name, field.values.getOrNull(row)) }
            fields.first().labels.forEach { (name, value) -> set(name, value) }
            fields.forEach { cells[1 + values.indexOf(it.name)] = if (isGap(it, row)) ABSENT else it.values.getOrNull(row) }
            cells
        }
    }
    val columnTypes = listOf(FieldType.TIME) + values.map { types.getValue(it) } + labels.map { FieldType.STRING }
    return LongTable(frame, names, columnTypes, values.size, rows)
}

private fun multi(table: LongTable): List<Frame> {
    val time = table.source.time!!
    val meta = table.source.meta.withType("timeseries-multi")
    val labels = (table.valueCount + 1)..table.names.lastIndex
    return (1..table.valueCount).filter { table.types[it] == FieldType.NUMBER }.flatMap { column ->
        val series = LinkedHashMap<List<Any?>, MutableList<Array<Any?>>>()
        for (row in table.rows) {
            if (row[column] !== ABSENT && row[0] != null) series.getOrPut(labels.map { row[it].orNull() }) { ArrayList() } += row
        }
        series.map { (key, rows) ->
            val names = labels.mapIndexedNotNull { i, label -> key[i]?.let { table.names[label] to jsText(it) } }.toMap()
            val fields = listOf(
                Field(time.name, FieldType.TIME, rows.map { it[0] }),
                Field(table.names[column], FieldType.NUMBER, rows.map { it[column] }, names),
            )
            Frame(table.source.name, table.source.refId, fields, meta)
        }
    }
}

/** Makes rows of the fields and fields of the rows. */
internal fun TransformRun.transpose(data: List<Frame>, options: JSONObject): List<Frame> = data.map { frame ->
    val first = frame.fields.firstOrNull() ?: return@map frame
    checkFields(frame.rows)
    val empty = specialValue(options.text("emptyValue"))
    val firstName = options.text("firstFieldName") ?: "Field"
    val restName = options.text("restFieldsName") ?: "Value"
    val hasHeaders = first.type == FieldType.STRING || first.type == FieldType.TIME
    val source = if (hasHeaders) frame.fields.drop(1) else frame.fields
    val type = source.map { it.type }.distinct().singleOrNull() ?: FieldType.STRING
    val fields = List(frame.rows) { row ->
        val label = if (hasHeaders) first.name to jsText(first.values.getOrNull(row) ?: empty) else "row" to "${row + 1}"
        val values = columnOf(source.size) { i ->
            val value = source[i].values.getOrNull(row)
            if (type == FieldType.STRING) (value ?: empty)?.let(::jsText) else value
        }
        Field(restName, type, values, mapOf(label))
    }
    frame.copy(refId = "transpose-${frame.refId}", fields = listOf(textField(firstName, source.map { name(it, frame, data) })) + fields)
}

/** Nobody can look at more fields than this, and each one costs much more than a row. */
internal fun checkFields(count: Int) = require(count <= 10_000) { "The result would have $count fields." }

/** Only points on top of other data can be made of a frame so far. */
internal fun convertFrameType(data: List<Frame>, options: JSONObject): List<Frame> {
    if (options.str("targetType") != "exemplar") return data
    return data.map { frame ->
        val meta = frame.meta
        val custom = meta.custom.with("resultType", "exemplar")
        frame.copy(
            name = "exemplar",
            meta = FrameMeta(meta.type, meta.preferredVisualization, meta.notices, meta.executedQuery, meta.dataSourceType, custom),
        )
    }
}
