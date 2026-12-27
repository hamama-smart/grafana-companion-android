package io.github.yogevm15.grafana.dashboard

import io.github.yogevm15.grafana.dashboard.field.fromNow
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What numbers look like, compared with Grafana 13.4. */
class UnitsTest {
    private val may2020 = 1589976123456.0 // 2020-05-20 12:02:03.456 UTC

    private fun check(unit: String?, vararg cases: Triple<Number, Int?, String>) =
        cases.forEach { (v, decimals, expected) -> assertEquals("$v as $unit with $decimals", expected, formatNumber(v.toDouble(), unit, decimals, UTC).full) }

    private infix fun Pair<Number, Int?>.shows(text: String) = Triple(first, second, text)
    private infix fun Number.shows(text: String) = Triple(this, null, text)

    @Test
    fun `finds the decimals that fit a number`() {
        check(
            null, 0 shows "0", 1 shows "1", 3.23 shows "3.23", 0.0245 shows "0.0245", 1 / 3.0 shows "0.333", 100.4 shows "100", 100.5 shows "101",
            27.4 shows "27.4", -100.5 shows "-100", -100.6 shows "-101", -0.4 shows "-0.400", 1234567.89 shows "1234568", 0.00000012 shows "1.2e-7",
            1e21 shows "1e+21", 1e15 shows "1000000000000000", Double.POSITIVE_INFINITY shows "∞", Double.NEGATIVE_INFINITY shows "-∞", Double.NaN shows "NaN",
        )
    }

    @Test
    fun `keeps the decimals that are asked for`() {
        check(
            "none", 100 to 1 shows "100.0", 100.37 to 1 shows "100.4", 0 to 2 shows "0.00", 99.995 to 2 shows "100.00", 1.005 to 2 shows "1.00", -0.4 to 0 shows "0",
            186.123 to -2 shows "186", 5 to 20 shows "5." + "0".repeat(20), 1.5 to 101 shows "1.5" + "0".repeat(99), 12345678.9 to 2 shows "12345678.90",
        )
    }

    @Test
    fun `scales to a readable size`() {
        check("short", 999 shows "999", 1000 shows "1 K", 1200 shows "1.20 K", 98765 shows "98.8 K", 9876543 shows "9.88 Mil", -1500000 shows "-1.50 Mil", 1e30 shows "1000000 Sept")
        check("bytes", 0 shows "0 B", 1023 shows "1023 B", 1024 shows "1 KiB", 123456789 to 1 shows "117.7 MiB", 1e30 to 0 shows "827181 YiB")
        check("decbytes", 1500 shows "1.50 kB", 0.0015 shows "1.50 mB")
        check("kbytes", 10000000 shows "9.54 GiB")
        check("deckbytes", 10000000 shows "10 GB")
        check("bps", 1234567 shows "1.23 Mb/s")
        check("binBps", 2048 shows "2 KiB/s")
        check("megwatt", 1000 to 3 shows "1.000 GW")
        check("mohm", 1000 to 3 shows "1.000 Ω")
        check("ffarad", 1000 to 3 shows "1.000 pF")
        check("pressurepsi", 1500 shows "1.50ksi")
        check("reqps", 1234 to 2 shows "1.23K req/s", 0 shows "0 req/s")
        check("si:µF", 0 to 2 shows "0.00 µF", 1234 to 2 shows "1.23 mF", 1234000000 to 2 shows "1.23 kF")
        check("count:x/min", 1234 to 2 shows "1.23K x/min")
    }

    @Test
    fun `writes percent, currencies and plain units`() {
        check("percent", 33.33333 to 2 shows "33.33%", 100 shows "100%")
        check("percentunit", 0.3333333 to 2 shows "33.33%", 1.5 shows "150%")
        check("celsius", 21.55 shows "21.6 °C")
        check("currencyUSD", 1532.82 to 2 shows "$1.53K", -5 shows "-$5")
        check("currencyDKK", 1200 shows "1.20Kkr", -3 shows "-3kr")
        check("currency:@", 1234567 to 2 shows "@1.23M")
        check("currency:financial:$", 1234567 to 2 shows "$1,234,567.00", 1234567 shows "$1,234,567", 0.25 shows "$0.3")
        check("currency:financial:€:suffix", 1234.56 to 2 shows "1,234.56€")
        check("prefix:b", 1532.82 shows "b1533")
        check("suffix:d", 1532.82 shows "1533 d")
        check("apples", 3 shows "3 apples")
        check("bool", 1 shows "True", 0 shows "False")
        check("bool:up/down", 2 shows "up", 0 shows "down")
        check("string", 0.5 shows "0.5")
    }

