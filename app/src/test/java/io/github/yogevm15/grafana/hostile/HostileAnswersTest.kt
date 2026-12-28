package io.github.yogevm15.grafana.hostile

import io.github.yogevm15.grafana.alerts.RuleSource
import io.github.yogevm15.grafana.alerts.data.Definition
import io.github.yogevm15.grafana.alerts.data.LabelTest
import io.github.yogevm15.grafana.alerts.data.comparisonIn
import io.github.yogevm15.grafana.alerts.data.parseAlertAnnotations
import io.github.yogevm15.grafana.alerts.data.parseHistory
import io.github.yogevm15.grafana.alerts.data.parseRuleGroups
import io.github.yogevm15.grafana.alerts.data.parseSilences
import io.github.yogevm15.grafana.alerts.data.planOf
import io.github.yogevm15.grafana.alerts.data.ruleOfPath
import io.github.yogevm15.grafana.alerts.data.searchOfPath
import io.github.yogevm15.grafana.alerts.ui.list.RuleFilter
import io.github.yogevm15.grafana.alerts.ui.list.RuleSearch
import io.github.yogevm15.grafana.assistant.data.conversationFrom
import io.github.yogevm15.grafana.assistant.ui.markdown.parseMarkdown
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.UTC
import io.github.yogevm15.grafana.dashboard.field.DatePattern
import io.github.yogevm15.grafana.dashboard.field.FieldEnv
import io.github.yogevm15.grafana.dashboard.field.processFields
import io.github.yogevm15.grafana.dashboard.frame.LiveBuffer
import io.github.yogevm15.grafana.dashboard.frame.parseAnswers
import io.github.yogevm15.grafana.dashboard.frame.parseLabels
import io.github.yogevm15.grafana.dashboard.geo.parseGazetteer
import io.github.yogevm15.grafana.dashboard.geo.parseGeoJson
import io.github.yogevm15.grafana.dashboard.load.arrange
import io.github.yogevm15.grafana.dashboard.load.parseClassic
import io.github.yogevm15.grafana.dashboard.load.parseV2
import io.github.yogevm15.grafana.dashboard.model.Panel
import io.github.yogevm15.grafana.dashboard.panels.community.Template
import io.github.yogevm15.grafana.dashboard.panels.community.TemplateException
import io.github.yogevm15.grafana.dashboard.panels.community.parseFlowchart
import io.github.yogevm15.grafana.dashboard.panels.content.ansiSpans
import io.github.yogevm15.grafana.dashboard.panels.content.markdownToHtml
import io.github.yogevm15.grafana.dashboard.panels.content.parseFields
import io.github.yogevm15.grafana.dashboard.panels.content.parseHtml
import io.github.yogevm15.grafana.dashboard.panels.content.parseStyle
import io.github.yogevm15.grafana.dashboard.panels.content.prettyJson
import io.github.yogevm15.grafana.dashboard.panels.trace.Trace
import io.github.yogevm15.grafana.dashboard.query.DataSources
import io.github.yogevm15.grafana.dashboard.query.parseCsv
import io.github.yogevm15.grafana.dashboard.state.DashboardAddress
import io.github.yogevm15.grafana.dashboard.transform.TransformEnv
import io.github.yogevm15.grafana.dashboard.transform.applyTransformations
import io.github.yogevm15.grafana.dashboard.vars.JsRegex
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.login.SignInOptions
import io.github.yogevm15.grafana.ui.nav.BackStack
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.util.ServerAddress
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Whatever a server, a dashboard or a link says, the app neither crashes nor hangs. */
class HostileAnswersTest {
    private val problems = LinkedHashMap<String, String>()

    private fun <T> read(name: String, all: Sequence<T>, isExpected: (Throwable) -> Boolean = { it is JSONException }, reader: (T) -> Any?) {
        for (input in all) trouble(isExpected) { reader(input) }?.let { problem ->
            // One example of each problem is enough.
            problems.putIfAbsent(name + problem.lines().take(3).joinToString(), "$name: $problem\n  with ${input.toString().take(600)}")
        }
    }

    private fun json(name: String, text: String, count: Int = 400, reader: (JSONObject) -> Any?) {
        val mutations = Mutations(name.hashCode())
        read(name, sequence { repeat(count) { yield(mutations.of(JSONObject(text))) } }, reader = reader)
        // Cut and broken texts, as the parser sees them.
        read("$name as text", sequence { repeat(100) { yield(mutations.of(text)) } }) { reader(JSONObject(it)) }
    }

