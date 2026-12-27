package io.github.yogevm15.grafana.dashboard.panels.community

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.load.angularMappings
import io.github.yogevm15.grafana.dashboard.load.angularThresholds
import io.github.yogevm15.grafana.dashboard.load.child
import io.github.yogevm15.grafana.dashboard.load.fixedColor
import io.github.yogevm15.grafana.dashboard.load.list
import io.github.yogevm15.grafana.dashboard.load.number
import io.github.yogevm15.grafana.dashboard.load.override
import io.github.yogevm15.grafana.dashboard.load.statistic
import io.github.yogevm15.grafana.dashboard.load.thresholds
import io.github.yogevm15.grafana.dashboard.load.valueMapping
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONArray
import org.json.JSONObject

// Panels of other people's plugins, in the classic format. Those that show the same as one of Grafana's own become one here, and the
// rest get the settings their plugin gives them today. What can't be shown right keeps its type, and so leads to Grafana's own page.

internal const val POLYSTAT = "grafana-polystat-panel"
internal const val STATUS = "vonage-status-panel"
internal const val BUSINESS_TEXT = "marcusolsson-dynamictext-panel"
internal const val DIAGRAM = "jdbranham-diagram-panel"
internal const val BUBBLES = "digrich-bubblechart-panel"

/** Changes the type and settings of [panel] when it's one this knows. */
internal fun translateCommunity(panel: JSONObject) {
    when (panel.text("type")) {
        POLYSTAT -> renewPolystat(panel)
        STATUS -> renewStatus(panel)
        BUBBLES -> renewBubbles(panel)
        BUSINESS_TEXT -> if (TextWriter.needsScript(panel.child("options"))) panel.put("type", "$BUSINESS_TEXT + JavaScript")
        DIAGRAM -> diagram(panel)
        "briangann-gauge-panel" -> gauge(panel)
        "briangann-datatable-panel" -> dataTable(panel)
        "volkovlabs-table-panel" -> businessTable(panel)
        "flant-statusmap-panel" -> statusMap(panel)
        "michaeldmoore-multistat-panel" -> multiStat(panel)
        "michaeldmoore-scatter-panel" -> scatter(panel)
        "farski-blendstat-panel" -> blendStat(panel)
        "blackmirror1-singlestat-math-panel" -> if (panel.text("math") == null) panel.put("type", "singlestat")
        "snuids-trafficlights-panel" -> trafficLights(panel)
        "heywesty-trafficlight-panel" -> trafficLight(panel)
        "orchestracities-iconstat-panel" -> panel.put("type", "stat")
        "grafana-worldmap-panel" -> worldMap(panel)
        "yesoreyeram-boomtable-panel" ->
            panel.moveIn("patterns", "defaultPattern", "default_title_for_rows", "hide_headers", "hide_first_column")
        "grafana-clock-panel" -> panel.moveIn(
            "mode", "clockType", "timezone", "bgColor", "countdownSettings", "countupSettings", "dateSettings", "timeSettings", "timezoneSettings", "descriptionSettings",
        )
        "ryantxu-annolist-panel" -> {
            panel.put("type", "annolist")
            panel.moveIn("limit", "tags", "onlyFromThisDashboard", "onlyInTimeRange", "showTags", "showUser", "showTime", "navigateToPanel", "navigateBefore", "navigateAfter")
        }
    }
}

/** Settings that stood next to the title of the panel, unless there are newer ones. */
private fun JSONObject.moveIn(vararg names: String) {
    val options = child("options")
    for (name in names) if (!options.has(name)) opt(name)?.takeIf { it != JSONObject.NULL }?.let { options.put(name, it) }
}

private fun calcs(name: String?) = JSONObject().put("calcs", JSONArray().put(name ?: "lastNotNull")).put("values", false)

private fun JSONObject.defaults() = child("fieldConfig").child("defaults")

private fun JSONObject.add(transformation: String, options: JSONObject) { list("transformations").put(JSONObject().put("id", transformation).put("options", options)) }

