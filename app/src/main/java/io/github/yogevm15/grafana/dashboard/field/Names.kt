package io.github.yogevm15.grafana.dashboard.field

import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.earlierBy
import io.github.yogevm15.grafana.dashboard.model.FieldConfig

/** What data sources call the values of a time series when they have no better name. */
private const val VALUE = "Value"

/** What Grafana adds to the names of series of an earlier time. Overrides go by it, so it isn't translated. */
internal const val COMPARISON = " (comparison)"

/** The name of a field as Grafana shows it: what sets it apart from the [all] others. Also what transformations and overrides go by. */
fun fieldName(field: Field, frame: Frame?, all: List<Frame> = emptyList()): String = FieldNames(all).of(field, frame)

/** The name of a frame as Grafana shows it. [index] is its place among the frames, if that matters. */
fun frameName(frame: Frame, index: Int? = null): String = frameName(frame, index) { it.config }

/** [configOf] gives the settings as they are by now. */
internal fun frameName(frame: Frame, index: Int?, configOf: (Field) -> FieldConfig): String {
    if (!frame.name.isNullOrEmpty()) return frame.name
    val names = FieldNames(emptyList())
    val values = frame.fields.filter { it.type != FieldType.TIME }
    return when {
        values.size == 1 -> names.of(values[0], frame, configOf(values[0]))
        index == null && values.isNotEmpty() -> values.joinToString(", ") { names.of(it, frame, configOf(it)) }
        frame.refId != null -> "Series (${frame.refId})"
        else -> if (index == null) "Series" else "Series ($index)"
    }
}

/** Names many fields of the same [frames], and looks only once at what all of them have in common. */
internal class FieldNames(val frames: List<Frame>) {
    private val framesDiffer by lazy(LazyThreadSafetyMode.PUBLICATION) { (1 until frames.size).any { frames[it].name != frames[it - 1].name } }

    /** The name of the label when all fields have just that one. */
    private val onlyLabel by lazy(LazyThreadSafetyMode.PUBLICATION) { onlyLabel(frames) }

    fun of(field: Field, frame: Frame?, config: FieldConfig = field.config): String =
        nameOf(field, frame, config).let { if (frame != null && frame.earlierBy > 0 && field.type != FieldType.TIME) it + COMPARISON else it }

    private fun nameOf(field: Field, frame: Frame?, config: FieldConfig): String {
        config.displayName?.takeIf { it.isNotEmpty() }?.let { return it }
        if (frame != null) config.displayNameFromDS?.takeIf { it.isNotEmpty() }?.let { return it }
        if (field.type == FieldType.TIME && field.labels.isEmpty()) return field.name

        val parts = ArrayList<String>(3)
        var hasFrame = false
        if (framesDiffer && !frame?.name.isNullOrEmpty()) {
            parts += frame.name
            hasFrame = true
        }
        if (field.name.isNotEmpty() && field.name != VALUE) parts += field.name
        var hasLabels = false
        if (field.labels.isNotEmpty() && frame != null) {
            val label = if (frames.isEmpty()) onlyLabel(listOf(frame)) else onlyLabel
            val text = if (label == null) labelText(field.labels) else field.labels[label].orEmpty()
            if (text.isNotEmpty()) {
                parts += text
                hasLabels = true
            }
        }
        if (!hasFrame && !hasLabels && field.name == VALUE && !frame?.name.isNullOrEmpty()) parts += frame.name
        val name = when {
            parts.isNotEmpty() -> parts.joinToString(" ")
            field.name.isNotEmpty() -> field.name
            else -> VALUE
        }
        return if (name == field.name) numbered(field, frame) else name
    }

    private fun onlyLabel(frames: List<Frame>): String? {
        var only: String? = null
        for (frame in frames) for (field in frame.fields) for (label in field.labels.keys) {
            if (only == null) only = label else if (only != label) return null
        }
        return only
    }

    /** "Value 1" and "Value 2" when a frame has the same name twice. */
    private fun numbered(field: Field, frame: Frame?): String {
        var others = 0
        var isPast = false
        for (other in frame?.fields.orEmpty()) {
            if (other === field) {
                isPast = true
                if (others > 0) return "${field.name} ${others + 1}"
            } else if (other.name == field.name) {
                others++
                if (isPast) break
            }
        }
        return if (others > 0) "${field.name} $others" else field.name
    }
}

/** `{a="1", b="2"}` */
internal fun labelText(labels: Map<String, String>, withBraces: Boolean = true): String {
    if (labels.isEmpty()) return ""
    val text = labels.entries.sortedBy { it.key }.joinToString(", ") { "${it.key}=\"${it.value}\"" }
    return if (withBraces) "{$text}" else text
}
