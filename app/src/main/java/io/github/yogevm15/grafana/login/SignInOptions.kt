package io.github.yogevm15.grafana.login

import io.github.yogevm15.grafana.data.word
import org.json.JSONException
import org.json.JSONObject

/** A sign-in service of the server, reached at `login/<id>`. */
data class SignInProvider(val id: String, val name: String)

/** The ways into a Grafana, as it tells anyone who asks. */
data class SignInOptions(
    val hasForm: Boolean = true,
    val providers: List<SignInProvider> = emptyList(),
    /** Grafana mails a code instead of asking for a password. */
    val hasEmailCode: Boolean = false,
    val canResetPassword: Boolean = true,
    val canSignUp: Boolean = false,
    /** What the server's owner wants people to enter, when that isn't the usual. */
    val userHint: String? = null,
    val passwordHint: String? = null,
    /** Passwords come from somewhere else, such as a company directory, and can't be changed in Grafana. */
    val hasForeignPasswords: Boolean = false,
) {
    /** Nothing the app could offer. A header or a link signs people in there. */
    val isEmpty: Boolean get() = !hasForm && !hasEmailCode && providers.isEmpty()

    companion object {
        /** The order of Grafana's own page. Others come last. */
        private val ORDER = listOf("saml", "google", "azuread", "github", "gitlab", "grafana_com", "okta", "generic_oauth")
        private val NAMES = mapOf(
            "google" to "Google", "azuread" to "Microsoft", "github" to "GitHub", "gitlab" to "GitLab",
            "grafana_com" to "Grafana.com", "okta" to "Okta", "generic_oauth" to "OAuth", "saml" to "SAML",
        )

        internal fun provider(id: String, name: String? = null) =
            SignInProvider(id, (name?.trim()?.ifEmpty { null } ?: NAMES[id] ?: id).short(MAX_NAME))

        internal fun of(settings: JSONObject): SignInOptions {
            val oauth = settings.optJSONObject("oauth") ?: JSONObject()
            val auth = settings.optJSONObject("auth") ?: JSONObject()
            val saml = if (settings.optBoolean("samlEnabled")) listOf(provider("saml", settings.word("samlName"))) else emptyList()
            val others = oauth.keys().asSequence().take(MAX_PROVIDERS).map { id -> provider(id, oauth.optJSONObject(id)?.word("name")) }.toList()
            val hasEmailCode = auth.optBoolean("passwordlessEnabled")
            return SignInOptions(
                hasForm = !settings.optBoolean("disableLoginForm") && !hasEmailCode,
                providers = (saml + others).sortedWith(
                    compareBy({ ORDER.indexOf(it.id).let { place -> if (place < 0) ORDER.size else place } }, { it.name.lowercase() }),
                ),
                hasEmailCode = hasEmailCode,
                canResetPassword = !auth.optBoolean("disableLogin"),
                canSignUp = !settings.optBoolean("disableUserSignUp", true),
                userHint = settings.hint("loginHint", "email or username"),
                passwordHint = settings.hint("passwordHint", "password"),
                hasForeignPasswords = settings.optBoolean("ldapEnabled") || settings.optBoolean("authProxyEnabled"),
            )
        }

        private fun JSONObject.hint(name: String, usual: String) =
            word(name).trim().takeIf { it.isNotEmpty() && !it.equals(usual, ignoreCase = true) }?.short(MAX_NAME)

        /** Reads the settings out of an answer in JSON (`bootdata`) or out of the sign-in page, where a script sets them. */
        internal fun settingsIn(body: String): JSONObject? = try {
            if (body.trimStart().startsWith("{")) {
                JSONObject(body).optJSONObject("settings")
            } else {
                settingsObject(body)?.let(::JSONObject)
            }
        } catch (_: JSONException) {
            null
        } catch (_: StackOverflowError) {
            // Android's parser goes as deep as the text does.
            null
        }

        private val SETTINGS = Regex("[\"']?\\bsettings[\"']?\\s*:\\s*(?=\\{)")

        /** The text of the object after `settings:`. The page around it is a script, but this part is always JSON. */
        private fun settingsObject(page: String): String? {
            val script = page.indexOf(BOOT_DATA).takeIf { it >= 0 } ?: return null
            val start = SETTINGS.find(page, script)?.range?.last?.plus(1) ?: return null
            var depth = 0
            var inText = false
            var i = start
            while (i < page.length) {
                when (page[i]) {
                    '\\' -> if (inText) i++
                    '"' -> inText = !inText
                    '{' -> if (!inText) depth++
                    '}' -> if (!inText && --depth == 0) return page.substring(start, i + 1)
                }
                i++
            }
            return null
        }

        /** Nobody has signed in yet, so the server may be anyone's: what it says must not fill the screen, or hang the app. */
        internal fun String.short(max: Int = MAX_MESSAGE) = if (length > max) take(max) + "…" else this

        private const val MAX_PROVIDERS = 19
        private const val MAX_NAME = 100
        private const val MAX_MESSAGE = 500
        internal const val BOOT_DATA = "grafanaBootData"
    }
}
