package io.github.yogevm15.grafana.assistant.engine

import org.json.JSONArray
import org.json.JSONObject

// Results of POST api/ds/query: data frames, and the series and rows in them.

enum class FieldKind { Time, Number, Text, Bool }

class Field(
    val name: String,
    val kind: FieldKind,
    val labels: Map<String, String>,
    val displayName: String?,
    val unit: String?,
    /** Long (ms) for times, Double for numbers, String or Boolean; null where there's no value. */
    val values: List<Any?>,
)

class Frame(val name: String?, val refId: String?, val fields: List<Field>) {
    val rows: Int get() = fields.maxOfOrNull { it.values.size } ?: 0
}

/** One line of a chart. [times] are ms and ascending; [values] has NaN where there's no value. */
class Series(val name: String, val times: LongArray, val values: DoubleArray, val unit: String? = null) {
    val last: Double? get() = values.lastOrNull { it.isFinite() }
    val finite: List<Double> get() = values.filter { it.isFinite() }
}

class DataTable(val columns: List<Field>, val rows: Int)

class ChartData(val frames: List<Frame>) {
    val series: List<Series> by lazy { seriesOf(frames) }
    val isEmpty: Boolean get() = frames.all { it.rows == 0 }

    /** The frame with the most columns that aren't one series each, for a table. */
    val table: DataTable? by lazy {
        frames.filter { it.rows > 0 }.maxByOrNull { it.fields.size }?.let { DataTable(it.fields, it.rows) }
    }
}

class QueryFailedException(message: String) : Exception(message)

/** Reads the frames of every query. Throws the data source's message when one failed. */
fun parseFrames(body: String): List<Frame> {
    val results = parseObject(body)?.obj("results") ?: throw QueryFailedException("Grafana's answer to the query could not be read.")
    val frames = mutableListOf<Frame>()
    for (refId in results.keys().asSequence().sorted()) {
        val r = results.obj(refId) ?: continue
        r.str("error")?.takeIf { it.isNotEmpty() }?.let { throw QueryFailedException(it) }
        r.arr("frames")?.objects()?.mapTo(frames) { frame(it, refId) }
    }
    return frames
}

private fun frame(o: JSONObject, refId: String): Frame {
    val schema = o.obj("schema")
    val data = o.obj("data")
    val columns = data?.arr("values")
    val entities = data?.arr("entities")
    val fields = schema?.arr("fields")?.objects().orEmpty().mapIndexed { i, f ->
        val config = f.obj("config")
        val kind = when (f.str("type")) {
            "time" -> FieldKind.Time
            "number" -> FieldKind.Number
            "boolean" -> FieldKind.Bool
            else -> FieldKind.Text
        }
        val special = entities?.optJSONObject(i)
        val inf = special?.arr("Inf")?.ints().orEmpty()
        val negInf = special?.arr("NegInf")?.ints().orEmpty()
        Field(
            name = f.str("name").orEmpty(),
            kind = kind,
            labels = f.obj("labels")?.let { l -> l.keys().asSequence().associateWith { l.opt(it)?.toString().orEmpty() } }.orEmpty(),
            displayName = config?.str("displayNameFromDS")?.ifEmpty { null } ?: config?.str("displayName")?.ifEmpty { null },
            unit = config?.str("unit")?.ifEmpty { null },
            values = columns?.optJSONArray(i)?.let { a ->
                List(a.length()) { row ->
                    when (row) {
                        in inf -> Double.POSITIVE_INFINITY
                        in negInf -> Double.NEGATIVE_INFINITY
                        else -> cell(a.opt(row), kind)
                    }
                }
            }.orEmpty(),
        )
    }
    return Frame(schema?.str("name")?.ifEmpty { null }, schema?.str("refId") ?: refId, fields)
}

private fun JSONArray.ints(): Set<Int> = (0 until length()).mapNotNullTo(HashSet()) { (opt(it) as? Number)?.toInt() }

private fun cell(v: Any?, kind: FieldKind): Any? = when {
    v == null || v == JSONObject.NULL -> null
    kind == FieldKind.Time -> (v as? Number)?.toLong()
    kind == FieldKind.Number -> (v as? Number)?.toDouble() ?: (v as? String)?.toDoubleOrNull()
    kind == FieldKind.Bool -> v as? Boolean
    else -> v.toString()
}

private class RawSeries(val field: Field, val frame: Frame, val times: LongArray, val values: DoubleArray, val group: String? = null)

