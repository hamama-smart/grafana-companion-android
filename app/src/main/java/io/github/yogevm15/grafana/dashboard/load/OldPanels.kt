package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.panels.community.translateCommunity
import org.json.JSONArray
import org.json.JSONObject

// Dashboards stay in Grafana's database as they were once saved, so panels of every age turn up. Grafana's web page
// brings them up to date each time it opens a dashboard; this does the same, on a panel in the classic format.

/**
 * Replaces the type and settings of an old [panel] by today's. Returns what the panel leaves to the dashboard:
 * annotations, in the classic format, for the time regions of old graphs.
 */
internal fun renewPanel(panel: JSONObject): List<JSONObject> {
    val before = panel.text("type")
    translateCommunity(panel)
    // Now it's of another old type, whatever the server says it once was.
    if (panel.text("type") != before) panel.remove("autoMigrateFrom")
    val options = panel.child("options")
    val fields = panel.child("fieldConfig")
    fields.child("defaults")
    fields.list("overrides")
    val old = panel.text("autoMigrateFrom") ?: panel.text("type")
    var annotations = emptyList<JSONObject>()
    when (old) {
        "graph" -> annotations = renewGraph(panel)
        "singlestat", "grafana-singlestat-panel" -> renewSingleStat(panel)
        "table-old" -> renewAngularTable(panel)
        "table" -> if (panel.arr("styles") != null && options.length() == 0) renewAngularTable(panel)
        "grafana-piechart-panel" -> renewPie(panel)
        "natel-discrete-panel" -> renewDiscrete(panel)
        "grafana-worldmap-panel" -> if (options.arr("layers") == null) renewWorldmap(panel)
        "heatmap" -> if (options.length() == 0) renewAngularHeatmap(panel)
        "heatmap-new" -> {
            panel.put("type", "heatmap")
            options.opt("bucketFrame")?.let { options.put("rowsFrame", it) }
        }
        "text", "text2" -> renewText(panel)
        "dashlist" -> DASHLIST_NAMES.forEach { (before, now) -> if (!options.has(now)) panel.opt(before)?.let { options.put(now, it) } }
    }
    when (panel.text("type")) {
        "stat", "gauge", "bargauge" -> {
            renewFieldOptions(panel)
            renewPercent(panel)
        }
        "table" -> renewTable(panel)
        "xychart" -> renewXYChart(panel)
    }
    if (panel.text("type") == "gauge") renewGauge(panel)
    renewShared(panel)
    return annotations
}

/** JSON can't hold an infinite one. */
internal fun Any?.number(): Double? = asDouble()?.takeIf { !it.isInfinite() }

private val DASHLIST_NAMES = mapOf(
    "starred" to "showStarred", "recent" to "showRecentlyViewed", "search" to "showSearch", "headings" to "showHeadings",
    "limit" to "maxItems", "query" to "query", "folderId" to "folderId", "tags" to "tags",
)

/** What several panel types have in common. */
private fun renewShared(panel: JSONObject) {
    val options = panel.child("options")
    options.obj("tooltipOptions")?.let { if (!options.has("tooltip")) options.put("tooltip", it) }
    options.obj("legend")?.let {
        if (it.text("displayMode") == "hidden") it.put("displayMode", "list").put("showLegend", false)
        else if (it.has("displayMode") && !it.has("showLegend")) it.put("showLegend", true)
    }
    options.obj("tooltip")?.let { if (it.has("show") && !it.has("mode")) it.put("mode", if (it.optBoolean("show")) "single" else "none") }

    val fields = panel.child("fieldConfig")
    val defaults = fields.child("defaults")
    defaults.arr("mappings")?.let { defaults.put("mappings", renewMappings(it)) }
    // The first graphs of the current kind hid the lines of a series under the name "graph".
    defaults.obj("custom")?.obj("hideFrom")?.renewHideFrom()
    (options.arr("dataLinks") ?: defaults.arr("links"))?.takeIf { it.length() > 0 }?.let { defaults.put("links", renewLinks(it)) }
    fields.list("overrides").objects().flatMap { it.arr("properties")?.objects().orEmpty() }.forEach { p ->
        when (p.text("id")) {
            "mappings" -> p.arr("value")?.let { p.put("value", renewMappings(it)) }
            "links" -> p.arr("value")?.let { p.put("value", renewLinks(it)) }
            "custom.hideFrom" -> p.obj("value")?.renewHideFrom()
        }
    }
    panel.arr("transformations")?.objects()?.forEach { t ->
        // The statistic used to be a text for each query, now it's one of several settings.
        val stats = t.obj("options")?.obj("refIdToStat")?.takeIf { t.text("id") == "timeSeriesTable" } ?: return@forEach
        t.put("options", JSONObject().also { new -> stats.keys().forEach { new.put(it, JSONObject().put("stat", stats.opt(it))) } })
    }
}

private fun JSONObject.renewHideFrom() {
    opt("graph")?.let { put("viz", it) }
    remove("graph")
}

private val OLD_NAMES = Regex("(\\$?)(__series_name|__value_time|__field_name)")

private fun renewLinks(links: JSONArray): JSONArray = links.map { link ->
    val url = link.text("url") ?: return@map link
    // `$__series_name` is `${__series.name}` now, and without the dollar sign it was already in brackets.
    link.put("url", OLD_NAMES.replace(url) { m ->
        val name = "__" + m.groupValues[2].removePrefix("__").replace('_', '.')
        if (m.groupValues[1].isEmpty()) name else "\${$name}"
    })
}

/** Value mappings from before Grafana 8 have numbers for types, and "null" as a value. */
private fun renewMappings(mappings: JSONArray): JSONArray = mappings.map { m ->
    when (m.opt("type")?.toString()) {
        "1" -> valueMapping(m.text("value") ?: return@map null, m.text("text"), m.text("color"))
        "2" -> rangeMapping(m.opt("from"), m.opt("to"), m.text("text"), m.text("color"))
        else -> m
    }
}

