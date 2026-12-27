package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.frame.AnswerReader
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.UnauthorizedException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONException
import org.json.JSONObject

/** What was sent over a channel. */
class LiveMessage internal constructor(
    private val line: String,
    /** With the columns of data frames as [io.github.yogevm15.grafana.dashboard.frame.Columns]; null when it's no object. */
    internal val data: JSONObject?,
    private val path: List<String>,
) {
    /** As it was sent. */
    val value: Any? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        path.dropLast(1).fold(JSONObject(line) as JSONObject?) { at, key -> at?.obj(key) }?.opt(path.last())?.takeIf { it != JSONObject.NULL }
    }
}

sealed interface LiveEvent {
    /** The channel is open. Often it starts with a message that only says which fields there will be, or the last one that did. */
    class Joined(val first: LiveMessage?) : LiveEvent
    class Message(val message: LiveMessage) : LiveEvent

    /** Nothing comes in for now. It keeps trying, unless the server said no. */
    class Lost(val problem: QueryProblem) : LiveEvent
}

/**
 * Grafana Live: messages of the server over one WebSocket for all channels. It's only open while someone listens, and comes back by
 * itself after it was lost. The protocol is Centrifugo's, with one JSON object on each line.
 */
class LiveClient(
    private val open: (WebSocketListener) -> WebSocket,
    /** What the names of all channels start with. */
    private val prefix: suspend () -> String,
    /** Has to throw [UnauthorizedException] when the session is over. */
    private val renewSession: suspend () -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : AutoCloseable {
    private class Topic {
        val listeners = mutableListOf<SendChannel<LiveEvent>>()

        /** What someone who joins later has missed. */
        var last: LiveEvent? = null
        var isRefused = false
    }

    private sealed interface Signal {
        data object Changed : Signal
        class Opened(val socket: WebSocket) : Signal
        class Text(val socket: WebSocket, val text: String) : Signal
        class Ended(val socket: WebSocket, val problem: QueryProblem, val isSession: Boolean) : Signal
    }

    private class End(val problem: QueryProblem?, val isSession: Boolean = false, val wasConnected: Boolean = false)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val signals = Channel<Signal>(Channel.UNLIMITED)

    // Listeners come and go on any thread. All else belongs to the one coroutine of [job].
    private val lock = Any()
    private val topics = HashMap<String, Topic>()
    private var job: Job? = null

    /** Everything on a channel such as "plugin/testdata/random-2s-stream". Fails when the session is over. */
    fun listen(channel: String): Flow<LiveEvent> = callbackFlow {
        val listener = this.channel
        synchronized(lock) {
            val topic = topics.getOrPut(channel) { Topic() }
            topic.listeners += listener
            topic.last?.let { trySend(it) }
            if (job == null) job = scope.launch { run() }
        }
        signals.trySend(Signal.Changed)
        awaitClose {
            synchronized(lock) {
                val topic = topics[channel]
                topic?.listeners?.remove(listener)
                if (topic?.listeners?.isEmpty() == true) topics.remove(channel)
            }
            signals.trySend(Signal.Changed)
        }
    }.buffer(Channel.UNLIMITED)

    override fun close() = scope.cancel()

    private suspend fun run() {
        var failures = 0
        while (true) {
            val end = try {
                connection()
            } catch (_: UnauthorizedException) {
                End(QueryProblem.Offline, isSession = true)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                End(problemOf(e, ""))
            }
            if (end.wasConnected) failures = 0
            if (end.isSession) {
                try {
                    renewSession()
                } catch (e: UnauthorizedException) {
                    return synchronized(lock) {
                        topics.values.flatMap { it.listeners }.forEach { it.close(e) }
                        topics.clear()
                        job = null
                    }
                } catch (_: Exception) {
                    // Then it's the connection again.
                    currentCoroutineContext().ensureActive()
                }
            }
            synchronized(lock) {
                if (topics.isEmpty()) {
                    job = null
                    return
                }
                topics.values.forEach { it.isRefused = false }
                // A short break is none of the user's business.
                if (end.problem != null && failures > 0) topics.values.forEach { it.tell(LiveEvent.Lost(end.problem)) }
            }
            delay((minOf(FIRST_WAIT_MS shl failures.coerceAtMost(10), LONGEST_WAIT_MS) * Random.nextDouble(0.8, 1.2)).toLong())
            failures++
        }
    }

    /** Until it's lost, or nobody has listened for a moment. */
    private suspend fun connection(): End {
        val prefix = prefix()
        val listener = Listener()
        val socket = open(listener)
        var isConnected = false
        var nextId = 1
        var silence = CONNECT_WAIT_MS
        val joined = HashSet<String>()
        val asked = HashMap<Int, String>()

        fun send(what: String, content: JSONObject) = nextId++.also { socket.send(JSONObject().put("id", it).put(what, content).toString()) }

        /** Joins what someone listens to and leaves all else. */
        fun follow() {
            if (!isConnected) return
            val wanted = synchronized(lock) { topics.filterValues { !it.isRefused }.keys.toSet() }
            for (channel in wanted - joined - asked.values.toSet()) {
                asked[send("subscribe", JSONObject().put("channel", "$prefix/$channel"))] = channel
            }
            for (channel in joined - wanted) {
                send("unsubscribe", JSONObject().put("channel", "$prefix/$channel"))
                joined -= channel
            }
        }

        fun answered(id: Int, reply: JSONObject, line: String): End? {
            val error = reply.obj("error")
            reply.obj("connect")?.let {
                isConnected = true
                val ping = it.optLong("ping") * 1000
                silence = if (ping > 0) ping + PING_LATE_MS else Long.MAX_VALUE
                follow()
                return null
            }
            val channel = asked.remove(id) ?: return error?.takeIf { !isConnected }?.let { End(problemOf(it)) }
            if (error == null) {
                joined += channel
                val data = reply.obj("subscribe")?.obj("data")
                tell(channel, LiveEvent.Joined(data?.let { LiveMessage(line, it, listOf("subscribe", "data")) }))
            } else {
                synchronized(lock) { topics[channel]?.isRefused = true }
                tell(channel, LiveEvent.Lost(problemOf(error)))
                if (error.optBoolean("temporary")) scope.launch {
                    delay(LONGEST_WAIT_MS)
                    synchronized(lock) { topics[channel]?.isRefused = false }
                    signals.trySend(Signal.Changed)
                }
            }
            follow()
            return null
        }

        fun pushed(push: JSONObject, line: String): End? {
            push.obj("disconnect")?.let { return End(problemOf(it), wasConnected = true) }
            val channel = push.text("channel")?.removePrefix("$prefix/")?.takeIf { it in joined } ?: return null
            if (push.has("unsubscribe")) {
                joined -= channel
                follow()
            }
            val message = push.obj("pub") ?: return null
            tell(channel, LiveEvent.Message(LiveMessage(line, message.obj("data"), listOf("push", "pub", "data"))))
            return null
        }

        fun received(text: String): End? {
            for (line in text.lineSequence()) {
                if (line.isBlank()) continue
                val reply = try {
                    AnswerReader(line).read() as? JSONObject
                } catch (_: JSONException) {
                    null
                } ?: continue
                val push = reply.obj("push")
                val end = when {
                    reply.length() == 0 -> null.also { socket.send("{}") }
                    push != null -> pushed(push, line)
                    else -> answered(reply.optInt("id"), reply, line)
                }
                if (end != null) return end
            }
            return null
        }

        try {
            while (true) {
                val isIdle = synchronized(lock) { topics.isEmpty() }
                val signal = withTimeoutOrNull(if (isIdle) IDLE_MS else silence) { signals.receive() }
                    ?: return End(if (isIdle) null else QueryProblem.Offline, wasConnected = isConnected)
                when (signal) {
                    Signal.Changed -> follow()
                    is Signal.Opened -> if (signal.socket === socket) send("connect", JSONObject().put("name", "android"))
                    is Signal.Text -> if (signal.socket === socket) received(signal.text)?.let { return it }
                    is Signal.Ended -> if (signal.socket === socket) return End(signal.problem, signal.isSession, isConnected)
                }
            }
        } finally {
            // Without waiting for the other side, which may be long gone.
            if (!socket.close(NORMAL, null)) socket.cancel()
        }
    }

    private fun tell(channel: String, event: LiveEvent) = synchronized(lock) { topics[channel]?.tell(event) }

    private fun Topic.tell(event: LiveEvent) {
        val message = (event as? LiveEvent.Message)?.message ?: (event as? LiveEvent.Joined)?.first
        // Rows make no sense to anyone who doesn't know the fields.
        if (event !is LiveEvent.Message) last = event else if (message?.data?.has("schema") == true) last = LiveEvent.Joined(message)
        listeners.forEach { it.trySend(event) }
    }

    private fun problemOf(error: JSONObject): QueryProblem {
        val words = error.text("message") ?: error.text("reason") ?: "Live: ${error.opt("code")}"
        return if (error.optInt("code") == PERMISSION_DENIED) QueryProblem.NotAllowed(words) else QueryProblem.Failed(words)
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = put(Signal.Opened(webSocket))
        override fun onMessage(webSocket: WebSocket, text: String) = put(Signal.Text(webSocket, text))

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL, null)
            put(Signal.Ended(webSocket, QueryProblem.Offline, isSession = false))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val status = response?.code
            // A sign-in page in front of Grafana answers with a redirect.
            val isSession = status == 401 || status != null && status in 300..399
            val problem = when {
                status == null || isSession -> QueryProblem.Offline
                status == 403 -> QueryProblem.NotAllowed("HTTP 403")
                else -> QueryProblem.Failed("HTTP $status")
            }
            put(Signal.Ended(webSocket, problem, isSession))
        }

        private fun put(signal: Signal) {
            signals.trySend(signal)
        }
    }

    companion object {
        private const val NORMAL = 1000
        private const val PERMISSION_DENIED = 103
        private const val FIRST_WAIT_MS = 1_000L
        private const val LONGEST_WAIT_MS = 30_000L
        private const val CONNECT_WAIT_MS = 20_000L
        private const val PING_LATE_MS = 10_000L

        /** How long it stays open for whoever comes next, such as the panel that is scrolled into view. */
        private const val IDLE_MS = 3_000L

        fun of(rest: GrafanaRest, prefix: suspend () -> String): LiveClient = LiveClient(
            open = { listener -> rest.session.openSocket(socketRequest(rest.session), listener) },
            prefix = prefix,
            renewSession = { rest.text("api/user") },
        )

        /** Grafana only takes connections that come from its own pages, so this says what those would. */
        private fun socketRequest(session: GrafanaSession) = session.request("api/live/ws")
            .header("Origin", session.baseUrl.resolve("/").toString().removeSuffix("/")).build()
    }
}
