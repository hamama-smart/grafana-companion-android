package io.github.yogevm15.grafana.alerts.data

import android.content.res.Resources
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.RuleQuery
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONObject

/** The queries and expressions of a rule for people: "Last value of A", "B is above 5". */
internal fun wordsOf(nodes: List<RuleNode>, condition: String?,
    nameOf: (uid: String) -> String?, resources: Resources,
): List<RuleQuery> = nodes.map { node ->
    RuleQuery(
        node.refId, if (node.isExpression) null else nameOf(node.dataSource) ?: node.dataSource,
        if (node.isExpression) Words(resources).expression(node.model) else queryText(node.model), isCondition = node.refId == condition,
    )
}

/** What a data source is asked, in its own language. */
internal fun queryText(model: JSONObject): String =
    listOf("expr", "rawSql", "rawSQL", "sql", "rawQuery", "query", "target", "expression", "queryText").firstNotNullOfOrNull { key -> (model.opt(key) as? String)?.trim()?.ifEmpty { null } }
        ?: JSONObject().also { rest -> model.keys().asSequence().filter { it !in NOISE }.sorted().forEach { rest.put(it, model.get(it)) } }.toString()

private val NOISE = setOf("refId", "datasource", "intervalMs", "maxDataPoints", "hide", "instant", "range", "editorMode", "legendFormat", "key")

private class Words(private val resources: Resources) {
    fun expression(model: JSONObject): String = when (model.text("type")) {
        "reduce" -> reduced(model.text("reducer"), model.text("expression").plain())
        "threshold" -> compared(model.text("expression").plain(), limitOf(evaluatorOf(model)))
        "math" -> math(model.text("expression").orEmpty())
        "resample" -> say(R.string.alerts_data_resampled, model.text("expression").plain(), model.text("window").orEmpty())
        "classic_conditions" -> classic(model)
        else -> queryText(model)
    }

    private fun say(id: Int, vararg values: String) = resources.getString(id, *values)

    private fun String?.plain() = orEmpty().trim().let { t -> REFERENCE.replace(t) { it.groupValues[1].ifEmpty { it.groupValues[2] } } }

    private fun reduced(reducer: String?, of: String) = when (reducer) {
        "last" -> say(R.string.alerts_data_last, of)
        "mean", "avg" -> say(R.string.alerts_data_mean, of)
        "min" -> say(R.string.alerts_data_min, of)
        "max" -> say(R.string.alerts_data_max, of)
        "sum" -> say(R.string.alerts_data_sum, of)
        "count" -> say(R.string.alerts_data_count, of)
        "median" -> say(R.string.alerts_data_median, of)
        "diff" -> say(R.string.alerts_data_diff, of)
        else -> "${reducer.orEmpty()}($of)"
    }

    private fun compared(what: String, limit: Limit?): String {
        if (limit == null) return what
        val from = numberText(limit.from)
        return when (limit.comparison) {
            Comparison.ABOVE -> say(R.string.alerts_data_above, what, from)
            Comparison.AT_LEAST -> say(R.string.alerts_data_at_least, what, from)
            Comparison.BELOW -> say(R.string.alerts_data_below, what, from)
            Comparison.AT_MOST -> say(R.string.alerts_data_at_most, what, from)
            Comparison.EQUAL -> say(R.string.alerts_data_equal, what, from)
            Comparison.NOT_EQUAL -> say(R.string.alerts_data_not_equal, what, from)
            Comparison.WITHIN -> say(R.string.alerts_data_within, what, from, numberText(limit.to))
            Comparison.OUTSIDE -> say(R.string.alerts_data_outside, what, from, numberText(limit.to))
        }
    }

    /** The formula, only easier to read. */
    private fun math(text: String): String = text.plain()
        .replace(AND) { " ${say(R.string.alerts_data_and)} " }.replace(OR) { " ${say(R.string.alerts_data_or)} " }

    private fun classic(model: JSONObject): String = model.arr("conditions")?.objects().orEmpty().withIndex().joinToString(" ") { (i, c) ->
        val what = reduced(c.obj("reducer")?.text("type"), c.obj("query")?.arr("params")?.strings()?.firstOrNull().orEmpty())
        val evaluator = c.obj("evaluator")
        val said = if (evaluator?.text("type") == "no_value") say(R.string.alerts_data_no_value, what) else compared(what, limitOf(evaluator))
        if (i == 0) said
        else say(if (c.obj("operator")?.text("type") == "or") R.string.alerts_data_or else R.string.alerts_data_and) + " " + said.replaceFirstChar { it.lowercase() }
    }

    private companion object {
        val REFERENCE = Regex("""\$(?:\{([^}]+)\}|(\w+))""")
        val AND = Regex("""\s*&&\s*""")
        val OR = Regex("""\s*\|\|\s*""")
    }
}
