package io.github.yogevm15.grafana.alerts

import androidx.compose.runtime.mutableStateOf
import io.github.yogevm15.grafana.alerts.ui.rule.Coverage
import io.github.yogevm15.grafana.alerts.ui.rule.Quiet
import io.github.yogevm15.grafana.alerts.ui.rule.SilenceEnd
import io.github.yogevm15.grafana.alerts.ui.rule.Stretch
import io.github.yogevm15.grafana.alerts.ui.rule.annotationOf
import io.github.yogevm15.grafana.alerts.ui.rule.daysBetween
import io.github.yogevm15.grafana.alerts.ui.rule.distinctLabels
import io.github.yogevm15.grafana.alerts.ui.rule.matchersOf
import io.github.yogevm15.grafana.alerts.ui.rule.measured
import io.github.yogevm15.grafana.alerts.ui.rule.nameOf
import io.github.yogevm15.grafana.alerts.ui.rule.pickerDay
import io.github.yogevm15.grafana.alerts.ui.rule.quietBy
import io.github.yogevm15.grafana.alerts.ui.rule.reasonOf
import io.github.yogevm15.grafana.alerts.ui.rule.silencesOf
import io.github.yogevm15.grafana.alerts.ui.rule.stateOf
import io.github.yogevm15.grafana.alerts.ui.rule.stretches
import io.github.yogevm15.grafana.alerts.ui.rule.time
import io.github.yogevm15.grafana.alerts.ui.rule.timeOf
import io.github.yogevm15.grafana.alerts.ui.rule.turnsOf
import io.github.yogevm15.grafana.alerts.ui.rule.valueText
import io.github.yogevm15.grafana.alerts.ui.rule.InstanceList
import io.github.yogevm15.grafana.alerts.ui.rule.worstFirst
import io.github.yogevm15.grafana.alerts.ui.spanParts
import io.github.yogevm15.grafana.dashboard.HOUR
import io.github.yogevm15.grafana.dashboard.NOW
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

class RuleLogicTest {
    private val rule = Samples.latency
    private val jerusalem = ZoneId.of("Asia/Jerusalem")

    private fun ZoneId.ms(text: String) = LocalDateTime.parse(text).atZone(this).toInstant().toEpochMilli()
    private fun ZoneId.end(end: SilenceEnd, now: String): String =
        Instant.ofEpochMilli(end.time(ms(now), this)).atZone(this).toLocalDateTime().toString()

    /** Without the marks that keep directions and lines. */
    private fun plain(text: String?) = text?.filter { it !in "\u2060\u2066\u2068\u2069" }?.replace('\u00A0', ' ')

    @Test fun `ends of silences`() {
        val minutes = SilenceEnd.After(30, ChronoUnit.MINUTES)
        val eight = SilenceEnd.After(8, ChronoUnit.HOURS)
        val day = SilenceEnd.After(1, ChronoUnit.DAYS)
        val week = SilenceEnd.After(1, ChronoUnit.WEEKS)
        with(jerusalem) {
            assertEquals("2026-12-28T00:15", end(minutes, "2026-12-27T23:45"))
            assertEquals("2027-01-01T06:00", end(eight, "2026-12-31T22:00"))
            // Clocks go forward at 2:00 on 27 March 2026: hours stay hours, days keep the time of day.
            assertEquals("2026-03-27T08:00", end(eight, "2026-03-26T23:00"))
            assertEquals("2026-03-27T23:00", end(day, "2026-03-26T23:00"))
            assertEquals(23 * HOUR, day.time(ms("2026-03-26T23:00"), this) - ms("2026-03-26T23:00"))
            // Clocks go back at 2:00 on 25 October 2026.
            assertEquals("2026-10-25T06:00", end(eight, "2026-10-24T23:00"))
            assertEquals(25 * HOUR, day.time(ms("2026-10-24T12:00"), this) - ms("2026-10-24T12:00"))
            assertEquals("2026-10-28T12:00", end(week, "2026-10-21T12:00"))
            // A time that doesn't exist on that day is the first one that does.
            assertEquals("2026-03-27T03:30", end(day, "2026-03-26T02:30"))
        }
    }