    private fun text(name: String, vararg texts: String, count: Int = 400, reader: (String) -> Any?) {
        val mutations = Mutations(name.hashCode())
        read(name, sequence { for (text in texts) { yield(text); repeat(count / texts.size) { yield(mutations.of(mutations.of(text))) } } }, reader = reader)
    }

    private fun check() = assertEquals("", problems.values.joinToString("\n\n"))

    @Test fun dashboards() {
        json("classic", CLASSIC, 1500) { use(parseClassic("u", it).let { d -> arrange(d, emptyList(), 3600_000); d.panels.values }) }
        json("v2", V2, 1000) { use(parseV2("u", it).let { d -> arrange(d, emptyList(), 3600_000); d.panels.values }) }
        check()
    }

    private val frames by lazy { parseAnswers(ANSWER.byteInputStream()).byRefId.values.flatMap { it.frames } }

    private fun use(panels: Collection<Panel>) = panels.forEach { panel ->
        for (t in panel.transformations) try {
            applyTransformations(frames, listOf(t), TransformEnv(zone = UTC, to = NOW))
        } catch (_: Exception) {
            // Then it's skipped, and the panel says so.
        }
        processFields(frames, panel.fieldConfig, FieldEnv(true, UTC, to = NOW, panelType = panel.type)).forEach { frame ->
            frame.fields.forEach { f -> f.field.values.forEach { v -> f.display(v).full } }
        }
    }

    @Test fun answers() {
        val config = parseClassic("u", JSONObject(CLASSIC)).panels.values.first().fieldConfig
        json("frames", ANSWER, 1500) { json ->
            parseAnswers(json.toString().byteInputStream()).byRefId.values.forEach { answer ->
                processFields(answer.frames, config, FieldEnv(true, UTC, to = NOW)).forEach { frame ->
                    frame.fields.forEach { f -> f.field.values.forEach { v -> f.display(v).full } }
                    Trace.of(frame)
                }
            }
        }
        json("live", JSONObject(ANSWER).getJSONObject("results").getJSONObject("A").getJSONArray("frames").getString0(), 600) { json ->
            LiveBuffer().apply { keep(50, null); push(json); push(JSONObject().put("data", json.opt("data"))); frame("A", 10, null) }
        }
        json("settings", SETTINGS) { DataSources.parse(it); SignInOptions.of(it) }
        json("geojson", GEO) { parseGeoJson(it) }
        text("gazetteer", """[{"keys":["a","b"],"latitude":1,"longitude":2,"name":"A"}]""", GEO) { parseGazetteer(it) }
        text("csv", "time,a,b\n1,2,\"x\"\"y\"\n2,,z") { parseCsv(it, null, "A") }
        text("labels", """{a="b", c="d\"e"}""", "a=b, c=d") { parseLabels(it) }
        check()
    }

    @Test fun alerts() {
        json("rules", RULES, 800) { parseRuleGroups(it, RuleSource("grafana", "Grafana", "grafana")); parseRuleGroups(it, RuleSource("prom", "Prometheus", "prometheus")) }
        json("rule", RULE, 800) { json -> Definition.ofRuler(json)?.let { planOf(it.nodes, it.condition) { "prometheus" } } }
        json("history", HISTORY) { parseHistory(it, NOW) }
        json("silences", """{"all":$SILENCES}""") { json ->
            json.optJSONArray("all")?.let { all -> parseSilences(all).forEach { s -> s.matchers.forEach { LabelTest(it).matches(mapOf("a" to "b")) } } }
        }
        json("annotations", """{"all":[{"alertUID":"a","newState":"Alerting","prevState":"Normal","time":5,"text":"x {a=b, c=d} - B=1","data":{"values":{"B":1}}}]}""") { json ->
            json.optJSONArray("all")?.let { parseAlertAnnotations(it, "a", 1) }
        }
        text("expression", "sum(rate(a{b=\"c > d\"}[5m])) by (x) > bool 2 * 3 and on() b < 1e3 # c", "(a > 1) or (b == 2)", count = 800) { comparisonIn(it) }
        text("search", "state:firing label:a=~\"b c\" -type:x \"a b\" folder:'x'") { RuleSearch.termsOf(it); RuleFilter.ofSearch(it) }
        text("rule filter", """{"statuses":["FIRING"],"folders":["a"],"sources":[],"labels":[["a","b"]],"sort":"NAME"}""") { RuleFilter.fromJson(it) }
        check()
    }

