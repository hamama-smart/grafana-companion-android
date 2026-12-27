package io.github.yogevm15.grafana.dashboard.field

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.frame.Field
import org.json.JSONObject

/** Works out one of Grafana's calculations, such as "lastNotNull", "mean", "max", "sum", "count", "range", "diff" or "p95". */
fun reduce(field: Field, calc: String): Any? =
    // TODO(field)
    field.numbers.lastOrNull { !it.isNaN() }

/** The name of a calculation as Grafana shows it, such as "Last *". */
fun calcName(calc: String): String = calc

/** One big number of a stat, a gauge, a bar gauge or a slice of a pie. */
class ReducedValue(
    val title: String,
    val value: DisplayValue,
    val field: DisplayField,
    /** The numbers and times behind it, for a sparkline. */
    val trend: DoubleArray? = null,
    val times: LongArray? = null,
    val links: List<ResolvedLink> = emptyList(),
    /** The change from first to last value, 0.1 for 10%. */
    val change: Double? = null,
    val color: Color = value.color,
)

/** What `options.reduceOptions` asks for: one value for each field, or one for each row. */
fun reduceValues(frames: List<DisplayFrame>, reduceOptions: JSONObject?): List<ReducedValue> =
    // TODO(field)
    frames.flatMap { frame ->
        frame.fields.filter { it.type == io.github.yogevm15.grafana.dashboard.frame.FieldType.NUMBER }.map {
            ReducedValue(it.name, it.display(reduce(it.field, "lastNotNull")), it, it.field.numbers, frame.time?.field?.times)
        }
    }