    @Test fun `the next morning`() = with(jerusalem) {
        assertEquals("2026-12-28T09:00", end(SilenceEnd.Morning, "2026-12-27T14:30"))
        assertEquals("2026-12-28T09:00", end(SilenceEnd.Morning, "2026-12-27T23:59"))
        // Woken at three, "the morning" is this one.
        assertEquals("2026-12-28T09:00", end(SilenceEnd.Morning, "2026-12-28T03:00"))
        assertEquals("2026-12-28T09:00", end(SilenceEnd.Morning, "2026-12-28T05:59"))
        assertEquals("2026-12-29T09:00", end(SilenceEnd.Morning, "2026-12-28T06:00"))
        assertEquals("2026-03-27T09:00", end(SilenceEnd.Morning, "2026-03-26T22:00"))
        assertEquals(10 * HOUR, SilenceEnd.Morning.time(ms("2026-03-26T22:00"), this) - ms("2026-03-26T22:00"))
    }

    @Test fun `picked days and days apart`() {
        listOf("Pacific/Auckland", "America/Los_Angeles", "Asia/Jerusalem").map(ZoneId::of).forEach { zone ->
            val at = zone.ms("2026-12-31T00:30")
            assertEquals(zone.ms("2026-12-31T18:45"), timeOf(pickerDay(at, zone), 18, 45, zone))
            assertEquals(1, daysBetween(zone.ms("2026-12-30T23:59"), at, zone))
            assertEquals(0, daysBetween(at, zone.ms("2026-12-31T23:59"), zone))
            assertEquals(-1, daysBetween(at, zone.ms("2026-12-30T23:59"), zone))
        }
    }

    @Test fun `lengths of time`() {
        assertEquals(listOf(0 to 'm'), spanParts(30_000))
        assertEquals(listOf(30 to 's'), spanParts(30_000, withSeconds = true))
        assertEquals(listOf(1 to 'm', 30 to 's'), spanParts(90_000, withSeconds = true))
        assertEquals(listOf(12 to 'm'), spanParts(12 * MIN + 59_000))
        assertEquals(listOf(2 to 'h', 5 to 'm'), spanParts(125 * MIN))
        assertEquals(listOf(2 to 'h'), spanParts(2 * HOUR))
        assertEquals(listOf(1 to 'd'), spanParts(24 * HOUR + 5 * MIN))
        assertEquals(listOf(40 to 'd'), spanParts(40 * 24 * HOUR + 5 * HOUR))
        assertEquals(listOf(0 to 'm'), spanParts(-5))
    }

    @Test fun `names of instances`() {
        assertEquals(listOf("instance", "route"), distinctLabels(rule))
        assertEquals("web-1.example.com · /checkout", plain(nameOf(rule.instances[1], distinctLabels(rule))))
        assertEquals("shard 3 · eu", plain(nameOf(mapOf("shard" to "3", "zone" to "eu"), listOf("shard", "zone"))))
        val one = rule.copy(instances = rule.instances.take(1))
        assertEquals(listOf("instance", "route"), distinctLabels(one))
        assertEquals(emptyList<String>(), distinctLabels(rule.copy(instances = emptyList())))
        assertEquals(listOf(RuleState.FIRING, RuleState.PENDING, RuleState.NORMAL, RuleState.NORMAL), worstFirst(rule.instances).map { it.state })
        val quiet = listOf(rule.instances[1].copy(silencedBy = listOf("x")), rule.instances[1].copy(since = NOW))
        assertFalse(worstFirst(quiet).first().isSilenced)
    }