    @Test fun addressesAndSavedStates() {
        val urls = GrafanaUrls("http://10.0.0.1:3000/grafana/".toHttpUrl())
        val links = arrayOf(
            "d/abc/title?from=now-6h&to=now&var-a=x&var-a=%24__all&viewPanel=panel-1", "https://user:pass@[::1]:3000/grafana/d/a?b=%E2%82%AC#c", "alerting/grafana/a/view",
            "alerting/list?search=state%3Afiring", "alerting/Mimir/ns%2Fa%20b%2Fgroup%2Frule/find",
        )
        text("links", *links, count = 1500) { link ->
            urls.resolve(link); urls.pathOf(link); urls.pageUrl(link, true, true, 1); urls.onThisServer(link); urls.shareUrl(link); GrafanaUrls.isNativeDashboard(link)
            DashboardAddress.of(link)?.toString(); ruleOfPath(link); searchOfPath(link); ServerAddress.parse(link)
        }
        val stack = BackStack().openPage("d/a?x=1", "A").openAlertRules("a").openWebAssistant().toJson()
        text("back stack", stack) { BackStack.fromJson(it) }
        json("conversation", """{"id":"a","title":"t","updatedAt":5,"exchanges":[{"user":"q","steps":[{"type":"text","text":"a"}],"startedAt":1}]}""") { conversationFrom(it) }
        json("folders and dashboards", """{"uid":"a","title":"b","url":"/d/a","tags":["x"],"folderUid":"f","isStarred":true}""") {
            GrafanaApiClient.parseDashboard(it); GrafanaApiClient.parseFolder(it); GrafanaApiClient.parseUser(it, "Admin")
        }
        val alert = """[{"labels":{"alertname":"a","severity":"page"},"annotations":{"__dashboardUid__":"d","__panelId__":"1"},"startsAt":"2026-12-27T11:00:00Z","status":{"state":"active"}}]"""
        json("firing", """{"all":$alert}""") { json -> GrafanaApiClient.parseAlerts(json.optJSONArray("all")?.toString() ?: "[]", urls) }
        check()
    }

    @Test fun textsOfPeople() {
        val markdown = "# A\n\n- a\n  1. b `c`\n\n| a | b |\n|---|:-:|\n| 1 | **2** |\n\n> [x](http://y \"z\") ![i](a.png)\n\n```js\nvar a = 1;\n```\n<b>x</b> &amp; https://a.b/c_d_ *a **b** c*"
        text("markdown", markdown, count = 800) { parseMarkdown(it) }
        text("markdown page", markdown, count = 800) { parseHtml(markdownToHtml(it)) }
        text("html", "<div style=\"color:red;background:url('a')\"><table><tr><td colspan=2>a<ul><li>b<li>c</table><img src=x><script>a<b</script><!-- x --><a href='y'>z</a>&#x41;&nope;", count = 800) { parseHtml(it) }
        text("style", "color: rgb(1,2,3); width: calc(1px + 2em); background: linear-gradient(red, blue); font: 12px a") { parseStyle(it) }
        text("handlebars", "{{#each data}}{{@index}} {{this.[a b]}} {{#if (eq a 1)}}x{{else if b}}y{{else}}z{{/if}}{{/each}}{{{raw}}} {{!-- c --}}", count = 800) {
            try { Template.parse(it) } catch (_: TemplateException) {}
        }
        text("flowchart", "graph LR\nA[a b]-->|x|B((c))\nsubgraph s\nC{d} -.-> D\nend\nclassDef x fill:#f00\nclass A x\nA --- B & C --> D", count = 800) { parseFlowchart(it) }
        text("log lines", "level=info msg=\"a \\\"b\\\"\" x=1", """{"a":{"b":[1,"x\"y"]},"c":null}""", "\u001B[1;31mred\u001B[0m x \u001B]8;;http://a\u0007b", count = 800) {
            parseFields(it); prettyJson(it); ansiSpans(it)
        }
        text("dates", "YYYY-MM-DD [at] HH:mm:ss.SSS Z dddd Do wo gggg A x X", count = 800) { DatePattern(it).format(NOW.toDouble(), UTC) }
        text("patterns", "/^(a|b{2,3})[^c-e]\\d+$/gi", "(?<name>.*)\\s\\k<name>", "/a|(b)/g", count = 800) { JsRegex.parseOrNull(it)?.run { find("aabb 12"); replace("aabb 12", "$1-$<name>") } }
        check()
    }

