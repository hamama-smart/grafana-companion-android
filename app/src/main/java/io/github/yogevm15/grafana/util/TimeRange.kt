package io.github.yogevm15.grafana.util

/** A Grafana time range as written in a dashboard's address. */
data class TimeRange(val from: String, val to: String) {
    val isRelative: Boolean get() = to.startsWith("now") && from.startsWith("now")

    /** Start and end in milliseconds for a fixed range. */
    val absolute: Pair<Long, Long>?
        get() {
            val start = from.toEpoch() ?: return null
            val end = to.toEpoch() ?: return null
            return start to end
        }

    /** For "now-90m" to "now": 90 and 'm'. */
    val last: Pair<Int, Char>?
        get() = LAST.matchEntire(from)?.takeIf { to == "now" }?.let { it.groupValues[1].toInt() to it.groupValues[2][0] }

    private fun String.toEpoch(): Long? = toLongOrNull()?.takeIf { it > 0 }
        ?: runCatching { java.time.Instant.parse(this).toEpochMilli() }.getOrNull()

    companion object {
        private val LAST = Regex("now-(\\d{1,6})([smhdwMy])")

        fun of(url: String): TimeRange? {
            val from = queryParameter(url, "from")?.takeIf { it.isNotBlank() } ?: return null
            return TimeRange(from, queryParameter(url, "to")?.takeIf { it.isNotBlank() } ?: "now")
        }

        fun last(amount: Int, unit: Char) = TimeRange("now-$amount$unit", "now")

        val TODAY = TimeRange("now/d", "now/d")
        val TODAY_SO_FAR = TimeRange("now/d", "now")
        val YESTERDAY = TimeRange("now-1d/d", "now-1d/d")
        val THIS_WEEK = TimeRange("now/w", "now")
        val LAST_WEEK = TimeRange("now-1w/w", "now-1w/w")
        val THIS_MONTH = TimeRange("now/M", "now")

        val RECENT = listOf(5 to 'm', 15 to 'm', 30 to 'm', 1 to 'h', 3 to 'h', 6 to 'h', 12 to 'h', 24 to 'h', 2 to 'd', 7 to 'd', 30 to 'd', 90 to 'd')
            .map { (amount, unit) -> last(amount, unit) }
        val CALENDAR = listOf(TODAY_SO_FAR, YESTERDAY, THIS_WEEK, LAST_WEEK, THIS_MONTH)
        val REFRESH = listOf("10s", "30s", "1m", "5m", "15m")
    }
}