/** The value and range mappings of a panel from the time of Angular, unless it has newer ones. */
private fun mappings(panel: JSONObject) {
    if (!panel.defaults().has("mappings")) angularMappings(JSONObject().put("valueMaps", panel.arr("valueMaps")).put("rangeMaps", panel.arr("rangeMaps")))?.let { panel.defaults().put("mappings", it) }
}

/** The settings the first polystats had, by the names they have now. */
private val POLYSTAT_NAMES = mapOf(
    "columnAutoSize" to "autoSizeColumns", "columns" to "layoutNumColumns", "rowAutoSize" to "autoSizeRows", "rows" to "layoutNumRows",
    "defaultClickThrough" to "globalClickthrough", "displayLimit" to "layoutDisplayLimit", "ellipseCharacters" to "ellipseCharacters",
    "ellipseEnabled" to "ellipseEnabled", "fontAutoColor" to "globalTextFontAutoColorEnabled", "fontAutoScale" to "globalAutoScaleFonts",
    "fontSize" to "globalLabelFontSize", "globalDecimals" to "globalDecimals", "globalDisplayMode" to "globalDisplayMode",
    "globalDisplayTextTriggeredEmpty" to "globalDisplayTextTriggeredEmpty", "globalOperatorName" to "globalOperator", "globalThresholds" to "globalThresholdsConfig",
    "globalUnitFormat" to "globalUnitFormat", "gradientEnabled" to "globalGradientsEnabled", "hexagonSortByDirection" to "sortByDirection",
    "hexagonSortByField" to "sortByField", "polygonBorderColor" to "globalPolygonBorderColor", "polygonBorderSize" to "globalPolygonBorderSize",
    "polygonGlobalFillColor" to "globalFillColor", "radius" to "globalPolygonSize", "radiusAutoSize" to "autoSizePolygons", "regexPattern" to "globalRegexPattern",
    "shape" to "globalShape", "tooltipDisplayMode" to "tooltipDisplayMode", "tooltipDisplayTextTriggeredEmpty" to "tooltipDisplayTextTriggeredEmpty",
    "tooltipEnabled" to "globalTooltipsEnabled", "tooltipPrimarySortDirection" to "tooltipPrimarySortDirection", "tooltipPrimarySortField" to "tooltipPrimarySortByField",
    "tooltipSecondarySortDirection" to "tooltipSecondarySortDirection", "tooltipSecondarySortField" to "tooltipSecondarySortByField",
    "tooltipTimestampEnabled" to "globalTooltipsShowTimestampEnabled", "valueEnabled" to "globalShowValueEnabled",
)

private fun renewPolystat(panel: JSONObject) {
    val old = panel.obj("polystat") ?: return
    val options = JSONObject()
    for ((before, now) in POLYSTAT_NAMES) old.opt(before)?.takeIf { it != JSONObject.NULL && it != "" }?.let { options.put(now, it) }
    // Letters were black on every color, and lines around each shape drawn in full black. Both are left to the app.
    options.remove("globalTextFontAutoColorEnabled")
    if (options.text("globalPolygonBorderColor") == "black") options.remove("globalPolygonBorderColor")
    val composites = JSONArray()
    panel.arr("savedComposites")?.objects()?.forEach { c ->
        val metrics = JSONArray()
        c.arr("members")?.objects()?.mapNotNull { it.text("seriesName") }?.forEach { metrics.put(JSONObject().put("seriesMatch", it)) }
        composites.put(
            c.put("name", c.text("compositeName")).put("displayMode", if (c.text("animateMode") == "triggered") "triggered" else "all")
                .put("showComposite", c.optBoolean("enabled", true)).put("showMembers", !c.optBoolean("hideMembers", true)).put("metrics", metrics),
        )
    }
    options.put("compositeConfig", JSONObject().put("enabled", true).put("animationSpeed", old.opt("animationSpeed")).put("composites", composites))
    options.put("overrideConfig", JSONObject().put("overrides", panel.arr("savedOverrides") ?: JSONArray()))
    panel.put("options", options)
    mappings(panel)
}