    @Test
    fun `writes numbers in other ways`() {
        check("hex", 255 shows "FF", 0.5 to 1 shows "0.8", -65.458 to 1 shows "-41.8")
        check("hex0x", 74.443 to 3 shows "0x4A.716872B020C4", -16 shows "-0x10")
        check("sci", 1234 shows "1.234e+3", 0.00012 shows "1.2e-4", 9.99 to 1 shows "1.0e+1", 0 to 2 shows "0.00e+0")
        check("locale", 1234567.8915 shows "1,234,567.892", 1234.5 to 0 shows "1,235", 999 shows "999", -0.0001 shows "0")
        check("ordinal", 1 shows "1st", 2 shows "2nd", 13 shows "13th", 111 shows "111th", 1002 shows "1002nd", -3 shows "-3rd", 10.5 shows "11th")
    }

    @Test
    fun `writes lengths of time`() {
        check(
            "s", 0 shows "0 s", 0.0000005 shows "500 ns", 0.0125 shows "12.5 ms", 59 shows "59 s", 60 shows "1 min", 90 shows "1.50 mins", 7200 shows "2 hours",
            172800 shows "2 days", 1209600 shows "2 weeks", -7200 shows "-2 hours", 63113800 shows "2 years",
        )
        check("ms", 0.0024 to 4 shows "0.0024 ms", 1250 to 2 shows "1.25 s", 10000086.123 to 1 shows "2.8 hours", 1200 to 0 shows "1 s")
        check("ns", 3000 shows "3 µs", 5400000000000 shows "1.50 hours")
        check("m", 5 shows "5 min", 120 shows "2 hours")
        check("h", 5 shows "5 hour", 48 shows "2 days")
        check("d", 2 shows "2 days", 14 shows "2 weeks")
        check("dthms", 1 shows "00:00:01", 360000 shows "100:00:00", -61 shows "00:01:01 ago")
        check("dtdhms", 86399 shows "23:59:59", 1179811 shows "13 d 15:43:31")
        check("clockms", 999 shows "999ms", 59999 shows "59s:999ms", 3599999 to 1 shows "59m:59s", 89999999 shows "24h:59m:59s:999ms", 7199999 to 0 shows "1h")
        check("clocks", -3600 to 0 shows "1h ago")
        check("timeticks", 200 shows "2 s")
        check("dtdurations", 1 shows "1 second", 90 to 1 shows "1 minute, 30 seconds", 0 shows "0 seconds", -60 shows "1 minute ago")
        check("dtdurationms", 38898367008 to 20 shows "1 year, 2 months, 3 weeks, 4 days, 5 hours, 6 minutes, 7 seconds, 8 milliseconds", 0.5 to 1 shows "0.5 milliseconds")
        check("dtdurationcompacts", 90061 to 3 shows "1d 1h 1m 1s", 1.001 to 1 shows "1s 1ms", 86460 to 1 shows "1d", 0 shows "0s")
    }

    @Test
    fun `writes moments`() {
        check("dateTimeAsIso", may2020 shows "2020-05-20 12:02:03", 1e300 shows "Invalid date")
        check("dateTimeAsUS", may2020 shows "05/20/2020 12:02:03 pm")
        check("dateTimeAsLocal", may2020 shows "05/20/2020, 12:02:03 PM")
        check("time:YYYY.MM", may2020 shows "2020.05")
        check("time:ddd D MMM [at] HH:mm:ss.SSS", may2020 shows "Wed 20 May at 12:02:03.456")
        check("time:Do MMMM YY, h A, [Q]Q, GGGG-[W]WW, X", may2020 shows "20th May 20, 12 PM, Q2, 2020-W21, 1589976123")
        check("time:LLLL", may2020 shows "Wednesday, May 20, 2020 12:02 PM")
        assertEquals("2020-05-20 21:02:03 +09:00", formatNumber(may2020, "time:YYYY-MM-DD HH:mm:ss Z", null, ZoneId.of("Asia/Tokyo")).full)
        assertEquals(formatNumber(NOW.toDouble(), "time:HH:mm:ss", null, UTC).text, "12:00:00")
        val now = System.currentTimeMillis().toDouble()
        assertTrue(formatNumber(now, "dateTimeAsIsoNoDateIfToday", null, UTC).text.length == 8)
        assertTrue(formatNumber(now - 3 * 86400_000, "dateTimeAsIsoNoDateIfToday", null, UTC).text.length == 19)
    }

    @Test
    fun `says how long ago something was`() {
        val cases = mapOf(
            -10_000L to "a few seconds ago", -60_000L to "a minute ago", -120_000L to "2 minutes ago", -50 * 60_000L to "an hour ago", -5 * HOUR to "5 hours ago",
            -23 * HOUR to "a day ago", -7 * 24 * HOUR to "7 days ago", -40 * 24 * HOUR to "a month ago", -100 * 24 * HOUR to "3 months ago",
            -400 * 24 * HOUR to "a year ago", 3 * HOUR to "in 3 hours",
        )
        cases.forEach { (difference, expected) -> assertEquals(expected, fromNow((NOW + difference).toDouble(), NOW, Locale.ENGLISH)) }
    }
}
