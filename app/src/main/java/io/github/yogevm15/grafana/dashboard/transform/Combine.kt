package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.numberedName
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.text
import java.util.BitSet
import org.json.JSONObject

// Transformations that make one frame of several.

/** The refId Grafana gives to what a transformation made, which later ones may ask for. */
internal fun madeFrom(id: String, data: List<Frame>) = "$id-" + data.joinToString("-") { it.refId.orEmpty() }

internal fun TransformRun.joinByField(data: List<Frame>, options: JSONObject): List<Frame> {
    if (data.size < 2) return data
    val by = options.text("byField")?.let { byNames(setOf(it)) }
    val mode = options.str("mode") ?: "outer"
    if (by != null && options.optBoolean("keepUnjoinedFrames")) {
        val (joined, others) = data.partition { frame -> frame.fields.any { by(it, frame, data) } }
        return if (joined.isEmpty()) data else listOf(join(joined, by, mode).copy(refId = madeFrom("joinByField", joined))) + others
    }
    return listOf(join(data, by, mode).copy(refId = madeFrom("joinByField", data)))
}

/** Joins time series by their time, when they all have one of the same name. */
internal fun TransformRun.ensureColumns(data: List<Frame>): List<Frame> {
    val name = data.map { it.time?.name }.distinct().singleOrNull() ?: return data
    return if (data.size > 1) joinByField(data, JSONObject().put("byField", name)) else data
}

/** A frame ready to be joined by its [key]. */
private class Part(val key: Field, val fields: List<Field>)

/** [mode] is outer (one row for each key), inner or outerTabular (rows for every pair with the same key, as in SQL). */
internal fun TransformRun.join(data: List<Frame>, by: FieldMatch?, mode: String): Frame {
    val match = by ?: if (data.first().time != null) fieldMatch("firstTimeField", null) else { _, _, _ -> false }
    val parts = data.mapNotNull { frame ->
        val key = frame.fields.firstOrNull { match(it, frame, data) } ?: return@mapNotNull null
        if (data.size == 1) return sortByKey(frame, key)
        val name = frame.name.orEmpty()
        Part(key, frame.fields.filter { it !== key }.map { field ->
            forgetName(field)
            when {
                name.isEmpty() || field.name != "Value" && "name" in field.labels -> field
                field.name == "Value" -> field.copy(name = name).keepGaps(field)
                else -> field.copy(labels = field.labels + ("name" to name)).keepGaps(field)
            }
        })
    }
    val joined = when {
        data.size == 1 -> return data.first()
        parts.isEmpty() -> return Frame()
        // Nothing can match what isn't there.
        mode == "inner" && parts.size < data.size ->
            Frame(fields = (listOf(parts[0].key) + parts.flatMap { it.fields }).map { it.copy(values = emptyList()) })
        mode == "inner" || mode == "outerTabular" -> joinTables(parts, isOuter = mode == "outerTabular")
        else -> align(parts)
    }
    return joined.copy(
        fields = joined.fields.mapIndexed { i, field ->
            // The times that aren't joined by are columns like others, called "Time 1" and "Time 2".
            val isColumn = i > 0 && field.type == FieldType.TIME && field.labels.isEmpty()
            if (isColumn) field.copy(config = field.config.copy(displayNameFromDS = field.config.displayNameFromDS ?: numberedName(field, joined))).keepGaps(field) else field
        },
    )
}

private fun TransformRun.sortByKey(frame: Frame, key: Field): Frame {
    if (key.type == FieldType.STRING) return frame
    return if ((1 until key.size).any { key.numbers[it] < key.numbers[it - 1] }) sortRows(frame, listOf(key to false)) else frame
}

/** The keys of all parts in order, and for each part where its rows went. */
private class Keys(val values: List<Any?>, val places: List<IntArray>, /** Set when the keys are times. */ val times: LongArray?)

private fun TransformRun.align(parts: List<Part>): Frame {
    val first = parts.first().key
    if (parts.all { it.key.values === first.values || it.key.values == first.values }) {
        return sortByKey(Frame(fields = listOf(first) + parts.flatMap { it.fields }), first)
    }
    val keys = numericKeys(parts) ?: otherKeys(parts)
    checkSize(keys.values.size.toLong(), parts.sumOf { it.fields.size })
    val fields = parts.flatMapIndexed { i, part -> part.fields.map { spread(it, keys, keys.places[i]) } }
    return Frame(fields = listOf(first.copy(values = keys.values)) + fields)
}

