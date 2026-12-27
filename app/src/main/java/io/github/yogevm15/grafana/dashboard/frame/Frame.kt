package io.github.yogevm15.grafana.dashboard.frame

import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import org.json.JSONObject

enum class FieldType { TIME, NUMBER, STRING, BOOLEAN, /** Other frames, for nested tables and sparklines. */ FRAMES, OTHER }

/**
 * A column of data. Immutable; a changed one is a [copy].
 *
 * [values] holds Long (epoch ms) for TIME, Double for NUMBER (also infinite and NaN), String, Boolean, List<Frame> for
 * FRAMES, and JSONObject, JSONArray or simple values for OTHER. null means there's no value.
 */
class Field(
    val name: String,
    val type: FieldType,
    val values: List<Any?>,
    val labels: Map<String, String> = emptyMap(),
    val config: FieldConfig = FieldConfig(),
    /** All values it can have, in their order, when a STRING was a number for each of them ("enum" in Grafana). */
    val states: List<String>? = null,
) {
    val size: Int get() = values.size

    /** The values as numbers, with NaN where there's none. Booleans are 0 and 1. */
    val numbers: DoubleArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (values is NumberColumn) values.withNaN() else DoubleArray(values.size) { i ->
            when (val v = values[i]) {
                is Number -> v.toDouble()
                is Boolean -> if (v) 1.0 else 0.0
                else -> Double.NaN
            }
        }
    }

    /** The values of a TIME field; 0 where there's none. */
    val times: LongArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (values is TimeColumn) values.withZeros() else LongArray(values.size) { (values[it] as? Number)?.toLong() ?: 0L }
    }

    fun copy(
        name: String = this.name, type: FieldType = this.type, values: List<Any?> = this.values,
        labels: Map<String, String> = this.labels, config: FieldConfig = this.config,
    ) = Field(name, type, values, labels, config, states.takeIf { type == FieldType.STRING })

    override fun toString() = "$name:$type$labels$values"
}

/** A table of data: fields of the same length. Immutable. */
class Frame(
    val name: String? = null,
    val refId: String? = null,
    val fields: List<Field> = emptyList(),
    val meta: FrameMeta = FrameMeta(),
) {
    val rows: Int get() = fields.maxOfOrNull { it.size } ?: 0
    val time: Field? get() = fields.firstOrNull { it.type == FieldType.TIME }

    fun copy(name: String? = this.name, refId: String? = this.refId, fields: List<Field> = this.fields, meta: FrameMeta = this.meta) =
        Frame(name, refId, fields, meta)

    override fun toString() = "Frame($name, $refId, $fields)"
}

private const val EARLIER_BY = "earlierBy"

/** How many ms earlier its data is than that of the panel, when it's only there to compare with; else 0. */
val Frame.earlierBy: Long get() = meta.custom.optLong(EARLIER_BY)

internal fun Frame.earlier(by: Long): Frame {
    val custom = JSONObject().also { copy -> meta.custom.keys().forEach { copy.put(it, meta.custom.opt(it)) } }.put(EARLIER_BY, by)
    // As the page calls them, so transformations and overrides find them.
    return copy(refId = refId?.let { "$it-compare" }, meta = meta.run { FrameMeta(type, preferredVisualization, notices, executedQuery, dataSourceType, custom, topic) })
}

class FrameMeta(
    /** Such as "timeseries-multi", "table", "log-lines" or "heatmap-rows". */
    val type: String? = null,
    /** "graph", "table", "logs", "trace"… */
    val preferredVisualization: String? = null,
    val notices: List<QueryNotice> = emptyList(),
    /** The query as the data source ran it. */
    val executedQuery: String? = null,
    /** The kind of data source it came from. */
    val dataSourceType: String? = null,
    val custom: JSONObject = JSONObject(),
    /** Such as "annotations" when it isn't data to draw as series. */
    val topic: String? = null,
    /** The channel of Grafana Live where more rows of it come in. */
    val channel: String? = null,
    /** The data source it came from, for panels that ask it for more. */
    val dataSourceUid: String? = null,
)

class QueryNotice(/** info, warning or error. */ val severity: String, val text: String, val link: String? = null)