private fun seriesOf(frames: List<Frame>): List<Series> {
    val raw = frames.flatMap { f ->
        val time = f.fields.firstOrNull { it.kind == FieldKind.Time }
        val numbers = f.fields.filter { it.kind == FieldKind.Number }
        val text = f.fields.filter { it.kind == FieldKind.Text }
        val times = time?.values?.map { it as? Long ?: 0L }?.toLongArray()
        when {
            times != null && text.isNotEmpty() -> {
                // Long format: one series per combination of the text columns.
                val rows = (0 until f.rows).groupBy { row -> text.joinToString(" ") { it.values.getOrNull(row)?.toString().orEmpty() } }
                rows.flatMap { (group, idx) ->
                    numbers.map { n -> RawSeries(n, f, times.pick(idx), n.doubles().pick(idx), if (numbers.size > 1) "$group ${n.name}" else group) }
                }
            }
            text.isNotEmpty() && numbers.isNotEmpty() -> {
                // Rows such as (region, count): each row is one value.
                val v = numbers.first().doubles()
                (0 until f.rows).map { row ->
                    RawSeries(numbers.first(), f, longArrayOf(0), doubleArrayOf(v.getOrElse(row) { Double.NaN }), text.first().values.getOrNull(row)?.toString().orEmpty())
                }
            }
            else -> numbers.map { n -> RawSeries(n, f, times ?: LongArray(n.values.size) { it.toLong() }, n.doubles()) }
        }
    }
    val names = displayNames(raw)
    return raw.mapIndexed { i, r ->
        val order = r.times.indices.sortedBy { r.times[it] }
        val sorted = order.withIndex().all { (a, b) -> a == b }
        Series(names[i], if (sorted) r.times else r.times.pick(order), if (sorted) r.values else r.values.pick(order), r.field.unit)
    }
}

private fun LongArray.pick(idx: List<Int>) = LongArray(idx.size) { this[idx[it]] }
private fun DoubleArray.pick(idx: List<Int>) = DoubleArray(idx.size) { this[idx[it]] }
private fun Field.doubles() = DoubleArray(values.size) { values[it] as? Double ?: Double.NaN }

/** Names series by what tells them apart, as Grafana does: only the labels that differ. */
private fun displayNames(all: List<RawSeries>): List<String> {
    val labelSets = all.map { it.field.labels.filterKeys { k -> k != "__name__" } }
    val keys = labelSets.flatMapTo(sortedSetOf()) { it.keys }
    val differing = if (all.size < 2) emptyList() else keys.filter { k -> labelSets.mapTo(HashSet()) { it[k] }.size > 1 }
    val metrics = all.mapTo(HashSet()) { it.field.name }
    val names = all.mapIndexed { i, s ->
        val f = s.field
        val base = f.name.takeUnless { it.isEmpty() || it.equals("value", ignoreCase = true) } ?: s.frame.name
        f.displayName ?: s.group?.ifEmpty { null } ?: run {
            val own = differing.mapNotNull { k -> labelSets[i][k]?.let { k to it } }
            val labels = when {
                own.isEmpty() && base == null -> labelSets[i].values.joinToString(" ").ifEmpty { null }
                own.isEmpty() -> null
                own.size == 1 -> own[0].second
                else -> own.joinToString(", ") { "${it.first}=${it.second}" }
            }
            listOfNotNull(base.takeIf { labels == null || metrics.size > 1 }, labels).joinToString(" ").ifEmpty { f.name.ifEmpty { s.frame.refId ?: "Value" } }
        }
    }
    val seen = HashMap<String, Int>()
    return names.map { n -> seen.merge(n, 1, Int::plus)!!.let { if (it == 1) n else "$n $it" } }
}

private const val MAX_SERIES_IN_SUMMARY = 12

/** What the model learns about a chart it showed. */
fun summarize(data: ChartData, unit: String?, decimals: Int?): String {
    val lines = data.series.take(MAX_SERIES_IN_SUMMARY).map { s ->
        val f = ValueFormat(unit ?: s.unit, decimals)
        val v = s.finite
        if (v.isEmpty()) "- ${s.name}: no values"
        else "- ${s.name}: last ${f.format(v.last())}, min ${f.format(v.min())}, max ${f.format(v.max())}, ${v.size} points"
    }
    val more = data.series.size - MAX_SERIES_IN_SUMMARY
    return (if (more > 0) lines + "- …and $more more series" else lines).joinToString("\n")
}
