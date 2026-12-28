package io.github.yogevm15.grafana.data

import io.github.yogevm15.grafana.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.json.JSONObject

/** Sends requests with the shared session cookies and keeps the session token fresh. */
class SessionHttp(
    val cookies: SessionCookieStore,
    client: OkHttpClient = defaultClient(),
) {
    private val client = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(CookieInterceptor(cookies) { clearings })
        .addInterceptor(StreamTimeoutInterceptor)
        .build()

    @Volatile private var clearings = 0

    private val rotation = Mutex()

    /** Counts the renewals made here, to tell whether one happened while a request was on its way. */
    @Volatile private var renewals = 0

    /** The same connection settings with a different set of cookies. */
    fun withCookies(other: SessionCookieStore) = SessionHttp(
        other,
        client.newBuilder().apply {
            interceptors().removeAll { it is CookieInterceptor || it === StreamTimeoutInterceptor }
        }.build(),
    )

    /** Forgets every cookie, also those that answers still on their way bring: they belong to whoever was signed in. */
    suspend fun clearCookies() {
        clearings++
        cookies.clearAll()
    }

    /** Sends [request] without touching the session token. */
    suspend fun send(request: Request, connectTimeoutMs: Int? = null): Response {
        val sender = connectTimeoutMs
            ?.let { client.newBuilder().connectTimeout(it.toLong(), TimeUnit.MILLISECONDS).readTimeout(it.toLong(), TimeUnit.MILLISECONDS).build() }
            ?: client
        return sender.newCall(request).await()
    }

    /** See [GrafanaSession.openSocket]. */
    fun openSocket(request: Request, listener: WebSocketListener): WebSocket = client.newWebSocket(request, listener)

    /** See [GrafanaSession.open]. */
    suspend fun open(baseUrl: HttpUrl, request: Request): Response {
        val url = request.url.toString()
        val renewalsBefore = renewals
        val sentCookies = cookies.getCookieHeader(url)
        val response = send(request)
        if (response.code != 401) return response
        val needsRotation = response.useOnIo {
            it.body.source().request(ERROR_BODY_LIMIT)
            needsTokenRotation(it.body.source().buffer.readUtf8())
        }

        val refreshed = if (needsRotation) {
            rotate(baseUrl, renewalsBefore)
        } else {
            // The WebView or another request may have replaced the token while this one was on its way.
            replacedMeanwhile(url, sentCookies, response)
        }
        if (!refreshed) throw UnauthorizedException()
        if (request.body?.isOneShot() == true) {
            throw IOException("The session was renewed. Send the request again.")
        }
        val second = send(request)
        if (second.code == 401) {
            second.useOnIo { }
            throw UnauthorizedException()
        }
        return second
    }

    /**
     * Swaps the session token, one request at a time, unless that was done since
     * [renewalsBefore]. The cookies can't tell: a proxy may change its own with every
     * answer. Renewing a token that the WebView has just renewed does no harm.
     *
     * @return false when Grafana says the session is over
     * @throws IOException when it could not be asked, in which case the session may well be fine
     */
    private suspend fun rotate(baseUrl: HttpUrl, renewalsBefore: Int): Boolean = rotation.withLock {
        if (renewals != renewalsBefore) return true
        val url = baseUrl.resolve("api/user/auth-tokens/rotate")!!
        val sentCookies = cookies.getCookieHeader(url.toString())
        val request = Request.Builder().url(url).post("{}".toRequestBody(JSON)).build()
        val response = send(request)
        response.useOnIo { }
        when (response.code) {
            in 200..299 -> {
                renewals++
                true
            }
            401, 403 -> replacedMeanwhile(url.toString(), sentCookies, response)
            else -> throw IOException("Token rotation failed with HTTP ${response.code}")
        }
    }

    /** Whether someone else changed the cookies since [sent], apart from what [answer] itself set. */
    private fun replacedMeanwhile(url: String, sent: String?, answer: Response): Boolean {
        val before = parseCookies(sent)
        val now = parseCookies(cookies.getCookieHeader(url))
        val set = answer.headers("Set-Cookie").associate { it.substringBefore('=').trim() to it.substringAfter('=', "").substringBefore(';').trim() }
        return now.any { (name, value) -> value != before[name] && value != set[name] }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val ERROR_BODY_LIMIT = 64L * 1024

        /** OkHttp's own limit is 5, and then a few slow queries would hold up every other screen of the app. */
        private const val REQUESTS_AT_ONCE = 32

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = REQUESTS_AT_ONCE })
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .build()

        private fun parseCookies(header: String?): Map<String, String> = header.orEmpty().split(';')
            .associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }

        internal fun needsTokenRotation(body: String): Boolean = runCatching {
            JSONObject(body).optString("messageId") == "session.token.rotate"
        }.getOrDefault(false)
    }
}

