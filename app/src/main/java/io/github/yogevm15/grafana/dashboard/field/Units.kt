package io.github.yogevm15.grafana.dashboard.field

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** A number as text, with what stands before and after it. */
internal class NumberText(val text: String, val prefix: String = "", val suffix: String = "")

/** Writes the numbers of one unit. Without decimals it uses as many as fit the number. */
internal fun interface UnitFormat {
    fun format(v: Double, decimals: Int?): NumberText
}

/** Writes a number that isn't a value of a field. [unit] is an id of Grafana's: "bytes", "currencyUSD", "time:HH:mm", "suffix:km"… */
fun formatNumber(v: Double, unit: String? = null, decimals: Int? = null, zone: ZoneId = ZoneId.systemDefault()): DisplayValue =
    unitFormat(unit, zone).format(v, decimals).let { DisplayValue(it.text, v, it.prefix, it.suffix) }

/** Whether numbers of this [unit] are moments in time. */
internal fun isDateUnit(unit: String?) = unit != null && (unit.startsWith("dateTime") || unit.startsWith("time:"))

/** The format of a unit id. One that isn't known is written after the number. */
internal fun unitFormat(id: String?, zone: ZoneId, withMs: Boolean = false): UnitFormat {
    if (id.isNullOrEmpty()) return PLAIN
    UNITS[id]?.let { return it }
    when (id) {
        "locale" -> return UnitFormat { v, d -> NumberText(Grouping(0, d ?: 3).format(v)) }
        "bool" -> return yesNo("True", "False")
        "bool_yes_no" -> return yesNo("Yes", "No")
        "bool_on_off" -> return yesNo("On", "Off")
        "dateTimeAsIso" -> return date(DatePattern(DatePattern.FULL), zone)
        "dateTimeAsIsoNoDateIfToday" -> return date(DatePattern(DatePattern.FULL), zone, DatePattern("HH:mm:ss"))
        "dateTimeAsUS" -> return date(DatePattern("MM/DD/YYYY h:mm:ss a"), zone)
        "dateTimeAsUSNoDateIfToday" -> return date(DatePattern("MM/DD/YYYY h:mm:ss a"), zone, DatePattern("h:mm:ss a"))
        "dateTimeAsLocal" -> return date(DatePattern.local(withDate = true), zone)
        "dateTimeAsLocalNoDateIfToday" -> return date(DatePattern.local(withDate = true), zone, DatePattern.local(withDate = false))
        "dateTimeAsSystem" -> return date(DatePattern(if (withMs) DatePattern.FULL + ".SSS" else DatePattern.FULL), zone)
        "dateTimeFromNow" -> return UnitFormat { v, _ -> NumberText(fromNow(v)) }
    }
    val colon = id.indexOf(':')
    if (colon <= 0) return fixed(id)
    val rest = id.substring(colon + 1)
    return when (id.substring(0, colon)) {
        "prefix" -> UnitFormat { v, d -> NumberText(toFixed(v, d), prefix = rest) }
        "suffix" -> fixed(rest)
        "time" -> date(DatePattern(rest), zone)
        "si" -> SI_PREFIXES.indexOfFirst { it.isNotEmpty() && rest.startsWith(it) || it == "µ" && rest.startsWith("μ") }
            .let { if (it < 0) si(rest) else si(rest.substring(1), it - SI_BASE) }
        "count" -> count(rest)
        "currency" -> rest.split(':').let { parts ->
            when {
                parts[0] != "financial" || parts.size < 2 -> currency(rest)
                parts[1].isEmpty() -> PLAIN
                else -> money(parts[1], isSuffix = parts.getOrNull(2) == "suffix")
            }
        }
        "bool" -> yesNo(rest.substringBefore('/'), rest.substringAfter('/', "-"))
        else -> fixed(id)
    }
}

private val PLAIN = UnitFormat { v, d -> NumberText(toFixed(v, d)) }

private fun fixed(unit: String): UnitFormat {
    if (unit.isEmpty()) return PLAIN
    val suffix = " $unit"
    return UnitFormat { v, d -> NumberText(toFixed(v, d), suffix = suffix) }
}

private fun yesNo(yes: String, no: String) = UnitFormat { v, _ -> NumberText(if (v != 0.0 && !v.isNaN()) yes else no) }

private fun date(pattern: DatePattern, zone: ZoneId, today: DatePattern? = null) = UnitFormat { v, _ ->
    val isToday = today != null && Instant.ofEpochMilli(v.toLong()).atZone(zone).toLocalDate() == Instant.now().atZone(zone).toLocalDate()
    NumberText((if (isToday) today else pattern).format(v, zone))
}

