package io.github.yogevm15.grafana.dashboard.frame

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * The newest rows of a data frame that arrives in pieces: first the fields, then rows, and now and then other fields.
 * Safe to use from several threads.
 */
internal class LiveBuffer {
    private class Column(
        val name: String, val type: FieldType, var labels: Map<String, String>, var config: FieldConfig, var states: List<String>?,
        val values: ArrayList<Any?>,
    )

    private var schema: JSONObject? = null
    private var meta = FrameMeta()
    private var columns = emptyList<Column>()
    private var time = -1
    private var rows = 0

    /** How much is worth keeping, by the most demanding of those who read it. */
    private var mostRows = 0
    private var longestSpan = 0L

    /** Rows that name their series in the first column: which columns each one has here. */
    private val series = LinkedHashMap<String, List<Column>>()
    private var perSeries: List<Field>? = null

    val isEmpty: Boolean @Synchronized get() = rows == 0

    @Synchronized
    fun keep(rows: Int, span: Long?) {
        mostRows = maxOf(mostRows, rows)
        longestSpan = maxOf(longestSpan, span ?: Long.MAX_VALUE)
    }

    /** Takes a message with `schema`, `data` or both. What doesn't fit the fields is left out. */
    @Synchronized
    fun push(message: JSONObject) {
        val data = message.obj("data")
        val given = message.obj("schema")
        val fields = given ?: schema ?: guessedSchema(data ?: return)
        val packet = parseFrame(JSONObject().put("schema", fields).put("data", data ?: JSONObject())) ?: return
        if (given != null || schema == null) {
            schema = fields
            use(packet)
        }
        if (packet.rows > 0 && data?.columns() == packet.fields.size) append(packet)
    }

    private fun JSONObject.columns() = (opt("values") as? Columns)?.list?.size ?: (opt("values") as? JSONArray)?.length()

    /** Takes the first message of a channel, which may come again. */
    @Synchronized
    fun begin(message: JSONObject) {
        if (rows == 0) push(message) else message.obj("schema")?.let { push(JSONObject().put("schema", it)) }
    }

    /** The rows known before the first message, or from further back than what is here. */
    @Synchronized
    fun begin(with: Frame) {
        val isLabeled = with.isLabeled()
        if (rows == 0) {
            use(with)
            append(with)
            return
        }
        if (isLabeled || time < 0 || with.fields.map { it.name to it.type } != columns.map { it.name to it.type }) return
        val start = columns[time].values.firstNotNullOfOrNull { it as? Long } ?: return
        val older = with.fields[time].values.indexOfFirst { it is Long && it >= start }.let { if (it < 0) with.rows else it }
        columns.forEachIndexed { i, c -> c.values.addAll(0, with.fields[i].values.subList(0, older)) }
        rows += older
    }

    @Synchronized
    fun push(packet: Frame) {
        if (columns.isEmpty()) use(packet)
        append(packet)
    }

    /** The newest rows; null while the fields aren't known. */
    @Synchronized
    fun frame(refId: String?, most: Int, span: Long?, only: Set<String>? = null): Frame? {
        if (columns.isEmpty()) return null
        val start = firstRow(most, span)
        val fields = columns.filter { only == null || it.name in only }.map { c ->
            val kept = c.values.subList(start, rows)
            val values: List<Any?> = when (c.type) {
                FieldType.NUMBER -> NumberColumn.of(kept.size) { kept[it] as? Double }
                else -> ArrayList(kept)
            }
            Field(c.name, c.type, values, c.labels, c.config, c.states)
        }
        // Grafana leaves out the name of the frame, and so does the legend.
        return Frame(null, refId, fields, meta)
    }

    private fun firstRow(most: Int, span: Long?): Int {
        var start = (rows - most).coerceAtLeast(0)
        if (span == null || span == Long.MAX_VALUE || time < 0) return start
        val times = columns[time].values
        val newest = (rows - 1 downTo start).firstNotNullOfOrNull { times[it] as? Long } ?: return start
        while (start < rows && (times[start] as? Long)?.let { it < newest - span } != false) start++
        return start
    }

    private fun Frame.isLabeled() = fields.size > 2 && fields[0].type == FieldType.STRING && fields[0].name.equals("labels", ignoreCase = true) &&
        fields[1].type == FieldType.TIME

