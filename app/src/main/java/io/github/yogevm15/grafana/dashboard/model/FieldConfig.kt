package io.github.yogevm15.grafana.dashboard.model

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.arr
import org.json.JSONArray
import org.json.JSONObject

/** How to show the values of a field. */
data class FieldConfig(
    val displayName: String? = null,
    /** The name the data source gave it, such as a filled-in legend. */
    val displayNameFromDS: String? = null,
    val description: String? = null,
    val unit: String? = null,
    val decimals: Int? = null,
    val min: Double? = null,
    val max: Double? = null,
    /** Shown when there's no value. */
    val noValue: String? = null,
    val mappings: List<ValueMapping> = emptyList(),
    val thresholds: Thresholds? = null,
    val color: FieldColor? = null,
    val links: List<DataLink> = emptyList(),
    /** How far apart the points should be, in ms. */
    val interval: Double? = null,
    /** The options of the panel's plugin for this field. Never change it, make a copy. */
    val custom: JSONObject = JSONObject(),
    /** How calculations see missing values: "connected" (left out), "null" or "null as zero". */
    val nullValueMode: String? = null,
    /** Whether min and max, when not set, are those of the field alone and not of all the panel's data. */
    val fieldMinMax: Boolean? = null,
)

class FieldConfigSource(val defaults: FieldConfig = FieldConfig(), val overrides: List<FieldOverride> = emptyList())

/** [properties] are ids such as "unit" or "custom.lineWidth" with their JSON values (null for none). */
class FieldOverride(val matcher: Matcher, val properties: List<Pair<String, Any?>>)

/** Picks fields or frames; [options] is whatever JSON value the matcher [id] uses. */
class Matcher(val id: String, val options: Any?)

/** [mode] is a Grafana id such as "fixed", "thresholds", "palette-classic" or "continuous-GrYlRd". */
data class FieldColor(
    val mode: String, val fixedColor: String? = null, /** last, min or max. */ val seriesBy: String? = null,
    /** Turns a continuous scale around. */
    val reverse: Boolean = false,
    /** What a palette goes by, when not as usual: "seriesIndex", "seriesName" or "value". */
    val assignment: String? = null,
)

data class Thresholds(val isPercentage: Boolean, /** Ascending; the first starts at minus infinity. */ val steps: List<ThresholdStep>)

data class ThresholdStep(val value: Double, val color: String)

sealed interface ValueMapping {
    data class Values(val results: Map<String, MappingResult>) : ValueMapping
    data class Range(val from: Double?, val to: Double?, val result: MappingResult) : ValueMapping
    data class Regex(val pattern: String, val result: MappingResult) : ValueMapping

    /** [match] is null, nan, null+nan, true, false or empty. */
    data class Special(val match: String, val result: MappingResult) : ValueMapping
}

data class MappingResult(val text: String? = null, val color: String? = null, val icon: String? = null, val index: Int = 0)

data class DataLink(val title: String, val url: String, val targetBlank: Boolean = false, val oneClick: Boolean = false)

// The JSON of field settings is the same in dashboards of every format, in overrides and in the answers of data sources.

/** A text that isn't missing, null or empty. */
internal fun JSONObject.text(key: String): String? = opt(key)?.takeIf { it != JSONObject.NULL }?.toString()?.takeIf { it.isNotEmpty() }

internal fun Any?.asDouble(): Double? = when (this) {
    is Number -> toDouble()
    is String -> trim().toDoubleOrNull()
    else -> null
}?.takeIf { !it.isNaN() }

fun parseFieldConfig(json: JSONObject?): FieldConfig {
    if (json == null) return FieldConfig()
    return FieldConfig(
        displayName = json.text("displayName"),
        displayNameFromDS = json.text("displayNameFromDS"),
        description = json.text("description"),
        unit = json.text("unit"),
        decimals = json.opt("decimals").asDouble()?.toInt(),
        min = json.opt("min").asDouble(),
        max = json.opt("max").asDouble(),
        noValue = json.text("noValue"),
        mappings = parseMappings(json.arr("mappings")),
        thresholds = parseThresholds(json.obj("thresholds")),
        color = parseColor(json.obj("color")),
        links = parseLinks(json.arr("links")),
        interval = json.opt("interval").asDouble(),
        custom = json.obj("custom") ?: JSONObject(),
        fieldMinMax = json.opt("fieldMinMax") as? Boolean,
        nullValueMode = json.text("nullValueMode"),
    )
}

fun parseFieldConfigSource(json: JSONObject?): FieldConfigSource = FieldConfigSource(
    parseFieldConfig(json?.obj("defaults")),
    json?.arr("overrides")?.objects().orEmpty().mapNotNull { override ->
        FieldOverride(
            parseMatcher(override.obj("matcher")) ?: return@mapNotNull null,
            override.arr("properties")?.objects().orEmpty().mapNotNull { p -> p.text("id")?.let { it to p.opt("value").takeIf { v -> v != JSONObject.NULL } } },
        )
    },
)

fun parseMatcher(json: JSONObject?): Matcher? = json?.text("id")?.let { Matcher(it, json.opt("options").takeIf { o -> o != JSONObject.NULL }) }

fun parseColor(json: JSONObject?): FieldColor? = json?.text("mode")?.let {
    FieldColor(it, json.text("fixedColor"), json.text("seriesBy"), json.optBoolean("reverse"), json.text("assignment"))
}

fun parseThresholds(json: JSONObject?): Thresholds? {
    val steps = json?.arr("steps")?.objects() ?: return null
    return Thresholds(
        json.text("mode") == "percentage",
        steps.mapIndexed { i, s -> ThresholdStep(if (i == 0) Double.NEGATIVE_INFINITY else s.opt("value").asDouble() ?: Double.NEGATIVE_INFINITY, s.text("color") ?: "green") }
            .sortedBy { it.value },
    )
}

fun parseLinks(json: JSONArray?): List<DataLink> = json?.objects().orEmpty().mapNotNull { l ->
    DataLink(l.text("title").orEmpty(), l.text("url") ?: return@mapNotNull null, l.optBoolean("targetBlank"), l.optBoolean("oneClick"))
}

fun parseMappings(json: JSONArray?): List<ValueMapping> = json?.objects().orEmpty().mapNotNull { m ->
    val options = m.obj("options")
    // An empty text is kept: it hides the value.
    fun result(o: JSONObject?) = MappingResult(o?.opt("text")?.takeIf { it != JSONObject.NULL }?.toString(), o?.text("color"), o?.text("icon"), o?.optInt("index") ?: 0)
    when (m.opt("type")?.toString()) {
        "value" -> options?.let { o -> ValueMapping.Values(o.keys().asSequence().associateWith { result(o.obj(it)) }) }
        "range" -> options?.let { ValueMapping.Range(it.opt("from").asDouble(), it.opt("to").asDouble(), result(it.obj("result"))) }
        "regex" -> options?.text("pattern")?.let { ValueMapping.Regex(it, result(options.obj("result"))) }
        "special" -> options?.text("match")?.let { ValueMapping.Special(it, result(options.obj("result"))) }
        // How they were written before Grafana 8.
        "1" -> m.text("value")?.let { ValueMapping.Values(mapOf(it to MappingResult(m.text("text"), m.text("color")))) }
        "2" -> ValueMapping.Range(m.opt("from").asDouble(), m.opt("to").asDouble(), MappingResult(m.text("text"), m.text("color")))
        else -> null
    }
}