internal fun valueMapping(value: String, text: String?, color: String? = null): JSONObject {
    val result = JSONObject().put("text", text).put("color", color)
    return if (value == "null") JSONObject().put("type", "special").put("options", JSONObject().put("match", "null").put("result", result))
    else JSONObject().put("type", "value").put("options", JSONObject().put(value, result))
}

private fun rangeMapping(from: Any?, to: Any?, text: String?, color: String? = null): JSONObject {
    if (from == "null" && to == "null") return valueMapping("null", text, color)
    return JSONObject().put("type", "range").put(
        "options", JSONObject().put("from", from.number()).put("to", to.number()).put("result", JSONObject().put("text", text).put("color", color)),
    )
}

/** The mappings of old single stats and table columns: texts for values or for ranges. */
internal fun angularMappings(old: JSONObject): JSONArray? {
    val type = old.opt("mappingType").number()?.toInt()
    val values = old.arr("valueMaps")?.objects().orEmpty().mapNotNull { valueMapping(it.text("value") ?: return@mapNotNull null, it.text("text")) }
    val ranges = old.arr("rangeMaps")?.objects().orEmpty().map { rangeMapping(it.opt("from"), it.opt("to"), it.text("text")) }
    return when (type) {
        1 -> values
        2 -> ranges
        else -> values + ranges
    }.takeIf { it.isNotEmpty() }?.let { JSONArray().apply { it.forEach(::put) } }
}

private fun renewGraph(panel: JSONObject): List<JSONObject> {
    val xMode = panel.obj("xaxis")?.text("mode")
    if (panel.text("type") == "graph") {
        panel.put(
            "type",
            when (xMode) {
                "series" -> if (panel.obj("legend")?.optBoolean("values") == true) "bargauge" else "barchart"
                "histogram" -> "histogram"
                else -> "timeseries"
            },
        )
    }
    val fields = panel.child("fieldConfig")
    val defaults = fields.child("defaults")
    val options = panel.child("options")
    val firstAxis = angularAxis(panel.arr("yaxes")?.optJSONObject(0))
    when (panel.text("type")) {
        "timeseries" -> return graphToTimeSeries(panel, defaults, firstAxis)
        "histogram" -> {
            options.put("combine", false).put("legend", angularLegend(null)).put("tooltip", JSONObject().put("mode", "single").put("sort", "none"))
            defaults.put("custom", JSONObject().put("stacking", graphStacking(panel)))
        }
        "barchart" -> {
            panel.transform("reduce", JSONObject().put("reducers", panel.obj("xaxis").seriesStatistics()))
            panel.transform("transpose", JSONObject())
            // The name of the statistic says nothing under a single group of bars.
            fields.list("overrides").put(override("byName", "Field", "custom.axisPlacement" to "hidden"))
            options.put("groupWidth", 1)
        }
        "bargauge" -> {
            options.put("reduceOptions", JSONObject().put("calcs", panel.obj("xaxis").seriesStatistics()).put("values", false)).put("valueMode", "color")
            options.put("legend", angularLegend(panel.obj("legend")))
            defaults.put("color", JSONObject().put("mode", "palette-classic"))
        }
    }
    if (!defaults.has("unit")) firstAxis.text("unit")?.let { defaults.put("unit", it) }
    return emptyList()
}

/** Adds a transformation, unless Grafana did so when the dashboard was saved the last time. */
private fun JSONObject.transform(id: String, options: JSONObject) {
    val steps = list("transformations")
    if (steps.objects().none { it.text("id") == id }) steps.put(JSONObject().put("id", id).put("options", options))
}

private fun JSONObject?.seriesStatistics(): JSONArray =
    this?.arr("values")?.let { v -> JSONArray().also { all -> v.strings().mapNotNull(::statistic).forEach(all::put) } } ?: JSONArray().put("sum")

private fun graphStacking(panel: JSONObject) = JSONObject()
    .put("mode", if (!panel.optBoolean("stack")) "none" else if (panel.optBoolean("percentage")) "percent" else "normal")
    .put("group", "A")

private val REGEX_ALIAS = Regex("^([/~@;%#'])(.*?)\\1([gimsuy]*)$")

private fun graphToTimeSeries(panel: JSONObject, saved: JSONObject, firstAxis: JSONObject): List<JSONObject> {
    val fields = panel.child("fieldConfig")
    val overrides = fields.list("overrides")
    val defaults = saved.copy().apply { firstAxis.keys().forEach { put(it, firstAxis.get(it)) } }
    val custom = defaults.child("custom")

    colorOverrides(panel, overrides)
    var isBand = false
    panel.arr("seriesOverrides")?.objects()?.forEach { series ->
        val alias = series.text("alias") ?: return@forEach
        val properties = seriesProperties(series, panel, firstAxis)
        if (series.has("fillBelowTo")) isBand = true
        if (properties.isNotEmpty()) overrides.put(override(if (REGEX_ALIAS.matches(alias)) "byRegexp" else "byName", alias, *properties.toTypedArray()))
    }

    val style = if (panel.optBoolean("bars")) "bars" else if (panel.optBoolean("lines", true)) "line" else "points"
    custom.put("drawStyle", style)
    if (panel.optBoolean("points")) {
        custom.put("showPoints", "always")
        panel.opt("pointradius").number()?.let { custom.put("pointSize", 2 + it * 2) }
    } else if (style != "points") {
        custom.put("showPoints", "never")
    }
    panel.opt("linewidth").number()?.let { custom.put("lineWidth", it) }
    if (panel.optBoolean("dashes")) custom.put("lineStyle", dashes(panel, null))
    val fill = panel.opt("fill").number()
    val gradient = panel.opt("fillGradient").number() ?: 0.0
    if (isBand) custom.put("fillOpacity", 35) else if (fill != null) custom.put("fillOpacity", fill * 10)
    if (gradient > 0) custom.put("gradientMode", "opacity").put("fillOpacity", gradient * 10)
    if (style == "bars") custom.put("fillOpacity", 100)
    custom.put("spanNulls", panel.text("nullPointMode") == "connected")
    if (panel.optBoolean("steppedLine")) custom.put("lineInterpolation", "stepAfter")
    if (panel.optBoolean("stack")) {
        custom.put("stacking", graphStacking(panel))
        if (panel.optBoolean("percentage") && panel.has("yaxis")) {
            defaults.remove("min")
            defaults.remove("max")
            if (defaults.opt("decimals").number() == 0.0) defaults.remove("decimals")
        }
    }
    graphThresholds(panel, defaults, custom)

    val legend = panel.obj("legend")
    if (legend?.optBoolean("hideZero") == true) overrides.put(hideInLegend("allIsZero"))
    if (legend?.optBoolean("hideEmpty") == true) overrides.put(hideInLegend("allIsNull"))
    val xAxis = panel.obj("xaxis")
    if (xAxis != null && !xAxis.optBoolean("show", true) && xAxis.text("mode") == "time") {
        overrides.put(override("byType", "time", "custom.axisPlacement" to "hidden"))
    }

    fields.put("defaults", defaults)
    val options = panel.child("options")
    options.put("legend", angularLegend(legend))
    val tooltip = panel.obj("tooltip")
    val isShared = tooltip?.optBoolean("shared") == true
    options.put(
        "tooltip",
        JSONObject().put("mode", if (isShared) "multi" else "single")
            .put("sort", mapOf(1 to "asc", 2 to "desc")[tooltip?.opt("sort").number()?.toInt()]?.takeIf { isShared } ?: "none"),
    )
    return timeRegions(panel)
}

