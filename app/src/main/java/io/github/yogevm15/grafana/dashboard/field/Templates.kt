package io.github.yogevm15.grafana.dashboard.field

import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.DataLink
import io.github.yogevm15.grafana.dashboard.vars.ScopedVar

/**
 * What `${__field.…}`, `${__series.name}`, `${__value.…}` and `${__data.…}` stand for at one place in the data. These are
 * filled in here, for only here the data is at hand; everything else in a text is left to the dashboard's interpolator.
 */
internal class DataScope(
    private val env: FieldEnv,
    private val frame: Frame,
    private val frameIndex: Int,
    private val field: Field,
    private val name: () -> String,
    /** The fields of the frame as they are shown. */
    private val shown: () -> List<DisplayField> = { emptyList() },
    private val row: Int? = null,
    /** The value when it's worked out from many rows, and the calculation. */
    private val calculated: DisplayValue? = null,
    private val calc: String? = null,
) {
    fun at(row: Int?, calculated: DisplayValue? = null, calc: String? = null) = DataScope(env, frame, frameIndex, field, name, shown, row, calculated, calc)

    /** [format] is how to write what doesn't say it itself, "uriencode" in links. */
    fun fill(text: String, format: String? = null): String {
        if ('$' !in text && "[[" !in text) return text
        if ("__" !in text) return others(text, format)
        val out = StringBuilder()
        var done = 0
        for (match in VARIABLE.findAll(text)) {
            val variable = match.groupValues[1]
            if (variable !in OURS) continue
            out.append(others(text.substring(done, match.range.first), format))
            val value = value(variable, match.groupValues[2])
            out.append(if (value === UNKNOWN) match.value else written(value, match.groupValues[3].ifEmpty { format }))
            done = match.range.last + 1
        }
        return out.append(others(text.substring(done), format)).toString()
    }

    private fun others(text: String, format: String?): String {
        if ('$' !in text && "[[" !in text) return text
        val filled = env.interpolator.replace(text, if (calc == null) emptyMap() else mapOf("__calc" to ScopedVar(calc)), format)
        if ("__" !in filled) return filled
        return TIME.replace(filled) { match ->
            when (match.groupValues[1].ifEmpty { match.groupValues[2] }) {
                "from" -> env.from.toString()
                "to" -> env.to.toString()
                else -> "from=${env.from}&to=${env.to}"
            }
        }
    }

    private fun value(variable: String, path: String): Any? {
        val steps = steps(path)
        val first = steps.firstOrNull() ?: return if (variable == "__value") ofValue(null) else if (variable == "__calc") calc ?: UNKNOWN else UNKNOWN
        return when (variable) {
            "__field" -> ofField(field, steps)
            "__series" -> if (first == "name") frameName(frame, frameIndex) else UNKNOWN
            "__value" -> ofValue(first)
            "__data" -> if (row == null) UNKNOWN else when (first) {
                "name" -> frame.name
                "refId" -> frame.refId
                "fields" -> steps.getOrNull(1)?.let { cell(it)?.let { value -> part(value, steps.getOrNull(2)) } }
                else -> null
            }
            else -> UNKNOWN
        }
    }

    private fun ofField(field: Field, steps: List<String>): Any? = when (steps[0]) {
        "name" -> field.name
        "displayName" -> name()
        "labels", "formattedLabels" -> when (val label = steps.getOrNull(1)) {
            null -> labelText(field.labels, withBraces = false)
            "__values" -> field.labels.values.sorted().joinToString(", ")
            else -> field.labels[label]
        }
        else -> null
    }

    private fun ofValue(part: String?): Any? {
        if (calculated != null) return when (part) {
            "numeric", "raw" -> calculated.numeric
            "time" -> ""
            else -> calculated.full
        }
        if (row == null) return UNKNOWN
        val value = field.values.getOrNull(row)
        return when (part) {
            "time" -> frame.time?.values?.getOrNull(row)
            "raw" -> value
            "numeric", "text" -> part(shownValue(field, value), part)
            else -> shownValue(field, value).full
        }
    }

    private fun shownValue(field: Field, value: Any?): DisplayValue =
        shown().firstOrNull { it.field === field }?.display(value) ?: DisplayValue(textOf(value), numberOf(value))

    /** The value in this row of the field called, numbered, renamed or labeled [key]. */
    private fun cell(key: String): DisplayValue? {
        val field = frame.fields.firstOrNull { it.name == key }
            ?: key.toIntOrNull()?.let { frame.fields.getOrNull(it) }
            ?: shown().firstOrNull { it.config.displayName == key }?.field
            ?: frame.fields.firstOrNull { it.labels["name"] == key }
            ?: return null
        return shownValue(field, field.values.getOrNull(row ?: 0))
    }

    private fun part(value: DisplayValue, part: String?): Any? = when (part) {
        null -> value.full
        "text" -> value.text
        "numeric" -> value.numeric
        "prefix" -> value.prefix
        "suffix" -> value.suffix
        "percent" -> value.percent
        else -> null
    }

    private fun written(value: Any?, format: String?): String {
        val text = textOf(value)
        return when (format) {
            null, "raw", "text", "glob", "csv", "pipe" -> text
            "uriencode" -> encodeUri(text, ";,/?:@&=+$#")
            "percentencode" -> encodeUri(text, "")
            else -> "\${value:$format}".let { template ->
                env.interpolator.replace(template, mapOf("value" to ScopedVar(value, text))).let { if (it == template) text else it }
            }
        }
    }

    private companion object {
        val UNKNOWN = Any()
        val OURS = setOf("__field", "__series", "__value", "__data", "__calc")
        val VARIABLE = Regex("""\$\{(\w+)(?:\.([^:}]+))?(?::([^}]+))?\}""")
        val TIME = Regex("""\$\{__(from|to|url_time_range)\}|[$]__(from|to|url_time_range)\b""")
        private val STEP = Regex("""\[\s*"([^"]*)"\s*\]|\[\s*'([^']*)'\s*\]|\[([^\]]*)\]|([^.\[\]]+)""")

        /** `fields["a b"].text` and `labels.job` in pieces. */
        fun steps(path: String): List<String> =
            if (path.isEmpty()) emptyList() else STEP.findAll(path).map { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty() }.toList()
    }
}

