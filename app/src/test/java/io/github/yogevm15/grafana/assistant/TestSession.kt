package io.github.yogevm15.grafana.assistant

import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.GrafanaUser
import io.github.yogevm15.grafana.data.UnauthorizedException
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

val TEST_USER = GrafanaUser(1, 1, "demo", "Demo User", "demo@example.com", "Editor", false)

/** A small session over OkHttp that keeps the contract of [GrafanaSession]. */
class TestSession(override val baseUrl: HttpUrl, override val user: GrafanaUser = TEST_USER) : GrafanaSession {
    private val cookies = mutableMapOf<String, Cookie>()
    private val client = OkHttpClient.Builder()
        .readTimeout(60, TimeUnit.SECONDS)
        .cookieJar(object : CookieJar {
            override fun loadForRequest(url: HttpUrl) = synchronized(cookies) { cookies.values.toList() }
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) =
                synchronized(this@TestSession.cookies) { cookies.forEach { this@TestSession.cookies[it.name] = it } }
        })
        .addInterceptor { chain ->
            val own = settings
            if (own == null || "/user-storage/grafana-assistant-app:" !in chain.request().url.encodedPath) chain.proceed(chain.request())
            else Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(JSONObject().put("spec", JSONObject().put("data", JSONObject(own))).toString().toResponseBody()).build()
        }
        .build()

    /** Used instead of the user's settings on a shared server, which stay as they are. */
    var settings: Map<String, String>? = null

    override fun openSocket(request: Request, listener: WebSocketListener): WebSocket = client.newWebSocket(request, listener)

    @OptIn(InternalCoroutinesApi::class)
    override suspend fun open(request: Request): Response {
        val res = execute(request)
        if (res.code != 401) return res
        res.close()
        // Grafana wants its session token rotated every few minutes.
        val rotated = execute(request("api/user/auth-tokens/rotate").post(ByteArray(0).toRequestBody()).build()).use { it.isSuccessful }
        if (rotated) execute(request).let { if (it.code != 401) return it else it.close() }
        throw UnauthorizedException("Session ended")
    }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun execute(request: Request): Response {
        val call = client.newCall(request)
        // Also cancels while the body is read, after this has returned.
        val handle = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true) { if (it != null) call.cancel() }
        return suspendCancellableCoroutine { c ->
            c.invokeOnCancellation { handle.dispose(); call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = c.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) = c.resume(response)
            })
        }
    }

    fun signIn(login: String, password: String) {
        val body = """{"user":"$login","password":"$password"}""".toRequestBody()
        client.newCall(request("login").header("Content-Type", "application/json").post(body).build()).execute()
            .use { check(it.isSuccessful) { "Login answered ${it.code}" } }
    }
}

/** JSON with its keys in order, to compare. */
fun sorted(json: String): String {
    fun of(v: Any?): String = if (v is JSONObject) v.keys().asSequence().sorted().joinToString(",", "{", "}") { "$it:${of(v.get(it))}" } else v.toString()
    return of(JSONObject(json))
}