private fun seriesProperties(series: JSONObject, panel: JSONObject, firstAxis: JSONObject): List<Pair<String, Any>> = buildList {
    var hasDashes = false
    series.keys().forEach { key ->
        val number = series.opt(key).number()
        val isOn = series.optBoolean(key)
        when (key) {
            "yaxis" -> if (number == 2.0) {
                val second = angularAxis(panel.arr("yaxes")?.optJSONObject(1))
                second.keys().forEach { if (it != "custom" && second.get(it) != firstAxis.opt(it)) add(it to second.get(it)) }
                add("custom.axisPlacement" to "right")
                val look = second.child("custom")
                look.keys().forEach { if (look.get(it).toString() != firstAxis.child("custom").opt(it)?.toString()) add("custom.$it" to look.get(it)) }
            }
            "fill" -> number?.let { add("custom.fillOpacity" to it * 10) }
            "fillBelowTo" -> series.text(key)?.let { add("custom.fillBelowTo" to it) }
            "fillGradient" -> number?.takeIf { it > 0 }?.let {
                add("custom.gradientMode" to "opacity")
                add("custom.fillOpacity" to it * 10)
            }
            "points" -> add("custom.showPoints" to if (isOn) "always" else "never")
            "bars" -> {
                add("custom.drawStyle" to if (isOn) "bars" else "line")
                if (isOn) add("custom.fillOpacity" to 100)
            }
            "lines" -> add(if (isOn) "custom.drawStyle" to "line" else "custom.lineWidth" to 0)
            "linewidth" -> number?.let { add("custom.lineWidth" to it) }
            "pointradius" -> number?.let { add("custom.pointSize" to 2 + it * 2) }
            "dashes", "dashLength", "spaceLength" -> hasDashes = true
            // A letter stands for a stack of its own.
            "stack" -> {
                val group = series.opt(key) as? String
                add("custom.stacking" to JSONObject().put("mode", if (isOn || group != null) "normal" else "none").put("group", group ?: "A"))
            }
            "color" -> series.text(key)?.let { add("color" to fixedColor(it)) }
            "transform" -> add("custom.transform" to if (series.text(key) == "negative-Y") "negative-Y" else "constant")
        }
    }
    if (hasDashes) add("custom.lineStyle" to dashes(panel, series))
}

private fun dashes(panel: JSONObject, series: JSONObject?): JSONObject {
    fun of(key: String) = series?.opt(key) ?: panel.opt(key)
    return JSONObject().put("fill", if (of("dashes") == true) "dash" else "solid")
        .put("dash", JSONArray().put(of("dashLength").number() ?: 10.0).put(of("spaceLength").number() ?: 10.0))
}

private fun graphThresholds(panel: JSONObject, defaults: JSONObject, custom: JSONObject) {
    val old = panel.arr("thresholds")?.objects().orEmpty().mapNotNull { t -> t.opt("value").number()?.let { it to t } }.sortedBy { it.first }
    if (old.isEmpty()) return
    fun JSONObject.color() = when (text("colorMode")) {
        "warning" -> "orange"
        "custom" -> text("fillColor") ?: text("lineColor") ?: "red"
        else -> "red"
    }
    val steps = mutableListOf<Pair<Double?, String>>()
    old.forEachIndexed { i, (value, threshold) ->
        when (threshold.text("op")) {
            "gt" -> steps += value to threshold.color()
            "lt" -> {
                if (steps.isEmpty()) steps += null to threshold.color()
                steps += value to (old.getOrNull(i + 1)?.second?.takeIf { it.text("op") == "lt" }?.color() ?: "transparent")
            }
        }
    }
    if (steps.isEmpty()) return
    if (steps[0].first != null) steps.add(0, null to "transparent")
    val hasArea = old.any { it.second.optBoolean("fill") }
    val hasLine = old.any { it.second.optBoolean("line") }
    custom.put("thresholdsStyle", JSONObject().put("mode", if (hasArea && hasLine) "line+area" else if (hasArea) "area" else "line"))
    defaults.put("thresholds", thresholds(steps))
}

private fun angularAxis(axis: JSONObject?): JSONObject {
    val result = JSONObject()
    if (axis == null) return result
    axis.text("format")?.let { result.put("unit", it) }
    listOf("decimals", "min", "max").forEach { key -> axis.opt(key).number()?.let { result.put(key, it) } }
    val custom = JSONObject().put("axisPlacement", if (axis.optBoolean("show", true)) "auto" else "hidden")
    axis.text("label")?.let { custom.put("axisLabel", it) }
    axis.opt("logBase").number()?.toInt()?.takeIf { it == 2 || it == 10 }?.let { custom.put("scaleDistribution", JSONObject().put("type", "log").put("log", it)) }
    return result.put("custom", custom)
}