private fun renewBubbles(panel: JSONObject) {
    val scheme = panel.text("colorScheme") ?: return
    val colors = JSONObject().put("colorScheme", scheme)
    listOf("groupDepthColors", "thresholds", "thresholdColors", "gradientThresholds", "gradientColors").forEach { key -> panel.opt(key)?.let { colors.put(key, it) } }
    panel.put(
        "options",
        JSONObject().put("stat", panel.text("valueName") ?: "current").put("unit", panel.text("format") ?: "short").put("decimals", panel.opt("decimal"))
            .put("groupSeparator", panel.text("groupSeperator") ?: ",").put("colorSchemeParams", colors)
            .put("displayLabels", JSONArray().apply { if (panel.optBoolean("displayLabel")) put("name") }),
    )
}

private fun diagram(panel: JSONObject) {
    if (panel.child("options").text("content") == null && panel.text("content") != null) {
        panel.moveIn("content", "mode", "valueName", "composites", "metricCharacterReplacements")
        panel.child("options").put("useBackground", true)
        val defaults = panel.defaults()
        panel.text("format")?.let { defaults.put("unit", it) }
        panel.opt("decimals").number()?.let { defaults.put("decimals", it.toInt()) }
        angularThresholds(panel.text("thresholds")?.split(','), panel.arr("colors"))?.let { defaults.put("thresholds", it) }
    }
    val options = panel.child("options")
    // The name of the kind stands in front, also when variables bring the rest.
    if (options.text("mode") == "url" || !isFlowchart(options.text("content") ?: "graph LR")) panel.put("type", "$DIAGRAM + Mermaid")
}

private val STATUS_CALCS = mapOf("Last" to "last", "First" to "first", "Max" to "max", "Min" to "min", "Sum" to "sum", "Avg" to "mean", "Delta" to "delta")

/** The settings of each series used to be those of its query. */
private fun renewStatus(panel: JSONObject) {
    if (!panel.has("clusterName") && !panel.has("colorMode")) return
    val options = JSONObject()
    listOf("clusterName", "maxAlertNumber", "colorMode", "colors", "isGrayOnNoData", "isIgnoreOKColors", "isHideAlertsOnDisable").forEach { key -> panel.opt(key)?.let { options.put(key, it) } }
    panel.arr("links")?.objects()?.firstOrNull()?.text("url")?.let { options.put("clusterUrl", it) }
    val overrides = panel.child("fieldConfig").list("overrides")
    for (target in panel.arr("targets")?.objects().orEmpty()) {
        val refId = target.text("refId") ?: continue
        val properties = buildList<Pair<String, Any>> {
            target.text("aggregation")?.let { add("custom.aggregation" to (STATUS_CALCS[it] ?: it)) }
            if (target.has("crit") || target.has("warn") || target.has("valueHandler")) {
                add("custom.thresholds" to JSONObject().put("valueHandler", target.text("valueHandler") ?: "Number Threshold").put("crit", target.opt("crit")).put("warn", target.opt("warn")))
            }
            listOf("displayType", "displayAliasType", "displayValueWithAlias", "valueDisplayRegex", "disabledValue").forEach { key -> target.text(key)?.let { add("custom.$key" to it) } }
            panel.text("fontFormat")?.let { add("custom.fontFormat" to it) }
            target.opt("decimals").number()?.let { add("decimals" to it.toInt()) }
            target.text("units")?.takeIf { it != "none" }?.let { add("unit" to it) }
            target.text("alias")?.takeIf { '$' !in it && "{{" !in it }?.let { add("displayName" to it) }
        }
        overrides.put(override("byFrameRefID", refId, *properties.toTypedArray()))
    }
    panel.put("options", options)
}