/** Divides by [factor] until the number is easy to read. The numbers come in the unit at [offset] of [names]. */
private class Scaled(private val factor: Double, private val names: Array<String>, private val offset: Int = 0) : UnitFormat {
    override fun format(v: Double, decimals: Int?): NumberText {
        if (v.isNaN() || v.isInfinite()) return NumberText(toFixed(v))
        val step = if (v == 0.0) 0 else floor(log10(abs(v)) / log10(factor)).toInt().coerceIn(-offset, names.size - 1 - offset)
        return NumberText(toFixed(if (step == 0) v else v / factor.pow(step), decimals), suffix = names[offset + step])
    }
}

private val SI_PREFIXES = arrayOf("f", "p", "n", "µ", "m", "", "k", "M", "G", "T", "P", "E", "Z", "Y")
private const val SI_BASE = 5
private val THOUSANDS = arrayOf("", "K", "M", "B", "T")

private fun si(unit: String, step: Int = 0): UnitFormat =
    Scaled(1000.0, Array(SI_PREFIXES.size) { " ${SI_PREFIXES[it]}$unit" }, SI_BASE + step)

private fun binary(unit: String, step: Int = 0): UnitFormat =
    Scaled(1024.0, arrayOf(" $unit", " Ki$unit", " Mi$unit", " Gi$unit", " Ti$unit", " Pi$unit", " Ei$unit", " Zi$unit", " Yi$unit"), step)

private fun count(unit: String): UnitFormat = Scaled(1000.0, THOUSANDS).let { scale ->
    UnitFormat { v, d -> scale.format(v, d).let { NumberText(it.text, suffix = "${it.suffix} $unit") } }
}

private fun currency(symbol: String, isSuffix: Boolean = false): UnitFormat = Scaled(1000.0, THOUSANDS).let { scale ->
    UnitFormat { v, d ->
        val n = scale.format(abs(v), d)
        val sign = if (v < 0) "-" else ""
        if (isSuffix) NumberText(n.text, sign, n.suffix + symbol) else NumberText(n.text, sign + symbol, n.suffix)
    }
}

/** A currency with every digit: "$1,234.50". */
private fun money(symbol: String, isSuffix: Boolean) = UnitFormat { v, d ->
    val text = Grouping(d ?: 0, d ?: 1).format(v)
    if (isSuffix) NumberText(text, suffix = symbol) else NumberText(text, prefix = symbol)
}

private fun hex(v: Double, decimals: Int?, prefix: String): NumberText {
    if (v.isNaN() || v.isInfinite()) return NumberText(toFixed(v))
    val text = toHex(toFixed(v, decimals).toDouble())
    return NumberText(if (text.startsWith("-")) "-$prefix${text.drop(1)}" else prefix + text)
}

private fun nth(v: Double, @Suppress("UNUSED_PARAMETER") decimals: Int?): NumberText {
    if (v.isNaN() || v.isInfinite()) return NumberText(toFixed(v))
    return NumberText(jsText(jsRound(v)), suffix = ordinal(Math.round(v)))
}

/** For numbers below [limit]: divided or multiplied, with the name of the unit. */
private class TimeStep(val limit: Double, val divideBy: Double, val name: String, val times: Double = 1.0)

private const val MANY = Double.POSITIVE_INFINITY

/** Lengths of time, in the largest unit that fits. The unit the numbers came in stays as it is, larger ones are "2 hours". */
private fun time(vararg steps: TimeStep) = UnitFormat { v, d ->
    val a = abs(v)
    val step = steps.firstOrNull { a < it.limit } ?: steps.last()
    val x = if (step.times != 1.0) v * step.times else v / step.divideBy
    val hasPlural = step.name.length > 3 || step.name == "min" || step.name == "day"
    val isUnchanged = step.divideBy == 1.0 && step.times == 1.0 && step.name != "day"
    NumberText(toFixed(x, d), suffix = if (hasPlural && !isUnchanged && abs(x) > 1) " ${step.name}s" else " ${step.name}")
}