    @Test fun endlessNesting() {
        val deep = 20_000
        fun nested(open: String, close: String, middle: String = "", count: Int = deep) = open.repeat(count) + middle + close.repeat(count)
        // The parser of answers may give up on its stack; whoever asked expects that.
        val isExpected = { e: Throwable -> e is JSONException || e is StackOverflowError && e.stackTrace.any { "org.json" in it.className || "AnswerReader" in it.className } }
        read("markdown", sequenceOf(nested("> ", ""), nested("- ", ""), nested("[", "](a)", "x"), nested("*", "*", "x"), nested("<b>", "</b>"), nested("`", "`"), nested("(", ")")), isExpected) {
            parseMarkdown(it); parseHtml(markdownToHtml(it))
        }
        read("html", sequenceOf(nested("<div>", "</div>", "x"), nested("<table><tr><td>", ""), nested("<a \"", ""), nested("<script>", ""), nested("<!--", ""), nested("<ul><li>", "")), isExpected) { parseHtml(it) }
        read("handlebars", sequenceOf(nested("{{#if a}}", "{{/if}}"), "{{" + nested("(a ", ")") + "}}", "{{a" + ".b".repeat(deep) + "}}"), { it is TemplateException }) { Template.parse(it) }
        read("flowchart", sequenceOf("graph LR\n" + nested("subgraph a\n", "end\n", "A-->B\n"), "graph LR\n" + nested("A-->", "", "A"), "graph LR\nA" + nested("[", "]", "x")), isExpected) { parseFlowchart(it) }
        read("logs", sequenceOf(nested("[", "]"), nested("{\"a\":", "}", "1"), "a=\"" + "x".repeat(200_000) + "\" b=1"), isExpected) { parseFields(it); prettyJson(it) }
        read("expression", sequenceOf(nested("(", ")", "a > 1"), nested("-", "", "1"), "a > " + nested("(", ")", "1"), nested("2^", "", "2")), isExpected) { comparisonIn(it) }
        // As deep as the parser gets, and then through all that follows.
        val shallow = 400
        read("layouts", sequenceOf(nested("""{"elements":{},"layout":{"kind":"RowsLayout","spec":{"rows":[{"kind":"Row","spec":{"layout":""", "}}]}}}", """{"kind":"GridLayout","spec":{"items":[]}}""", 1)), isExpected) {
            parseV2("u", JSONObject(it))
        }
        val rows = generateSequence("""{"kind":"GridLayout","spec":{"items":[]}}""") { """{"kind":"RowsLayout","spec":{"rows":[{"kind":"Row","spec":{"title":"a","layout":$it}}]}}""" }.elementAt(shallow)
        read("deep rows", sequenceOf("""{"elements":{},"layout":$rows}"""), isExpected) { arrange(parseV2("u", JSONObject(it)), emptyList(), 1) }
        val geometry = generateSequence("""{"type":"Point","coordinates":[1,2]}""") { """{"type":"GeometryCollection","geometries":[$it]}""" }.elementAt(1000)
        read("geometry", sequenceOf(geometry), isExpected) { parseGeoJson(JSONObject(it)) }
        check()
    }

    private fun JSONArray.getString0() = getJSONObject(0).toString()

