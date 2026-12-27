package io.github.yogevm15.grafana.login

import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.ServerProbe
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.data.useOnIo
import io.github.yogevm15.grafana.data.word
import io.github.yogevm15.grafana.login.SignInOptions.Companion.short
import io.github.yogevm15.grafana.util.GrafanaUrls
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

/** Why someone didn't get in, in terms a person can act on. */
sealed interface SignInProblem {
    /** @property isMaybeBlocked after so many wrong tries, Grafana refuses the right password too, with the same words */
    data class WrongPassword(val tries: Int, val isMaybeBlocked: Boolean) : SignInProblem
    data object Blocked : SignInProblem
    data object Disabled : SignInProblem

    /** The server doesn't take passwords. */
    data object NoPasswords : SignInProblem
    data class Unreachable(val problem: ConnectProblem) : SignInProblem

    /** Something else that Grafana says about it. */
    data class Refused(val message: String) : SignInProblem

    /** A sign-in service sent the user back. [message] is what Grafana says about it, if anything. */
    data class Provider(val name: String, val message: String?) : SignInProblem

    /** Grafana isn't set up to send mail. */
    data object NoMail : SignInProblem

    /** The password can't be changed in Grafana. */
    data object ForeignPassword : SignInProblem
    data object PasswordTooShort : SignInProblem
    data object PasswordTooWeak : SignInProblem
}

internal sealed interface OptionsAnswer {
    /** @property error what went wrong with the last sign-in service */
    data class Known(val options: SignInOptions, val error: String?) : OptionsAnswer

    /** Grafana, but not one whose answer the app understands. */
    data object Unreadable : OptionsAnswer

    /** Something in front of Grafana wants a sign-in of its own. */
    data object Guarded : OptionsAnswer

    /** Grafana sees no need to sign in. */
    data object SignedIn : OptionsAnswer
    data class Failed(val problem: ConnectProblem) : OptionsAnswer
}

internal sealed interface SignInAnswer {
    data object Accepted : SignInAnswer
    data object Guarded : SignInAnswer
    data class Refused(val problem: SignInProblem) : SignInAnswer
}

/**
 * The requests of the sign-in screen. None follows a redirect, so a password
 * only ever goes to the server it is meant for, and it is in no answer or error.
 */
internal class SignInClient(private val http: SessionHttp) {

    /**
     * What the server offers. [afterProvider] also takes the message that Grafana left
     * in a cookie when a sign-in service sent the user back. It is there only once.
     */
    suspend fun options(urls: GrafanaUrls, afterProvider: Boolean): OptionsAnswer = trying(urls, OptionsAnswer::Failed, OPTIONS_TIMEOUT_MS) {
        if (afterProvider) {
            ask(http, urls, "login")
        } else {
            // With a copy of the cookies: Grafana 9 notes the page someone asked for in one, and would lead there after the sign-in.
            val quiet = http.withCookies(MemoryCookieStore(http.cookies.getCookieHeader(urls.login)))
            val answer = ask(quiet, urls, "login?disableAutoLogin=true")
            // Newer versions are about to drop the settings from the page.
            if (answer is OptionsAnswer.Unreadable || answer is OptionsAnswer.Guarded) {
                ask(quiet, urls, "bootdata").takeIf { it is OptionsAnswer.Known } ?: answer
            } else {
                answer
            }
        }
    }

    private suspend fun ask(client: SessionHttp, urls: GrafanaUrls, path: String): OptionsAnswer {
        val request = Request.Builder().url(urls.base.resolve(path)!!).header("Accept", "text/html,application/json").build()
        val (code, target, body) = client.send(request, CONNECT_TIMEOUT_MS).useOnIo { Triple(it.code, it.target(), it.text()) }
        if (code in 300..399) {
            val to = target?.let(urls::pathOf)?.substringBefore('?')
            val provider = to?.takeIf { it.startsWith("login/") }?.removePrefix("login/")
            return when {
                to == "" -> OptionsAnswer.SignedIn
                // Grafana goes straight to its only sign-in service.
                provider != null -> OptionsAnswer.Known(SignInOptions(hasForm = false, providers = listOf(SignInOptions.provider(provider))), null)
                else -> OptionsAnswer.Guarded
            }
        }
        if (code >= 500) return OptionsAnswer.Failed(ConnectProblem.ServerError(urls.base.host, code))
        val settings = withContext(Dispatchers.Default) { SignInOptions.settingsIn(body) }
        return when {
            settings != null -> OptionsAnswer.Known(SignInOptions.of(settings), settings.word("loginError").ifBlank { null }?.short())
            code == 404 || body.contains(SignInOptions.BOOT_DATA) -> OptionsAnswer.Unreadable
            else -> OptionsAnswer.Guarded
        }
    }

