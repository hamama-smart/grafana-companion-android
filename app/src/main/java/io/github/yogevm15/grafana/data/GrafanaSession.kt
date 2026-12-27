package io.github.yogevm15.grafana.data

import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * A signed-in Grafana session: what features need to talk to Grafana without
 * knowing about cookies, token rotation or sub-paths.
 */
interface GrafanaSession {
    /** Grafana's base URL including any sub-path, always ending in "/". */
    val baseUrl: HttpUrl
    val user: GrafanaUser

    /**
     * Runs a request with the session cookie, rotating the session token when
     * Grafana asks for it. The caller closes the response; the body may be a
     * stream (server-sent events) with no overall time limit. Cancelling the
     * coroutine, also while the body is read, cancels the call. Any HTTP status
     * except 401 and redirects is returned as is: Grafana's API never redirects,
     * but a sign-in page in front of it does, once its own session is over.
     *
     * @throws UnauthorizedException when the session has ended
     * @throws java.io.IOException when Grafana can't be reached
     */
    suspend fun open(request: Request): Response

    /**
     * Opens a WebSocket with the session cookie. It doesn't renew the session: [listener] fails with the status 401
     * then, and any request to [open] will do it.
     */
    fun openSocket(request: Request, listener: WebSocketListener): WebSocket = throw UnsupportedOperationException()

    /** A request builder for a path below [baseUrl], e.g. "api/user" (no leading slash). */
    fun request(path: String): Request.Builder = Request.Builder().url(baseUrl.resolve(path)!!)
}