    /** Changes to the fields of [frame]. Those that were there before keep their rows. */
    private fun use(frame: Frame) {
        meta = frame.meta
        if (frame.isLabeled()) {
            val own = frame.fields.drop(1)
            if (perSeries?.map { it.name to it.type } == own.map { it.name to it.type }) return
            clear()
            perSeries = own
            columns = listOf(own[0].toColumn())
            time = 0
            return
        }
        if (perSeries != null) clear()
        val before = columns.toMutableList()
        columns = frame.fields.map { f ->
            val same = before.firstOrNull { it.name == f.name && it.type == f.type && it.labels == f.labels }
                ?: before.firstOrNull { it.name == f.name && it.type == f.type }
            before -= same ?: return@map f.toColumn()
            same.also {
                it.labels = f.labels
                it.config = f.config
                it.states = f.states
            }
        }
        time = columns.indexOfFirst { it.type == FieldType.TIME }
    }

    private fun clear() {
        columns = emptyList()
        series.clear()
        perSeries = null
        rows = 0
        time = -1
    }

    private fun Field.toColumn(labels: Map<String, String> = this.labels) =
        Column(name, type, labels, config, states, ArrayList<Any?>().also { all -> repeat(rows) { all += null } })

    private fun append(packet: Frame) {
        val before = rows
        if (perSeries != null) appendLabeled(packet) else {
            if (packet.fields.size != columns.size) return
            columns.forEachIndexed { i, c -> c.values.addAll(packet.fields[i].values) }
            rows += packet.rows
        }
        if (rows > before) trim()
    }

    /** Puts rows of one moment for several series into one row. */
    private fun appendLabeled(packet: Frame) {
        val fields = perSeries ?: return
        if (packet.fields.size != fields.size + 1) return
        val names = packet.fields[0].values
        val times = packet.fields[1].values
        var last: Any? = null
        var isFirst = true
        for (row in times.indices.sortedBy { times[it] as? Long ?: 0L }) {
            val label = names[row]?.toString().orEmpty()
            val own = series[label] ?: run {
                if (series.size >= MOST_SERIES) null
                else fields.drop(1).map { it.toColumn(parseLabels(label)) }.also {
                    series[label] = it
                    columns = columns + it
                }
            } ?: continue
            if (isFirst || times[row] != last) {
                columns.forEach { it.values += null }
                columns[0].values[rows] = times[row]
                last = times[row]
                isFirst = false
                rows++
            }
            own.forEachIndexed { i, c -> c.values[rows - 1] = packet.fields[i + 2].values[row] }
        }
    }

    /** Not for each row, since it moves all others. */
    private fun trim() {
        if (mostRows == 0) return
        val first = firstRow(mostRows, longestSpan)
        if (first < TRIM_ROWS && first < rows / 2) return
        columns.forEach { it.values.subList(0, first).clear() }
        rows -= first
    }

    private companion object {
        const val TRIM_ROWS = 256
        const val MOST_SERIES = 200

        /** For rows without a word about their fields. */
        fun guessedSchema(data: JSONObject): JSONObject {
            val fields = JSONArray()
            columnsOf(data.opt("values")).forEachIndexed { i, values ->
                val isTime = i == 0 && ((values.firstOrNull() as? Number)?.toDouble() ?: 0.0) > 1e12
                fields.put(JSONObject().put("name", if (isTime) "Time" else "Field $i"))
            }
            return JSONObject().put("fields", fields)
        }
    }
}

private val LABEL = Regex("""([^=,\s"{}]+)\s*=\s*(?:"([^"\\]*(?:\\.[^"\\]*)*)"|([^,]*))""")

/** `a="b", c="d"`, `{a="b"}` or `a=b,c=d`. A text without any is the name of the series. */
internal fun parseLabels(text: String): Map<String, String> {
    val found = LinkedHashMap<String, String>()
    for (m in LABEL.findAll(text.trim().removeSurrounding("{", "}"))) found[m.groupValues[1]] = m.groupValues[2].ifEmpty { m.groupValues[3].trim() }
    return found.ifEmpty { if (text.isBlank()) emptyMap() else mapOf("name" to text) }
}
