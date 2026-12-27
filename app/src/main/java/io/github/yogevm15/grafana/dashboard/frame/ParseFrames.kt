package io.github.yogevm15.grafana.dashboard.frame

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.CLASSIC_NAMES
import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.model.parseFieldConfig
import io.github.yogevm15.grafana.dashboard.model.text
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What Grafana answered to one query. It can have both data and an error. */
class QueryAnswer(val frames: List<Frame>, val error: String? = null, val status: Int = 200)

/** The whole answer: by refId, or only a [message] when Grafana didn't run anything. */
class QueryAnswers(val byRefId: Map<String, QueryAnswer>, val message: String? = null)

/** Reads the answer of `api/ds/query`, also one with an error status. Takes a while for big ones. */
fun parseAnswers(body: InputStream): QueryAnswers {
    val json = AnswerReader(body).read() as? JSONObject ?: throw JSONException("Not an answer to a query")
    val results = json.obj("results") ?: return QueryAnswers(emptyMap(), json.text("message") ?: json.text("error"))
    val answers = LinkedHashMap<String, QueryAnswer>()
    for (refId in results.keys()) {
        val result = results.obj(refId) ?: continue
        val error = result.text("error")
        val frames = result.arr("frames")?.objects().orEmpty().mapNotNull { parseFrame(it, refId) }
        answers[refId] = QueryAnswer(
            // A failed query comes with an empty frame that only repeats the query.
            if (error == null) frames else frames.filter { it.fields.isNotEmpty() || it.meta.notices.isNotEmpty() },
            error, (result.opt("status") as? Number)?.toInt() ?: 200,
        )
    }
    return QueryAnswers(answers, json.text("message"))
}

/**
 * Reads one frame, as data sources send it (`schema` and `data`), or in the forms people paste into dashboards:
 * fields with their values, a list of points, or columns and rows. Null when it's none of them.
 */
fun parseFrame(json: JSONObject, refId: String? = null): Frame? {
    val schema = json.obj("schema")
    return when {
        schema != null -> {
            val data = json.obj("data")
            val columns = columnsOf(data?.opt("values"))
            val rows = columns.maxOfOrNull { it.size } ?: 0
            val entities = data?.arr("entities")
            val enums = data?.arr("enums")
            Frame(
                schema.text("name"), schema.text("refId") ?: refId,
                schema.arr("fields")?.objects().orEmpty().mapIndexed { i, f ->
                    field(f, columns.getOrElse(i) { emptyList() }, rows, entities?.optJSONObject(i), enums?.optJSONArray(i))
                },
                parseMeta(schema.obj("meta")),
            )
        }
        json.arr("fields") != null -> {
            val fields = json.arr("fields")!!.objects()
            val columns = fields.map { columnOf(it.opt("values")) }
            val rows = columns.maxOfOrNull { it.size } ?: 0
            Frame(
                json.text("name"), json.text("refId") ?: refId,
                fields.mapIndexed { i, f -> field(f, columns[i], rows, f.obj("entities"), null) }, parseMeta(json.obj("meta")),
            )
        }
        json.arr("datapoints") != null || json.arr("points") != null -> {
            val points = (json.arr("datapoints") ?: json.arr("points")!!).let { a -> (0 until a.length()).mapNotNull { a.optJSONArray(it) } }
            val config = parseFieldConfig(JSONObject().put("unit", json.opt("unit")).put("displayNameFromDS", json.opt("title")))
            Frame(
                json.text("target") ?: json.text("name"), json.text("refId") ?: refId,
                listOf(
                    Field("Time", FieldType.TIME, times(points.map { it.opt(1) })),
                    Field("Value", FieldType.NUMBER, numbers(points.map { it.opt(0) }), labelsOf(json.obj("tags")), config),
                ),
                parseMeta(json.obj("meta")),
            )
        }
        json.arr("columns") != null -> {
            val rows = json.arr("rows").let { a -> (0 until (a?.length() ?: 0)).map { a!!.optJSONArray(it) } }
            val columns = json.arr("columns")!!
            val fields = (0 until columns.length()).map { i ->
                val column = columns.optJSONObject(i) ?: JSONObject().put("text", columns.opt(i))
                val schemaOf = JSONObject().put("name", column.text("text").orEmpty()).put("type", column.opt("type")).put("config", column)
                field(schemaOf, rows.map { it?.opt(i).orNull() }, rows.size, null, null)
            }
            Frame(json.text("name"), json.text("refId") ?: refId, fields, parseMeta(json.obj("meta")))
        }
        else -> null
    }
}