private const val PLAIN = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~"

/** `encodeURI` when [keep] has what separates the parts of an address, else `encodeURIComponent`; both also for !'()*. */
internal fun encodeUri(text: String, keep: String): String {
    if (text.all { it in PLAIN || it in keep }) return text
    return buildString {
        for (byte in text.toByteArray()) {
            val c = (byte.toInt() and 0xFF).toChar()
            if (c in PLAIN || c in keep) append(c) else append('%').append("0123456789ABCDEF"[c.code shr 4]).append("0123456789ABCDEF"[c.code and 15])
        }
    }
}

/** The links of a field at the place [scope] is about. Those that would run a script are left out. */
internal fun DataScope.links(links: List<DataLink>): List<ResolvedLink> = links.mapNotNull { link ->
    val url = fill(link.url.replace("\n", "").trim(), "uriencode")
    if (url.isEmpty() || SCRIPT.containsMatchIn(url)) null else ResolvedLink(fill(link.title).ifBlank { url }, url, link.targetBlank, link.oneClick)
}

private val SCRIPT = Regex("""^[\s\u0000-\u001f]*(javascript|data|vbscript)\s*:""", RegexOption.IGNORE_CASE)

private val CELL = Regex("""\$\{__cell_(\d+)([^}]*)\}|\[\[__cell_(\d+)([^\]]*)\]\]|[$]__cell_(\d+)(\S*)""")

/** Writes the old `$__cell_0` as `${__data.fields[0]}`. */
internal fun withoutCells(text: String): String = if ("__cell_" !in text) text else CELL.replace(text) { m ->
    val (a, a2, b, b2, c, c2) = m.destructured
    "\${__data.fields[${a + b + c}]${a2 + b2 + c2}}"
}