private fun angularLegend(old: JSONObject?): JSONObject {
    val legend = JSONObject().put("displayMode", "list").put("showLegend", true).put("placement", "bottom")
    val calcs = JSONArray()
    if (old != null) {
        if (!old.optBoolean("show")) legend.put("showLegend", false) else if (old.optBoolean("alignAsTable")) legend.put("displayMode", "table")
        if (old.optBoolean("rightSide")) legend.put("placement", "right")
        if (old.optBoolean("values")) old.keys().forEach { key -> if (old.opt(key) == true && key != "values") statistic(key)?.let(calcs::put) }
        old.opt("sideWidth").number()?.takeIf { it > 0 }?.let { legend.put("width", it) }
    }
    return legend.put("calcs", calcs)
}

private fun hideInLegend(reducer: String) = JSONObject()
    .put("matcher", JSONObject().put("id", "byValue").put("options", JSONObject().put("reducer", reducer).put("op", "gte").put("value", 0)))
    .put("properties", JSONArray().put(property("custom.hideFrom", JSONObject().put("tooltip", true).put("viz", false).put("legend", true))))

private fun timeRegions(panel: JSONObject): List<JSONObject> {
    val title = panel.text("title").orEmpty()
    return panel.arr("timeRegions")?.objects().orEmpty().mapIndexedNotNull { i, region ->
        val isFilled = region.optBoolean("fill")
        if (!isFilled && !region.optBoolean("line")) return@mapIndexedNotNull null
        val color = when {
            region.text("colorMode") != "custom" -> region.text("colorMode")
            isFilled -> region.text("fillColor")
            else -> region.text("lineColor")
        }
        val times = JSONObject().put("timezone", "utc")
        listOf("fromDayOfWeek", "toDayOfWeek", "from", "to").forEach { key -> region.opt(key)?.let { times.put(key, it) } }
        JSONObject()
            .put("name", "Time region for panel $title" + if (i > 0) " $i" else "").put("enable", true).put("hide", true).put("iconColor", color)
            .put("datasource", JSONObject().put("type", "datasource").put("uid", "grafana"))
            .put("filter", JSONObject().put("exclude", false).put("ids", JSONArray().put(panel.optInt("id"))))
            .put("target", JSONObject().put("queryType", "timeRegions").put("refId", "Anno").put("timeRegion", times))
    }
}

private fun colorOverrides(panel: JSONObject, overrides: JSONArray) {
    val colors = panel.obj("aliasColors") ?: return
    colors.keys().forEach { name -> colors.text(name)?.let { overrides.put(override("byName", name, "color" to fixedColor(it))) } }
}

private fun renewSingleStat(panel: JSONObject) {
    val gauge = panel.obj("gauge")
    val hasGauge = gauge?.optBoolean("show") == true
    if (panel.text("type") !in listOf("stat", "gauge")) panel.put("type", if (hasGauge) "gauge" else "stat")
    val isGauge = panel.text("type") == "gauge"
    // Newer servers have already done this, and left the old settings where they were.
    if (panel.child("options").has("reduceOptions")) return

    val calcs = JSONArray().put(statistic(panel.text("valueName")) ?: "mean")
    val reduce = JSONObject().put("calcs", calcs).put("values", false)
    panel.text("tableColumn")?.let { reduce.put("fields", "/^${Regex.escape(it)}$/") }
    val options = JSONObject().put("reduceOptions", reduce).put("orientation", "horizontal")
    val defaults = JSONObject()
    panel.text("format")?.let { defaults.put("unit", it) }
    panel.text("nullText")?.let { defaults.put("noValue", it) }
    panel.opt("decimals").number()?.let { defaults.put("decimals", it) }
    angularThresholds(panel.text("thresholds")?.split(','), panel.arr("colors"))?.let { defaults.put("thresholds", it) }
    angularMappings(panel)?.let { defaults.put("mappings", it) }
    if (hasGauge) {
        gauge?.opt("minValue").number()?.let { defaults.put("min", it) }
        gauge?.opt("maxValue").number()?.let { defaults.put("max", it) }
    }
    if (isGauge) {
        defaults.put("color", JSONObject().put("mode", "thresholds"))
        options.put("showThresholdMarkers", gauge?.optBoolean("thresholdMarkers") == true).put("showThresholdLabels", gauge?.optBoolean("thresholdLabels") == true)
    } else {
        val sparkline = panel.obj("sparkline")?.takeIf { it.optBoolean("show") }
        val hasColor = panel.optBoolean("colorBackground") || panel.optBoolean("colorValue")
        options.put("graphMode", if (sparkline != null) "area" else "none")
        options.put("colorMode", if (panel.optBoolean("colorBackground")) "background" else if (hasColor) "value" else "none")
        if (!hasColor) sparkline?.text("lineColor")?.let { defaults.put("color", fixedColor(it)) }
        if (panel.text("valueName") == "name") options.put("textMode", "name")
    }
    panel.put("options", options)
    panel.child("fieldConfig").put("defaults", defaults)
}

/** One color more than there are [values]: the first is for everything below them. */
internal fun angularThresholds(values: List<String>?, colors: JSONArray?): JSONObject? {
    val limits = values.orEmpty().mapNotNull { it.number() }.ifEmpty { return null }
    val names = colors?.strings()?.ifEmpty { null } ?: return null
    return thresholds((listOf(null) + limits).zip(names))
}

