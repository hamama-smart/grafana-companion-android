package io.github.yogevm15.grafana.dashboard.panels.content

import io.github.yogevm15.grafana.alerts.data.epoch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** As Grafana answers, with every kind of state. */
internal val RULES = """
{"status":"success","data":{"groups":[
 {"name":"g","file":"Production","folderUid":"prod","rules":[
  {"uid":"r1","state":"firing","name":"High error rate on checkout","type":"alerting","labels":{"severity":"critical","team":"payments"},"annotations":{"__dashboardUid__":"abc","summary":"5xx"},
   "alerts":[{"labels":{"alertname":"High error rate on checkout","grafana_folder":"Production","severity":"critical","region":"eu-west-1","team":"payments"},"state":"Alerting","activeAt":"2026-12-27T11:35:00Z","value":"1"},
             {"labels":{"alertname":"High error rate on checkout","severity":"critical","region":"us-east-1","team":"payments"},"state":"Alerting","activeAt":"2026-12-27T10:15:00Z"},
             {"labels":{"region":"us-west-2"},"state":"Normal","activeAt":"0001-01-01T00:00:00Z"}]},
  {"uid":"r2","state":"pending","name":"Disk almost full","type":"alerting","labels":{"severity":"warning"},
   "alerts":[{"labels":{"instance":"db-3","severity":"warning","device":"/dev/nvme0n1"},"state":"Pending","activeAt":"2026-12-27T11:58:00Z"}]},
  {"uid":"r3","state":"inactive","name":"Queue age","type":"alerting","alerts":[{"labels":{},"state":"Normal (NoData)","activeAt":"2026-12-26T11:58:00Z"},{"labels":{"q":"1"},"state":"NoData","activeAt":"2026-12-26T11:58:00Z"}]},
  {"name":"job:rate5m","type":"recording"}]},
 {"name":"h","file":"Staging","folderUid":"stage","rules":[
  {"uid":"r4","state":"inactive","name":"certificate expires","alerts":[]},
  {"uid":"r5","state":"recovering","name":"Latency p99","type":"alerting","labels":{"team":"web"},"alerts":[{"labels":{"team":"web","severity":"info"},"state":"Recovering","activeAt":"2026-12-27T06:00:00Z"}]},
  {"uid":"r6","state":"inactive","name":"Broken query","type":"alerting","alerts":[{"labels":{"team":"web"},"state":"Error","activeAt":"2026-12-27T09:00:00Z"}]}]}
]}}
""".trimIndent()

class RulesTest {
    private val rules = parseRules(JSONObject(RULES))
    private fun shown(options: String, dashboard: String? = null) = filterRules(rules, AlertListOptions(JSONObject(options)) { it }, dashboard).map { it.uid }

    @Test fun readsRules() {
        assertEquals(listOf("r1", "r2", "r3", "r4", "r5", "r6"), rules.map { it.uid })
        with(rules[0]) {
            assertEquals(AlertState.FIRING, state)
            assertEquals("Production", folder)
            assertEquals("critical", severity)
            assertEquals(epoch("2026-12-27T10:15:00Z"), since)
            assertEquals(setOf("severity", "region", "team"), instances[0].ownLabels.keys)
        }
        assertEquals("info", rules[4].severity)
        assertTrue(parseRules(JSONObject("{}")).isEmpty())
        assertTrue(parseRules(JSONObject("""{"data":{"groups":[{"rules":[{}]}]}}""")).single().name.isEmpty())
        assertNull(epoch("0001-01-01T00:00:00Z"))
        assertNull(epoch("x"))
    }

    @Test fun filters() {
        assertEquals(listOf("r6", "r2", "r1", "r5"), shown("{}"))
        assertEquals(listOf("r1"), shown("""{"stateFilter":{"firing":true,"pending":false,"error":false,"recovering":false}}"""))
        assertEquals(listOf("r2"), shown("""{"alertName":"DISK"}"""))
        assertEquals(listOf("r6", "r5"), shown("""{"folder":{"uid":"stage","title":"Staging"}}"""))
        assertEquals(listOf("r1"), shown("""{"dashboardAlerts":true}""", "abc"))
        assertTrue(shown("""{"dashboardAlerts":true}""", null).isEmpty())
        assertEquals(listOf("r1"), shown("""{"alertInstanceLabelFilter":"{region=~\"eu.*\", team!=\"web\"}"}"""))
        assertEquals(listOf("r2", "r1", "r3"), shown("""{"folder":{"uid":"prod"},"stateFilter":{"noData":true}}"""))
        assertTrue("r4" in shown("""{"stateFilter":{"normal":true},"showInactiveAlerts":true}"""))
        assertFalse("r4" in shown("""{"stateFilter":{"normal":true}}"""))
    }

    @Test fun sorts() {
        assertEquals(listOf("r5", "r1", "r2", "r6"), shown("""{"sortOrder":2}"""))
        assertEquals(listOf("r1", "r6", "r2", "r5"), shown("""{"sortOrder":3}"""))
        assertEquals(listOf("r5", "r6", "r1", "r2"), shown("""{"sortOrder":4}"""))
        assertEquals(listOf("r2", "r1", "r6", "r5"), shown("""{"sortOrder":5}"""))
    }

    @Test fun groups() {
        val groups = groupInstances(filterRules(rules, AlertListOptions(JSONObject("{}")) { it }, null), listOf("team"))
        assertEquals(listOf(mapOf("team" to "web"), mapOf("team" to "payments"), emptyMap()), groups.map { it.first })
        assertEquals(listOf(2, 2, 1), groups.map { it.second.size })
    }

    @Test fun matchers() {
        val labels = mapOf("a" to "1", "b" to "xy")
        fun matches(text: String) = parseMatchers(text).also { assertTrue(it.isNotEmpty()) }.all { it.matches(labels) }
        assertTrue(matches("a=1"))
        assertTrue(matches("""{a="1",b=~"x."}"""))
        assertFalse(matches("b!~\"x.*\""))
        assertTrue(matches("c!=z"))
        assertFalse(matches("b=~\"[\""))
        assertTrue(parseMatchers("").isEmpty())
    }

    @Test fun durations() {
        assertEquals(600_000L, durationMs("10m"))
        assertEquals(600_000L, durationMs(null))
        assertEquals(7_200_000L, durationMs("2h"))
        assertEquals(300_000L, durationMs("soon"))
    }

    @Test fun queries() {
        assertEquals("api/search?type=dash-db&tag=a%20b&tag=c%26d", withQuery("api/search", listOf("type" to "dash-db", "query" to null, "x" to "", "tag" to "a b", "tag" to "c&d")))
        assertEquals("api/x", withQuery("api/x", emptyList()))
    }
}
