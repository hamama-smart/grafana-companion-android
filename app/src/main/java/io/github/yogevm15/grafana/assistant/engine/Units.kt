package io.github.yogevm15.grafana.assistant.engine

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Formats numbers with Grafana's unit ids ("bytes", "percent", "s"…). Unknown ids are shown as a suffix, as Grafana does. */
class ValueFormat(unit: String?, private val decimals: Int? = null) {
    private val unit = unit?.trim().orEmpty()

    fun format(v: Double): String = parts(v).let { (n, u) ->
        when {
            u.isEmpty() -> n
            this.unit.startsWith("currency") || this.unit.startsWith("prefix:") ->
                if (n.startsWith("-")) "-$u${n.drop(1)}" else u + n
            u == "%" || u.startsWith("°") -> n + u
            else -> "$n $u"
        }
    }

    /** The number and its unit, which large displays show in different sizes. */
    fun parts(v: Double): Pair<String, String> {
        if (v.isNaN()) return "–" to ""
        if (v.isInfinite()) return (if (v > 0) "∞" else "-∞") to ""
        return when (unit) {
            "", "none", "string" -> number(v) to ""
            "short", "locale" -> if (unit == "locale") number(v, grouped = true) to "" else scaled(v, 1000.0, SHORT)
            "percent" -> number(v) to "%"
            "percentunit" -> number(v * 100) to "%"
            "bytes" -> scaled(v, 1024.0, IEC.map { it + "B" })
            "decbytes" -> scaled(v, 1000.0, SI.map { it + "B" })
            "bits" -> scaled(v, 1024.0, IEC.map { it + "b" })
            "decbits" -> scaled(v, 1000.0, SI.map { it + "b" })
            "kbytes" -> scaled(v * 1024, 1024.0, IEC.map { it + "B" })
            "mbytes" -> scaled(v * 1024 * 1024, 1024.0, IEC.map { it + "B" })
            "gbytes" -> scaled(v * 1024 * 1024 * 1024, 1024.0, IEC.map { it + "B" })
            "deckbytes" -> scaled(v * 1e3, 1000.0, SI.map { it + "B" })
            "decmbytes" -> scaled(v * 1e6, 1000.0, SI.map { it + "B" })
            "decgbytes" -> scaled(v * 1e9, 1000.0, SI.map { it + "B" })
            "binBps" -> scaled(v, 1024.0, IEC.map { it + "B/s" })
            "Bps" -> scaled(v, 1000.0, SI.map { it + "B/s" })
            "binbps" -> scaled(v, 1024.0, IEC.map { it + "b/s" })
            "bps" -> scaled(v, 1000.0, SI.map { it + "b/s" })
            "KBs" -> scaled(v * 1e3, 1000.0, SI.map { it + "B/s" })
            "MBs" -> scaled(v * 1e6, 1000.0, SI.map { it + "B/s" })
            "Kbits" -> scaled(v * 1e3, 1000.0, SI.map { it + "b/s" })
            "Mbits" -> scaled(v * 1e6, 1000.0, SI.map { it + "b/s" })
            "ns" -> duration(v / 1e9)
            "µs", "us" -> duration(v / 1e6)
            "ms" -> duration(v / 1e3)
            "s", "dtdurations" -> duration(v)
            "m" -> duration(v * 60)
            "h" -> duration(v * 3600)
            "d" -> duration(v * 86400)
            "dtdurationms" -> duration(v / 1e3)
            in PER_SECOND -> scaled(v, 1000.0, SHORT.map { "$it${PER_SECOND[unit]}" })
            in SI_UNITS -> SI_UNITS.getValue(unit).let { (factor, name) -> scaled(v * factor, 1000.0, SI.map { it + name }) }
            in FIXED -> number(v) to FIXED.getValue(unit)
            else -> when {
                unit.startsWith("currency") -> number(v, grouped = true) to (CURRENCY[unit.removePrefix("currency").trimStart(':')] ?: unit.removePrefix("currency").trimStart(':'))
                unit.startsWith("suffix:") -> number(v) to unit.removePrefix("suffix:")
                unit.startsWith("prefix:") -> number(v) to unit.removePrefix("prefix:")
                else -> number(v) to unit
            }
        }
    }

    private fun scaled(v: Double, base: Double, names: List<String>): Pair<String, String> {
        var x = v
        var i = 0
        while (abs(x) >= base && i < names.lastIndex) {
            x /= base
            i++
        }
        return number(x) to names[i].trim()
    }