private fun renewAngularTable(panel: JSONObject) {
    panel.put("type", "table")
    val transform = when (panel.text("transform")) {
        "timeseries_to_rows" -> "seriesToRows"
        "timeseries_to_columns" -> "seriesToColumns"
        "timeseries_aggregations" -> "reduce"
        "table" -> "merge"
        else -> null
    }
    if (transform != null) {
        val settings = JSONObject().put("reducers", JSONArray())
        if (transform == "reduce") {
            val statistics = JSONArray()
            panel.arr("columns")?.objects()?.mapNotNull { statistic(it.text("value")) }?.forEach(statistics::put)
            settings.put("reducers", statistics).put("includeTimeField", false)
        }
        panel.transform(transform, settings)
    }
    val styles = panel.arr("styles")?.objects().orEmpty()
    val defaults = JSONObject()
    styles.firstOrNull { it.text("pattern") == "/.*/" }?.let { style ->
        val custom = JSONObject()
        columnStyle(style).forEach { (id, value) ->
            when {
                id == "displayName" || id == "links" -> Unit
                id.startsWith("custom.") -> custom.put(id.removePrefix("custom."), value)
                else -> defaults.put(id, value)
            }
        }
        defaults.put("custom", custom)
    }
    val overrides = JSONArray()
    styles.forEach { style ->
        val pattern = style.text("pattern")?.takeIf { it != "/.*/" } ?: return@forEach
        val properties = columnStyle(style)
        if (properties.isNotEmpty()) overrides.put(override(if (Regex("^/.*/$").matches(pattern)) "byRegexp" else "byName", pattern, *properties.toTypedArray()))
    }
    panel.put("fieldConfig", JSONObject().put("defaults", defaults).put("overrides", overrides))
    if (panel.has("showHeader")) panel.child("options").put("showHeader", panel.optBoolean("showHeader"))
}

private fun columnStyle(style: JSONObject): List<Pair<String, Any>> = buildList {
    style.text("alias")?.let { add("displayName" to it) }
    style.text("unit")?.let { add("unit" to it) }
    style.opt("decimals").number()?.let { add("decimals" to it) }
    when (style.text("type")) {
        "date" -> add("unit" to "time: ${style.text("dateFormat") ?: "YYYY-MM-DD HH:mm:ss"}")
        "hidden" -> add("custom.hidden" to true)
        "string" -> angularMappings(style)?.let { add("mappings" to it) }
    }
    if (style.optBoolean("link")) {
        // A cell of the old table and what it's called now.
        val url = style.text("linkUrl").orEmpty()
            .replace(Regex("\\$\\{?__cell_(\\d+)(:raw)?\\}?"), "\\\${__data.fields[$1]}")
            .replace(Regex("\\$\\{?__cell(:raw)?\\}?"), "\\\${__value.raw}")
        val link = JSONObject().put("title", style.text("linkTooltip").orEmpty()).put("url", url).put("targetBlank", style.optBoolean("linkTargetBlank"))
        add("links" to JSONArray().put(link))
    }
    when (style.text("colorMode")) {
        "cell", "row" -> add("custom.cellOptions" to JSONObject().put("type", "color-background"))
        "value" -> add("custom.cellOptions" to JSONObject().put("type", "color-text"))
    }
    style.text("align")?.let { add("custom.align" to if (it == "auto") JSONObject.NULL else it) }
    val limits = style.arr("thresholds")?.let { list -> (0 until list.length()).map { list.opt(it)?.toString().orEmpty() } }
    angularThresholds(limits, style.arr("colors"))?.let { add("thresholds" to it) }
}

/** Settings of the current table that moved since its first version. */
private fun renewTable(panel: JSONObject) {
    val fields = panel.child("fieldConfig")
    val custom = fields.child("defaults").child("custom")
    custom.text("displayMode")?.let { if (!custom.has("cellOptions")) custom.put("cellOptions", cellOptions(it)) }
    custom.remove("displayMode")
    custom.obj("cellOptions")?.let { cell -> cell.remove("wrapText")?.let { if (!custom.has("wrapText")) custom.put("wrapText", it) } }
    if (custom.optBoolean("hidden")) custom.child("hideFrom").put("viz", true)

    fields.list("overrides").objects().forEach { rule ->
        rule.put("properties", (rule.arr("properties") ?: JSONArray()).let { properties ->
            JSONArray().also { new ->
                properties.objects().forEach { p ->
                    when (p.text("id")) {
                        "custom.hidden" -> new.put(property("custom.hideFrom.viz", p.opt("value")))
                        "custom.displayMode" -> new.put(property("custom.cellOptions", cellOptions(p.text("value") ?: "auto")))
                        "custom.cellOptions" -> {
                            val wrap = p.obj("value")?.remove("wrapText")
                            new.put(p)
                            if (wrap != null) new.put(property("custom.wrapText", wrap))
                        }
                        else -> new.put(p)
                    }
                }
            }
        })
    }

    val options = panel.child("options")
    val footer = options.remove("footer") as? JSONObject ?: return
    footer.opt("enablePagination")?.takeIf { it is Boolean }?.let { options.put("enablePagination", it) }
    if (!footer.optBoolean("show")) return
    val reducers = footer.arr("reducer") ?: JSONArray()
    val names = footer.arr("fields") ?: JSONArray().also { list -> footer.text("fields")?.let(list::put) }
    when {
        footer.optBoolean("countRows") && reducers.opt(0) == "count" -> custom.put("footer", JSONObject().put("reducers", JSONArray().put("countAll")))
        names.length() > 1 -> fields.list("overrides").put(
            override("byNames", JSONObject().put("mode", "include").put("names", names), "custom.footer.reducers" to reducers),
        )
        names.length() == 1 -> fields.list("overrides").put(override("byName", names.opt(0), "custom.footer.reducers" to reducers))
        else -> custom.put("footer", JSONObject().put("reducers", reducers))
    }
}

private fun cellOptions(displayMode: String): JSONObject = when (displayMode) {
    "basic" -> JSONObject().put("type", "gauge").put("mode", "basic")
    "gradient-gauge" -> JSONObject().put("type", "gauge").put("mode", "gradient")
    "lcd-gauge" -> JSONObject().put("type", "gauge").put("mode", "lcd")
    "color-background" -> JSONObject().put("type", "color-background").put("mode", "gradient")
    "color-background-solid" -> JSONObject().put("type", "color-background").put("mode", "basic")
    else -> JSONObject().put("type", displayMode)
}