private fun numericKeys(parts: List<Part>): Keys? {
    if (parts.any { it.key.type != FieldType.TIME && it.key.type != FieldType.NUMBER }) return null
    if (parts.any { part -> part.key.numbers.any { it.isNaN() } }) return null
    // Most series have the times of the one before.
    val columns = parts.map { it.key.numbers }
    val different = columns.filterIndexed { i, column -> i == 0 || !column.contentEquals(columns[i - 1]) }
    val all = DoubleArray(different.sumOf { it.size })
    different.fold(0) { at, column -> column.copyInto(all, at); at + column.size }
    all.sort()
    var count = 0
    for (key in all) if (count == 0 || key != all[count - 1]) all[count++] = key
    var last: IntArray? = null
    val places = columns.mapIndexed { i, column ->
        last?.takeIf { column.contentEquals(columns[i - 1]) } ?: run {
            var next = 0
            IntArray(column.size) { row ->
                if (next >= count || all[next] != column[row]) next = all.binarySearch(column[row], 0, count).coerceAtLeast(0)
                next++
            }.also { last = it }
        }
    }
    val isTime = parts.first().key.type == FieldType.TIME
    val times = if (isTime) LongArray(count) { all[it].toLong() } else null
    return Keys(columnOf(count) { if (times != null) times[it] else all[it] }, places, times)
}

private fun otherKeys(parts: List<Part>): Keys {
    val rows = LinkedHashMap<Any?, Int>()
    for (part in parts) for (key in part.key.values) rows.getOrPut(key) { rows.size }
    var keys: List<Any?> = rows.keys.toList()
    if (keys.all { it == null || it is Number }) {
        keys = keys.sortedBy { (it as Number?)?.toDouble() ?: 0.0 }
        keys.forEachIndexed { i, key -> rows[key] = i }
    }
    return Keys(keys, parts.map { part -> IntArray(part.key.size) { rows.getValue(part.key.values[it]) } }, null)
}

/** Puts the values of a field to the rows of their keys. */
private fun TransformRun.spread(field: Field, keys: Keys, places: IntArray): Field {
    val values = arrayOfNulls<Any?>(keys.values.size)
    val empty = BitSet()
    for (row in 0 until minOf(field.size, places.size)) {
        val value = field.values[row]
        values[places[row]] = value
        if (value == null) empty.set(places[row]) else empty.clear(places[row])
    }
    // What's missing only because other series have more points isn't a hole in this one, unless there's one right next to it.
    val gaps = BitSet()
    var longest = 0L
    var row = 0
    while (row < values.size) {
        if (values[row] != null) {
            row++
            continue
        }
        val start = row
        while (row < values.size && values[row] == null) row++
        val hole = empty.nextSetBit(start)
        if (hole in start until row) continue
        gaps.set(start, row)
        if (keys.times != null && start > 0 && row < values.size) longest = maxOf(longest, keys.times[row] - keys.times[start - 1])
    }
    if (gaps.isEmpty) return field.copy(values = values.asList())
    val custom = field.config.custom
    val config = if (longest == 0L || custom.has("spanNulls")) field.config else {
        // Tells charts to draw their lines over the gaps, but not over the holes.
        field.config.copy(custom = custom.with("spanNulls", if (empty.isEmpty) true else longest + 1))
    }
    return field.copy(values = values.asList(), config = config).also { markGaps(it, gaps) }
}