/** Reads a list of frames, or of the objects or simple values of a single one. */
fun parseFrameList(json: JSONArray, refId: String? = null): List<Frame> = json.objects().mapNotNull { parseFrame(it, refId) }

/** A table with a row for each object, and columns named like the keys of the first one. */
fun frameOfObjects(list: JSONArray, refId: String? = null, name: String? = null): Frame {
    val all = (0 until list.length()).map { list.opt(it).orNull() }
    val first = all.firstOrNull { it != null }
    val columns = when (first) {
        null -> emptyMap()
        is JSONObject -> first.keys().asSequence().toList().associateWith { key -> all.map { (it as? JSONObject)?.opt(key).orNull() } }
        else -> mapOf("Value" to all)
    }
    return frameOfColumns(columns.toList(), name, refId)
}

/** Columns that don't say what they hold: it's guessed from their names and values. */
internal fun frameOfColumns(columns: List<Pair<String, List<Any?>>>, name: String?, refId: String?): Frame {
    val rows = columns.maxOfOrNull { it.second.size } ?: 0
    return Frame(name, refId, columns.map { (key, values) -> field(JSONObject().put("name", key), values, rows, null, null) })
}

private fun parseMeta(json: JSONObject?): FrameMeta {
    if (json == null) return FrameMeta()
    return FrameMeta(
        type = json.text("type"),
        preferredVisualization = json.text("preferredVisualisationType"),
        notices = json.arr("notices")?.objects().orEmpty().mapNotNull { n ->
            val severity = when (val s = n.text("severity")) {
                "1", "warning" -> "warning"
                "2", "error" -> "error"
                else -> if (s == null || s == "0") "info" else s
            }
            QueryNotice(severity, n.text("text") ?: return@mapNotNull null, n.text("link"))
        },
        executedQuery = json.text("executedQueryString"),
        custom = json.obj("custom") ?: JSONObject(),
        topic = json.text("dataTopic"),
        channel = json.text("channel"),
    )
}

private fun field(schema: JSONObject, values: List<Any?>, rows: Int, entities: JSONObject?, enumTexts: JSONArray?): Field {
    val name = schema.text("name").orEmpty()
    val json = schema.obj("config")
    val config = parseFieldConfig(json)
    val labels = labelsOf(schema.obj("labels"))
    val enum = json?.obj("type")?.obj("enum")
    val texts = enumTexts ?: enum?.arr("text")
    val type = when (val t = schema.text("type")) {
        "time" -> FieldType.TIME
        // Some sources call it a number and send true and false, which is also what Grafana shows then.
        "number" -> if (values.firstOrNull { it != null } is Boolean && values.all { it == null || it is Boolean }) FieldType.BOOLEAN else FieldType.NUMBER
        "string" -> FieldType.STRING
        "boolean" -> FieldType.BOOLEAN
        "enum" -> null
        "frame", "frames", "nestedFrames" -> FieldType.FRAMES
        else -> if (t == null) guessType(name, values) else FieldType.OTHER
    }
    if (type == null || enumTexts != null) {
        val named = all(values, rows) { v -> (v as? Number)?.let { texts?.opt(it.toInt()).orNull()?.toString() ?: it.toInt().toString() } }
        val states = texts?.let { all -> List(all.length()) { all.opt(it).orNull()?.toString().orEmpty() } }
        return Field(name, FieldType.STRING, named, labels, config.copy(mappings = config.mappings + enumColors(enum, texts)), states)
    }
    val special = entities?.let { e ->
        listOf(Double.NaN to "NaN", Double.POSITIVE_INFINITY to "Inf", Double.NEGATIVE_INFINITY to "NegInf")
            .mapNotNull { (value, key) -> e.arr(key)?.let { value to it.ints() } }
    }.orEmpty()
    val converted: List<Any?> = when (type) {
        FieldType.TIME -> times(values, rows)
        FieldType.NUMBER -> numbers(values).with(rows, special)
        FieldType.STRING -> all(values, rows) { v -> if (v is Double) plain(v) else v?.toString() }
        FieldType.BOOLEAN -> all(values, rows) { v ->
            when (v) {
                is Boolean -> v
                is Number -> v.toDouble() != 0.0
                is String -> v.equals("true", ignoreCase = true)
                else -> null
            }
        }
        FieldType.FRAMES -> all(values, rows) { v ->
            when (v) {
                is JSONArray -> parseFrameList(v)
                is JSONObject -> listOfNotNull(parseFrame(v))
                else -> null
            }
        }
        FieldType.OTHER -> all(values, rows) { it }
    }
    return Field(name, type, converted, labels, config)
}