    @Test fun `a rule that is about to fire isn't quiet because of missing data somewhere`() {
        val waits = rule.instances.first { it.state == RuleState.PENDING }
        val missing = waits.copy(state = RuleState.NO_DATA, silencedBy = listOf("x"))
        assertFalse(rule.copy(state = RuleState.PENDING, instances = listOf(waits, missing)).isSilenced)
        assertTrue(rule.copy(state = RuleState.NO_DATA, instances = listOf(missing)).isSilenced)
    }

    @Test fun `what narrows the instances down can be taken away again`() {
        val query = mutableStateOf("node")
        val filter = mutableStateOf<RuleState?>(RuleState.FIRING)
        val calm = List(12) { RuleInstance(mapOf("host" to "node-$it"), RuleState.NORMAL, null, null) }
        val list = InstanceList(calm, listOf("host"), mutableStateOf(true), query, filter)
        // There were more of them, and some were firing, a moment ago.
        assertTrue(list.hasSearch)
        assertEquals(listOf(RuleState.FIRING to 0, RuleState.NORMAL to 12), list.counts)
        list.filter = null
        list.query = ""
        assertFalse(list.hasSearch)
        assertEquals(listOf(RuleState.NORMAL to 12), list.counts)
    }

    @Test fun `words of the rule`() {
        assertEquals("95% of requests to web-1.example.com take longer than half a second", annotationOf(rule, "summary"))
        assertEquals("95% of requests to ‹instance› take longer than half a second", annotationOf(rule.copy(instances = emptyList()), "summary"))
        assertEquals("Now …", annotationOf(rule.copy(instances = emptyList(), annotations = mapOf("summary" to "Now {{ \$values.A.Value }}")), "summary"))
        assertEquals("Plain", annotationOf(rule.copy(annotations = mapOf("summary" to " Plain ")), "summary"))
        assertNull(annotationOf(rule.copy(instances = emptyList(), annotations = emptyMap()), "summary"))
    }

    @Test fun values() {
        assertEquals("873 ms", plain(valueText("0.873", "s")))
        assertEquals("[ var='B' value=1 ]", valueText("[ var='B' value=1 ]", "s"))
        assertNull(valueText(" ", null))
        assertEquals(0.87, measured(Samples.history[1], "C")!!, 0.0)
        assertEquals(1.0, measured(Samples.history[1].copy(values = mapOf("C" to 1.0)), "C")!!, 0.0)
        assertNull(measured(Samples.history[1].copy(values = emptyMap()), "C"))
    }

    @Test fun `what a silence catches`() {
        val web1 = rule.instances[1]
        assertEquals(listOf(LabelMatcher("__alert_rule_uid__", "lat")), matchersOf(rule))
        assertEquals("""[__alert_rule_uid__="lat", instance="web-1.example.com", route="/checkout"]""", matchersOf(rule, web1).toString())
        assertEquals("""[alertname="InstanceDown", severity="critical"]""", matchersOf(Samples.fromPrometheus).toString())
        val other = rule.copy(id = RuleId(RuleSource.GRAFANA, "other"), name = "Other")
        val all = listOf(rule, other)
        assertEquals(Quiet(1, 4, 1, 0), quietBy(matchersOf(rule), rule, all))
        assertEquals(Quiet(1, 1, 1, 0), quietBy(matchersOf(rule, web1), rule, all))
        assertEquals(Quiet(0, 1, 1, 0), quietBy(matchersOf(rule, rule.instances[0]), rule, all))
        assertEquals(Quiet(1, 2, 1, 1), quietBy(listOf(LabelMatcher("instance", "web-1.*", isRegex = true)), rule, all))
        assertEquals(Quiet(0, 2, 1, 0), quietBy(listOf(LabelMatcher("instance", "web-1.*", isRegex = true, isEqual = false)), rule, all))
        // A label that isn't there is an empty one, as in Alertmanager. Patterns are for the whole value.
        assertTrue(Coverage(listOf(LabelMatcher("zone", ""))).covers(rule, web1))
        assertTrue(Coverage(listOf(LabelMatcher("zone", "eu", isEqual = false))).covers(rule, web1))
        assertFalse(Coverage(listOf(LabelMatcher("instance", "web", isRegex = true))).covers(rule, web1))
        assertFalse(Coverage(listOf(LabelMatcher("instance", "(", isRegex = true))).covers(rule, web1))
        assertFalse(Coverage(emptyList()).covers(rule, web1))
        assertTrue(Coverage(listOf(LabelMatcher("alertname", rule.name), LabelMatcher("grafana_folder", "Shop"))).covers(rule, web1))
    }

