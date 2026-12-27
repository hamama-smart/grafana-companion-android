package io.github.yogevm15.grafana.dashboard.panels.community

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.load.parseClassic
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.model.ValueMapping
import io.github.yogevm15.grafana.dashboard.panels.PANEL_TYPES
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateTest {
    private fun read(json: String): Panel = parseClassic("u", JSONObject("""{"schemaVersion":42,"panels":[$json]}""")).panels.values.single()
    private fun Panel.calcs() = options.obj("reduceOptions")?.arr("calcs")?.strings()
    private fun Panel.steps() = fieldConfig.defaults.thresholds?.steps?.map { it.value to it.color }

    @Test fun gauges() {
        val old = read("""{"type":"briangann-gauge-panel","format":"percent","decimals":2,"operatorName":"current","thresholds":"60,80","colors":["green","orange","red"],"gauge":{"minValue":10,"maxValue":90,"showThresholdOnGauge":true}}""")
        assertEquals("gauge", old.type)
        assertEquals(listOf("lastNotNull"), old.calcs())
        assertEquals(listOf(10.0, 90.0, "percent", 2), old.fieldConfig.defaults.run { listOf(min, max, unit, decimals) })
        assertEquals(listOf(Double.NEGATIVE_INFINITY to "green", 60.0 to "orange", 80.0 to "red"), old.steps())
        val new = read("""{"type":"briangann-gauge-panel","options":{"operatorName":"max","minValue":0,"maxValue":7},"fieldConfig":{"defaults":{"unit":"short"},"overrides":[]}}""")
        assertEquals(listOf("gauge", 7.0, "fixed"), listOf(new.type, new.fieldConfig.defaults.max, new.fieldConfig.defaults.color?.mode))
        assertEquals("briangann-gauge-panel", read("""{"type":"briangann-gauge-panel","options":{"operatorName":"last_time"}}""").type)
    }

    @Test fun oldPolystats() {
        val p = read(
            """{"type":"grafana-polystat-panel","polystat":{"globalUnitFormat":"ms","globalOperatorName":"avg","hexagonSortByDirection":"desc","columnAutoSize":true,"polygonBorderColor":"black","shape":"circle"},
            "savedComposites":[{"compositeName":"c","enabled":true,"hideMembers":false,"animateMode":"triggered","members":[{"seriesName":"/a/"}]}],"savedOverrides":[{"metricName":"x","label":"o"}],
            "valueMaps":[{"op":"=","text":"N/A","value":"null"}]}""",
        )
        assertEquals(listOf("ms", "avg", "desc", "circle", false), listOf("globalUnitFormat", "globalOperator", "sortByDirection", "globalShape").map(p.options::opt) + p.options.has("globalPolygonBorderColor"))
        val composite = p.options.obj("compositeConfig")!!.arr("composites")!!.getJSONObject(0)
        assertEquals(listOf("c", "triggered", true, "/a/"), listOf(composite.opt("name"), composite.opt("displayMode"), composite.opt("showMembers"), composite.arr("metrics")!!.getJSONObject(0).opt("seriesMatch")))
        assertEquals("x", p.options.obj("overrideConfig")!!.arr("overrides")!!.getJSONObject(0).opt("metricName"))
        assertTrue(p.fieldConfig.defaults.mappings.single() is ValueMapping.Special)
    }

    @Test fun oldStatusPanels() {
        val p = read("""{"type":"vonage-status-panel","clusterName":"Shop","colorMode":"Metric","links":[{"url":"/d/x"}],"targets":[{"refId":"A","aggregation":"Avg","crit":9,"warn":5,"valueHandler":"Number Threshold","units":"ms","decimals":1}]}""")
        assertEquals(listOf("Shop", "Metric", "/d/x"), listOf("clusterName", "colorMode", "clusterUrl").map(p.options::opt))
        val rule = p.fieldConfig.overrides.single()
        assertEquals("byFrameRefID" to "A", rule.matcher.id to rule.matcher.options)
        assertEquals("mean", rule.properties.toMap()["custom.aggregation"])
        assertEquals("ms", rule.properties.toMap()["unit"])
    }

    @Test fun tables() {
        val old = read("""{"type":"briangann-datatable-panel","transform":"timeseries_to_rows","columnAliases":[{"name":"h","alias":"Host"}],"styles":[{"pattern":"v","type":"number","unit":"percent","decimals":1}]}""")
        assertEquals(listOf("table", "seriesToRows"), listOf(old.type, old.transformations.single().id))
        assertEquals(mapOf("v" to "unit", "h" to "displayName"), old.fieldConfig.overrides.associate { it.matcher.options to it.properties.first().first })
        val new = read(
            """{"type":"briangann-datatable-panel","options":{"transformation":"timeseries-aggregations","transformationAggregations":["last","mean"],"columnStylesConfig":[
            {"enabled":true,"activeStyle":"metric","nameOrRegex":"/^v/","metricStyle":{"unitFormat":"s","decimals":"2","colorMode":"cell","thresholds":[{"value":5,"color":"red","state":1},{"value":0,"color":"green","state":0}]}},{"enabled":true,"activeStyle":"hidden","nameOrRegex":"x"}]}}""",
        )
        assertEquals(listOf("table", "reduce"), listOf(new.type, new.transformations.single().id))
        assertEquals("byRegexp", new.fieldConfig.overrides[0].matcher.id)
        assertEquals(setOf("unit", "decimals", "thresholds", "custom.cellOptions"), new.fieldConfig.overrides[0].properties.map { it.first }.toSet())
        val business = read("""{"type":"volkovlabs-table-panel","options":{"tables":[{"name":"","showHeader":true,"items":[{"enabled":true,"field":{"source":"A","name":"b"},"label":"B","type":"coloredText"},{"enabled":false,"field":{"source":"A","name":"c"}},{"enabled":true,"field":{"source":"A","name":"a"}}]}]}}""")
        assertEquals("table", business.type)
        assertEquals(listOf("filterByRefId", "filterFieldsByName", "organize"), business.transformations.map { it.id })
        assertEquals("volkovlabs-table-panel", read("""{"type":"volkovlabs-table-panel","options":{"tables":[{"items":[]},{"items":[]}]}}""").type)
    }

    /** Since Grafana 12, servers hand out settings from before Grafana 7 in a place of their own, with the name of the old plugin. */
    @Test fun settingsThatServersPutAside() {
        fun aside(type: String, settings: String) = read("""{"type":"$type","options":{"__angularMigration":{"autoMigrateFrom":"$type","originalOptions":$settings}}}""")
        val table = aside("briangann-datatable-panel", """{"transform":"table","styles":[{"pattern":"v","type":"number","unit":"percent","decimals":1}]}""")
        assertEquals("table" to "v", table.type to table.fieldConfig.overrides.single().matcher.options)
        assertEquals("stat", aside("farski-blendstat-panel", """{"valueName":"max","blendName":"total"}""").type)
        assertEquals("stat", aside("blackmirror1-singlestat-math-panel", """{"valueName":"max"}""").type)
    }

    @Test fun statusMaps() {
        val p = read("""{"type":"flant-statusmap-panel","color":{"mode":"discrete","thresholds":[{"color":"red","tooltip":"off","value":"0"},{"color":"green","tooltip":"on","value":"1"}]},"legend":{"show":true},"data":{"unitFormat":"short"}}""")
        assertEquals("status-history", p.type)
        assertEquals(listOf("off", "on"), p.fieldConfig.defaults.mappings.map { (it as ValueMapping.Values).results.values.single().text })
        assertEquals("continuous-blues", read("""{"type":"flant-statusmap-panel","color":{"mode":"spectrum","colorScheme":"interpolateBlues"}}""").fieldConfig.defaults.color?.mode)
    }

    @Test fun singleNumbers() {
        val blend = read("""{"type":"farski-blendstat-panel","valueName":"max","blendName":"total","format":"ms","colorValue":true,"thresholds":"1,2","colors":["green","orange","red"]}""")
        assertEquals(listOf("stat", "reduce", listOf("sum"), "ms"), listOf(blend.type, blend.transformations.single().id, blend.calcs(), blend.fieldConfig.defaults.unit))
        val lights = read("""{"type":"snuids-trafficlights-panel","trafficLightSettings":{"invertScale":true,"greenThreshold":0.9,"redThreshold":1.1,"digits":1,"units":"","showValue":false}}""")
        assertEquals(listOf("stat", "name", "background"), listOf(lights.type, lights.options.opt("textMode"), lights.options.opt("colorMode")))
        assertEquals(listOf(Double.NEGATIVE_INFINITY to "green", 0.9 to "orange", 1.1 to "red"), lights.steps())
        assertEquals("bargauge", read("""{"type":"michaeldmoore-multistat-panel","LabelColName":"n","ValueColName":"v","Aggregate":"last"}""").type)
    }

    @Test fun whatNeedsAScriptStaysOutside() {
        assertFalse(read("""{"type":"marcusolsson-dynamictext-panel","options":{"content":"{{own x}}"}}""").type in PANEL_TYPES)
        assertTrue(read("""{"type":"marcusolsson-dynamictext-panel","options":{"content":"{{x}}"}}""").type in PANEL_TYPES)
        assertFalse(read("""{"type":"jdbranham-diagram-panel","options":{"content":"sequenceDiagram\n a->>b: c"}}""").type in PANEL_TYPES)
        assertTrue(read("""{"type":"jdbranham-diagram-panel","content":"graph LR\n a-->b","valueName":"current"}""").type in PANEL_TYPES)
    }

    @Test fun settingsMoveToWhereTheyBelong() {
        assertEquals("time", read("""{"type":"grafana-clock-panel","mode":"time","dateSettings":{"showDate":true}}""").options.opt("mode"))
        assertEquals(1, read("""{"type":"yesoreyeram-boomtable-panel","patterns":[{"pattern":"a"}],"defaultPattern":{}}""").options.arr("patterns")!!.length())
        assertEquals("Unique", read("""{"type":"digrich-bubblechart-panel","colorScheme":"Unique","groupSeperator":","}""").options.obj("colorSchemeParams")!!.opt("colorScheme"))
    }
}