private fun joinTables(parts: List<Part>, isOuter: Boolean): Frame {
    fun text(key: Any?): String? = key?.let(::jsText)
    var keys = parts.first().key.values
    var columns = parts.first().fields.map { it.values }
    for (part in parts.drop(1)) {
        val rowsOf = HashMap<String, Rows>()
        part.key.values.forEachIndexed { row, key -> text(key)?.let { rowsOf.getOrPut(it) { Rows(2) }.add(row) } }
        val left = Rows(keys.size.coerceAtLeast(1))
        val right = Rows(keys.size.coerceAtLeast(1))
        val alone = Rows()
        val met = HashSet<String>()
        keys.forEachIndexed { row, key ->
            val matches = text(key)?.let(rowsOf::get)
            if (matches == null) {
                if (isOuter) alone.add(row)
            } else {
                checkSize(left.size.toLong() + matches.size, columns.size + part.fields.size)
                met += text(key)!!
                repeat(matches.size) {
                    left.add(row)
                    right.add(matches[it])
                }
            }
        }
        repeat(alone.size) {
            left.add(alone[it])
            right.add(-1)
        }
        if (isOuter) part.key.values.forEachIndexed { row, key ->
            if (text(key)?.let { it !in met } != false) {
                left.add(-1)
                right.add(row)
            }
        }
        checkSize(left.size.toLong(), columns.size + part.fields.size)
        val leftRows = left.toArray()
        val rightRows = right.toArray()
        val isSame = leftRows.size == keys.size && leftRows.indices.all { leftRows[it] == it }
        if (!isSame) {
            val old = keys
            keys = columnOf(leftRows.size) { if (leftRows[it] >= 0) old[leftRows[it]] else part.key.values[rightRows[it]] }
            columns = columns.map { it.pick(leftRows) }
        }
        columns = columns + part.fields.map { it.values.pick(rightRows) }
    }
    val fields = parts.flatMap { it.fields }.mapIndexed { i, field -> field.copy(values = columns[i]) }
    return Frame(fields = listOf(parts.first().key.copy(values = keys)) + fields)
}

/** Puts rows together that agree in the fields all frames have. */
internal fun merge(data: List<Frame>): List<Frame> {
    if (data.size < 2) return data
    val frames = data.filter { it.fields.isNotEmpty() }.ifEmpty { return data.take(1) }
    val columns = frames.flatMap { it.fields }.distinctBy { it.name }
    val sources = frames.map { frame -> frame.fields.associateBy { it.name }.let { byName -> columns.map { byName[it.name] } } }
    val keys = columns.indices.filter { i -> sources.all { it[i] != null } }.ifEmpty { return data }

    val rowsByKey = HashMap<List<Any?>, MutableList<Array<Any?>>>()
    val rows = ArrayList<Array<Any?>>(frames.maxOf { it.rows })
    frames.forEachIndexed { f, frame ->
        val source = sources[f]
        for (row in 0 until frame.rows) {
            val cells = Array(columns.size) { i ->
                val field = source[i]
                if (field == null) ABSENT else field.values.getOrNull(row).fit(columns[i].type)
            }
            val alike = rowsByKey.getOrPut(keys.map { cells[it] }) { ArrayList(1) }
            var isMerged = false
            for (existing in alike) {
                if (cells.indices.any { i -> cells[i] !== ABSENT && existing[i].orNull().let { it != null && it != cells[i] } }) continue
                for (i in cells.indices) if (cells[i] !== ABSENT) existing[i] = cells[i]
                isMerged = true
            }
            if (!isMerged) {
                alike += cells
                rows += cells
            }
        }
    }
    val fields = columns.mapIndexed { i, field ->
        Field(field.name, field.type, columnOf(rows.size) { rows[it][i].orNull() }, config = field.config.copy(displayName = null))
    }
    return listOf(Frame(refId = madeFrom("merge", frames), fields = fields))
}

internal fun concatenate(data: List<Frame>, options: JSONObject): List<Frame> {
    if (data.size < 2) return data
    val mode = options.str("frameNameMode")
    val label = options.str("frameNameLabel") ?: "frame"
    val rows = data.maxOf { it.rows }
    val fields = data.flatMap { frame ->
        val name = frame.name.orEmpty()
        frame.fields.map { field ->
            val values = if (field.size == rows) field.values else columnOf(rows) { field.values.getOrNull(it) }
            when {
                name.isEmpty() || mode == "drop" -> field.copy(values = values)
                mode == "label" -> field.copy(values = values, labels = field.labels + (label to name))
                field.name.isEmpty() || field.name == "Value" -> field.copy(values = values, name = name)
                else -> field.copy(values = values, name = "$name · ${field.name}")
            }
        }
    }
    return listOf(Frame(fields = fields))
}

