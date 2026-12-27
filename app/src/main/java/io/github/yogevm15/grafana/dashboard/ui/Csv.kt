package io.github.yogevm15.grafana.dashboard.ui

import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Tables as text for a spreadsheet: raw numbers, times of the dashboard's time zone. Several tables are parted by an empty line. */
internal fun toCsv(frames: List<DisplayFrame>, zone: ZoneId): String = buildString {
    val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone)
    frames.forEachIndexed { n, frame ->
        if (n > 0) append("\r\n")
        val fields = frame.fields.filter { it.type != FieldType.FRAMES }
        fields.joinTo(this, ",", postfix = "\r\n") { quoted(it.name) }
        for (row in 0 until frame.rows) {
            fields.joinTo(this, ",", postfix = "\r\n") { field ->
                val value = field.field.values.getOrNull(row)
                when {
                    value == null -> ""
                    field.type == FieldType.TIME && value is Number -> time.format(Instant.ofEpochMilli(value.toLong()))
                    value is Double -> if (value.isNaN()) "" else if (value == Math.rint(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()
                    value is Frame -> ""
                    else -> quoted(value.toString())
                }
            }
        }
    }
}

private fun quoted(text: String): String {
    // A spreadsheet would run a text that looks like a formula.
    val safe = if (text.firstOrNull()?.let { it in "=+-@\t\r" } == true && text.toDoubleOrNull() == null) "'$text" else text
    return if (safe.any { it in ",\"\r\n" }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
}
