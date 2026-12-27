package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.dashboard.field.CLASSIC_NAMES
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

// Transformations that change the type or the form of single values.

/** Changes the fields that match and passes on the rest. */
private inline fun TransformRun.mapFields(data: List<Frame>, match: FieldMatch, change: (Field) -> Field): List<Frame> = data.map { frame ->
    if (frame.fields.none { match(it, frame, data) }) frame
    else frame.copy(fields = frame.fields.map { field -> if (match(field, frame, data)) change(field).keepName(field) else field })
}

internal fun TransformRun.convertFieldType(data: List<Frame>, options: JSONObject): List<Frame> =
    options.arr("conversions")?.objects().orEmpty().fold(data) { frames, conversion ->
        val target = conversion.text("targetField") ?: return@fold frames
        val type = conversion.text("destinationType") ?: return@fold frames
        mapFields(frames, byNames(setOf(target))) { convert(it, type, conversion) }
    }

private fun TransformRun.convert(field: Field, type: String, options: JSONObject): Field {
    val format = options.text("dateFormat")
    val zone = zoneNamed(options.text("timezone"), env.zone)
    return when (type) {
        "time" -> field.copy(type = FieldType.TIME, values = toTimes(field, format, MomentFormat(format ?: MomentFormat.DEFAULT, zone)))
        "number" -> field.mapTo(FieldType.NUMBER) { v ->
            // Some sources write large numbers with commas.
            val number = (if (v is String) v.replace(",", "") else v).fit(FieldType.NUMBER) as? Double
            number?.takeIf { it.isFinite() }
        }
        "string" -> toTexts(field, MomentFormat(format.orEmpty(), zone), options.text("joinWith"))
        "boolean" -> field.mapTo(FieldType.BOOLEAN) { v ->
            when (v) {
                null, false, "" -> false
                is Number -> v.toDouble() != 0.0 && !v.toDouble().isNaN()
                else -> true
            }
        }
        "enum" -> toStates(field, options.obj("enumConfig"))
        "other" -> field.mapTo(FieldType.OTHER) { v -> if (v is String) parseJson(v) else v }
        else -> field
    }
}

private inline fun Field.mapTo(type: FieldType, value: (Any?) -> Any?) = copy(type = type, values = columnOf(size) { value(values[it]) })

private fun toTimes(field: Field, format: String?, moment: MomentFormat): List<Any?> {
    if (field.type == FieldType.TIME) return field.values
    val factor = if (format == "X") 1000.0 else 1.0
    val iso = MomentFormat("YYYY-MM-DDTHH:mm:ssZ", ZoneOffset.UTC)
    val isoWithFraction = MomentFormat("YYYY-MM-DDTHH:mm:ss.SSSZ", ZoneOffset.UTC)
    val isIso = field.values.firstOrNull { it != null }.let { it is String && ISO.matches(it) }
    return columnOf(field.size) { row ->
        when (val value = field.values[row]) {
            is Number -> (value.toDouble() * factor).takeIf { it != 0.0 }.fit(FieldType.TIME)
            "" -> null
            is String -> when {
                !isIso && !value.endsWith("Z") -> moment.parse(value) ?: value.toLongOrNull()
                '.' in value -> isoWithFraction.parse(value)
                else -> iso.parse(value)
            }
            else -> null
        }
    }
}

private val ISO = Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{3,})?(?:Z|[-+]\d\d:?\d\d)""")

private fun toTexts(field: Field, times: MomentFormat, joinWith: String?): Field = field.mapTo(FieldType.STRING) { v ->
    when {
        v == null -> null
        field.type == FieldType.TIME -> (v as? Long)?.let(times::format)
        joinWith != null && v is JSONArray ->
            List(v.length()) { i -> v.opt(i).takeIf { it != JSONObject.NULL }?.let(::jsText).orEmpty() }.joinToString(joinWith)
        else -> jsText(v)
    }
}

/** States stay texts, but in the order and with the colors that were set for them. */
private fun toStates(field: Field, config: JSONObject?): Field {
    val texts = config?.arr("text")?.let { a -> List(a.length()) { a.opt(it)?.toString().orEmpty() } }.orEmpty().ifEmpty { return field }
    val colors = config?.arr("color")
    val states = texts.toSet()
    val results = texts.withIndex().associate { (i, text) -> text to MappingResult(text, colors?.opt(i) as? String ?: CLASSIC_NAMES[i % CLASSIC_NAMES.size], index = i) }
    return field.mapTo(FieldType.STRING) { v -> v?.let(::jsText)?.takeIf { it in states } }
        .run { Field(name, type, values, labels, field.config.copy(mappings = field.config.mappings + ValueMapping.Values(results)), texts) }
}

/** The value a JSON text stands for, or null when it's no JSON. */
internal fun parseJson(text: String): Any? = try {
    val tokener = JSONTokener(text)
    val value = tokener.nextValue()
    // Something after the end, or a word without quotes, is only fine for a lenient parser.
    val isWhole = tokener.nextClean().let { it.code == 0 }
    value.takeIf { it != JSONObject.NULL && isWhole && (it !is String || text.trimStart().startsWith("\"")) }
} catch (_: JSONException) {
    null
}

internal fun TransformRun.formatTime(data: List<Frame>, options: JSONObject): List<Frame> {
    val target = options.text("timeField") ?: return data
    val format = MomentFormat(options.text("outputFormat").orEmpty(), zoneNamed(options.text("timezone"), env.zone))
    return mapFields(data, { field, frame, all -> name(field, frame, all) == target }) { toTexts(it, format, null) }
}

internal fun TransformRun.formatString(data: List<Frame>, options: JSONObject): List<Frame> {
    val target = options.text("stringField") ?: return data
    val change = stringFormat(options)
    return mapFields(data, byNames(setOf(target))) { field -> field.mapTo(FieldType.STRING) { v -> v?.let { change(jsText(it)) } } }
}

private fun stringFormat(options: JSONObject): (String) -> String {
    fun words(text: String) = text.split(' ').map { word -> word.lowercase().replaceFirstChar { it.uppercaseChar() } }
    return when (options.str("outputFormat")) {
        "Lower Case" -> { s -> s.lowercase() }
        "Sentence Case" -> { s -> s.replaceFirstChar { it.uppercaseChar() } }
        "Title Case" -> { s -> words(s).joinToString(" ") }
        "Pascal Case" -> { s -> words(s).joinToString("") }
        "Camel Case" -> { s -> words(s).joinToString("").replaceFirstChar { it.lowercaseChar() } }
        "Snake Case" -> { s -> s.lowercase().replace(' ', '_') }
        "Kebab Case" -> { s -> s.lowercase().replace(' ', '-') }
        "Trim" -> { s -> s.trim() }
        "Substring" -> {
            val start = options.opt("substringStart").asDouble()?.toInt() ?: 0
            val end = options.opt("substringEnd").asDouble()?.toInt() ?: Int.MAX_VALUE;
            // JavaScript turns them around when they're the wrong way.
            { s -> s.substring(minOf(start, end).coerceIn(0, s.length), maxOf(start, end).coerceIn(0, s.length)) }
        }
        else -> { s -> s.uppercase() }
    }
}
