package io.github.yogevm15.grafana.data

import io.github.yogevm15.grafana.util.ServerAddress
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response

/** Why a server can't be used, in terms a person can act on. */
sealed interface ConnectProblem {
    data object InvalidAddress : ConnectProblem
    data class PublicHttp(val host: String) : ConnectProblem
    data class HostNotFound(val host: String) : ConnectProblem
    data class Refused(val host: String) : ConnectProblem
    data class TimedOut(val host: String) : ConnectProblem
    data class UntrustedCertificate(val host: String) : ConnectProblem
    data class WrongCertificateName(val host: String) : ConnectProblem
    data class NotHttps(val host: String) : ConnectProblem
    data class NotGrafana(val host: String) : ConnectProblem
    data class ServerError(val host: String, val code: Int) : ConnectProblem
    data class DatabaseDown(val host: String) : ConnectProblem
    data class BasicAuth(val host: String) : ConnectProblem

    /** Another sign-in page guards the server. Signing in there may still lead to Grafana. */
    data class GuardedBy(val guard: String, val baseUrl: HttpUrl) : ConnectProblem

    /** Found, but only over plain http, which the user didn't ask for. [https] is what is wrong with the certificate, if that is why. */
    data class Unencrypted(val baseUrl: HttpUrl, val https: ConnectProblem? = null) : ConnectProblem
    data class Unreachable(val host: String) : ConnectProblem
}

sealed interface ProbeResult {
    data class Found(val baseUrl: HttpUrl, val health: GrafanaHealth) : ProbeResult
    data class Failed(val problem: ConnectProblem) : ProbeResult
}

/** Finds Grafana from an address as typed or pasted. */
class ServerProbe(private val http: SessionHttp) {

    suspend fun find(input: String): ProbeResult = when (val parsed = ServerAddress.parse(input)) {
        ServerAddress.Parsed.Invalid -> ProbeResult.Failed(ConnectProblem.InvalidAddress)
        is ServerAddress.Parsed.PublicHttp -> ProbeResult.Failed(ConnectProblem.PublicHttp(parsed.host))
        is ServerAddress.Parsed.Candidates -> tryAll(parsed.urls, httpAllowed = parsed.urls.none { it.isHttps })
    }

    private suspend fun tryAll(candidates: List<HttpUrl>, httpAllowed: Boolean): ProbeResult {
        val queue = ArrayDeque(candidates)
        val tried = mutableSetOf<HttpUrl>()
        val deadOrigins = mutableSetOf<String>()
        var problem: ConnectProblem? = null
        var certificate: ConnectProblem? = null
        while (queue.isNotEmpty() && tried.size < MAX_TRIES) {
            val base = queue.removeFirst()
            if (origin(base) in deadOrigins || !tried.add(base)) continue
            when (val answer = ask(base)) {
                is Answer.Ok -> return if (base.isHttps || httpAllowed) {
                    ProbeResult.Found(base, answer.health)
                } else {
                    ProbeResult.Failed(ConnectProblem.Unencrypted(base, certificate))
                }
                is Answer.MovedTo -> if (answer.base !in tried) queue.addFirst(answer.base)
                is Answer.Bad -> {
                    if (answer.unreachable) deadOrigins += origin(base)
                    if (answer.problem is ConnectProblem.UntrustedCertificate || answer.problem is ConnectProblem.WrongCertificateName) {
                        certificate = answer.problem
                    }
                    if (problem == null || rank(answer.problem) > rank(problem)) problem = answer.problem
                }
            }
        }
        val guarded = problem as? ConnectProblem.GuardedBy
        if (guarded != null && !guarded.baseUrl.isHttps && !httpAllowed) {
            return ProbeResult.Failed(ConnectProblem.Unencrypted(guarded.baseUrl, certificate))
        }
        return ProbeResult.Failed(problem ?: ConnectProblem.InvalidAddress)
    }

    private sealed interface Answer {
        data class Ok(val health: GrafanaHealth) : Answer
        data class MovedTo(val base: HttpUrl) : Answer
        data class Bad(val problem: ConnectProblem, val unreachable: Boolean = false) : Answer
    }