private fun renewPie(panel: JSONObject) {
    panel.put("type", "piechart")
    val overrides = JSONArray()
    colorOverrides(panel, overrides)
    val defaults = JSONObject().put("decimals", panel.opt("decimals").number() ?: 0.0)
    panel.text("format")?.let { defaults.put("unit", it) }
    panel.put("fieldConfig", JSONObject().put("defaults", defaults).put("overrides", overrides))

    val old = panel.obj("legend")
    val shown = listOfNotNull("value".takeIf { old?.optBoolean("values") == true }, "percent".takeIf { old?.optBoolean("percentage") == true })
    val isOnGraph = panel.text("legendType") == "On graph"
    val options = panel.child("options")
    options.put(
        "legend",
        JSONObject().put("displayMode", "table").put("placement", if (panel.text("legendType") == "Under graph") "bottom" else "right")
            .put("showLegend", !isOnGraph && (old == null || old.optBoolean("show"))).put("calcs", JSONArray())
            .put("values", JSONArray().apply { shown.forEach(::put) }),
    )
    if (isOnGraph) options.put("displayLabels", JSONArray().put("name").apply { shown.forEach(::put) })
    panel.text("pieType")?.let { options.put("pieType", it) }
    statistic(panel.text("valueName"))?.let { options.put("reduceOptions", JSONObject().put("calcs", JSONArray().put(it))) }
}

private fun renewDiscrete(panel: JSONObject) {
    panel.put("type", "state-timeline")
    panel.child("options").put("mergeValues", true)
    val defaults = panel.child("fieldConfig").child("defaults")
    panel.text("units")?.let { defaults.put("unit", it) }
    defaults.put("custom", JSONObject().put("fillOpacity", 100).put("lineWidth", 0))

    fun pairs(list: String, key: String, value: String): Map<String, String> = panel.arr(list)?.objects().orEmpty()
        .mapNotNull { (it.text(key) ?: return@mapNotNull null) to (it.text(value) ?: return@mapNotNull null) }.toMap()
    val colors = pairs("colorMaps", "text", "color")
    val texts = pairs("valueMaps", "value", "text")
    val values = JSONObject()
    (colors.keys + texts.keys).forEach { v -> values.put(v, JSONObject().put("text", texts[v]).put("color", colors[v] ?: colors[texts[v]])) }
    val mappings = JSONArray().put(JSONObject().put("type", "value").put("options", values))
    panel.arr("rangeMaps")?.objects().orEmpty().forEach { r -> r.text("text")?.let { mappings.put(rangeMapping(r.opt("from"), r.opt("to"), it, colors[it])) } }
    defaults.put("mappings", mappings)
}

private val HEATMAP_SCHEMES = (
    "BrBG PiYG PRGn PuOr RdBu RdGy RdYlBu RdYlGn Spectral Blues Greens Greys Oranges Purples Reds Turbo Cividis Viridis Magma Inferno " +
        "Plasma Warm Cool Cubehelix BuGn BuPu GnBu OrRd PuBuGn PuBu PuRd RdPu YlGnBu YlGn YlOrBr YlOrRd Rainbow Sinebow"
    ).split(' ')

/** The map with circles from before Grafana had one itself. Circles get their size and color from the numbers, as they used to. */
private fun renewWorldmap(panel: JSONObject) {
    panel.put("type", "geomap")
    val defaults = panel.child("fieldConfig").child("defaults")
    panel.opt("decimals").number()?.takeIf { it != 0.0 }?.let { defaults.put("decimals", it) }
    angularThresholds(panel.text("thresholds")?.split(','), panel.arr("colors"))?.let { defaults.put("thresholds", it) }
    defaults.put("color", JSONObject().put("mode", "thresholds"))

    val calc = statistic(panel.text("valueName"))
    val names = when (panel.text("locationData")) {
        "countries", "countries_3letter" -> "public/gazetteer/countries.json"
        "states" -> "public/gazetteer/usa-states.json"
        else -> null
    }
    val table = panel.obj("tableQueryOptions")?.takeIf { panel.text("locationData") == "table" }
    val hash = if (table != null) table.text("geohashField").takeIf { table.text("queryType") != "coordinates" } else panel.text("esGeoPoint")
    val location = when {
        names != null -> JSONObject().put("mode", "lookup").put("gazetteer", names)
        table?.text("queryType") == "coordinates" ->
            JSONObject().put("mode", "coords").put("latitude", table.text("latitudeField")).put("longitude", table.text("longitudeField"))
        hash != null -> JSONObject().put("mode", "geohash").put("geohash", hash)
        else -> JSONObject().put("mode", "auto")
    }
    // Series are named after the places, so each becomes one row with its name.
    if (names != null && calc != null) panel.transform("reduce", JSONObject().put("reducers", JSONArray().put(calc)))
    val number = if (names != null) calc?.let(::calcName) else table?.text("metricField") ?: panel.text("esMetric")
    val style = JSONObject().put("opacity", 0.5).put("color", JSONObject().put("fixed", "dark-green").put("field", number)).put(
        "size", JSONObject().put("fixed", 5).put("field", number).put("min", panel.opt("circleMinSize").number() ?: 2).put("max", panel.opt("circleMaxSize").number() ?: 15),
    )
    val layer = JSONObject().put("type", "markers").put("name", panel.text("title")).put("location", location).put("tooltip", true)
        .put("config", JSONObject().put("showLegend", panel.optBoolean("showLegend", true)).put("style", style))
    val view = JSONObject().put("zoom", panel.opt("initialZoom").number()?.takeIf { it > 0 } ?: 1).put(
        "id",
        when (val center = panel.text("mapCenter")) {
            "North America", "Europe", "West Asia", "SE Asia" -> center.lowercase().replace(' ', '-')
            "custom", "Last GeoHash" -> "coords"
            else -> "zero"
        },
    ).put("lat", panel.opt("mapCenterLatitude").number()).put("lon", panel.opt("mapCenterLongitude").number())
    panel.put(
        "options",
        JSONObject().put("view", view).put("layers", JSONArray().put(layer)).put("basemap", JSONObject().put("type", "default"))
            .put("controls", JSONObject().put("showZoom", true).put("mouseWheelZoom", panel.optBoolean("mouseWheelZoom")))
            .put("tooltip", JSONObject().put("mode", "details")),
    )
}

