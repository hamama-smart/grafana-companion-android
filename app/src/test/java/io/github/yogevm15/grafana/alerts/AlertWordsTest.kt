package io.github.yogevm15.grafana.alerts

import io.github.yogevm15.grafana.alerts.data.Definition
import io.github.yogevm15.grafana.alerts.data.wordsOf
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlertWordsTest {
    private fun words(vararg models: String): List<String> {
        val data = models.withIndex().joinToString { (i, m) -> """{"refId":"${'A' + i}","datasourceUid":"${if ("\"type\"" in m) "__expr__" else "prom"}","model":{"refId":"${'A' + i}",$m}}""" }
        val written = Definition.ofRuler(JSONObject("""{"grafana_alert":{"uid":"a","condition":"B","data":[$data]}}"""))!!
        val words = wordsOf(written.nodes, written.condition, { "Prometheus".takeIf { _ -> it == "prom" } }, RuntimeEnvironment.getApplication().resources)
        assertEquals(listOf("Prometheus", null), words.take(2).map { it.dataSource })
        assertEquals(listOf(false, true), words.take(2).map { it.isCondition })
        return words.map { it.text }
    }

    private fun threshold(type: String, vararg params: Number) = """"type":"threshold","expression":"B","conditions":[{"evaluator":{"type":"$type","params":[${params.joinToString()}]}}]"""

    private val all = arrayOf(
        """"expr":" up """", """"type":"reduce","expression":"A","reducer":"last"""", threshold("gt", 5), threshold("within_range", 0.5, 9),
        """"type":"math","expression":"${'$'}A > 5&&${'$'}{B} < 2 || ${'$'}A == 0"""", """"type":"resample","expression":"A","window":"10s","downsampler":"mean"""",
        """"type":"classic_conditions","conditions":[{"evaluator":{"type":"gt","params":[1]},"operator":{"type":"and"},"query":{"params":["A"]},"reducer":{"type":"avg"}},{"evaluator":{"type":"no_value"},"operator":{"type":"or"},"query":{"params":["B"]},"reducer":{"type":"max"}}]""",
        """"type":"reduce","expression":"A","reducer":"odd"""", """"scenarioId":"random_walk","maxDataPoints":5,"hide":false""",
    )

    @Test fun english() = assertEquals(
        listOf(
            "up", "Last value of A", "B is above 5", "B is between 0.5 and 9", "A > 5 and B < 2 or A == 0", "A, one value every 10s",
            "Average of A is above 1 or highest value of B has no value", "odd(A)", """{"scenarioId":"random_walk"}""",
        ),
        words(*all),
    )

    @Test @Config(qualifiers = "iw") fun hebrew() = {
        assertEquals("הערך האחרון של A", words(*all)[1])
        // The mark keeps the minus in front of the number.
        assertEquals("B מתחת ל־\u200E-5", words(all[0], threshold("lt", -5))[1])
    }
}