    private suspend fun ask(base: HttpUrl): Answer {
        val url = base.resolve(HEALTH)!!
        val host = base.host
        return try {
            http.send(Request.Builder().url(url).header("Accept", "application/json").build(), TIMEOUT_MS).useOnIo { response -> judge(base, response) }
        } catch (e: IOException) {
            Answer.Bad(problemOf(e, host), unreachable = true)
        } catch (_: TooMuchDataException) {
            Answer.Bad(ConnectProblem.NotGrafana(host))
        }
    }

    private fun judge(base: HttpUrl, response: Response): Answer {
        val host = base.host
        if (response.code in 300..399) {
            val target = response.header("Location")?.let(response.request.url::resolve)
                ?: return Answer.Bad(ConnectProblem.NotGrafana(host))
            val isHealth = target.encodedPath.endsWith("/$HEALTH")
            return when {
                isHealth && (target.isHttps || ServerAddress.isLocalHost(target.host)) ->
                    // Without a name before an @, which would show as if it were the server's.
                    Answer.MovedTo(
                        target.newBuilder().username("").password("").query(null).fragment(null)
                            .encodedPath(target.encodedPath.removeSuffix(HEALTH)).build(),
                    )
                isHealth && target.host == host -> Answer.Bad(ConnectProblem.NotGrafana(host))
                else -> Answer.Bad(ConnectProblem.GuardedBy(target.host, base))
            }
        }
        val health = GrafanaApiClient.parseHealth(response.body.text())
        return when {
            health != null && response.isSuccessful && health.database.equals("ok", ignoreCase = true) -> Answer.Ok(health)
            health != null -> Answer.Bad(ConnectProblem.DatabaseDown(host))
            response.code == 401 && response.header("WWW-Authenticate")?.startsWith("Basic", ignoreCase = true) == true ->
                Answer.Bad(ConnectProblem.BasicAuth(host))
            // Grafana lets anyone ask for its health. A sign-in proxy doesn't redirect requests that want JSON.
            response.code == 401 || response.code == 403 -> Answer.Bad(ConnectProblem.GuardedBy(host, base))
            response.code >= 500 -> Answer.Bad(ConnectProblem.ServerError(host, response.code))
            else -> Answer.Bad(ConnectProblem.NotGrafana(host))
        }
    }

    companion object {
        private const val HEALTH = "api/health"
        private const val TIMEOUT_MS = 8_000
        private const val MAX_TRIES = 14

        private fun origin(url: HttpUrl) = "${url.scheme}://${url.host}:${url.port}"

        /** When several addresses fail, the answer that says most about the real cause wins. */
        private fun rank(problem: ConnectProblem) = when (problem) {
            is ConnectProblem.DatabaseDown -> 8
            // On the same host it may just as well be a router or another app that wants a password.
            is ConnectProblem.GuardedBy -> if (problem.guard == problem.baseUrl.host) 4 else 7
            is ConnectProblem.BasicAuth -> 7
            is ConnectProblem.ServerError -> 6
            is ConnectProblem.UntrustedCertificate, is ConnectProblem.WrongCertificateName -> 5
            is ConnectProblem.NotGrafana -> 3
            is ConnectProblem.TimedOut, is ConnectProblem.HostNotFound -> 2
            is ConnectProblem.Refused, is ConnectProblem.Unreachable -> 1
            else -> 0
        }

        fun problemOf(e: Throwable, host: String): ConnectProblem = when (e) {
            is UnknownHostException -> ConnectProblem.HostNotFound(host)
            is SocketTimeoutException -> ConnectProblem.TimedOut(host)
            is SSLPeerUnverifiedException -> ConnectProblem.WrongCertificateName(host)
            is SSLException -> if (generateSequence(e as Throwable) { it.cause }.take(8).any { it is CertificateException || it is CertPathValidatorException }) {
                ConnectProblem.UntrustedCertificate(host)
            } else {
                ConnectProblem.NotHttps(host)
            }
            is ConnectException, is NoRouteToHostException -> ConnectProblem.Refused(host)
            else -> ConnectProblem.Unreachable(host)
        }
    }
}
