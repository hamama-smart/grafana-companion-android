package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.alerts.data.ChartPlan
import io.github.yogevm15.grafana.alerts.data.Comparison
import io.github.yogevm15.grafana.alerts.data.Definition
import io.github.yogevm15.grafana.alerts.data.LabelTest
import io.github.yogevm15.grafana.alerts.data.Silencing
import io.github.yogevm15.grafana.alerts.data.chartSpan
import io.github.yogevm15.grafana.alerts.data.comparisonIn
import io.github.yogevm15.grafana.alerts.data.constant
import io.github.yogevm15.grafana.alerts.data.durationMs
import io.github.yogevm15.grafana.alerts.data.isRuleList
import io.github.yogevm15.grafana.alerts.data.labelsIn
import io.github.yogevm15.grafana.alerts.data.linesOf
import io.github.yogevm15.grafana.alerts.data.numberText
import io.github.yogevm15.grafana.alerts.data.parseAlertAnnotations
import io.github.yogevm15.grafana.alerts.data.parseHistory
import io.github.yogevm15.grafana.alerts.data.parseRuleGroups
import io.github.yogevm15.grafana.alerts.data.parseSilences
import io.github.yogevm15.grafana.alerts.data.planOf
import io.github.yogevm15.grafana.alerts.data.readingOf
import io.github.yogevm15.grafana.alerts.data.ruleOfPath
import io.github.yogevm15.grafana.alerts.data.searchOfPath
import io.github.yogevm15.grafana.alerts.data.toPath
import io.github.yogevm15.grafana.alerts.data.valueText
import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.NOW
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.numbers
import io.github.yogevm15.grafana.dashboard.query.DataSourceInfo
import io.github.yogevm15.grafana.dashboard.times
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertDataTest {
    private val grafana = RuleSource("grafana", "Grafana", "grafana")
    private val prometheus = RuleSource("prom", "Prometheus", "prometheus")

    // Rules

    private fun groups(vararg rules: String, file: String = "Shop") = JSONObject(
        """{"data":{"groups":[{"name":"g","file":"$file","folderUid":"shop","interval":60,"rules":[${rules.joinToString()}]}]}}""",
    )

    @Test fun `rules of Grafana`() {
        val rules = parseRuleGroups(
            groups(
                """{"uid":"a","name":"Slow","state":"firing","health":"ok","type":"alerting","duration":300,"isPaused":false,"labels":{"severity":"page"},"lastEvaluation":"2026-12-27T11:59:00Z",
                "alerts":[{"state":"Normal","activeAt":"2026-12-27T08:00:00Z","value":"","labels":{"alertname":"Slow","grafana_folder":"Shop","severity":"page","pod":"b","__name__":"x"}},
                {"state":"Alerting (NoData)","activeAt":"2026-12-27T11:00:00Z","value":"1e+00","labels":{"alertname":"Slow","grafana_folder":"Shop","severity":"other","pod":"a"}}]}""",
                """{"uid":"b","name":"Gone","state":"inactive","health":"nodata","type":"alerting","isPaused":false,"alerts":[{"state":"NoData","activeAt":"2026-12-27T10:00:00Z","labels":{}}]}""",
                """{"uid":"c","name":"Broken","state":"inactive","health":"error","lastError":"no","type":"alerting","isPaused":false}""",
                """{"uid":"d","name":"Off","state":"inactive","health":"ok","type":"alerting","isPaused":true,"lastEvaluation":"0001-01-01T00:00:00Z"}""",
                """{"uid":"e","name":"m:x","health":"ok","type":"recording","isPaused":false}""",
            ),
            grafana,
        ).map { it.rule }
        assertEquals(listOf(RuleState.FIRING, RuleState.NO_DATA, RuleState.ERROR, RuleState.PAUSED, RuleState.NORMAL), rules.map { it.state })
        val slow = rules[0]
        assertEquals(RuleId("grafana", "a"), slow.id)
        assertEquals(300_000L, slow.pendingMs)
        assertEquals(60_000L, slow.intervalMs)
        assertEquals(NOW - HOUR, slow.since)
        assertEquals("page", slow.severity)
        // The worst first, and only with labels of their own.
        assertEquals(listOf(mapOf("severity" to "other", "pod" to "a"), mapOf("pod" to "b")), slow.instances.map { it.labels })
        assertEquals(listOf(null, null), slow.instances.map { it.value })
        assertNull(slow.instances[1].since)
        assertEquals("no", rules[2].error)
        assertNull(rules[3].lastEvaluation)
        assertTrue(rules[4].isRecording)
        assertTrue(parseRuleGroups(JSONObject("""{"data":{"groups":null}}"""), grafana).isEmpty())
        assertTrue(parseRuleGroups(JSONObject(), grafana).isEmpty())
    }

    @Test fun `rules of a data source have ids of their own`() {
        val burn = { query: String -> """{"name":"Burn","state":"firing","type":"alerting","query":"$query","alerts":[{"state":"firing","value":"8.125e+02","labels":{"alertname":"Burn"}}]}""" }
        val rules = parseRuleGroups(groups(burn("a > 1"), burn("a > 2"), burn("a > 2"), file = "x.yml"), prometheus)
        assertEquals(3, rules.map { it.rule.id }.distinct().size)
        assertEquals(RuleId("prom", null, "x.yml", "g", "Burn"), rules[0].rule.id)
        assertEquals(rules.map { it.rule.id }, parseRuleGroups(groups(burn("a > 1"), burn("a > 2"), burn("a > 2"), file = "x.yml"), prometheus).map { it.rule.id })
        assertEquals("812.5", rules[0].rule.instances[0].value)
        assertTrue(rules[0].saysPaused)
    }

    @Test fun `values and durations`() {
        assertEquals("812", valueText("8.12e+02", true))
        assertNull(valueText("1e+00", true))
        assertEquals("1", valueText("1e+00", false))
        assertEquals("3, 0.5", valueText("B0: 3e+00, B1: 5e-01", true))
        assertNull(valueText("", true))
        assertEquals(listOf("0", "12345679", "12.35", "0.001235", "-4", "∞", "NaN"), listOf(0.0, 12345678.9, 12.345678, 0.0012345678, -4.0, Double.POSITIVE_INFINITY, Double.NaN).map(::numberText))
        assertEquals(listOf(5400_000L, 86400_000L, 10_000L, 0L, 0L), listOf("1h30m", "1d", 10, null, "").map(::durationMs))
    }

    // Silences

    @Test fun `matches labels as Alertmanager does`() {
        val labels = mapOf("team" to "shop", "pod" to "a-1")
        fun test(name: String, value: String, isRegex: Boolean, isEqual: Boolean) = LabelTest(LabelMatcher(name, value, isRegex, isEqual)).matches(labels)
        assertTrue(test("team", "shop", false, true))
        assertFalse(test("team", "sho", true, true))
        assertTrue(test("pod", "a-.*", true, true))
        assertTrue(test("pod", "b|a-1", true, true))
        assertFalse(test("pod", "a-.*", true, false))
        assertTrue(test("gone", "", false, true))
        assertTrue(test("gone", ".*", true, true))
        assertFalse(test("gone", ".+", true, true))
        assertTrue(test("gone", "x", false, false))
        assertFalse(test("team", "(", true, true))
    }

    @Test fun `silences keep instances quiet`() {
        val silences = parseSilences(JSONArray(
            """[{"id":"1","status":{"state":"active"},"startsAt":"2026-12-27T11:00:00Z","endsAt":"2026-12-27T13:00:00Z","createdBy":"x","comment":"y","matchers":[{"name":"__alert_rule_uid__","value":"a","isRegex":false,"isEqual":true},{"name":"pod","value":"b.*","isRegex":true}]},
            {"id":"2","status":{"state":"expired"},"endsAt":"2026-12-27T11:30:00Z","matchers":[]},
            {"id":"3","status":{"state":"pending"},"startsAt":"2026-12-28T11:00:00Z","endsAt":"2026-12-28T13:00:00Z","matchers":[{"name":"alertname","value":"Slow"}]},
            {"id":"4","status":{"state":"active"},"endsAt":"2026-12-28T13:00:00Z","matchers":[{"name":"alertname","value":"DatasourceNoData"}]}]""",
        ))
        assertEquals(listOf("1", "3", "4"), silences.map { it.id })
        assertEquals("a", silences[0].ruleUid)
        assertTrue(silences[1].isPending && !silences[1].isActive)
        val rule = Rule(
            RuleId("grafana", "a"), grafana, "Slow", RuleState.FIRING, "Shop", "shop", "g", emptyMap(), emptyMap(),
            listOf(RuleInstance(mapOf("pod" to "b1"), RuleState.FIRING, 1, null), RuleInstance(mapOf("pod" to "c"), RuleState.FIRING, 1, null), RuleInstance(emptyMap(), RuleState.NO_DATA, 1, null)),
            null, null, null,
        )
        assertEquals(listOf(listOf("1"), emptyList(), listOf("4")), Silencing(silences).applyTo(rule).instances.map { it.silencedBy })
    }

    // Conditions

    private fun compared(text: String) = comparisonIn(text)?.let { c -> "${c.left} | " + (c.limit?.let { "${it.comparison} ${numberText(it.from)}" + if (it.to != it.from) "..${numberText(it.to)}" else "" } ?: c.right) }

    @Test fun `finds the comparison`() {
        mapOf(
            "up == 0" to "up | EQUAL 0",
            "sum(rate(x{a!=\"b > 1\"}[5m])) by (job) > 0.5" to "sum(rate(x{a!=\"b > 1\"}[5m])) by (job) | ABOVE 0.5",
            "(a / b) * 100 >= bool 14.4 * (1 - 0.999)" to "(a / b) * 100 | AT_LEAST 0.0144",
            "(node_filesystem < 5 * 60 and x == 0)" to "node_filesystem | BELOW 300",
            "5 < up" to "up | ABOVE 5",
            "a > b" to "a | b",
            "a > 5 # more > than" to "a | ABOVE 5",
            "a > 5\n  unless on(x) b" to "a | ABOVE 5",
            "\$A < 2 || \$A > 10" to "\$A | OUTSIDE 2..10",
            "\$A > 2 && \$A < 10" to "\$A | WITHIN 2..10",
            "\$A > 10 && \$B < 2" to "\$A | ABOVE 10",
            "a > -1" to "a | ABOVE -1",
        ).forEach { (text, expected) -> assertEquals(text, expected, compared(text)) }
        listOf("up", "absent(up)", "sum(x > 5)", "", "(", "a >", "\"a > 5\"", "band_total or_x").forEach { assertNull(it, compared(it)) }
        assertEquals(6.0, constant("2 * (1 + 2)")!!, 0.0)
        assertNull(constant("2 * x"))
        assertNull(constant("1 / 0"))
    }

    private fun query(ref: String, expr: String, source: String = "prom") =
        """{"refId":"$ref","datasourceUid":"$source","relativeTimeRange":{"from":600,"to":0},"model":{"refId":"$ref","expr":${JSONObject.quote(expr)},"instant":true}}"""

    private fun expression(ref: String, type: String, more: String) = """{"refId":"$ref","datasourceUid":"__expr__","model":{"refId":"$ref","type":"$type",$more}}"""

    private fun plan(condition: String, vararg data: String): ChartPlan? {
        val written = Definition.ofRuler(JSONObject("""{"for":"5m","grafana_alert":{"uid":"a","title":"t","condition":"$condition","data":[${data.joinToString()}]}}"""))!!
        return planOf(written.nodes, written.condition) { if (it == "prom") "prometheus" else "mysql" }
    }

    private fun ChartPlan?.text() = this?.let { p -> p.queries.joinToString { q -> q.refId + (if (q.isHidden) "-" else "") + ":" + (q.model.opt("expr") ?: q.model.opt("expression")) } + " " + p.limit?.run { "$comparison $from $to" } + " " + p.reducer }

    @Test fun `draws what a condition looks at`() {
        val last = expression("B", "reduce", """"expression":"A","reducer":"last"""")
        val above = """"conditions":[{"evaluator":{"type":"gt","params":[5]}}]"""
        assertEquals("A:up ABOVE 5.0 5.0 lastNotNull", plan("C", query("A", "up"), last, expression("C", "threshold", """"expression":"B",$above""")).text())
        assertEquals("A:up BELOW 3.0 3.0 lastNotNull", plan("C", query("A", "up"), last, expression("C", "math", """"expression":"${'$'}{B} < 3"""")).text())
        // A comparison whose result is compared again.
        assertEquals("A:up BELOW 3.0 3.0 lastNotNull", plan("D", query("A", "up"), last, expression("C", "math", """"expression":"${'$'}B < 3""""), expression("D", "threshold", """"expression":"C",$above""")).text())
        assertEquals(
            "A-:x, C-:y, M0:\${A} / \${C} * 100 ABOVE 5.0 5.0 null",
            plan("E", query("A", "x"), query("C", "y"), last, expression("D", "math", """"expression":"${'$'}B / ${'$'}C * 100""""), expression("E", "threshold", """"expression":"D",$above""")).text(),
        )
        assertEquals("A:x, C:y null null", plan("D", query("A", "x"), query("C", "y"), expression("D", "math", """"expression":"${'$'}A > ${'$'}C"""")).text())
        val classic = { type: String, params: String -> expression("B", "classic_conditions", """"conditions":[{"evaluator":{"type":"$type","params":$params},"query":{"params":["A"]},"reducer":{"type":"avg"}}]""") }
        assertEquals("A:up OUTSIDE 1.0 9.0 mean", plan("B", query("A", "up"), classic("outside_range", "[9,1]")).text())
        assertEquals("A:up null mean", plan("B", query("A", "up"), classic("no_value", "[]")).text())
        // Taken over from Prometheus: the comparison is in the query.
        assertEquals(
            "D0:up EQUAL 0.0 0.0 null",
            plan("C", query("query", "up == 0"), expression("math", "math", """"expression":"is_number(${'$'}query) || is_nan(${'$'}query)""""), expression("C", "threshold", """"expression":"math",$above""")).text(),
        )
        assertEquals(true, plan("A", query("A", "up"))!!.queries[0].model.opt("range"))
        assertEquals("A:up null null", plan("A", query("A", "up")).text())
        // Nothing to go by still shows the data, and rules that go around in circles end.
        assertEquals("A:up null null", plan("X", query("A", "up")).text())
        assertEquals("A:up null null", plan("B", query("A", "up"), expression("B", "math", """"expression":"${'$'}B + 1"""")).text())
        assertNull(plan("B", expression("B", "math", """"expression":"1 == 1"""")))
        val source = DataSourceInfo("prom", "Prometheus", "prometheus", true, true, JSONObject())
        assertEquals("D0:sum(x) ABOVE 3.0 3.0 null", planOf("sum(x) > 3 and y", source).text())
        assertEquals("D0:a, D1:b null null", planOf("a > b", source).text())
    }

    @Test fun `shows enough time`() {
        assertEquals(HOUR, chartSpan(600_000, 0, null, NOW))
        assertEquals(6 * HOUR, chartSpan(3 * HOUR, 0, null, NOW))
        assertEquals(24 * HOUR, chartSpan(24 * HOUR, 0, null, NOW))
        assertEquals(9 * HOUR, chartSpan(0, 3 * HOUR, null, NOW))
        assertEquals(10 * HOUR, chartSpan(0, 0, NOW - 8 * HOUR, NOW))
        assertEquals(HOUR, chartSpan(0, 0, NOW - 300 * HOUR, NOW))
    }

    @Test fun `names lines by what differs`() {
        fun line(ref: String, vararg labels: Pair<String, String>) = Frame(null, ref, listOf(times(3), numbers("Value", 1, 2, 3, labels = mapOf(*labels))))
        fun names(lines: List<Frame>?) = lines?.map { it.fields[1].config.displayNameFromDS }
        val two = listOf(line("A", "__name__" to "up", "instance" to "a", "job" to "x"), line("A", "__name__" to "up", "instance" to "b", "job" to "y"))
        assertEquals(listOf("a", "b"), names(linesOf(two, emptyList())))
        // Those that fire come first.
        assertEquals(listOf("b", "a"), names(linesOf(two, listOf(RuleInstance(mapOf("instance" to "b"), RuleState.FIRING, 1, null)))))
        assertEquals(listOf("a, x"), names(linesOf(two.take(1), emptyList())))
        assertEquals(listOf("used", "B"), names(linesOf(listOf(line("A"), line("B")), emptyList(), mapOf("A" to "used"))))
        assertNull(linesOf(listOf(Frame(null, "A", listOf(numbers("n", 1)))), emptyList()))
        assertEquals(12, linesOf(List(100) { line("A", "i" to "$it") }, listOf(RuleInstance(mapOf("i" to "70"), RuleState.FIRING, 1, null)))!!.size)
        assertEquals("3", readingOf(RuleInstance(mapOf("instance" to "b", "job" to "y"), RuleState.FIRING, 1, null), linesOf(two, emptyList())!!, "lastNotNull", 0))
        assertEquals("2", readingOf(RuleInstance(emptyMap(), RuleState.FIRING, 1, null), two.take(1), "mean", 0))
        assertNull(readingOf(RuleInstance(emptyMap(), RuleState.FIRING, 1, null), two, "mean", 0))
    }

    // History

    @Test fun `reads histories`() {
        fun states(time: String) = JSONObject(
            """{"schema":{"fields":[{"name":"time"},{"name":"text"},{"name":"prev"},{"name":"next"},{"name":"data"}]},
            "data":{"values":[[$time,1798372700000],["Disk {a} is full {alertname=Disk, instance=a:1, path=/x, y} - B=2.0","x"],["Pending","Normal"],["Alerting (NoData)","Pending"],["{\"values\":{\"B\":2,\"C\":null}}","{}"]]}}""",
        )
        for (time in listOf("1798372740000", "1798372740000000", "1798372740000000000")) {
            val history = parseHistory(states(time), NOW)!!
            assertEquals(StateChange(1798372740000, "Pending", "Alerting (NoData)", RuleState.NO_DATA, mapOf("instance" to "a:1", "path" to "/x, y"), mapOf("B" to 2.0)), history[0])
            assertEquals(RuleState.PENDING, history[1].state)
        }
        assertNull(parseHistory(states("9056204850173"), NOW))
        assertEquals(emptyList<StateChange>(), parseHistory(JSONObject("{}"), NOW))
        val loki = JSONObject("""{"schema":{"fields":[{"name":"time"},{"name":"line"},{"name":"labels"}]},"data":{"values":[[1798372740000],[{"previous":"Normal","current":"Error","values":{"A":1},"labels":{"pod":"x"}}],[{}]]}}""")
        assertEquals(listOf(StateChange(1798372740000, "Normal", "Error", RuleState.ERROR, mapOf("pod" to "x"), mapOf("A" to 1.0))), parseHistory(loki, NOW))
        assertEquals(emptyMap<String, String>(), labelsIn("No labels {} - no data"))
        val annotations = JSONArray(
            """[{"alertId":1,"newState":"Alerting","prevState":"Normal","time":5,"text":"x {a=b} - B=1","data":{"values":{"B":1}}},{"alertId":2,"newState":"Alerting","time":6,"text":""},
            {"alertId":2,"alertUID":"u","newState":"Normal","time":9,"text":""},{"alertId":1,"time":7,"text":"by hand"}]""",
        )
        assertEquals(listOf(9L, 5L), parseAlertAnnotations(annotations, "u", 1).map { it.time })
    }

    // Addresses

    @Test fun `rules in addresses`() {
        assertEquals(RuleId("grafana", "ab-1"), ruleOfPath("/alerting/grafana/ab-1/view?tab=history&returnTo=%2Falerting%2Flist"))
        assertEquals("alerting/grafana/ab-1/view", RuleId("grafana", "ab-1").toPath())
        val id = RuleId("Prom / EU", null, "/etc/a.yml", "g \$1", "100% up?", "1f")
        assertEquals(id, ruleOfPath(id.toPath()))
        assertEquals("Prom / EU", ruleOfPath(id.copy(source = "uid").toPath("Prom / EU"))?.source)
        assertEquals(
            RuleId("Prom", null, "/etc/a.yml", "g\$x", "Down"),
            ruleOfPath("alerting/Prom/${java.net.URLEncoder.encode("pri\$Prom\$\u001fetc\u001fa.yml\$g_DOLLAR_x\$Down\$-123", "UTF-8")}/view"),
        )
        assertEquals(RuleId("Prom", null, "ns", "g", ""), ruleOfPath("alerting/Prom/cri\$Prom\$ns\$g\$123/view"))
        listOf("alerting/ab/edit", "alerting/list", "alerting/grafana/new", "alerting/silence/new", "alerting//x/view", "d/abc", "", "alerting/x/pri\$y/view").forEach { assertNull(it, ruleOfPath(it)) }
        assertTrue(isRuleList("/alerting/list?search=x"))
        assertTrue(isRuleList("alerting"))
        assertFalse(isRuleList("alerting/silences"))
        assertEquals("state:firing label:a=b c", searchOfPath("alerting/list?search=state%3Afiring+label:a%3Db%20c"))
        assertEquals("disk", searchOfPath("alerting/list?queryString=disk&view=grouped"))
        assertEquals("", searchOfPath("alerting/list"))
    }
}