private val NANOS = time(
    TimeStep(1e3, 1.0, "ns"), TimeStep(1e6, 1e3, "µs"), TimeStep(1e9, 1e6, "ms"), TimeStep(6e10, 1e9, "s"), TimeStep(3.6e12, 6e10, "min"),
    TimeStep(8.64e13, 3.6e12, "hour"), TimeStep(MANY, 8.64e13, "day"),
)
private val MICROS = time(TimeStep(1e3, 1.0, "µs"), TimeStep(1e6, 1e3, "ms"), TimeStep(MANY, 1e6, "s"))
private val MILLIS = time(
    TimeStep(1e3, 1.0, "ms"), TimeStep(6e4, 1e3, "s"), TimeStep(3.6e6, 6e4, "min"), TimeStep(8.64e7, 3.6e6, "hour"),
    TimeStep(3.1536e10, 8.64e7, "day"), TimeStep(MANY, 3.1536e10, "year"),
)
private val SECONDS = time(
    TimeStep(1e-6, 1.0, "ns", times = 1e9), TimeStep(1e-3, 1.0, "µs", times = 1e6), TimeStep(1.0, 1.0, "ms", times = 1e3),
    TimeStep(60.0, 1.0, "s"), TimeStep(3600.0, 60.0, "min"), TimeStep(86400.0, 3600.0, "hour"), TimeStep(604800.0, 86400.0, "day"),
    TimeStep(31536000.0, 604800.0, "week"), TimeStep(MANY, 3.15569e7, "year"),
).let { all -> UnitFormat { v, d -> if (v == 0.0) NumberText("0", suffix = " s") else all.format(v, d) } }
private val MINUTES = time(
    TimeStep(60.0, 1.0, "min"), TimeStep(1440.0, 60.0, "hour"), TimeStep(10080.0, 1440.0, "day"), TimeStep(604800.0, 10080.0, "week"),
    TimeStep(MANY, 5.25948e5, "year"),
)
private val HOURS = time(TimeStep(24.0, 1.0, "hour"), TimeStep(168.0, 24.0, "day"), TimeStep(8760.0, 168.0, "week"), TimeStep(MANY, 8760.0, "year"))
private val DAYS = time(TimeStep(7.0, 1.0, "day"), TimeStep(365.0, 7.0, "week"), TimeStep(MANY, 365.0, "year"))