private fun gauge(panel: JSONObject) {
    val old = panel.obj("gauge")
    val options = panel.child("options")
    val calc = statistic(if (old != null) panel.text("operatorName") else options.text("operatorName") ?: "mean")
    // The name of the series, or a time, isn't something on a scale.
    if (calc == null) return
    val defaults = panel.defaults()
    val settings = old ?: options
    defaults.put("min", settings.opt("minValue").number() ?: 0.0).put("max", settings.opt("maxValue").number() ?: 100.0)
    val band = settings.optBoolean(if (old != null) "showThresholdOnGauge" else "showThresholdBandOnGauge")
    if (old != null) {
        panel.text("format")?.let { defaults.put("unit", it) }
        panel.opt("decimals").number()?.let { defaults.put("decimals", it.toInt()) }
        angularThresholds(panel.text("thresholds")?.split(','), panel.arr("colors"))?.let { defaults.put("thresholds", it) }
        mappings(panel)
    }
    val usesThresholds = band || listOf("showThresholdColorOnBackground", "showThresholdColorOnValue", "showThresholdStateOnBackground", "showThresholdStateOnValue", "showThresholdStateOnTitle").any(settings::optBoolean)
    if (!usesThresholds) defaults.put("color", fixedColor("blue")) else if (!defaults.has("color")) defaults.put("color", JSONObject().put("mode", "thresholds"))
    panel.put("type", "gauge").put("options", JSONObject().put("reduceOptions", calcs(calc)).put("showThresholdMarkers", band).put("showThresholdLabels", false).put("orientation", "auto"))
}

private fun dataTable(panel: JSONObject) {
    val options = panel.child("options")
    if (panel.has("styles") || panel.has("columnAliases")) {
        // Nearly the settings of Grafana's own old table, apart from the names.
        val styles = panel.list("styles")
        panel.arr("columnAliases")?.objects()?.forEach { a ->
            val name = a.text("name") ?: return@forEach
            val style = styles.objects().firstOrNull { it.text("pattern") == name } ?: JSONObject().put("pattern", name).also(styles::put)
            if (!style.has("alias")) style.put("alias", a.text("alias"))
        }
        panel.put("type", "table-old")
        return
    }
    when (options.text("transformation")) {
        "timeseries-to-columns" -> panel.add("seriesToColumns", JSONObject())
        "timeseries-to-rows" -> panel.add("seriesToRows", JSONObject())
        "timeseries-aggregations" -> {
            val reducers = JSONArray()
            options.arr("transformationAggregations")?.strings()?.mapNotNull(::statistic)?.forEach(reducers::put)
            panel.add("reduce", JSONObject().put("reducers", reducers))
        }
        // It takes apart what is written in a field, whichever that is.
        "json-data" -> return
    }
    val overrides = panel.child("fieldConfig").list("overrides")
    for (a in options.arr("columnAliases")?.objects().orEmpty()) overrides.put(override("byName", a.text("name"), "displayName" to a.text("alias").orEmpty()))
    for (a in options.arr("columnWidthHints")?.objects().orEmpty()) {
        a.text("width")?.removeSuffix("px")?.toDoubleOrNull()?.let { overrides.put(override("byName", a.text("name"), "custom.width" to it)) }
    }
    for (style in options.arr("columnStylesConfig")?.objects().orEmpty()) {
        if (!style.optBoolean("enabled", true)) continue
        val name = style.text("nameOrRegex") ?: continue
        val properties = buildList<Pair<String, Any>> {
            style.text("align")?.takeIf { it != "default" }?.let { add("custom.align" to it) }
            when (style.text("activeStyle")) {
                "hidden" -> add("custom.hidden" to true)
                "date" -> add("unit" to "time: ${style.obj("dateStyle")?.text("dateFormat") ?: "YYYY-MM-DD HH:mm:ss"}")
                "string" -> style.obj("stringStyle")?.text("clickThrough")?.let { add("links" to JSONArray().put(JSONObject().put("title", "").put("url", cells(it)))) }
                "metric" -> style.obj("metricStyle")?.let { metric ->
                    metric.text("unitFormat")?.let { add("unit" to it) }
                    metric.opt("decimals").number()?.let { add("decimals" to it.toInt()) }
                    val steps = metric.arr("thresholds")?.objects().orEmpty().mapNotNull { t -> t.opt("value").number()?.let { it to (t.text("color") ?: "green") } }.sortedBy { it.first }
                    if (steps.isNotEmpty()) add("thresholds" to thresholds(listOf(null to steps.first().second) + steps))
                    when (metric.text("colorMode")) {
                        "cell", "row", "row-column" -> JSONObject().put("type", "color-background").put("mode", "basic").put("applyToRow", metric.text("colorMode") != "cell")
                        "value" -> JSONObject().put("type", "color-text")
                        else -> null
                    }?.let { add("custom.cellOptions" to it) }
                }
            }
        }
        if (properties.isNotEmpty()) overrides.put(override(if (Regex("^/.*/$").matches(name)) "byRegexp" else "byName", name, *properties.toTypedArray()))
    }
    if (options.optBoolean("alignNumbersToRightEnabled")) overrides.put(override("byType", "number", "custom.align" to "right"))
    panel.put("type", "table").put("options", JSONObject().put("showHeader", true))
}