/** How the app introduces itself to servers other than Grafana. */
const val APP_USER_AGENT = "GrafanaCompanion/${BuildConfig.VERSION_NAME}"

/** Passes cookies between OkHttp and the shared store as they are. */
private class CookieInterceptor(private val store: SessionCookieStore, private val clearings: () -> Int) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url.toString()
        val clearingsBefore = clearings()
        val sent = store.getCookieHeader(url)
        val request = if (sent.isNullOrEmpty()) {
            chain.request()
        } else {
            chain.request().newBuilder().header("Cookie", sent).build()
        }
        val response = chain.proceed(request)
        val received = response.headers("Set-Cookie")
        // Grafana clears the session cookie on a 401. If a newer cookie arrived
        // in the meantime, that answer is about the old one and must not erase it.
        val outdated = response.code == 401 && store.getCookieHeader(url) != sent
        if (received.isNotEmpty() && !outdated && clearings() == clearingsBefore) {
            received.forEach { store.setCookie(url, it) }
            store.flush()
        }
        return response
    }
}

/** An answer that streams may be quiet for minutes, for example while a model is thinking. */
private object StreamTimeoutInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        if (chain.request().header("Accept")?.contains("text/event-stream") == true) {
            chain.withReadTimeout(10, TimeUnit.MINUTES).proceed(chain.request())
        } else {
            chain.proceed(chain.request())
        }
}

/**
 * Runs the call without blocking. Cancelling the calling coroutine cancels the
 * call, and keeps doing so until the response body is closed.
 */
private suspend fun Call.await(): Response {
    val job = currentCoroutineContext()[Job]
    val response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response) { _, unused, _ ->
                    // Called on the thread of the coroutine, which may be the main one. See useOnIo.
                    cancel()
                    Dispatchers.IO.dispatch(EmptyCoroutineContext) { unused.close() }
                }
            }
        })
    }
    if (job == null) return response
    return response.newBuilder().body(CancellableBody(response.body, job, ::cancel).body).build()
}

/** The public invokeOnCompletion only runs once the coroutine has ended, too late to unblock a read. */
@OptIn(InternalCoroutinesApi::class)
private fun Job.onCancelling(action: () -> Unit): DisposableHandle =
    invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause -> if (cause != null) action() }

/** Ends the call when [job] is cancelled, and then reports that instead of a broken connection. */
private class CancellableBody(original: ResponseBody, private val job: Job, cancelCall: () -> Unit) {
    private val watch = job.onCancelling(cancelCall)

    val body = object : ForwardingSource(original.source()) {
        override fun read(sink: Buffer, byteCount: Long): Long = try {
            super.read(sink, byteCount)
        } catch (e: IOException) {
            job.ensureActive()
            throw e
        }

        override fun close() {
            watch.dispose()
            super.close()
        }
    }.buffer().asResponseBody(original.contentType(), original.contentLength())
}

/**
 * Reads and closes the response off the main thread. Closing is network work as
 * well: OkHttp first reads what is left of the body, and Android ends an app
 * that does this on its main thread. It also happens when the coroutine was
 * cancelled, which ends the call and so doesn't wait.
 */
internal suspend fun <T> Response.useOnIo(block: (Response) -> T): T =
    withContext(NonCancellable + Dispatchers.IO) { use(block) }

/** The whole answer as text, which takes up about twice as much while it's read. */
@Throws(IOException::class, TooMuchDataException::class)
internal fun ResponseBody.text(): String {
    if (source().request(MOST_MEMORY / 2 + 1)) throw TooMuchDataException()
    return string()
}

/** The signed-in session handed to features. */
class CookieGrafanaSession(
    override val baseUrl: HttpUrl,
    override val user: GrafanaUser,
    private val http: SessionHttp,
) : GrafanaSession {
    override fun openSocket(request: Request, listener: WebSocketListener): WebSocket = http.openSocket(request, listener)

    override suspend fun open(request: Request): Response {
        val response = http.open(baseUrl, request)
        if (response.code !in 300..399) return response
        response.useOnIo { }
        throw UnauthorizedException()
    }
}