/** Grafana's units by id, apart from those that depend on the place or the time. */
private val UNITS: Map<String, UnitFormat> = hashMapOf(
    "none" to fixed(""), "string" to UnitFormat { v, _ -> NumberText(jsText(v)) },
    "short" to Scaled(1000.0, arrayOf("", " K", " Mil", " Bil", " Tri", " Quadr", " Quint", " Sext", " Sept")), "sishort" to si(""),
    "percent" to UnitFormat { v, d -> NumberText(toFixed(v, d), suffix = "%") },
    "percentunit" to UnitFormat { v, d -> NumberText(toFixed(100 * v, d), suffix = "%") }, "humidity" to fixed("%H"), "dB" to fixed("dB"),
    "candela" to si("cd"), "hex0x" to UnitFormat { v, d -> hex(v, d, "0x") }, "hex" to UnitFormat { v, d -> hex(v, d, "") },
    "sci" to UnitFormat { v, d -> NumberText(toExponential(v, d)) }, "ordinal" to UnitFormat(::nth), "pixel" to fixed("px"),
    "accMS2" to fixed("m/sec²"), "accFS2" to fixed("f/sec²"), "accG" to fixed("g"), "degree" to fixed("°"), "radian" to fixed("rad"),
    "grad" to fixed("grad"), "arcmin" to fixed("arcmin"), "arcsec" to fixed("arcsec"), "areaM2" to fixed("m²"), "areaF2" to fixed("ft²"),
    "areaMI2" to fixed("mi²"), "acres" to fixed("ac"), "hectares" to fixed("ha"), "flops" to si("FLOPS"), "mflops" to si("FLOPS", 2),
    "gflops" to si("FLOPS", 3), "tflops" to si("FLOPS", 4), "pflops" to si("FLOPS", 5), "eflops" to si("FLOPS", 6),
    "zflops" to si("FLOPS", 7), "yflops" to si("FLOPS", 8), "ppm" to fixed("ppm"), "conppb" to fixed("ppb"), "conngm3" to fixed("ng/m³"),
    "conngNm3" to fixed("ng/Nm³"), "conμgm3" to fixed("μg/m³"), "conμgNm3" to fixed("μg/Nm³"), "conmgm3" to fixed("mg/m³"),
    "conmgNm3" to fixed("mg/Nm³"), "congm3" to fixed("g/m³"), "congNm3" to fixed("g/Nm³"), "conmgdL" to fixed("mg/dL"),
    "conmmolL" to fixed("mmol/L"), "currencyUSD" to currency("\$"), "currencyGBP" to currency("£"), "currencyEUR" to currency("€"),
    "currencyJPY" to currency("¥"), "currencyRUB" to currency("₽"), "currencyUAH" to currency("₴"), "currencyBRL" to currency("R\$"),
    "currencyDKK" to currency("kr", true), "currencyISK" to currency("kr", true), "currencyNOK" to currency("kr", true),
    "currencySEK" to currency("kr", true), "currencyCZK" to currency("czk"), "currencyCHF" to currency("CHF"),
    "currencyPLN" to currency("PLN"), "currencyBTC" to currency("฿"), "currencymBTC" to currency("mBTC"),
    "currencyμBTC" to currency("μBTC"), "currencyZAR" to currency("R"), "currencyINR" to currency("₹"), "currencyKRW" to currency("₩"),
    "currencyIDR" to currency("Rp"), "currencyPHP" to currency("PHP"), "currencyVND" to currency("đ", true),
    "currencyTRY" to currency("₺", true), "currencyMYR" to currency("RM"), "currencyXPF" to currency("XPF"),
    "currencyBGN" to currency("BGN"), "currencyPYG" to currency("₲"), "currencyUYU" to currency("UYU"), "currencyILS" to currency("₪"),
    "bytes" to binary("B"), "decbytes" to si("B"), "bits" to binary("b"), "decbits" to si("b"), "kbytes" to binary("B", 1),
    "deckbytes" to si("B", 1), "mbytes" to binary("B", 2), "decmbytes" to si("B", 2), "gbytes" to binary("B", 3),
    "decgbytes" to si("B", 3), "tbytes" to binary("B", 4), "dectbytes" to si("B", 4), "pbytes" to binary("B", 5),
    "decpbytes" to si("B", 5), "pps" to si("p/s"), "binBps" to binary("B/s"), "Bps" to si("B/s"), "binbps" to binary("b/s"),
    "bps" to si("b/s"), "KiBs" to binary("B/s", 1), "Kibits" to binary("b/s", 1), "KBs" to si("B/s", 1), "Kbits" to si("b/s", 1),
    "MiBs" to binary("B/s", 2), "Mibits" to binary("b/s", 2), "MBs" to si("B/s", 2), "Mbits" to si("b/s", 2), "GiBs" to binary("B/s", 3),
    "Gibits" to binary("b/s", 3), "GBs" to si("B/s", 3), "Gbits" to si("b/s", 3), "TiBs" to binary("B/s", 4), "Tibits" to binary("b/s", 4),
    "TBs" to si("B/s", 4), "Tbits" to si("b/s", 4), "PiBs" to binary("B/s", 5), "Pibits" to binary("b/s", 5), "PBs" to si("B/s", 5),
    "Pbits" to si("b/s", 5), "watt" to si("W"), "kwatt" to si("W", 1), "megwatt" to si("W", 2), "gwatt" to si("W", 3),
    "mwatt" to si("W", -1), "Wm2" to si("W/m²"), "voltamp" to si("VA"), "kvoltamp" to si("VA", 1), "voltampreact" to si("VAr"),
    "kvoltampreact" to si("VAr", 1), "watth" to si("Wh"), "watthperkg" to si("Wh/kg"), "kwatth" to si("Wh", 1), "kwattm" to si("W-Min", 1),
    "mwatth" to si("Wh", 2), "amph" to si("Ah"), "kamph" to si("Ah", 1), "mamph" to si("Ah", -1), "joule" to si("J"), "ev" to si("eV"),
    "amp" to si("A"), "kamp" to si("A", 1), "mamp" to si("A", -1), "volt" to si("V"), "kvolt" to si("V", 1), "mvolt" to si("V", -1),
    "dBm" to fixed("dBm"), "mohm" to si("Ω", -1), "ohm" to si("Ω"), "kohm" to si("Ω", 1), "Mohm" to si("Ω", 2), "farad" to si("F"),
    "µfarad" to si("F", -2), "nfarad" to si("F", -3), "pfarad" to si("F", -4), "ffarad" to si("F", -5), "henry" to si("H"),
    "mhenry" to si("H", -1), "µhenry" to si("H", -2), "lumens" to si("Lm"), "flowgpm" to fixed("gpm"), "flowcms" to fixed("cms"),
    "flowcfs" to fixed("cfs"), "flowcfm" to fixed("cfm"), "litreh" to fixed("L/h"), "flowlpm" to fixed("L/min"),
    "flowmlpm" to fixed("mL/min"), "lux" to fixed("lux"), "forceNm" to si("Nm"), "forcekNm" to si("Nm", 1), "forceN" to si("N"),
    "forcekN" to si("N", 1), "Hs" to si("H/s"), "KHs" to si("H/s", 1), "MHs" to si("H/s", 2), "GHs" to si("H/s", 3), "THs" to si("H/s", 4),
    "PHs" to si("H/s", 5), "EHs" to si("H/s", 6), "massmg" to si("g", -1), "massg" to si("g"), "masslb" to fixed("lb"),
    "masskg" to si("g", 1), "masst" to fixed("t"), "lengthmm" to si("m", -1), "lengthcm" to fixed("cm"), "lengthin" to fixed("in"),
    "lengthft" to fixed("ft"), "lengthm" to si("m"), "lengthkm" to si("m", 1), "lengthmi" to fixed("mi"), "pressurembar" to si("bar", -1),
    "pressurebar" to si("bar"), "pressurekbar" to si("bar", 1), "pressurepa" to si("Pa"), "pressurehpa" to fixed("hPa"),
    "pressurekpa" to fixed("kPa"), "pressurehg" to fixed("\"Hg"), "pressurepsi" to Scaled(1000.0, arrayOf("psi", "ksi", "Mpsi")),
    "radbq" to si("Bq"), "radci" to si("Ci"), "radgy" to si("Gy"), "radrad" to si("rad"), "radsv" to si("Sv"), "radmsv" to si("Sv", -1),
    "radusv" to si("Sv", -2), "radrem" to si("rem"), "radexpckg" to si("C/kg"), "radr" to si("R"), "radsvh" to si("Sv/h"),
    "radmsvh" to si("Sv/h", -1), "radusvh" to si("Sv/h", -2), "rotrpm" to fixed("rpm"), "rothz" to si("Hz"), "rotkhz" to si("Hz", 1),
    "rotmhz" to si("Hz", 2), "rotghz" to si("Hz", 3), "rotrads" to fixed("rad/s"), "rotdegs" to fixed("°/s"), "celsius" to fixed("°C"),
    "fahrenheit" to fixed("°F"), "farenheit" to fixed("°F"), "kelvin" to fixed("K"), "hertz" to si("Hz"), "ns" to NANOS, "µs" to MICROS, "ms" to MILLIS,
    "s" to SECONDS, "m" to MINUTES, "h" to HOURS, "d" to DAYS, "dtdurationms" to UnitFormat { v, d -> duration(v, d, 1.0) },
    "dtdurations" to UnitFormat { v, d -> duration(v, d, 1000.0) },
    "dtdurationcompactms" to UnitFormat { v, d -> compactDuration(v, d, 1.0) },
    "dtdurationcompacts" to UnitFormat { v, d -> compactDuration(v, d, 1000.0) },
    "dthms" to UnitFormat { v, _ -> hoursMinutesSeconds(v, withDays = false) },
    "dtdhms" to UnitFormat { v, _ -> hoursMinutesSeconds(v, withDays = true) },
    "timeticks" to UnitFormat { v, d -> SECONDS.format(v / 100, d) }, "clockms" to UnitFormat { v, d -> clock(v, d) },
    "clocks" to UnitFormat { v, d -> clock(v * 1000, d) }, "cps" to count("c/s"), "ops" to count("ops/s"), "reqps" to count("req/s"),
    "rps" to count("rd/s"), "wps" to count("wr/s"), "iops" to count("io/s"), "eps" to count("evt/s"), "mps" to count("msg/s"),
    "recps" to count("rec/s"), "rowsps" to count("rows/s"), "cpm" to count("c/m"), "opm" to count("ops/m"), "reqpm" to count("req/m"),
    "rpm" to count("rd/m"), "wpm" to count("wr/m"), "epm" to count("evts/m"), "mpm" to count("msgs/m"), "recpm" to count("rec/m"),
    "rowspm" to count("rows/m"), "velocityms" to fixed("m/s"), "velocitykmh" to fixed("km/h"), "velocitymph" to fixed("mph"),
    "velocityknot" to fixed("kn"), "mlitre" to si("L", -1), "litre" to si("L"), "m3" to fixed("m³"), "Nm3" to fixed("Nm³"),
    "dm3" to fixed("dm³"), "gallons" to fixed("gal"),
)