/** The cells of a row by number, as links of a table write them. */
private fun cells(url: String) = url.replace(Regex("\\$\\{?__cell_(\\d+)(:raw)?\\}?"), "\\\${__data.fields[$1]}").replace(Regex("\\$\\{?__cell(:raw)?\\}?"), "\\\${__value.raw}")

private fun businessTable(panel: JSONObject) {
    val tables = panel.child("options").arr("tables")?.objects().orEmpty()
    val table = tables.singleOrNull() ?: return
    val items = table.arr("items")?.objects().orEmpty().filter { it.optBoolean("enabled", true) }
    val sources = items.mapNotNull { it.obj("field")?.opt("source")?.toString() }.distinct()
    // Columns of several queries belong together by their place, which Grafana's own table has no way to say.
    if (items.isEmpty() || sources.size > 1 || items.any { it.optBoolean("group") || it.text("type") == "nestedObjects" }) return
    if (sources.single().any { !it.isDigit() }) panel.add("filterByRefId", JSONObject().put("include", sources.single()))
    val names = items.mapNotNull { it.obj("field")?.text("name") }
    val order = JSONObject()
    names.forEachIndexed { i, name -> order.put(name, i) }
    panel.add("filterFieldsByName", JSONObject().put("include", JSONObject().put("names", JSONArray(names))))
    panel.add("organize", JSONObject().put("indexByName", order))
    val overrides = panel.child("fieldConfig").list("overrides")
    for (item in items) {
        val properties = buildList<Pair<String, Any>> {
            item.text("label")?.let { add("displayName" to it) }
            when (item.text("type")) {
                "coloredText" -> add("custom.cellOptions" to JSONObject().put("type", "color-text"))
                "coloredBackground" -> add("custom.cellOptions" to JSONObject().put("type", "color-background").put("mode", "basic").put("applyToRow", item.obj("appearance")?.obj("background")?.optBoolean("applyToRow") == true))
                "gauge" -> add("custom.cellOptions" to JSONObject().put("type", "gauge").put("mode", item.obj("gauge")?.text("mode") ?: "basic"))
                "json" -> add("custom.cellOptions" to JSONObject().put("type", "json-view"))
                "image" -> add("custom.cellOptions" to JSONObject().put("type", "image"))
            }
            item.obj("appearance")?.let { look ->
                look.text("alignment")?.let { add("custom.align" to if (it == "start") "left" else if (it == "end") "right" else it) }
                look.obj("width")?.takeIf { !it.optBoolean("auto", true) }?.opt("value").number()?.let { add("custom.width" to it) }
            }
            item.arr("footer")?.takeIf { it.length() > 0 }?.let { add("custom.footer.reducers" to it) }
            if (item.obj("filter")?.optBoolean("enabled") == true) add("custom.filterable" to true)
        }
        if (properties.isNotEmpty()) overrides.put(override("byName", item.obj("field")?.text("name"), *properties.toTypedArray()))
    }
    panel.put("type", "table").put("options", JSONObject().put("showHeader", table.optBoolean("showHeader", true)).put("enablePagination", table.obj("pagination")?.optBoolean("enabled") == true))
}

