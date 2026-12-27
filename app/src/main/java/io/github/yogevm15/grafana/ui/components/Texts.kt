package io.github.yogevm15.grafana.ui.components

import android.content.Context
import android.text.BidiFormatter
import android.text.format.DateUtils
import androidx.annotation.PluralsRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.ui.RefreshProblem
import io.github.yogevm15.grafana.util.TimeRange
import kotlinx.coroutines.delay

@Composable
fun problemText(problem: ConnectProblem): String = when (problem) {
    ConnectProblem.InvalidAddress -> stringResource(R.string.problem_invalid_address)
    is ConnectProblem.PublicHttp -> stringResource(R.string.problem_public_http, problem.host)
    is ConnectProblem.HostNotFound -> stringResource(R.string.problem_host_not_found, problem.host)
    is ConnectProblem.Refused -> stringResource(R.string.problem_refused, problem.host)
    is ConnectProblem.TimedOut -> stringResource(R.string.problem_timed_out, problem.host)
    is ConnectProblem.UntrustedCertificate -> stringResource(R.string.problem_untrusted_certificate, problem.host)
    is ConnectProblem.WrongCertificateName -> stringResource(R.string.problem_wrong_certificate_name, problem.host)
    is ConnectProblem.NotHttps -> stringResource(R.string.problem_not_https, problem.host)
    is ConnectProblem.NotGrafana -> stringResource(R.string.problem_not_grafana, problem.host)
    is ConnectProblem.ServerError -> stringResource(R.string.problem_server_error, problem.host, problem.code)
    is ConnectProblem.DatabaseDown -> stringResource(R.string.problem_database_down, problem.host)
    is ConnectProblem.BasicAuth -> stringResource(R.string.problem_basic_auth, problem.host)
    is ConnectProblem.GuardedBy -> stringResource(R.string.problem_guarded, problem.guard)
    is ConnectProblem.Unencrypted -> listOfNotNull(
        problem.https?.let { problemText(it) },
        stringResource(R.string.problem_unencrypted, problem.baseUrl.toString().trimEnd('/')),
    ).joinToString("\n\n")
    is ConnectProblem.Unreachable -> stringResource(R.string.problem_unreachable, problem.host)
}

@Composable
fun problemText(problem: RefreshProblem): String = when (problem) {
    is RefreshProblem.Offline -> problemText(problem.cause)
    is RefreshProblem.Refused -> stringResource(R.string.problem_refused_by_grafana, problem.message.isolated())
}

@Composable
fun timeRangeLabel(range: TimeRange): String {
    val context = LocalContext.current
    val last = range.last
    return when {
        range == TimeRange.TODAY || range == TimeRange.TODAY_SO_FAR -> stringResource(R.string.time_today)
        range == TimeRange.YESTERDAY -> stringResource(R.string.time_yesterday)
        range == TimeRange.THIS_WEEK -> stringResource(R.string.time_this_week)
        range == TimeRange.LAST_WEEK -> stringResource(R.string.time_last_week)
        range == TimeRange.THIS_MONTH -> stringResource(R.string.time_this_month)
        last != null -> pluralStringResource(lastPlural(last.second), last.first, last.first)
        else -> range.absolute?.let { (from, to) -> formatRange(context, from, to) }
            ?: stringResource(R.string.time_custom_range, range.from, range.to)
    }
}

@PluralsRes
private fun lastPlural(unit: Char) = when (unit) {
    's' -> R.plurals.time_last_seconds
    'm' -> R.plurals.time_last_minutes
    'h' -> R.plurals.time_last_hours
    'd' -> R.plurals.time_last_days
    'w' -> R.plurals.time_last_weeks
    'M' -> R.plurals.time_last_months
    else -> R.plurals.time_last_years
}

private fun formatRange(context: Context, from: Long, to: Long): String = DateUtils.formatDateRange(
    context, from, to, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
)

/** "10s" to "10 s", "5m" to "5 min", in the phone's language. */
@Composable
fun intervalLabel(interval: String): String {
    val amount = interval.dropLast(1).toIntOrNull() ?: return interval
    return when (interval.last()) {
        's' -> stringResource(R.string.unit_seconds, amount)
        'm' -> stringResource(R.string.unit_minutes, amount)
        'h' -> stringResource(R.string.unit_hours, amount)
        'd' -> pluralStringResource(R.plurals.unit_days, amount, amount)
        else -> interval
    }
}

/** How long ago [time] was. It goes on counting while it is on the screen. */
@Composable
fun timeAgo(time: Long, clock: () -> Long = System::currentTimeMillis): String {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(clock(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = clock()
                delay(DateUtils.MINUTE_IN_MILLIS)
            }
        }
    }
    return if (now - time < DateUtils.MINUTE_IN_MILLIS) {
        stringResource(R.string.time_just_now)
    } else {
        DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
    }
}

/** Someone else's text keeps its own writing direction, so that a number or a full stop stays at its end. */
fun ownDirection(text: String): String = BidiFormatter.getInstance().unicodeWrap(text)

/** Joins the parts that are there. Each keeps its own writing direction. */
fun joinDetails(vararg parts: String?): String {
    val bidi = BidiFormatter.getInstance()
    return parts.filterNotNull().joinToString(" · ") { bidi.unicodeWrap(it) }
}