    suspend fun signIn(urls: GrafanaUrls, user: String, password: String): SignInAnswer =
        trying(urls, { SignInAnswer.Refused(SignInProblem.Unreachable(it)) }) {
            val body = JSONObject().put("user", user).put("password", password)
            val (code, answer) = http.send(request(urls, "POST", "login", body)).useOnIo { it.code to it.json() }
            when {
                // Grafana always answers in JSON. Anything else comes from something in front of it.
                answer == null && code < 500 -> SignInAnswer.Guarded
                code in 200..299 -> SignInAnswer.Accepted
                else -> SignInAnswer.Refused(problemOf(urls, code, answer))
            }
        }

    private fun problemOf(urls: GrafanaUrls, code: Int, answer: JSONObject?): SignInProblem {
        val message = answer?.word("message").orEmpty().short()
        val id = answer?.word("messageId").orEmpty()
        return when {
            id == "login-attempt.blocked" || code == 429 -> SignInProblem.Blocked
            id == "identity.disabled" -> SignInProblem.Disabled
            id.startsWith("password-auth.") || id == "form-auth.invalid" || message.startsWith("Invalid username or password") ->
                SignInProblem.WrongPassword(tries = 1, isMaybeBlocked = false)
            message == "Login is disabled" || id == "auth.client.notConfigured" -> SignInProblem.NoPasswords
            message.isNotBlank() -> SignInProblem.Refused(message)
            else -> SignInProblem.Unreachable(ConnectProblem.ServerError(urls.base.host, code))
        }
    }

    /** Has Grafana mail a link for a new password. Null when it did, or when it doesn't know the user and won't say so. */
    suspend fun sendResetMail(urls: GrafanaUrls, user: String): SignInProblem? = trying(urls, SignInProblem::Unreachable) {
        val request = request(urls, "POST", "api/user/password/send-reset-email", JSONObject().put("userOrEmail", user))
        val (code, answer) = http.send(request).useOnIo { it.code to it.json() }
        val message = answer?.word("message").orEmpty().short()
        when {
            code in 200..299 && answer != null -> null
            code == 500 -> SignInProblem.NoMail
            code == 401 && message.contains("LDAP") -> SignInProblem.ForeignPassword
            code == 401 && answer != null -> SignInProblem.NoPasswords
            message.isNotBlank() -> SignInProblem.Refused(message)
            else -> SignInProblem.Unreachable(ConnectProblem.ServerError(urls.base.host, code))
        }
    }

    /** Sets a password for the user who has just signed in with [old]. */
    suspend fun changePassword(urls: GrafanaUrls, old: String, new: String): SignInProblem? = trying(urls, SignInProblem::Unreachable) {
        val body = JSONObject().put("oldPassword", old).put("newPassword", new).put("confirmNew", new)
        val (code, answer) = try {
            http.open(urls.base, request(urls, "PUT", "api/user/password", body)).useOnIo { it.code to it.json() }
        } catch (_: UnauthorizedException) {
            401 to null
        }
        val message = answer?.word("message").orEmpty().short()
        when {
            code in 200..299 && answer != null -> null
            message == "New password is too short" -> SignInProblem.PasswordTooShort
            answer?.word("messageId") == "password.password-policy-infringe" -> SignInProblem.PasswordTooWeak
            message.isNotBlank() -> SignInProblem.Refused(message)
            else -> SignInProblem.Unreachable(ConnectProblem.ServerError(urls.base.host, code))
        }
    }

    private fun request(urls: GrafanaUrls, method: String, path: String, body: JSONObject) = Request.Builder()
        .url(urls.base.resolve(path)!!).header("Accept", "application/json").method(method, body.toString().toRequestBody(JSON)).build()

    private suspend fun <T> trying(
        urls: GrafanaUrls, failed: (ConnectProblem) -> T, timeoutMs: Long = TIMEOUT_MS, block: suspend () -> T,
    ): T = try {
        withTimeout(timeoutMs) { block() }
    } catch (_: TimeoutCancellationException) {
        failed(ConnectProblem.TimedOut(urls.base.host))
    } catch (e: IOException) {
        failed(ServerProbe.problemOf(e, urls.base.host))
    }

    private fun Response.target(): String? = header("Location")?.let(request.url::resolve)?.toString()

    private fun Response.text(): String = body.source().run {
        request(MAX_BODY)
        buffer.readUtf8(minOf(buffer.size, MAX_BODY))
    }

    private fun Response.json(): JSONObject? = try {
        text().takeIf { it.trimStart().startsWith("{") }?.let(::JSONObject)
    } catch (_: JSONException) {
        null
    } catch (_: StackOverflowError) {
        null
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        const val CONNECT_TIMEOUT_MS = 8_000
        const val OPTIONS_TIMEOUT_MS = 12_000L

        /** Grafana may have to ask a directory far away. */
        const val TIMEOUT_MS = 45_000L

        /** The settings list every plugin. */
        const val MAX_BODY = 8L * 1024 * 1024
    }
}