/** The nearest of the app's scales to those of d3. */
private fun scale(name: String?): String = when (name?.removePrefix("interpolate")) {
    "GnYlRd" -> "continuous-GrYlRd"
    "RdYlGn" -> "continuous-RdYlGr"
    "Blues", "GnBu", "PuBu", "BuGn", "YlGnBu" -> "continuous-blues"
    "Reds", "OrRd", "Oranges", "YlOrRd", "YlOrBr" -> "continuous-reds"
    "Greens", "YlGn" -> "continuous-greens"
    "Purples", "BuPu", "PuRd", "RdPu" -> "continuous-purples"
    else -> "continuous-GrYlRd"
}

private fun statusMap(panel: JSONObject) {
    val color = panel.obj("color") ?: return
    val defaults = panel.defaults()
    if (color.text("mode") == "discrete") {
        val states = JSONArray()
        for (t in color.arr("thresholds")?.objects().orEmpty()) states.put(valueMapping(t.text("value") ?: continue, t.text("tooltip"), t.text("color")))
        defaults.put("mappings", states).put("thresholds", thresholds(listOf(null to (color.text("defaultColor") ?: "gray")))).put("color", JSONObject().put("mode", "thresholds"))
    } else {
        color.opt("min").number()?.let { defaults.put("min", it) }
        color.opt("max").number()?.let { defaults.put("max", it) }
        defaults.put("color", if (color.text("mode") == "opacity") JSONObject().put("mode", "shades").put("fixedColor", color.text("cardColor") ?: "blue") else JSONObject().put("mode", scale(color.text("colorScheme"))))
    }
    panel.obj("data")?.text("unitFormat")?.let { defaults.put("unit", it) }
    panel.put("type", "status-history").put(
        "options",
        JSONObject().put("showValue", "never").put("rowHeight", 0.9).put("legend", JSONObject().put("showLegend", panel.obj("legend")?.optBoolean("show") == true).put("displayMode", "list").put("placement", "bottom")),
    )
}

/** Bars from a table with a name and a value in each row. */
private fun multiStat(panel: JSONObject) {
    val label = panel.text("LabelColName") ?: return
    val values = panel.arr("Values")?.objects()?.mapNotNull { it.text("Name") }?.ifEmpty { null } ?: listOfNotNull(panel.text("ValueColName"))
    if (values.isEmpty() || panel.optBoolean("ShowLines") || panel.text("GroupColName") != null) return
    val calc = when (val aggregate = panel.text("Aggregate")) {
        "all" -> null
        "mean", "max", "min", "sum", "count", "first" -> aggregate
        else -> "last"
    }
    if (calc != null) {
        val fields = JSONObject().put(label, JSONObject().put("operation", "groupby").put("aggregations", JSONArray()))
        values.forEach { fields.put(it, JSONObject().put("operation", "aggregate").put("aggregations", JSONArray().put(calc))) }
        panel.add("groupBy", JSONObject().put("fields", fields))
        val names = JSONObject()
        values.forEach { names.put("$it ($calc)", it) }
        panel.add("organize", JSONObject().put("renameByName", names))
    }
    val by = if (panel.text("SortColName").let { it == "value" || it == panel.text("ValueColName") }) values.first() else label
    panel.add("sortBy", JSONObject().put("sort", JSONArray().put(JSONObject().put("field", by).put("desc", panel.text("SortDirection") == "descending"))))
    val defaults = panel.defaults()
    panel.opt("ValueDecimals").number()?.let { defaults.put("decimals", it.toInt()) }
    panel.opt("MinLineValue").number()?.let { defaults.put("min", it) }
    panel.opt("MaxLineValue").number()?.let { defaults.put("max", it) }
    val low = panel.opt("LowLimitValue").number()?.takeIf { panel.optBoolean("RecolorLowLimitBar") }
    val high = panel.opt("HighLimitValue").number()?.takeIf { panel.optBoolean("RecolorHighLimitBar") }
    val plain = panel.text("HighBarColor") ?: "blue"
    val steps = listOfNotNull(null to if (low != null) panel.text("LowLimitBarColor") ?: "red" else plain, low?.let { it to plain }, high?.let { it to (panel.text("HighLimitBarColor") ?: "red") })
    defaults.put("thresholds", thresholds(steps)).put("color", JSONObject().put("mode", "thresholds"))
    panel.put("type", "bargauge").put(
        "options",
        JSONObject().put("orientation", "horizontal").put("displayMode", "basic").put("showUnfilled", true)
            .put("reduceOptions", JSONObject().put("values", true).put("limit", 200).put("calcs", JSONArray()).put("fields", "/^(${values.joinToString("|") { Regex.escape(it) }})$/")),
    )
}