private fun enumColors(enum: JSONObject?, texts: JSONArray?): List<ValueMapping> {
    val colors = enum?.arr("color")
    val results = (0 until (texts?.length() ?: 0)).mapNotNull { i ->
        val text = texts!!.opt(i).orNull()?.toString() ?: return@mapNotNull null
        val color = colors?.opt(i).orNull()?.toString()?.ifEmpty { null } ?: CLASSIC_NAMES[i % CLASSIC_NAMES.size]
        text to MappingResult(text, color, index = i)
    }
    return if (results.isEmpty()) emptyList() else listOf(ValueMapping.Values(results.toMap()))
}

private inline fun all(values: List<Any?>, rows: Int, convert: (Any?) -> Any?): List<Any?> =
    ArrayList<Any?>(rows).also { for (i in 0 until rows) it += if (i < values.size) convert(values[i]) else null }

private fun numbers(values: List<Any?>): NumberColumn = values as? NumberColumn ?: NumberColumn.of(values.size) { i ->
    when (val v = values[i]) {
        is Number -> v.toDouble()
        is Boolean -> if (v) 1.0 else 0.0
        is String -> when (val s = v.trim()) {
            "+Inf", "Inf" -> Double.POSITIVE_INFINITY
            "-Inf" -> Double.NEGATIVE_INFINITY
            else -> s.toDoubleOrNull()
        }
        else -> null
    }
}

private fun times(values: List<Any?>, rows: Int = values.size): List<Any?> =
    if (values is NumberColumn) values.with(rows, emptyList()).toTimes()
    else all(values, rows) { v ->
        when (v) {
            is Number -> v.toLong()
            is String -> parseMoment(v)
            else -> null
        }
    }

/** Epoch ms, or a date in ISO form. */
private fun parseMoment(text: String): Long? {
    val s = text.trim()
    s.toDoubleOrNull()?.let { return it.toLong() }
    val iso = s.replace(' ', 'T')
    return runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
}

/** As Grafana does for columns that don't say what they hold. */
private fun guessType(name: String, values: List<Any?>): FieldType {
    if (name.equals("time", ignoreCase = true) || name.equals("date", ignoreCase = true)) return FieldType.TIME
    return when (val v = values.firstOrNull { it != null }) {
        is Number -> FieldType.NUMBER
        is Boolean -> FieldType.BOOLEAN
        is String -> when {
            NUMBER.matches(v) -> FieldType.NUMBER
            v.equals("true", ignoreCase = true) || v.equals("false", ignoreCase = true) -> FieldType.BOOLEAN
            else -> FieldType.STRING
        }
        else -> FieldType.OTHER
    }
}

private val NUMBER = Regex("""\s*-?(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?\s*""")

internal fun columnsOf(json: Any?): List<List<Any?>> = when (json) {
    is Columns -> json.list
    is JSONArray -> (0 until json.length()).map { columnOf(json.opt(it)) }
    else -> emptyList()
}

private fun columnOf(json: Any?): List<Any?> = when (json) {
    is JSONArray -> List(json.length()) { json.opt(it).orNull() }
    else -> emptyList()
}

private fun labelsOf(json: JSONObject?): Map<String, String> =
    if (json == null || json.length() == 0) emptyMap() else json.keys().asSequence().associateWith { json.opt(it).orNull()?.toString().orEmpty() }

private fun JSONArray.ints() = IntArray(length()) { optInt(it, -1) }
private fun Any?.orNull(): Any? = takeIf { it != JSONObject.NULL }
private fun plain(d: Double): String = if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()