private fun renewAngularHeatmap(panel: JSONObject) {
    if (!panel.has("color") && !panel.has("dataFormat") && !panel.has("yAxis")) return
    val axis = panel.obj("yAxis") ?: JSONObject()
    val calculate = panel.text("dataFormat") != "tsbuckets"
    val calculation = JSONObject()
    if (calculate) {
        fun buckets(size: String, number: String) = (panel.text(size)?.let { "size" to it } ?: panel.text(number)?.let { "count" to it })
            ?.let { (mode, value) -> JSONObject().put("mode", mode).put("value", value) }
        buckets("xBucketSize", "xBucketNumber")?.let { calculation.put("xBuckets", it) }
        buckets("yBucketSize", "yBucketNumber")?.let { calculation.put("yBuckets", it) }
        val base = axis.opt("logBase").number()?.toInt() ?: 1
        if (base > 1) {
            calculation.put(
                "yBuckets",
                JSONObject().put("mode", "count").put("value", axis.opt("splitFactor").number()?.takeIf { it > 0 }?.toInt()?.toString())
                    .put("scale", JSONObject().put("type", "log").put("log", base)),
            )
        }
    }
    val old = panel.obj("color") ?: JSONObject()
    val color = JSONObject().put("mode", "scheme").put("scale", "exponential").put("exponent", old.opt("exponent").number() ?: 0.5).put("steps", 128)
    val scheme = old.text("colorScheme").orEmpty()
    when (old.text("mode")) {
        "opacity" -> color.put("mode", "opacity").put("scale", if (old.text("colorScale") == "linear") "linear" else "exponential")
        else -> color.put("scheme", HEATMAP_SCHEMES.firstOrNull { it in scheme } ?: "Oranges")
    }
    color.put("fill", old.text("cardColor") ?: "dark-orange")
    val min = old.opt("min").number()
    val max = old.opt("max").number()
    if (min != null && max != null && min > max) color.put("min", max).put("max", min).put("reverse", true) else color.put("min", min).put("max", max)

    val cards = panel.obj("cards")
    val yAxis = JSONObject().put("axisPlacement", if (axis.optBoolean("show", true)) "left" else "hidden").put("reverse", panel.optBoolean("reverseYBuckets"))
        .put("unit", axis.text("format"))
    listOf("min" to "min", "max" to "max", "decimals" to "decimals", "width" to "axisWidth")
        .forEach { (key, now) -> axis.opt(key).number()?.let { yAxis.put(now, it) } }
    val tooltip = panel.obj("tooltip")
    val options = JSONObject()
        .put("calculate", calculate).put("calculation", calculation).put("color", color).put("yAxis", yAxis)
        .put("cellGap", cards?.opt("cardPadding").let { if (it.number() == 0.0) 1.0 else it.number() ?: 2.0 })
        .put("rowsFrame", JSONObject().put("layout", mapOf("upper" to "ge", "lower" to "le", "middle" to "unknown")[panel.text("yBucketBound")] ?: "auto"))
        .put("legend", JSONObject().put("show", panel.obj("legend")?.optBoolean("show") == true)).put("showValue", "never")
        .put(
            "tooltip",
            JSONObject().put("mode", if (tooltip?.optBoolean("show") == true) "single" else "none").put("yHistogram", tooltip?.optBoolean("showHistogram") == true),
        )
    cards?.opt("cardRound").number()?.let { options.put("cellRadius", it) }
    panel.opt("tooltipDecimals").number()?.let { options.put("cellValues", JSONObject().put("decimals", it)) }
    if (panel.optBoolean("hideZeroBuckets")) options.put("filterValues", JSONObject().put("le", 1e-9))
    panel.put("options", options).put("fieldConfig", JSONObject().put("defaults", JSONObject()).put("overrides", JSONArray()))
}

private fun renewText(panel: JSONObject) {
    panel.put("type", "text")
    val options = panel.child("options")
    if (!options.has("content")) panel.text("content")?.let { options.put("content", it).put("mode", panel.text("mode") ?: "markdown") }
    if (options.text("mode") !in listOf("html", "markdown", "code")) options.put("mode", "markdown")
}

/** The first stats and gauges kept the settings of the value among those of the panel. */
private fun renewFieldOptions(panel: JSONObject) {
    val options = panel.child("options")
    val fields = panel.child("fieldConfig")
    val defaults = fields.child("defaults")
    val value = options.remove("valueOptions") as? JSONObject
    val old = options.remove("fieldOptions") as? JSONObject
    if (value == null && old == null) {
        options.obj("reduceOptions")?.renewStatistics()
        return
    }
    val reduce = JSONObject()
    old?.arr("calcs")?.let { reduce.put("calcs", it) }
    value?.text("stat")?.let { reduce.put("calcs", JSONArray().put(it)) }
    reduce.renewStatistics()
    reduce.put("values", old?.optBoolean("values") == true)
    old?.opt("limit").number()?.let { reduce.put("limit", it) }
    if (!options.has("reduceOptions")) options.put("reduceOptions", reduce)

    fun fill(from: JSONObject?) = from?.keys()?.forEach { if (!defaults.has(it)) defaults.put(it, from.get(it)) }
    // Grafana 6.3 to 6.5 had a mere list of thresholds here, and the name of a color.
    val before = old?.obj("defaults")
    val listed = before?.arr("thresholds")?.also { before.remove("thresholds") }
    (before?.opt("color") as? String)?.let { before.put("color", fixedColor(it)) }
    fill(before)
    defaults.text("title")?.let { if (!defaults.has("displayName")) defaults.put("displayName", it) }
    if (!defaults.has("color")) defaults.put("color", JSONObject().put("mode", "thresholds"))
    value?.let { fill(JSONObject().put("unit", it.opt("unit")).put("decimals", it.opt("decimals"))) }
    fill(JSONObject().put("min", options.opt("minValue")).put("max", options.opt("maxValue")))
    (old?.arr("mappings") ?: options.arr("valueMappings"))?.let { if (!defaults.has("mappings")) defaults.put("mappings", it) }
    (listed ?: old?.arr("thresholds") ?: options.arr("thresholds"))?.let { list ->
        val steps = list.objects().mapNotNull { t -> t.text("color")?.let { t.opt("value").number() to it } }
        if (!defaults.has("thresholds")) defaults.put("thresholds", thresholds(steps.sortedBy { it.first ?: Double.NEGATIVE_INFINITY }))
    }
    (old?.arr("overrides") ?: old?.arr("override"))?.let { if (fields.list("overrides").length() == 0) fields.put("overrides", it) }
}