private fun scatter(panel: JSONObject) {
    val old = panel.child("options")
    val saved = old.arr("series")?.objects().orEmpty().filter { it.text("field") != null }
    val defaults = panel.defaults()
    defaults.child("custom").put("show", "points+lines")
    val x = old.text("xField")?.let { JSONObject().put("matcher", JSONObject().put("id", "byName").put("options", it)) }
    val frame = JSONObject().put("matcher", JSONObject().put("id", "byIndex").put("options", 0))
    val series = JSONArray()
    for (s in saved) {
        series.put(JSONObject().put("x", x).put("y", JSONObject().put("matcher", JSONObject().put("id", "byName").put("options", s.text("field")))).put("frame", frame))
        val properties = buildList<Pair<String, Any>> {
            s.text("color")?.let { add("color" to fixedColor(it)) }
            s.opt("lineWidth").number()?.let { add("custom.lineWidth" to it); if (it <= 0) add("custom.show" to "points") }
            s.opt("pointSize").number()?.let { add("custom.pointSize" to JSONObject().put("fixed", it)) }
            if (s.has("showPoints") && !s.optBoolean("showPoints")) add("custom.show" to "lines")
        }
        if (properties.isNotEmpty()) panel.child("fieldConfig").list("overrides").put(override("byName", s.text("field"), *properties.toTypedArray()))
    }
    panel.put("type", "xychart").put(
        "options",
        JSONObject().put("mapping", if (saved.isEmpty()) "auto" else "manual").put("series", if (saved.isEmpty()) JSONArray().put(JSONObject().put("x", x)) else series)
            .put("legend", JSONObject().put("showLegend", old.optBoolean("showLegend", true)).put("displayMode", "list").put("placement", "bottom"))
            .put("tooltip", JSONObject().put("mode", if (old.optBoolean("tooltip", true)) "single" else "none")),
    )
}

/** A number for each series first, and then one for all of them. */
private fun blendStat(panel: JSONObject) {
    val each = statistic(panel.text("valueName")) ?: return
    val all = statistic(panel.text("blendName") ?: "total") ?: return
    panel.add("reduce", JSONObject().put("reducers", JSONArray().put(each)))
    panel.remove("tableColumn")
    panel.remove("sparkline")
    // Its name is the one of the same statistic in the settings of single stats.
    panel.put("type", "singlestat").put("valueName", all)
}

private fun trafficLights(panel: JSONObject) {
    val old = panel.obj("trafficLightSettings") ?: return
    if (old.optBoolean("useDiffAsColor") || old.optBoolean("absThreshold")) return
    val red = old.opt("redThreshold").number() ?: 20.0
    val green = old.opt("greenThreshold").number() ?: 80.0
    val steps = if (old.optBoolean("invertScale")) listOf(null to "green", green to "orange", red to "red") else listOf(null to "red", red to "orange", green to "green")
    val defaults = panel.defaults().put("thresholds", thresholds(steps)).put("color", JSONObject().put("mode", "thresholds"))
    old.text("units")?.let { defaults.put("unit", "suffix:$it") }
    old.opt("digits").number()?.let { defaults.put("decimals", it.toInt()) }
    old.text("linkUrl")?.takeIf { old.optBoolean("renderLink") }?.let { defaults.put("links", JSONArray().put(JSONObject().put("title", old.text("linkTooltip").orEmpty()).put("url", it))) }
    lights(panel, old.optBoolean("showValue", true), true, "last")
}

