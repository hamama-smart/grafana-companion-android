package io.github.yogevm15.grafana.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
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
        .addInterceptor(CookieInterceptor(cookies))
        .addInterceptor(StreamTimeoutInterceptor)
        .build()

    private val rotation = Mutex()

    /** The same connection settings with a different set of cookies. */
    fun withCookies(other: SessionCookieStore) = SessionHttp(
        other,
        client.newBuilder().apply {
            interceptors().removeAll { it is CookieInterceptor || it === StreamTimeoutInterceptor }
        }.build(),
    )

    /** Sends [request] without touching the session token. */
    suspend fun send(request: Request, connectTimeoutMs: Int? = null): Response {
        val sender = connectTimeoutMs
            ?.let { client.newBuilder().connectTimeout(it.toLong(), TimeUnit.MILLISECONDS).readTimeout(it.toLong(), TimeUnit.MILLISECONDS).build() }
            ?: client
        return sender.newCall(request).await()
    }

    /** See [GrafanaSession.open]. */
    suspend fun open(baseUrl: HttpUrl, request: Request): Response {
        val sentCookies = cookies.getCookieHeader(request.url.toString())
        val response = send(request)
        if (response.code != 401) return response
        val needsRotation = response.use { needsTokenRotation(it.readTextUpTo(ERROR_BODY_LIMIT)) }

        val refreshed = when {
            // The WebView or another request replaced the token while this one was on its way.
            cookies.getCookieHeader(request.url.toString()).let { it != null && it != sentCookies } -> true
            needsRotation -> rotate(baseUrl, sentCookies)
            else -> false
        }
        if (!refreshed) throw UnauthorizedException()
        if (request.body?.isOneShot() == true) {
            throw IOException("The session was renewed. Send the request again.")
        }
        val second = send(request)
        if (second.code == 401) {
            second.close()
            throw UnauthorizedException()
        }
        return second
    }

    /**
     * Swaps the session token, one request at a time.
     *
     * @return false when Grafana says the session is over
     * @throws IOException when it could not be asked, in which case the session may well be fine
     */
    private suspend fun rotate(baseUrl: HttpUrl, rejectedCookies: String?): Boolean = rotation.withLock {
        val url = baseUrl.resolve("api/user/auth-tokens/rotate")!!
        val current = cookies.getCookieHeader(url.toString())
        if (current != null && current != rejectedCookies) return true
        val request = Request.Builder().url(url).post("{}".toRequestBody(JSON)).build()
        send(request).use { response ->
            when (response.code) {
                in 200..299 -> true
                401, 403 -> {
                    val latest = cookies.getCookieHeader(url.toString())
                    latest != null && latest != current
                }
                else -> throw IOException("Token rotation failed with HTTP ${response.code}")
            }
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private const val ERROR_BODY_LIMIT = 64L * 1024

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .build()

        internal fun needsTokenRotation(body: String): Boolean = runCatching {
            JSONObject(body).optString("messageId") == "session.token.rotate"
        }.getOrDefault(false)
    }
}

/** Passes cookies between OkHttp and the shared store as they are. */
private class CookieInterceptor(private val store: SessionCookieStore) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url.toString()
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
        if (received.isNotEmpty() && !outdated) {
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
                cont.resume(response) { _, unused, _ -> unused.close() }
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

/** Reads the body off the main thread. */
internal suspend fun Response.readText(): String = withContext(Dispatchers.IO) { body.string() }

private suspend fun Response.readTextUpTo(limit: Long): String = withContext(Dispatchers.IO) {
    val source = body.source()
    source.request(limit)
    source.buffer.readUtf8()
}

/** The signed-in session handed to features. */
class CookieGrafanaSession(
    override val baseUrl: HttpUrl,
    override val user: GrafanaUser,
    private val http: SessionHttp,
) : GrafanaSession {
    override suspend fun open(request: Request): Response = http.open(baseUrl, request)
}
