package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.dashboard.field.fieldName
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.geo.Gazetteer
import io.github.yogevm15.grafana.dashboard.model.Transformation
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.time.ZoneId
import java.util.BitSet
import java.util.IdentityHashMap
import org.json.JSONArray
import org.json.JSONObject

class TransformEnv(
    val interpolator: Interpolator = Interpolator.None, val zone: ZoneId = ZoneId.systemDefault(), val from: Long = 0, val to: Long = 0,
    /** Those that [gazetteersFor] asks for, by path. */
    val gazetteers: Map<String, Gazetteer> = emptyMap(),
)

/** A transformation this app doesn't have. */
class UnsupportedTransformation(val id: String) : Exception("The transformation \"$id\" isn't available here.")

/** Runs the panel's transformations one after another. */
fun applyTransformations(frames: List<Frame>, transformations: List<Transformation>, env: TransformEnv): List<Frame> {
    val run = TransformRun(env)
    return transformations.fold(frames) { data, transformation -> run.apply(transformation, data) }
}

/** The same, but skips what isn't available or fails on this data. Those ids come with the result. */
fun applyTransformationsSafely(
    frames: List<Frame>, transformations: List<Transformation>, env: TransformEnv,
): Pair<List<Frame>, List<String>> {
    val run = TransformRun(env)
    val skipped = LinkedHashSet<String>()
    var data = frames
    for (transformation in transformations) {
        try {
            data = run.apply(transformation, data)
        } catch (_: Exception) {
            skipped += transformation.id
        }
    }
    return data to skipped.toList()
}

/** More cells than this don't fit into a phone's memory. */
private const val MAX_CELLS = 10_000_000L

internal fun checkSize(rows: Long, columns: Int) =
    require(rows * columns <= MAX_CELLS) { "The result would have $rows rows and $columns columns." }

/** What transformations need to know about the ones before them. */
internal class TransformRun(val env: TransformEnv) {
    private class Name(val text: String, val isAmongMany: Boolean)

    private val names = IdentityHashMap<Field, Name>()
    private val gaps = IdentityHashMap<Field, BitSet>()

    /**
     * The display name. It stays the same while a field is passed on, as in Grafana, also when the
     * fields that made it longer are gone: after "Value 1" is removed, "Value 2" keeps its name.
     */
    fun name(field: Field, frame: Frame?, all: List<Frame> = emptyList()): String {
        val isAmongMany = all.size > 1
        names[field]?.let { if (it.isAmongMany == isAmongMany) return it.text }
        val text = fieldName(field, frame, if (all.isEmpty() && frame != null) listOf(frame) else all)
        names[field] = Name(text, isAmongMany)
        return text
    }

    fun forgetName(field: Field) {
        names.remove(field)
    }

    /** Says that this field is [old] with something changed that isn't its name. */
    fun Field.keepName(old: Field): Field = also { new -> names[old]?.let { names[new] = it } }

    /** Whether a value is only missing because the field was joined with others that have more rows. */
    fun isGap(field: Field, row: Int): Boolean = gaps[field]?.get(row) == true

    fun markGaps(field: Field, rows: BitSet) {
        gaps[field] = rows
    }

    /** Says that this field has the very rows of [old]. */
    fun Field.keepGaps(old: Field): Field = also { new -> gaps[old]?.let { gaps[new] = it } }

    fun apply(transformation: Transformation, data: List<Frame>): List<Frame> {
        if (transformation.isDisabled || transformation.topic != null && transformation.topic != "series") return data
        val options = fillIn(transformation.options) as JSONObject
        val matcher = transformation.filter?.takeIf { it.options != null && it.options != "" }
            ?: return transform(transformation.id, data, options)
        val isMine = frameMatch(matcher.id, fillIn(matcher.options))
        val others = data.filterNot(isMine)
        val result = transform(transformation.id, data.filter(isMine), options)
        if (others.isEmpty()) return result
        // They go back to where they were, as well as Grafana does it.
        val place = data.indices.firstOrNull { it > 0 && !isMine(data[it]) } ?: 0
        return result.take(place) + others + result.drop(place)
    }

    /** Variables may also be in the names of properties, as in `renameByName`. */
    private fun fillIn(json: Any?): Any? = when {
        env.interpolator === Interpolator.None -> json
        json is String -> env.interpolator.replace(json)
        json is JSONObject -> JSONObject().also { copy ->
            json.keys().forEach { copy.put(env.interpolator.replace(it), fillIn(json.get(it))) }
        }
        json is JSONArray -> JSONArray().also { copy -> repeat(json.length()) { copy.put(fillIn(json.get(it))) } }
        else -> json
    }

    private fun transform(id: String, data: List<Frame>, options: JSONObject): List<Frame> = when (id) {
        "noop" -> data
        "organize" -> organize(data, options)
        "order" -> order(data, options)
        "rename" -> rename(data, options)
        "renameByRegex" -> renameByRegex(data, options)
        "filterFieldsByName" -> filterFieldsByName(data, options)
        "filterFields" -> filterFields(data, options)
        "filterFrames" -> filterFrames(data, options)
        "filterByRefId" -> filterByRefId(data, options)
        "filterByValue" -> filterByValue(data, options)
        "sortBy" -> sortBy(data, options)
        "limit" -> limit(data, options)
        "merge" -> merge(data)
        "joinByField", "seriesToColumns" -> joinByField(data, options)
        "joinByLabels" -> joinByLabels(data, options)
        "ensureColumns" -> ensureColumns(data)
        "concatenate" -> concatenate(data, options)
        "seriesToRows" -> seriesToRows(data)
        "calculateField" -> calculateField(data, options)
        "regression" -> regression(data, options)
        "smoothing" -> smoothing(data, options)
        "reduce" -> reduceFrames(data, options)
        "groupBy" -> groupBy(data, options)
        "groupToNestedTable" -> groupToNestedTable(data, options)
        "groupingToMatrix" -> groupingToMatrix(data, options)
        "partitionByValues" -> partitionByValues(data, options)
        "timeSeriesTable" -> timeSeriesTable(data, options)
        "labelsToFields" -> labelsToFields(data, options)
        "prepareTimeSeries" -> prepareTimeSeries(data, options)
        "transpose" -> transpose(data, options)
        "convertFieldType" -> convertFieldType(data, options)
        "convertFrameType" -> convertFrameType(data, options)
        "formatTime" -> formatTime(data, options)
        "formatString" -> formatString(data, options)
        "extractFields" -> extractFields(data, options)
        "configFromData" -> configFromData(data, options)
        "rowsToFields" -> rowsToFields(data, options)
        "histogram" -> listOfNotNull(buildHistogram(data, options))
        "heatmap" -> listOf(calculateHeatmap(data, options)) + if (options.optBoolean("keepOriginalData")) data else emptyList()
        "fieldLookup" -> fieldLookup(data, options)
        "spatial" -> spatial(data, options)
        else -> throw UnsupportedTransformation(id)
    }
}
