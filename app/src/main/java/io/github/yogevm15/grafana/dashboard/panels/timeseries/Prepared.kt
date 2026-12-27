package io.github.yogevm15.grafana.dashboard.panels.timeseries

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One at a time: while the user zooms, work that is out of date is dropped before it starts. */
private val worker: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

/**
 * The result of [make], which runs again when one of [keys] changes. With [isHeavy] it does so in the background, and until it's done
 * the result before stays (null the first time). Otherwise it's there at once.
 */
@Composable
internal fun <T : Any> rememberPrepared(isHeavy: Boolean, vararg keys: Any?, make: () -> T): T? {
    var last by remember { mutableStateOf<T?>(null) }
    if (!isHeavy) return remember(*keys) { make() }.also { SideEffect { last = it } }
    LaunchedEffect(*keys) { last = withContext(worker) { make() } }
    return last
}