/** One long table of time, metric and value, the latest first. */
internal fun TransformRun.seriesToRows(data: List<Frame>): List<Frame> {
    val frames = data.filter { it.rows > 0 }
    if (frames.isEmpty() || !frames.all { it.isTimeSeries }) return frames
    val timeType = frames.first().time!!
    val valueType = frames.first().fields.first { it.type != FieldType.TIME }
    val rows = frames.sumOf { it.rows }
    val times = arrayOfNulls<Any?>(rows)
    val metrics = arrayOfNulls<Any?>(rows)
    val values = arrayOfNulls<Any?>(rows)
    var at = 0
    for (frame in frames) {
        val time = frame.fields.indexOfLast { it.type == FieldType.TIME }
        val value = frame.fields[if (time == 0) 1 else 0]
        val name = frameName(frame)
        for (row in 0 until frame.rows) {
            times[at] = frame.fields[time].values.getOrNull(row)
            metrics[at] = name
            values[at++] = value.values.getOrNull(row).fit(valueType.type)
        }
    }
    fun plain(field: Field) = field.config.copy(displayName = null, displayNameFromDS = null)
    val fields = listOf(
        Field("Time", FieldType.TIME, times.asList(), config = plain(timeType)),
        textField("Metric", metrics.asList()),
        Field("Value", valueType.type, values.asList(), config = plain(valueType)),
    )
    val ordered = if (frames.first().fields[0].type == FieldType.TIME) fields else listOf(fields[2], fields[0], fields[1])
    return listOf(sortRows(Frame(refId = madeFrom("seriesToRows", frames), fields = ordered), listOf(fields[0] to true)))
}

/** Whether it has numbers and a time that only goes up. */
internal val Frame.isTimeSeries: Boolean get() = fields.any { it.type == FieldType.NUMBER } && fields.any { it.isSeriesTime }

internal val Field.isSeriesTime: Boolean
    get() = type == FieldType.TIME && (1 until minOf(size, 100)).all { row ->
        val before = values[row - 1] as? Number
        before == null || (values[row] as? Number)?.let { it.toLong() > before.toLong() } == true
    }

/** The name Grafana shows for a frame. */
private fun TransformRun.frameName(frame: Frame): String {
    frame.name?.takeIf { it.isNotEmpty() }?.let { return it }
    val names = frame.fields.filter { it.type != FieldType.TIME }.map { name(it, frame) }
    return if (names.isEmpty()) frame.refId?.let { "Series ($it)" } ?: "Series" else names.joinToString(", ")
}

/** One row for each combination of labels, with a column for each value of the label that names what was measured. */
internal fun joinByLabels(data: List<Frame>, options: JSONObject): List<Frame> {
    if (data.isEmpty()) return data
    val value = requireNotNull(options.text("value")) { "No value label configured" }
    val labeled = data.flatMap { it.fields }.filter { it.labels.isNotEmpty() }
    val labels = labeled.flatMapTo(LinkedHashSet()) { it.labels.keys }
    require(value in labels) { "Value label not found" }
    val join = (options.arr("join")?.strings()?.takeIf { it.isNotEmpty() } ?: labels.toList()).filter { it != value }

    val columns = LinkedHashMap<String, Field>()
    val groups = LinkedHashMap<List<String?>, HashMap<String, List<Any?>>>()
    for (field in labeled) {
        if (field.type == FieldType.TIME) continue
        val name = field.labels[value].orEmpty()
        val type = columns.getOrPut(name) { field }.type
        val values = if (field.type == type) field.values else columnOf(field.size) { field.values[it].fit(type) }
        groups.getOrPut(join.map { field.labels[it] }) { HashMap() }.merge(name, values) { a, b -> a + b }
    }
    val keys = groups.keys.toList()
    val sizes = groups.values.map { group -> group.values.maxOf { it.size }.coerceAtLeast(1) }
    fun column(cell: (group: Int, row: Int) -> Any?) = sizes.flatMapIndexed { group, size -> List(size) { cell(group, it) } }
    val cells = groups.values.toList()
    val fields = join.mapIndexed { i, label -> textField(label, column { group, _ -> keys[group][i] }) } +
        columns.map { (name, field) -> Field(name, field.type, column { group, row -> cells[group][name]?.getOrNull(row) }) }
    return listOf(Frame(refId = madeFrom("joinByLabels", data), fields = fields))
}