private fun JSONObject.renewStatistics() {
    val names = arr("calcs")?.strings() ?: return
    put("calcs", JSONArray().apply { names.forEach { put(statistic(it) ?: it) } })
}

/** Until Grafana 8, percentages went from 0 to 100 without saying so. */
private fun renewPercent(panel: JSONObject) {
    if ((majorVersion(panel) ?: 6) >= 8) return
    val defaults = panel.child("fieldConfig").child("defaults")
    val most = when (defaults.text("unit")) { "percent" -> 100; "percentunit" -> 1; else -> return }
    if (defaults.opt("min") !is Number) defaults.put("min", 0)
    if (defaults.opt("max") !is Number) defaults.put("max", most)
}

private fun majorVersion(panel: JSONObject): Int? = panel.text("pluginVersion")?.let { Regex("^\\d+").find(it)?.value?.toIntOrNull() }

/** The gauge was drawn anew in Grafana 13. One saved before keeps the plainer look it had. */
private fun renewGauge(panel: JSONObject) {
    val options = panel.child("options")
    if (options.text("shape") != null || (if (panel.text("pluginVersion") == null) 8 else majorVersion(panel) ?: 13) >= 13) return
    if (panel.child("fieldConfig").child("defaults").obj("color")?.text("mode") != "thresholds") options.put("showThresholdMarkers", false)
    options.put("sparkline", false).put("effects", JSONObject().put("gradient", false))
    listOf("sizing", "minVizHeight", "minVizWidth").forEach(options::remove)
}

/** Points used to be told apart by names of fields, now by matchers. */
private fun renewXYChart(panel: JSONObject) {
    val options = panel.child("options")
    val series = options.arr("series")?.objects().orEmpty()
    val mapping = options.text("seriesMapping")
    if (mapping == null && !options.has("dims") && series.none { it.opt("x") is String || it.opt("y") is String }) return
    val dims = options.obj("dims")
    val overrides = panel.child("fieldConfig").list("overrides")
    fun matcher(name: String?) = JSONObject().put("id", if (name == null) "byType" else "byName").put("options", name ?: "number")
    fun dimension(name: String?) = name?.let { JSONObject().put("matcher", matcher(it)) }
    val isAuto = mapping == "auto"
    val renewed = JSONArray()
    (if (isAuto) listOf(JSONObject()) else series).forEachIndexed { i, s ->
        val y = matcher(s.text("y"))
        val color = s.obj("pointColor")
        val size = s.obj("pointSize")
        fun add(target: JSONObject, id: String, value: Any?) {
            if (value != null) overrides.put(JSONObject().put("matcher", target).put("properties", JSONArray().put(property(id, value))))
        }
        if (color?.text("field") == null) add(y, "color", color?.text("fixed")?.let(::fixedColor))
        val sizeField = size?.text("field")
        if (sizeField == null) add(y, "custom.pointSize.fixed", size?.opt("fixed").number())
        else listOf("min", "max").forEach { add(matcher(sizeField), "custom.pointSize.$it", size.opt(it).number()) }
        val exclude = dims?.arr("exclude")?.takeIf { it.length() > 0 }
        val frame = s.opt("frame").number()?.toInt() ?: if (mapping == "manual") i else dims?.optInt("frame") ?: 0
        renewed.put(
            JSONObject()
                .put("frame", JSONObject().put("matcher", JSONObject().put("id", "byIndex").put("options", frame)))
                .put("x", dimension(s.text("x") ?: dims?.text("x")) ?: JSONObject().put("matcher", matcher(null)))
                .put("y", JSONObject().put("matcher", y).put("exclude", exclude?.let { JSONObject().put("id", "byNames").put("options", it) }))
                .put("color", dimension(color?.text("field"))).put("size", dimension(sizeField)),
        )
    }
    listOf("dims", "seriesMapping").forEach(options::remove)
    options.put("mapping", if (isAuto) "auto" else "manual").put("series", renewed)
}

private val STATISTICS = setOf(
    "lastNotNull", "last", "firstNotNull", "first", "min", "max", "mean", "median", "variance", "stdDev", "sum", "count", "range", "delta", "step",
    "diff", "diffperc", "logmin", "allIsZero", "allIsNull", "changeCount", "distinctCount", "allValues", "uniqueValues",
)

/** Today's name of a statistic, null when there's none. */
internal fun statistic(name: String?): String? = when (name) {
    "current" -> "lastNotNull"
    "avg" -> "mean"
    "total" -> "sum"
    else -> name?.takeIf { it in STATISTICS }
}

internal fun fixedColor(color: String) = JSONObject().put("mode", "fixed").put("fixedColor", color)

private fun property(id: String, value: Any?) = JSONObject().put("id", id).put("value", value ?: JSONObject.NULL)

internal fun override(matcher: String, options: Any?, vararg properties: Pair<String, Any>) = JSONObject()
    .put("matcher", JSONObject().put("id", matcher).put("options", options))
    .put("properties", JSONArray().also { list -> properties.forEach { (id, value) -> list.put(property(id, value)) } })

/** A null stands for minus infinity, which JSON doesn't have. */
internal fun thresholds(steps: List<Pair<Double?, String>>) = JSONObject().put("mode", "absolute")
    .put("steps", JSONArray().also { list -> steps.forEach { (value, color) -> list.put(JSONObject().put("value", value ?: JSONObject.NULL).put("color", color)) } })
