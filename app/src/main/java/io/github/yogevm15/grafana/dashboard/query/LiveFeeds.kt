package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.LiveBuffer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch

/** Rows that keep coming in, for all panels that show them. It only runs while someone waits for [changes]. */
internal class LiveFeed(scope: CoroutineScope, private val clock: () -> Long, source: (LiveBuffer) -> Flow<QueryProblem?>) {
    val buffer = LiveBuffer()

    /** Why nothing comes in now. */
    @Volatile var problem: QueryProblem? = null
        private set

    @Volatile private var readers = 0
    @Volatile private var usedAt = clock()

    private val shared: Flow<Result<Unit>> = source(buffer)
        .map { Result.success(Unit).also { _ -> problem = it } }
        .catch { emit(Result.failure(it)) }
        .conflate()
        .shareIn(scope, SharingStarted.WhileSubscribed(STOP_MS, replayExpirationMillis = 0), replay = 1)

    /** Says when there's more in [buffer], or another [problem]. */
    val changes: Flow<Unit> = shared.map { it.getOrThrow() }
        .onStart { synchronized(this@LiveFeed) { readers++ } }
        .onCompletion {
            synchronized(this@LiveFeed) { readers-- }
            usedAt = clock()
        }

    fun isForgotten() = readers == 0 && clock() - usedAt > KEEP_MS

    private companion object {
        /** A panel that loads again listens again right after. */
        const val STOP_MS = 2_000L
        const val KEEP_MS = 5 * 60_000L
    }
}

/** What one query of a panel shows of a feed. */
internal class LiveQuery(
    val feed: LiveFeed, private val refId: String, private val rows: Int, private val span: Long?, private val only: Set<String>?,
    private val source: String,
) {
    init {
        feed.buffer.keep(rows, span)
    }

    fun frame(): Frame? = feed.buffer.frame(refId, rows, span, only)?.let { it.copy(meta = it.meta.with(dataSource = source)) }
}

/** The feeds in use, and those of the last minutes, so that a refresh or a moment off the screen doesn't start them over. */
internal class LiveFeeds(
    private val client: LiveClient?, dispatcher: CoroutineDispatcher = Dispatchers.Default, private val clock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val feeds = HashMap<String, LiveFeed>()

    fun get(key: String, source: (LiveBuffer) -> Flow<QueryProblem?>): LiveFeed = synchronized(feeds) {
        feeds.values.removeAll { it.isForgotten() }
        feeds.getOrPut(key) { LiveFeed(scope, clock, source) }
    }

    /** What comes over a channel of Grafana Live, such as "stream/telegraf/cpu"; null when there's no such connection. */
    fun channel(name: String): LiveFeed? {
        val client = client ?: return null
        return get("channel $name") { buffer ->
            client.listen(name).map { event ->
                when (event) {
                    is LiveEvent.Joined -> null.also { event.first?.data?.let(buffer::begin) }
                    is LiveEvent.Message -> null.also { event.message.data?.let(buffer::push) }
                    is LiveEvent.Lost -> event.problem
                }
            }
        }
    }

    override fun close() {
        scope.cancel()
        client?.close()
    }
}

/** At most this often, which is quick to the eye and leaves the phone some rest. */
private const val PACE_MS = 250L

/** A [result] whenever there's more in one of the [feeds], and now and then only because the time goes on, for as long as it's collected. */
internal fun <T> updatesOf(feeds: List<LiveFeed>, span: Long, result: () -> T): Flow<T> = channelFlow {
    val more = Channel<Unit>(Channel.CONFLATED)
    feeds.forEach { feed -> launch { feed.changes.collect { more.trySend(Unit) } } }
    launch {
        while (true) {
            // About when the chart moves by a pixel.
            delay((span / 600).coerceIn(1_000, 60_000))
            more.trySend(Unit)
        }
    }
    for (one in more) {
        send(result())
        delay(PACE_MS)
    }
}.buffer(Channel.RENDEZVOUS)
