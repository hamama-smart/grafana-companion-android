package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldColor
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.MappingResult
import io.github.yogevm15.grafana.dashboard.model.ThresholdStep
import io.github.yogevm15.grafana.dashboard.model.Thresholds
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONArray
import org.json.JSONObject

// Transformations that take field settings, such as a unit or a maximum, out of the data.

private const val NAME = "field.name"
private const val VALUE = "field.value"
private const val LABEL = "field.label"
private const val COLUMN = "mappings."
private val SETTINGS = setOf(
    "max", "min", "unit", "decimals", "displayName", "color", "threshold1",
    "mappings.value", "mappings.color", "mappings.text",
)
private val HANDLERS = SETTINGS + setOf(NAME, VALUE, LABEL, "__ignore")

/** What a field is used for. */
private class Use(val field: Field, val name: String, val handler: String?, val reducer: String?, val thresholdColor: String)

private fun TransformRun.usesOf(frame: Frame, options: JSONObject): List<Use> {
    val mappings = options.arr("mappings")?.objects().orEmpty()
    return frame.fields.map { field ->
        val name = name(field, frame)
        val mapping = mappings.firstOrNull { it.text("fieldName") == name }
        // Without a mapping a field is used for what it's called.
        val handler = (if (mapping == null) name.lowercase() else mapping.text("handlerKey"))?.takeIf { it in HANDLERS }
        Use(field, name, handler, mapping?.text("reducerId"), mapping?.obj("handlerArguments")?.obj("threshold")?.text("color") ?: "red")
    }
}

/** Puts settings on top of [config]. */
private fun configured(config: FieldConfig, uses: List<Use>, valueOf: (Use) -> Any?): FieldConfig {
    var result = config
    val steps = ArrayList<ThresholdStep>()
    val columns = HashMap<String, JSONArray>()
    for (use in uses) {
        val value = (if (use.handler in SETTINGS) valueOf(use) else null) ?: continue
        val number = value.asDouble()
        when (use.handler) {
            "max" -> if (number != null) result = result.copy(max = number)
            "min" -> if (number != null) result = result.copy(min = number)
            "decimals" -> if (number != null && number in 0.0..15.0 && number % 1 == 0.0) result = result.copy(decimals = number.toInt())
            "unit" -> result = result.copy(unit = jsText(value))
            "displayName" -> result = result.copy(displayName = jsText(value))
            "color" -> if (value is String && COLOR.matches(value)) result = result.copy(color = FieldColor("fixed", value))
            "threshold1" -> if (number != null) steps += ThresholdStep(number, use.thresholdColor)
            else -> if (value is JSONArray) columns[use.handler!!] = value
        }
    }
    if (steps.isNotEmpty()) result = result.copy(thresholds = Thresholds(false, steps.sortedBy { it.value }))
    val values = columns["mappings.value"] ?: return result
    fun JSONArray?.at(i: Int) = this?.opt(i)?.takeIf { it != JSONObject.NULL }?.let(::jsText)
    val results = (0 until values.length()).mapNotNull { i ->
        values.at(i)?.let { it to MappingResult(columns["mappings.text"].at(i), columns["mappings.color"].at(i), index = i) }
    }
    return result.copy(mappings = listOf(ValueMapping.Values(results.toMap())))
}

private val COLOR = Regex("#(?:[0-9a-fA-F]{3,4}){1,2}|(?:rgb|hsl)a?\\([^)]+\\)|[a-z][a-z-]+")

/** Gives the fields of some queries the settings that are the answer to another query. */
internal fun TransformRun.configFromData(data: List<Frame>, options: JSONObject): List<Frame> {
    val source = data.firstOrNull { it.refId == (options.text("configRefId") ?: "config") } ?: return data
    val applyTo = options.obj("applyTo")
    if (applyTo?.text("id") == "dynamic_field_name") return configByName(data, source, applyTo.text("options") ?: return data, options)

    val uses = usesOf(source, options)
    val values = uses.associateWith { use ->
        if (use.reducer == null && use.handler?.startsWith(COLUMN) == true) JSONArray(use.field.values)
        else reduce(use.field, use.reducer ?: "lastNotNull")
    }
    val match = applyTo?.let { fieldMatch(it) } ?: fieldMatch("numeric", null)
    return data.filter { it !== source || data.size == 1 }.map { frame ->
        frame.copy(fields = frame.fields.map { field ->
            if (match(field, frame, data)) field.copy(config = configured(field.config, uses) { values[it] }).keepGaps(field) else field
        })
    }
}

/** Here each row has the settings for the field that's named in it. */
private fun TransformRun.configByName(data: List<Frame>, source: Frame, nameField: String, options: JSONObject): List<Frame> {
    if (data.size == 1) return data
    val uses = usesOf(source, options)
    val names = uses.firstOrNull { it.name == nameField }?.field
    require(names?.type == FieldType.STRING) { "Invalid source field" }
    val settings = uses.filter { it.field !== names }
    val rows = names!!.values.withIndex().associate { (row, name) -> name to row }
    return data.filter { it !== source }.map { frame ->
        frame.copy(fields = frame.fields.map { field ->
            val row = rows[name(field, frame)] ?: return@map field
            field.copy(config = configured(field.config, settings) { it.field.values.getOrNull(row) }).keepGaps(field)
        })
    }
}

/** Makes a field of each row, with settings and labels from its other cells. */
internal fun TransformRun.rowsToFields(data: List<Frame>, options: JSONObject): List<Frame> = data.map { frame ->
    val uses = usesOf(frame, options)
    val mappings = options.arr("mappings")?.objects().orEmpty()
    val free = uses.filter { use -> use.handler == null && mappings.none { it.text("fieldName") == use.name } }
    fun find(handler: String, type: FieldType) = uses.lastOrNull { it.handler == handler }
        ?: if (mappings.any { it.text("handlerKey") == handler }) null else free.firstOrNull { it.field.type == type }
    val name = find(NAME, FieldType.STRING)
    val value = find(VALUE, FieldType.NUMBER)
    if (name == null || value == null) return@map frame
    checkFields(frame.rows)
    val labels = uses.filter { it !== name && it !== value && (it.handler == null || it.handler == LABEL) }
    val fields = List(frame.rows) { row ->
        val own = labels.mapNotNull { use -> use.field.values.getOrNull(row)?.let { use.name to jsText(it) } }
        Field(
            jsText(name.field.values.getOrNull(row)), value.field.type, listOf(value.field.values.getOrNull(row)), name.field.labels + own,
            configured(FieldConfig(), uses) { it.field.values.getOrNull(row) },
        )
    }
    Frame(refId = "rowsToFields-${frame.refId}", fields = fields)
}
