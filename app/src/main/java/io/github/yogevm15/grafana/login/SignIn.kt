package io.github.yogevm15.grafana.login

import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.util.GrafanaUrls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SignInState(
    val offer: Offer = Offer.Loading,
    val step: Step = Step.SIGN_IN,
    /** A request that the user is waiting for is on its way. */
    val isBusy: Boolean = false,
    /** Grafana has let the user in. The app is still to open. */
    val isAccepted: Boolean = false,
    val problem: SignInProblem? = null,
    /** The web page in place of the app's own form. */
    val web: WebSignIn? = null,
) {
    /** What to show when it isn't known: servers without a password form are rare. */
    val options: SignInOptions get() = (offer as? Offer.Known)?.options ?: SignInOptions()

    enum class Step {
        SIGN_IN, RESET, RESET_SENT,

        /** Suggested after signing in with the password every new Grafana has. */
        NEW_PASSWORD,
    }
}

sealed interface Offer {
    data object Loading : Offer
    data class Known(val options: SignInOptions) : Offer

    /** The server didn't say it in a way the app understands. */
    data object Unknown : Offer
    data class Unreachable(val problem: ConnectProblem) : Offer
}

/**
 * A page that signs in, for what the app can't do itself.
 *
 * @property key tells it apart from one opened before
 * @property provider whose sign-in it is, or null for Grafana's own page
 * @property isGuard it is there because something in front of Grafana wants a sign-in first
 */
data class WebSignIn(val key: String, val url: String, val provider: String? = null, val isGuard: Boolean = false)

/**
 * Signing in to one server. Passwords pass through and are kept nowhere.
 *
 * @param onAccepted Grafana has given the app a session
 */
class SignIn(private val scope: CoroutineScope, http: SessionHttp, private val onAccepted: () -> Unit) {
    private val client = SignInClient(http)
    private val _state = MutableStateFlow(SignInState())
    val state: StateFlow<SignInState> = _state.asStateFlow()

    private var urls: GrafanaUrls? = null
    private var isStale = true
    private var loading: Job? = null
    private var attempt: Job? = null
    private var pages = 0
    private var guardsPassed = 0
    private var triedUser = ""
    private var tries = 0

    /** Starts afresh, unless the user only went to look at the other servers. */
    fun open(server: GrafanaUrls) {
        if (!isStale && server.base == urls?.base && _state.value.offer !is Offer.Unreachable) return
        urls = server
        isStale = false
        guardsPassed = 0
        tries = 0
        cancelAll()
        _state.value = SignInState()
        load()
    }

    /** The user is in, or gave up on this server. What is on the screen stays, as it may be fading out. */
    fun close() {
        isStale = true
        cancelAll()
    }

    private fun cancelAll() {
        loading?.cancel()
        attempt?.cancel()
    }

    /** Asks for the ways to sign in again, when there was no answer. */
    fun retry() {
        if (_state.value.offer !is Offer.Unreachable || isStale) return
        _state.update { it.copy(offer = Offer.Loading) }
        load()
    }

    private fun load(provider: String? = null) {
        val server = urls ?: return
        loading?.cancel()
        loading = scope.launch {
            val answer = client.options(server, afterProvider = provider != null)
            when (answer) {
                is OptionsAnswer.Known -> _state.update { it.copy(offer = Offer.Known(answer.options)) }
                OptionsAnswer.Guarded -> if (provider == null) openWeb(server.login, isGuard = true)
                OptionsAnswer.SignedIn -> onAccepted()
                else -> Unit
            }
            _state.update {
                when {
                    it.offer != Offer.Loading -> it
                    answer is OptionsAnswer.Failed -> it.copy(offer = Offer.Unreachable(answer.problem))
                    else -> it.copy(offer = Offer.Unknown)
                }
            }
            if (provider != null && answer != OptionsAnswer.SignedIn) {
                val message = (answer as? OptionsAnswer.Known)?.error
                _state.update { it.copy(problem = SignInProblem.Provider(provider, message)) }
            }
        }
    }

    // With a password