    private fun duration(sec: Double): Pair<String, String> {
        val a = abs(sec)
        return when {
            a == 0.0 -> "0" to "s"
            a < 1e-6 -> number(sec * 1e9) to "ns"
            a < 1e-3 -> number(sec * 1e6) to "µs"
            a < 1 -> number(sec * 1e3) to "ms"
            a < 60 -> number(sec) to "s"
            a < 3600 -> number(sec / 60) to "min"
            a < 86400 -> number(sec / 3600) to "h"
            else -> number(sec / 86400) to "d"
        }
    }

    private fun number(v: Double, grouped: Boolean = false): String {
        // Whatever a dashboard asks for: Java can't write less than no digits, and takes forever for a hundred thousand.
        val d = (decimals ?: autoDecimals(v)).coerceIn(0, 20)
        val s = String.format(Locale.US, if (grouped) "%,.${d}f" else "%.${d}f", v)
        val out = if (decimals == null && '.' in s) s.trimEnd('0').trimEnd('.') else s
        return if (out == "-0") "0" else out
    }

    private companion object {
        val SI = listOf("", "k", "M", "G", "T", "P")
        val IEC = listOf("", "Ki", "Mi", "Gi", "Ti", "Pi")
        val SHORT = listOf("", "K", "Mil", "Bil", "Tri")
        val PER_SECOND = mapOf(
            "reqps" to " req/s", "ops" to " ops/s", "cps" to " c/s", "rps" to " rd/s", "wps" to " wr/s", "iops" to " io/s",
            "eps" to " events/s", "mps" to " msg/s", "pps" to " p/s", "recps" to " rec/s", "rowsps" to " rows/s",
        ).mapValues { it.value.trimEnd() }
        val SI_UNITS = mapOf(
            "hertz" to (1.0 to "Hz"), "rothz" to (1.0 to "Hz"), "watt" to (1.0 to "W"), "kwatt" to (1e3 to "W"), "watth" to (1.0 to "Wh"),
            "kwatth" to (1e3 to "Wh"), "voltamp" to (1.0 to "VA"), "volt" to (1.0 to "V"), "amp" to (1.0 to "A"), "joule" to (1.0 to "J"),
            "ohm" to (1.0 to "Ω"), "massg" to (1.0 to "g"), "masskg" to (1e3 to "g"), "mlitre" to (1e-3 to "L"), "farad" to (1.0 to "F"),
            "pressurepa" to (1.0 to "Pa"), "pressurekpa" to (1e3 to "Pa"), "litre" to (1.0 to "L"),
        )
        val FIXED = mapOf(
            "celsius" to "°C", "fahrenheit" to "°F", "kelvin" to "K", "humidity" to "%H", "degree" to "°", "rotrpm" to "rpm",
            "pressurembar" to "mbar", "pressurehpa" to "hPa", "pressurebar" to "bar", "pressurepsi" to "psi", "lux" to "lx",
            "ppm" to "ppm", "conppm" to "ppm", "conppb" to "ppb", "conmgm3" to "mg/m³", "conμgm3" to "μg/m³", "congm3" to "g/m³",
            "lengthm" to "m", "lengthkm" to "km", "lengthmm" to "mm", "lengthcm" to "cm", "velocityms" to "m/s", "velocitykmh" to "km/h",
            "velocitymph" to "mph", "dB" to "dB", "dBm" to "dBm", "flowlpm" to "L/min", "flowlph" to "L/h", "flowcms" to "m³/s",
            "m3" to "m³", "h2o" to "%", "radexpms" to "µSv/h", "areaM2" to "m²", "reqpm" to "req/min", "opm" to "ops/min",
        )
        val CURRENCY = mapOf(
            "USD" to "$", "GBP" to "£", "EUR" to "€", "JPY" to "¥", "ILS" to "₪", "INR" to "₹", "KRW" to "₩", "BTC" to "฿", "BRL" to "R$",
        )

        /** Enough decimals for about three significant digits. */
        fun autoDecimals(v: Double): Int {
            val a = abs(v)
            if (a == 0.0 || a % 1.0 == 0.0) return 0
            val magnitude = floor(log10(a)).toInt()
            return when {
                a >= 100 -> 0
                a >= 10 -> 1
                a >= 1 -> 2
                else -> minOf(10, 1 - magnitude + if (a / 10.0.pow(magnitude) > 2.25) 0 else 1)
            }
        }
    }
}