    @Test fun `silences of a rule`() {
        val own = Samples.silence
        val wide = own.copy(id = "wide", matchers = listOf(LabelMatcher("team", "payments")), ruleUid = null, endsAt = NOW + 5 * HOUR)
        val over = own.copy(id = "over", endsAt = NOW - 1)
        val others = own.copy(id = "others", ruleUid = "x", matchers = listOf(LabelMatcher("__alert_rule_uid__", "x")))
        val used = rule.copy(instances = rule.instances.map { it.copy(silencedBy = listOf("wide")) })
        assertEquals(listOf("wide", "s1"), silencesOf(used, listOf(own, wide, over, others), NOW).map { it.id })
        assertEquals(listOf("s1"), silencesOf(rule, listOf(own, wide, over, others), NOW).map { it.id })
    }

    @Test fun `states over time`() {
        val found = stretches(rule, Samples.history, NOW - 3 * HOUR, NOW)
        assertEquals(
            listOf(
                Stretch(RuleState.NORMAL, NOW - 180 * MIN, NOW - 123 * MIN), Stretch(RuleState.PENDING, NOW - 123 * MIN, NOW - 118 * MIN),
                Stretch(RuleState.FIRING, NOW - 118 * MIN, NOW - 100 * MIN), Stretch(RuleState.NORMAL, NOW - 100 * MIN, NOW - 12 * MIN),
                Stretch(RuleState.PENDING, NOW - 12 * MIN, NOW - 7 * MIN), Stretch(RuleState.FIRING, NOW - 7 * MIN, NOW),
            ), found,
        )
        // What happened before counts as it was left; a change right at the start is known by where it came from.
        assertEquals(RuleState.FIRING, stretches(rule, Samples.history, NOW - 110 * MIN, NOW).first().state)
        assertEquals(RuleState.FIRING, stretches(rule, listOf(Samples.change(5 * MIN, "Alerting", "Normal", RuleState.NORMAL)), NOW - HOUR, NOW).first().state)
        // Without any history, the instances say since when.
        assertEquals(
            listOf(Stretch(RuleState.NORMAL, NOW - HOUR, NOW - 12 * MIN), Stretch(RuleState.FIRING, NOW - 12 * MIN, NOW)), stretches(rule, emptyList(), NOW - HOUR, NOW),
        )
        assertEquals(emptyList<Stretch>(), stretches(rule, Samples.history, NOW, NOW))
        assertEquals(listOf(RuleState.PAUSED), stretches(rule.copy(state = RuleState.PAUSED, instances = emptyList()), emptyList(), NOW - HOUR, NOW).map { it.state })
    }

    @Test fun `changes at the same time are one`() {
        val turns = turnsOf(Samples.history)
        assertEquals(listOf(1, 1, 1, 1, 1, 1, 1, 1, 2, 2), turns.map { it.changes.size })
        assertEquals(RuleState.NO_DATA, stateOf("NoData"))
        assertEquals(RuleState.FIRING, stateOf("Alerting (Error)"))
        assertEquals(RuleState.NORMAL, stateOf(""))
        assertEquals("MissingSeries", reasonOf("Normal (MissingSeries)"))
        assertNull(reasonOf("Normal"))
    }
}