private fun trafficLight(panel: JSONObject) {
    val old = panel.child("options")
    if (old.optBoolean("reverseColors")) return
    lights(panel, old.optBoolean("showValue", true), old.optBoolean("showLegend", true), "lastNotNull")
}

private fun lights(panel: JSONObject, hasValue: Boolean, hasName: Boolean, calc: String) {
    panel.put("type", "stat").put(
        "options",
        JSONObject().put("reduceOptions", calcs(calc)).put("colorMode", "background").put("graphMode", "none")
            .put("textMode", if (hasValue && hasName) "value_and_name" else if (hasValue) "value" else "name"),
    )
}

/** As Grafana does when it opens such a map. */
private fun worldMap(panel: JSONObject) {
    val location = JSONObject().put("mode", "auto")
    val table = panel.obj("tableQueryOptions")
    when (panel.text("locationData")) {
        "countries", "countries_3letter" -> location.put("mode", "lookup").put("gazetteer", "public/gazetteer/countries.json")
        "states" -> location.put("mode", "lookup").put("gazetteer", "public/gazetteer/usa-states.json")
        "geohash" -> location.put("mode", "geohash").put("geohash", panel.text("esGeoPoint") ?: table?.text("geohashField"))
        "table" -> if (table?.text("queryType") == "geohash") location.put("mode", "geohash").put("geohash", table.text("geohashField"))
        else location.put("mode", "coords").put("latitude", table?.text("latitudeField") ?: "latitude").put("longitude", table?.text("longitudeField") ?: "longitude")
        // Places from a file somewhere else.
        else -> return
    }
    val isTable = location.text("mode") != "lookup"
    val calc = statistic(panel.text("valueName")) ?: "sum"
    if (!isTable) panel.add("reduce", JSONObject().put("reducers", JSONArray().put(calc)))
    val defaults = panel.defaults()
    panel.opt("decimals").number()?.let { defaults.put("decimals", it.toInt()) }
    angularThresholds(panel.text("thresholds")?.split(','), panel.arr("colors"))?.let { defaults.put("thresholds", it) }
    val metric = if (isTable) panel.text("esMetric") ?: table?.text("metricField") else null
    val size = JSONObject().put("min", panel.opt("circleMinSize").number() ?: 2.0).put("max", panel.opt("circleMaxSize").number() ?: 30.0)
    val color = JSONObject().put("fixed", "dark-green")
    metric?.let { size.put("field", it); color.put("field", it) }
    val center = when (panel.text("mapCenter")) {
        "North America" -> 40.0 to -100.0
        "Europe" -> 46.0 to 14.0
        "West Asia" -> 26.0 to 53.0
        "SE Asia" -> 10.0 to 106.0
        "custom" -> (panel.opt("mapCenterLatitude").number() ?: 0.0) to (panel.opt("mapCenterLongitude").number() ?: 0.0)
        else -> 0.0 to 0.0
    }
    val view = JSONObject().put("id", "coords").put("lat", center.first).put("lon", center.second).put("zoom", panel.opt("initialZoom").number() ?: 1.0)
    val style = JSONObject().put("size", size).put("color", color).put("opacity", 0.5).put("symbol", JSONObject().put("mode", "fixed").put("fixed", "img/icons/marker/circle.svg"))
    val layer = JSONObject().put("type", "markers").put("name", "").put("location", location).put("config", JSONObject().put("showLegend", panel.optBoolean("showLegend", true)).put("style", style))
    panel.put("type", "geomap").put(
        "options",
        JSONObject().put("view", view).put("controls", JSONObject().put("showZoom", true)).put("basemap", JSONObject().put("type", "default"))
            .put("layers", JSONArray().put(layer)).put("tooltip", JSONObject().put("mode", "details")),
    )
}