    private companion object {
        const val CLASSIC = """{"schemaVersion":36,"title":"T","tags":["a"],"time":{"from":"now-1h","to":"now"},"refresh":"5s","graphTooltip":1,"links":[{"type":"link","title":"L","url":"http://x"}],
            "templating":{"list":[{"name":"v","type":"query","query":{"query":"label_values(a)","refId":"A"},"current":{"text":["a"],"value":["a"]},"options":[{"text":"a","value":"a","selected":true}],
            "multi":true,"includeAll":true,"regex":"/a/","sort":1,"refresh":1,"datasource":{"uid":"p","type":"prometheus"}},{"name":"i","type":"interval","query":"1m,5m","auto":true,"auto_count":30},
            {"name":"c","type":"custom","query":"a : 1, b : 2"},{"name":"f","type":"adhoc","filters":[{"key":"a","operator":"=","value":"b"}]}]},
            "annotations":{"list":[{"name":"n","enable":true,"expr":"a","datasource":{"uid":"p"},"iconColor":"red","filter":{"ids":[1]}}]},
            "panels":[{"id":1,"type":"timeseries","title":"A","gridPos":{"x":0,"y":0,"w":12,"h":8},"repeat":"v","repeatDirection":"h","maxPerRow":4,"interval":"1m","maxDataPoints":100,"timeFrom":"1h",
            "targets":[{"refId":"A","expr":"up","legendFormat":"{{a}}","hide":false}],"options":{"legend":{"calcs":["mean"]}},
            "transformations":[{"id":"organize","options":{"excludeByName":{"a":true},"indexByName":{"b":1},"renameByName":{"a":"c"}}},{"id":"groupBy","options":{"fields":{"name":{"aggregations":["sum"],"operation":"groupby"}}}},
            {"id":"calculateField","options":{"mode":"binary","binary":{"left":"value","operator":"+","right":"2"},"alias":"x"}},{"id":"reduce","options":{"reducers":["max","p95"]}},
            {"id":"filterByValue","options":{"filters":[{"fieldName":"value","config":{"id":"greater","options":{"value":1}}}],"type":"include","match":"any"}},{"id":"sortBy","options":{"sort":[{"field":"value","desc":true}]}},
            {"id":"extractFields","options":{"source":"name","format":"regexp","regExp":"/(?<a>.)/"}},{"id":"histogram","options":{"bucketSize":1,"bucketCount":10}},{"id":"partitionByValues","options":{"fields":["name"]}},
            {"id":"convertFieldType","options":{"conversions":[{"targetField":"name","destinationType":"time","dateFormat":"YYYY"}]}},{"id":"renameByRegex","options":{"regex":"(.*)","renamePattern":"$1"}},
            {"id":"joinByField","options":{"byField":"time","mode":"outer"}},{"id":"limit","options":{"limitField":1}},{"id":"formatTime","options":{"timeField":"time","outputFormat":"YYYY"}},
            {"id":"heatmap","options":{"xBuckets":{"mode":"size","value":"1m"},"yBuckets":{"mode":"count","value":"5"}}},{"id":"regression","options":{"modelType":"polynomial","degree":2,"predictionCount":10}},
            {"id":"smoothing","options":{"resolution":10}},{"id":"timeSeriesTable","options":{}},{"id":"groupingToMatrix","options":{"columnField":"name","rowField":"time","valueField":"value"}},{"id":"labelsToFields","options":{"mode":"rows"}}],
            "fieldConfig":{"defaults":{"unit":"bytes","decimals":2,"min":0,"max":100,"color":{"mode":"continuous-GrYlRd"},"thresholds":{"mode":"absolute","steps":[{"value":null,"color":"green"},{"value":80,"color":"#f00"}]},
            "mappings":[{"type":"value","options":{"1":{"text":"up","color":"green","index":0}}},{"type":"range","options":{"from":1,"to":2,"result":{"text":"x"}}},{"type":"regex","options":{"pattern":"/a(.*)/","result":{"text":"$1"}}},
            {"type":"special","options":{"match":"null","result":{"text":"-"}}}],"links":[{"title":"l","url":"/d/a?v=${'$'}{__value.raw}"}],"displayName":"${'$'}{__field.name}","custom":{"lineWidth":1}},
            "overrides":[{"matcher":{"id":"byName","options":"value"},"properties":[{"id":"unit","value":"dateTimeAsIso"},{"id":"custom.width","value":100}]},{"matcher":{"id":"byRegexp","options":"/v.*/"},"properties":[{"id":"decimals","value":3}]},
            {"matcher":{"id":"byValue","options":{"reducer":"max","op":"gte","value":2}},"properties":[{"id":"color","value":{"mode":"fixed","fixedColor":"blue"}}]}]}},
            {"id":2,"type":"row","title":"R","collapsed":true,"gridPos":{"x":0,"y":9,"w":24,"h":1},"panels":[{"id":3,"type":"graph","title":"Old","gridPos":{"x":0,"y":10,"w":6,"h":4},"seriesOverrides":[{"alias":"/a/","color":"#fff","yaxis":2}],
            "yaxes":[{"format":"ms","logBase":2,"min":"0"},{"format":"short"}],"thresholds":[{"op":"gt","value":1,"colorMode":"critical","fill":true}],"xaxis":{"mode":"time"},"lines":true,"fill":1,"legend":{"show":true,"avg":true}}]},
            {"id":4,"type":"singlestat","title":"S","gridPos":{"x":0,"y":20,"w":6,"h":4},"format":"percent","thresholds":"1,2","colors":["a","b","c"],"valueMaps":[{"op":"=","value":"null","text":"N/A"}],"valueName":"avg","gauge":{"show":true,"minValue":0,"maxValue":100}},
            {"id":5,"type":"table-old","title":"T","styles":[{"pattern":"/.*/","type":"number","unit":"short","decimals":1,"thresholds":["1","2"],"colors":["a","b","c"],"colorMode":"cell","link":true,"linkUrl":"/${'$'}__cell_1"}],"columns":[{"text":"Avg","value":"avg"}],"transform":"timeseries_aggregations"}]}"""
        const val V2 = """{"title":"T","elements":{"p":{"kind":"Panel","spec":{"id":1,"title":"A","links":[],"data":{"kind":"QueryGroup","spec":{"queries":[{"kind":"PanelQuery","spec":{"refId":"A","hidden":false,
            "query":{"kind":"DataQuery","group":"prometheus","version":"v0","datasource":{"name":"p"},"spec":{"expr":"up"}}}}],"transformations":[{"kind":"reduce","spec":{"id":"reduce","options":{}}}],"queryOptions":{"maxDataPoints":5,"interval":"1m","timeFrom":"1h"}}},
            "vizConfig":{"kind":"VizConfig","group":"stat","version":"13","spec":{"options":{"reduceOptions":{"calcs":["last"]}},"fieldConfig":{"defaults":{"unit":"s"},"overrides":[]}}}}},"l":{"kind":"LibraryPanel","spec":{"id":2,"title":"L","libraryPanel":{"uid":"x","name":"y"}}}},
            "layout":{"kind":"TabsLayout","spec":{"tabs":[{"kind":"TabsLayoutTab","spec":{"title":"a","conditionalRendering":{"kind":"ConditionalRenderingGroup","spec":{"visibility":"show","condition":"and","items":[{"kind":"ConditionalRenderingVariable","spec":{"variable":"v","operator":"matches","value":"a"}},
            {"kind":"ConditionalRenderingTimeRangeSize","spec":{"value":"7d"}}]}},"layout":{"kind":"RowsLayout","spec":{"rows":[{"kind":"RowsLayoutRow","spec":{"title":"r","collapse":false,"repeat":{"mode":"variable","value":"v"},
            "layout":{"kind":"AutoGridLayout","spec":{"maxColumnCount":3,"columnWidthMode":"custom","columnWidth":200,"rowHeightMode":"short","fillScreen":true,"items":[{"kind":"AutoGridLayoutItem","spec":{"element":{"kind":"ElementReference","name":"p"},"repeat":{"mode":"variable","value":"v"}}}]}}}},
            {"kind":"RowsLayoutRow","spec":{"layout":{"kind":"GridLayout","spec":{"items":[{"kind":"GridLayoutItem","spec":{"x":0,"y":0,"width":12,"height":8,"element":{"kind":"ElementReference","name":"l"}}}]}}}}]}}}}]}},
            "variables":[{"kind":"QueryVariable","spec":{"name":"v","current":{"text":"a","value":"a"},"query":{"kind":"DataQuery","group":"prometheus","spec":{"expr":"label_values(a)"}},"regex":"","sort":"disabled","multi":true,"includeAll":true,"options":[]}},
            {"kind":"SwitchVariable","spec":{"name":"s","current":"true","enabledValue":"true","disabledValue":"false"}},{"kind":"GroupByVariable","spec":{"name":"g","current":{"text":[],"value":[]},"options":[]}}],
            "annotations":[{"kind":"AnnotationQuery","spec":{"name":"n","enable":true,"hide":false,"iconColor":"red","query":{"kind":"DataQuery","group":"grafana","spec":{}},"builtIn":true}}],"timeSettings":{"from":"now-1h","to":"now","autoRefresh":"5s"},"cursorSync":"Tooltip","links":[]}"""
        const val ANSWER = """{"results":{"A":{"status":200,"frames":[{"schema":{"name":"a","refId":"A","meta":{"type":"timeseries-multi","custom":{"resultType":"matrix"},"notices":[{"severity":"warning","text":"x"}],"stats":[{"displayName":"s","value":1}]},
            "fields":[{"name":"time","type":"time","typeInfo":{"frame":"time.Time"},"config":{"interval":60000}},{"name":"value","type":"number","labels":{"a":"b"},"config":{"displayNameFromDS":"x","unit":"s","custom":{}}},{"name":"name","type":"string"},{"name":"ok","type":"boolean"},
            {"name":"spanID","type":"string"},{"name":"tags","type":"other"},{"name":"level","type":"enum","config":{"type":{"enum":{"text":["a","b"]}}}}]},
            "data":{"values":[[1798372800000,1798372860000],[1.5,null],["x","y"],[true,false],["1","2"],[[{"key":"error","value":true}],null],[0,1]],"nanos":[[1,2]],"entities":[null,{"NaN":[0],"Inf":[1],"NegInf":[]}]}}]},"B":{"error":"no","status":400,"frames":[]}}}"""
        const val SETTINGS = """{"datasources":{"P":{"uid":"p","name":"P","type":"prometheus","isDefault":true,"meta":{"backend":true},"jsonData":{"a":1}}},"defaultDatasource":"P","namespace":"default","liveNamespaced":true,"oauth":{"github":{"name":"GitHub"}},
            "auth":{"disableLogin":false},"samlEnabled":true,"samlName":"S","loginHint":"x","passwordHint":"y","disableUserSignUp":true,"loginError":"z"}"""
        const val GEO = """{"type":"FeatureCollection","features":[{"type":"Feature","id":"a","properties":{"name":"A"},"geometry":{"type":"MultiPolygon","coordinates":[[[[0,0],[1,0],[1,1],[0,0]]]]}},{"type":"Feature","geometry":{"type":"GeometryCollection","geometries":[{"type":"Point","coordinates":[1,2]}]}}]}"""
        const val RULES = """{"data":{"groups":[{"name":"g","file":"F","folderUid":"f","interval":60,"rules":[{"uid":"a","name":"N","state":"firing","health":"ok","type":"alerting","duration":300,"keepFiringFor":60,"query":"up == 0","labels":{"severity":"page"},"annotations":{"summary":"s"},
            "lastEvaluation":"2026-12-27T11:59:00Z","evaluationTime":0.1,"alerts":[{"state":"Alerting (NoData)","activeAt":"2026-12-27T11:00:00Z","value":"B0: 1e+00, B1: 2e+00","labels":{"pod":"a"},"annotations":{}}]}]}]}}"""
        const val RULE = """{"for":"5m","keep_firing_for":"1h30m","labels":{"a":"b"},"grafana_alert":{"uid":"a","title":"t","condition":"C","id":4,"no_data_state":"OK","updated":"2026-12-27T11:59:00Z","updated_by":{"name":"x"},"notification_settings":{"receiver":"r"},
            "data":[{"refId":"A","datasourceUid":"p","relativeTimeRange":{"from":600,"to":0},"model":{"refId":"A","expr":"up"}},{"refId":"B","datasourceUid":"__expr__","model":{"refId":"B","type":"reduce","expression":"A","reducer":"last"}},
            {"refId":"M","datasourceUid":"__expr__","model":{"refId":"M","type":"math","expression":"${'$'}B * 2 > 1"}},{"refId":"C","datasourceUid":"__expr__","model":{"refId":"C","type":"threshold","expression":"M","conditions":[{"evaluator":{"type":"gt","params":[1,2]}}]}}]}}"""
        const val HISTORY = """{"schema":{"fields":[{"name":"time"},{"name":"line"},{"name":"labels"}]},"data":{"values":[[1798372800000,1798372800001],[{"previous":"Normal","current":"Alerting","values":{"B":1},"labels":{"a":"b"}},null],[{},{}]]}}"""
        const val SILENCES = """[{"id":"1","status":{"state":"active"},"startsAt":"2026-12-27T11:00:00Z","endsAt":"2026-12-28T13:00:00Z","createdBy":"x","comment":"y","matchers":[{"name":"a","value":"b.*","isRegex":true,"isEqual":true}]}]"""
    }
}
