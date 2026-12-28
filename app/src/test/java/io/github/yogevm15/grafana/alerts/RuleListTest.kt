package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.alerts.ui.list.RuleFilter
import io.github.yogevm15.grafana.alerts.ui.list.RuleList
import io.github.yogevm15.grafana.alerts.ui.list.RuleSearch
import io.github.yogevm15.grafana.alerts.ui.list.RuleSort
import io.github.yogevm15.grafana.alerts.ui.list.RuleStatus
import io.github.yogevm15.grafana.alerts.ui.list.RuleType
import io.github.yogevm15.grafana.alerts.ui.list.key
import io.github.yogevm15.grafana.alerts.ui.list.status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleListTest {
    private val rules = SampleAlerts.rules
    private fun found(search: String) = RuleSearch(search).let { s -> rules.filter(s::matches).map { it.name } }
    private fun shown(filter: RuleFilter, search: String = "") = RuleList.of(rules, filter, RuleSearch(search))
    private fun RuleList.names() = sections.flatMap { s -> s.groups.flatMap { g -> g.items.map { it.rule.name } } }

    @Test
    fun `plain words look at names, labels and folders`() {
        assertEquals(rules.size, found("").size)
        assertEquals(listOf("Disk almost full"), found("disk FULL"))
        assertEquals(listOf("Checkout latency above 500 ms"), found("payments"))
        assertEquals("labels of an instance", listOf("Checkout latency above 500 ms"), found("ap-south-1"))
        assertEquals(listOf("אחוז הכישלונות בבדיקות גבוה"), found("פיתוח"))
        assertEquals(listOf("Disk almost full"), found("\"almost full\""))
        assertEquals(emptyList<String>(), found("\"full almost\""))
        assertEquals("not one of the search words", emptyList<String>(), found("http://disk"))
    }

    @Test
    fun `knows Grafana's search words`() {
        assertEquals(listOf("Checkout latency above 500 ms", "Disk almost full", "KubePodCrashLooping"), found("state:firing"))
        assertEquals(found("state:firing"), found("STATE:alerting"))
        assertEquals("while it's being typed", found("state:firing"), found("state:fir"))
        assertEquals(rules.size, found("state:").size)
        assertEquals(listOf("Nightly backup is missing"), found("state:nodata"))
        assertEquals(listOf("Staging is down"), found("state:paused"))
        assertEquals(listOf("Disk almost full"), found("state:silenced"))
        assertEquals(5, found("state:firing state:pending").size)
        assertEquals(emptyList<String>(), found("state:nonsense"))
        assertEquals(listOf("Certificate expires in less than two weeks"), found("health:error"))
        assertEquals(listOf("Nightly backup is missing"), found("health:nodata"))
        assertEquals(2, found("type:recording").size)
        assertEquals(listOf("shop:conversion:rate1h"), found("type:recording folder:Shop"))
        assertEquals(listOf("Staging is down"), found("folder:\"Development\" group:staging"))
        assertEquals(found("folder:shop"), found("namespace:shop"))
        assertEquals(3, found("datasource:\"Mimir EU\"").size)
        assertEquals(listOf("Disk almost full"), found("rule:\"disk almost\""))
        assertEquals(listOf("Checkout latency above 500 ms"), found("dashboard:shop"))
    }

    @Test
    fun `finds by label`() {
        assertEquals(4, found("label:severity=critical").size)
        assertEquals("either of them", 5, found("label:severity=critical label:severity=info").size)
        assertEquals("both of them", listOf("Checkout latency above 500 ms"), found("label:severity=critical label:team=payments"))
        assertEquals(listOf("Checkout latency above 500 ms", "Error budget burns too fast"), found("label:team=~\"pay.*|search\""))
        assertEquals("a pattern that isn't done yet", rules.size, found("label:team=~\"pay(\"").size)
        assertEquals(3, found("label:team").size)
        assertTrue("Disk almost full" !in found("label:team!=platform"))
        assertEquals(listOf("Checkout latency above 500 ms"), found("label:\"region=eu-west-1\""))
    }

    @Test
    fun `puts problems first and the rest by folder`() {
        val list = shown(RuleFilter())
        assertEquals(RuleList.PROBLEMS, list.sections.first().key)
        assertEquals(
            listOf(
                "Checkout latency above 500 ms", "KubePodCrashLooping", "Certificate expires in less than two weeks", "Error budget burns too fast",
                "אחוז הכישלונות בבדיקות גבוה", "Nightly backup is missing", "Memory pressure",
            ),
            list.sections.first().groups.single().items.map { it.rule.name },
        )
        assertEquals("Grafana's own first", listOf(null, "Development", "Infrastructure", "Shop", "kubernetes"), list.sections.map { it.folder })
        assertEquals(listOf("ci", "staging"), list.sections[1].groups.map { it.name })
        assertEquals("a silenced one is taken care of", "Disk almost full", list.sections[2].groups.single().items.first().rule.name)
        assertEquals(rules.size, list.shown)
        val keys = list.sections.flatMap { s -> listOf(s.key) + s.groups.flatMap { g -> g.items.map { it.key } } }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `counts states among what matches everything else`() {
        val list = shown(RuleFilter(statuses = setOf(RuleStatus.PENDING), folders = setOf("Shop")))
        assertEquals(mapOf(RuleStatus.FIRING to 1, RuleStatus.PENDING to 1, RuleStatus.NORMAL to 2), list.counts)
        assertEquals(listOf("Error budget burns too fast"), list.names())
        assertEquals(rules.size, list.total)
        assertEquals(0, shown(RuleFilter(statuses = setOf(RuleStatus.FIRING)), "zebra").shown)
    }

    @Test
    fun `filters and sorts`() {
        assertEquals(9, shown(RuleFilter(labels = setOf("severity" to "critical", "severity" to "warning"))).shown)
        assertEquals(1, shown(RuleFilter(labels = setOf("severity" to "critical", "team" to "payments"))).shown)
        assertEquals(3, shown(RuleFilter(sources = setOf("mimir"))).shown)
        assertEquals(2, shown(RuleFilter(type = RuleType.RECORDING)).shown)
        assertEquals("Builds wait for more than 30 minutes", shown(RuleFilter(sort = RuleSort.NAME)).names().first())
        assertEquals("Error budget burns too fast", shown(RuleFilter(sort = RuleSort.CHANGED)).names().first())
        assertEquals(1, shown(RuleFilter(sort = RuleSort.CHANGED)).sections.size)
    }

    @Test
    fun `offers what there is to filter by`() {
        val choices = shown(RuleFilter()).choices
        assertEquals("Infrastructure" to 5, choices.folders.first().run { value to count })
        assertEquals(listOf("grafana", "mimir"), choices.sources.map { it.value })
        assertEquals(listOf("severity", "team"), choices.labels.map { it.first })
        assertEquals("worst first", listOf("critical", "warning", "info"), choices.labels.first().second.map { it.value })
        assertEquals(2, choices.recording)
    }

    @Test
    fun `the search of a link chooses what has a chip`() {
        val (filter, rest) = RuleFilter.ofSearch("state:firing type:alerting folder:\"My team\" disk")
        assertEquals(RuleFilter(statuses = setOf(RuleStatus.FIRING), type = RuleType.ALERTING), filter)
        assertEquals("folder:\"My team\" disk", rest)
        assertEquals(RuleFilter() to "", RuleFilter.ofSearch(""))
        assertEquals("state:nonsense", RuleFilter.ofSearch("state:nonsense").second)
    }

    @Test
    fun `a filter is saved`() {
        val filter = RuleFilter(setOf(RuleStatus.FIRING), setOf("Shop, \"old\"", ""), setOf("mimir"), setOf("a" to "b=c"), RuleType.RECORDING, RuleSort.CHANGED)
        assertEquals(filter, RuleFilter.fromJson(filter.toJson()))
        assertEquals(RuleFilter(), RuleFilter.fromJson(RuleFilter().toJson()))
        assertEquals(RuleFilter(), RuleFilter.fromJson("broken"))
        assertEquals(5, filter.sheetCount)
        assertEquals(RuleFilter(sort = RuleSort.CHANGED), filter.cleared())
    }

    @Test
    fun `rules with the same name stay apart`() {
        assertNotEquals(RuleId("p", null, "a/b", "c", "d").key(), RuleId("p", null, "a", "b/c", "d").key())
        val twin = rules.last()
        val list = RuleList.of(listOf(twin, twin, twin), RuleFilter(), RuleSearch(""))
        assertEquals(3, list.sections.single().groups.single().items.map { it.key }.toSet().size)
        assertEquals(RuleStatus.ERROR, twin.copy(error = "bad query").status)
    }

    @Test
    fun `folders and groups with a colon in their names stay apart`() {
        fun place(folder: String, group: String) = rules.last().copy(folder = folder, group = group, id = RuleId("mimir", null, folder, group, "r"))
        val list = RuleList.of(listOf(place("a", "b:c"), place("a", "x"), place("a:b", "c"), place("a:b", "x")), RuleFilter(), RuleSearch(""))
        val keys = list.sections.flatMap { s -> s.groups.map { it.key } }
        assertEquals(keys, keys.distinct())
    }

    @Test
    fun `finds words without their accents`() {
        val cafe = rules.first().copy(name = "Café résumé")
        assertTrue(RuleSearch("cafe resume").matches(cafe))
        assertTrue(RuleSearch("CAFÉ").matches(cafe))
        assertTrue(RuleSearch("café").matches(cafe.copy(name = "Cafe")))
    }

    @Test
    fun `thousands of rules are arranged quickly`() {
        val many = List(5000) { i -> rules[i % rules.size].let { it.copy(id = it.id.copy(uid = "r$i"), folder = "Folder ${i % 200}", group = "g${i % 7}") } }
        RuleList.of(many, RuleFilter(), RuleSearch(""))
        val start = System.nanoTime()
        assertEquals(5000, RuleList.of(many, RuleFilter(), RuleSearch("")).shown)
        assertTrue("took ${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 2_000_000_000)
    }
}
