package io.github.yogevm15.grafana.alerts.ui.rule

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.yogevm15.grafana.R
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** When a silence ends, as people say it. */
internal sealed interface SilenceEnd {
    /** Hours are hours, but a day later it's the same time of day, also when the clocks change in between. */
    data class After(val amount: Int, val unit: ChronoUnit) : SilenceEnd

    /** When the working day begins. */
    data object Morning : SilenceEnd

    data class At(val time: Long) : SilenceEnd

    companion object {
        val CHOICES = listOf(
            After(30, ChronoUnit.MINUTES), After(1, ChronoUnit.HOURS), After(2, ChronoUnit.HOURS), After(4, ChronoUnit.HOURS),
            After(8, ChronoUnit.HOURS), Morning, After(1, ChronoUnit.DAYS), After(1, ChronoUnit.WEEKS),
        )

        val Saved = Saver<SilenceEnd, String>(
            save = { end ->
                when (end) {
                    is After -> "${end.amount} ${end.unit.name}"
                    Morning -> ""
                    is At -> "${end.time}"
                }
            },
            restore = { text ->
                val parts = text.split(' ')
                if (text.isEmpty()) Morning else if (parts.size == 2) After(parts[0].toInt(), ChronoUnit.valueOf(parts[1])) else At(text.toLong())
            },
        )
    }
}

private val MORNING = LocalTime.of(9, 0)

/** Someone woken before this hour means the morning that comes next, not the one after it. */
private const val NIGHT_ENDS = 6

private fun at(time: Long, zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(time).atZone(zone)

internal fun SilenceEnd.time(now: Long, zone: ZoneId): Long = when (this) {
    is SilenceEnd.After -> at(now, zone).plus(amount.toLong(), unit).toInstant().toEpochMilli()
    SilenceEnd.Morning -> at(now, zone).let { it.toLocalDate().plusDays(if (it.hour < NIGHT_ENDS) 0 else 1).atTime(MORNING).atZone(zone) }.toInstant().toEpochMilli()
    is SilenceEnd.At -> time
}

/** How many midnights lie between two moments. */
internal fun daysBetween(now: Long, time: Long, zone: ZoneId): Long =
    ChronoUnit.DAYS.between(at(now, zone).toLocalDate(), at(time, zone).toLocalDate())

/** A picked day, which a date picker gives as midnight in UTC, and a time of day. */
internal fun timeOf(day: Long, hour: Int, minute: Int, zone: ZoneId): Long =
    Instant.ofEpochMilli(day).atZone(ZoneId.of("UTC")).toLocalDate().atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

internal fun pickerDay(time: Long, zone: ZoneId): Long = at(time, zone).toLocalDate().atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()

internal fun clockTime(context: Context, time: Long): String = DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_TIME)

/** "Fri, Jan 1", with the year only when it's a long way off. */
internal fun dayName(context: Context, time: Long, now: Long): String = DateUtils.formatDateTime(
    context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL or
        if (abs(time - now) < 180 * DateUtils.DAY_IN_MILLIS) DateUtils.FORMAT_NO_YEAR else DateUtils.FORMAT_SHOW_YEAR,
)

/** "14:30", "14:30, tomorrow", "14:30, Fri, Jan 1". */
@Composable
internal fun momentLabel(time: Long, now: Long): String {
    val context = LocalContext.current
    val clock = clockTime(context, time)
    val day = when (daysBetween(now, time, ZoneId.systemDefault())) {
        0L -> return clock
        1L -> stringResource(R.string.alert_rule_tomorrow)
        -1L -> stringResource(R.string.alert_rule_yesterday)
        else -> dayName(context, time, now)
    }
    return stringResource(R.string.alert_rule_moment, clock, day)
}
