package io.github.yogevm15.grafana.dashboard.panels.matrix

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

/**
 * The options of a heatmap. Grafana leaves those from before version 9 as they were, for its web page to
 * translate, so the same has to happen here.
 */
internal fun heatOptions(options: JSONObject): JSONObject {
    val old = options.obj("__angularMigration")?.obj("originalOptions") ?: return options
    val axis = old.obj("yAxis")
    val color = old.obj("color")
    val new = JSONObject()
    if (old.text("dataFormat") != "tsbuckets") {
        new.put("calculate", true)
        fun buckets(size: String, count: String) = old.text(size)?.let { JSONObject().put("mode", "size").put("value", it) }
            ?: old.text(count)?.let { JSONObject().put("mode", "count").put("value", it) } ?: JSONObject()
        val base = axis?.opt("logBase").asDouble() ?: 1.0
        val rows = if (base > 1) JSONObject().put("mode", "count").put("value", axis?.text("splitFactor")).put("scale", JSONObject().put("type", "log").put("log", base))
        else buckets("yBucketSize", "yBucketNumber")
        new.put("calculation", JSONObject().put("xBuckets", buckets("xBucketSize", "xBucketNumber")).put("yBuckets", rows))
    }
    val colors = JSONObject().put("steps", 128)
    if (color?.text("mode") == "opacity") colors.put("mode", "opacity").put("fill", color.text("cardColor")).put("scale", color.text("colorScale")).put("exponent", color.opt("exponent"))
    // Such as "interpolateOranges".
    else colors.put("mode", "scheme").put("scheme", color?.text("colorScheme")?.removePrefix("interpolate"))
    val from = color?.opt("min").asDouble()
    val to = color?.opt("max").asDouble()
    val isTurned = from != null && to != null && from > to
    new.put("color", colors.put("min", if (isTurned) to else from).put("max", if (isTurned) from else to).put("reverse", isTurned))
    new.put("cellGap", old.obj("cards")?.opt("cardPadding").asDouble()?.takeIf { it > 0 } ?: 1.0)
    new.put(
        "yAxis",
        JSONObject().put("axisPlacement", if (axis?.optBoolean("show", true) == false) "hidden" else "left").put("reverse", old.optBoolean("reverseYBuckets"))
            .put("min", axis?.opt("min").asDouble()).put("max", axis?.opt("max").asDouble()).put("unit", axis?.text("format")).put("decimals", axis?.opt("decimals").asDouble()),
    )
    new.put("cellValues", JSONObject().put("decimals", old.opt("tooltipDecimals").asDouble()))
    // The words changed their meaning with the new panel.
    new.put("rowsFrame", JSONObject().put("layout", when (old.text("yBucketBound")) { "upper" -> "ge"; "lower" -> "le"; "middle" -> "unknown"; else -> "auto" }))
    new.put("legend", JSONObject().put("show", old.obj("legend")?.optBoolean("show") == true))
    val tooltip = old.obj("tooltip")
    new.put("tooltip", JSONObject().put("mode", if (tooltip?.optBoolean("show") == false) "none" else "single").put("yHistogram", tooltip?.optBoolean("showHistogram") == true))
    new.put("showValue", "never")
    return new
}