    fun signIn(user: String, password: String) {
        val server = urls ?: return
        if (user != triedUser) tries = 0
        triedUser = user
        start {
            when (val answer = client.signIn(server, user, password)) {
                SignInAnswer.Accepted -> {
                    tries = 0
                    val isDefault = password == DEFAULT_PASSWORD && !_state.value.options.hasForeignPasswords
                    if (isDefault) {
                        _state.update { it.copy(isBusy = false, step = SignInState.Step.NEW_PASSWORD) }
                    } else {
                        enter()
                    }
                }
                SignInAnswer.Guarded -> openWeb(server.login, isGuard = true)
                is SignInAnswer.Refused -> fail(
                    if (answer.problem is SignInProblem.WrongPassword) {
                        tries++
                        SignInProblem.WrongPassword(tries, isMaybeBlocked = tries >= TRIES_BEFORE_BLOCK)
                    } else {
                        answer.problem
                    },
                )
            }
        }
    }

    /** The screen stays busy until the app opens or [onNotEntered]. */
    private fun enter() {
        _state.update { it.copy(isAccepted = true, isBusy = true, problem = null) }
        onAccepted()
    }

    /** The session turned out not to work, or couldn't be checked. */
    fun onNotEntered() = _state.update { it.copy(isAccepted = false, isBusy = false, step = SignInState.Step.SIGN_IN) }

    fun changePassword(new: String) {
        val server = urls ?: return
        start {
            when (val problem = client.changePassword(server, DEFAULT_PASSWORD, new)) {
                null -> enter()
                else -> fail(problem)
            }
        }
    }

    fun askForReset() = _state.update { it.copy(step = SignInState.Step.RESET, problem = null) }

    fun sendResetMail(user: String) {
        val server = urls ?: return
        start {
            when (val problem = client.sendResetMail(server, user)) {
                null -> _state.update { it.copy(isBusy = false, step = SignInState.Step.RESET_SENT) }
                else -> fail(problem)
            }
        }
    }

    private fun start(block: suspend () -> Unit) {
        if (_state.value.isBusy) return
        _state.update { it.copy(isBusy = true, problem = null) }
        attempt = scope.launch { block() }
    }

    private fun fail(problem: SignInProblem) = _state.update { it.copy(isBusy = false, problem = problem) }

    /** Gives up waiting. */
    fun cancel() {
        attempt?.cancel()
        _state.update { it.copy(isBusy = false, isAccepted = false) }
    }

    /** One step back. A password that was taken needs no change. */
    fun back() = when (_state.value.step) {
        SignInState.Step.NEW_PASSWORD -> {
            attempt?.cancel()
            enter()
        }
        else -> {
            attempt?.cancel()
            _state.update { it.copy(step = SignInState.Step.SIGN_IN, isBusy = false, problem = null) }
        }
    }

    // On a web page

    fun openProvider(provider: SignInProvider) {
        val server = urls ?: return
        openWeb(server.base.newBuilder().addPathSegment("login").addPathSegment(provider.id).build().toString(), provider.name)
    }

    fun openSignUp() {
        urls?.let { openWeb(it.base.resolve("signup").toString()) }
    }

    fun openWebPage() {
        urls?.let { openWeb(it.login) }
    }

    private fun openWeb(url: String, provider: String? = null, isGuard: Boolean = false) {
        attempt?.cancel()
        _state.update { it.copy(isBusy = false, problem = null, web = WebSignIn("$WEB_KEY-${++pages}", url, provider, isGuard)) }
    }

    fun closeWeb() = _state.update { it.copy(web = null) }

    /** A page of a sign-in service or for a new account has led back to Grafana's form. The app has its own. */
    fun onWebReturned() {
        val provider = _state.value.web?.provider
        closeWeb()
        if (provider != null) load(provider)
    }

    /** The guard has let the user through to Grafana's form, so the app may be able to ask now. */
    fun onGuardPassed() {
        val server = urls ?: return
        if (_state.value.web?.isGuard != true || loading?.isActive == true || guardsPassed >= MAX_GUARDS) return
        guardsPassed++
        loading = scope.launch {
            val answer = client.options(server, afterProvider = false)
            if (answer is OptionsAnswer.Known) _state.update { it.copy(offer = Offer.Known(answer.options), web = null) }
        }
    }

    companion object {
        const val WEB_KEY = "login"
        private const val DEFAULT_PASSWORD = "admin"

        /** Grafana's own limit, within five minutes, unless it is set up differently. */
        private const val TRIES_BEFORE_BLOCK = 5
        private const val MAX_GUARDS = 3
    }
}
