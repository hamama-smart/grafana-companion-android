package io.github.yogevm15.grafana.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.AlertsController
import io.github.yogevm15.grafana.alerts.ConnectAlerts
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.alerts.SessionAlerts
import io.github.yogevm15.grafana.alerts.data.LiveAlerts
import io.github.yogevm15.grafana.alerts.data.isRuleList
import io.github.yogevm15.grafana.alerts.data.ruleOfPath
import io.github.yogevm15.grafana.alerts.data.searchOfPath
import io.github.yogevm15.grafana.alerts.data.toPath
import io.github.yogevm15.grafana.alerts.forHome
import io.github.yogevm15.grafana.assistant.AssistantLaunch
import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.assistant.AssistantSessions
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.dashboard.state.DashboardSource
import io.github.yogevm15.grafana.dashboard.state.GrafanaDashboards
import io.github.yogevm15.grafana.dashboard.state.LiveDashboard
import io.github.yogevm15.grafana.dashboard.state.OpenDashboards
import io.github.yogevm15.grafana.data.AppPreferences
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.BrowseFilter
import io.github.yogevm15.grafana.data.BrowseIndex
import io.github.yogevm15.grafana.data.BrowseResult
import io.github.yogevm15.grafana.data.BrowseSort
import io.github.yogevm15.grafana.data.CachedSession
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.data.DashboardSummary
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.data.GrafanaApiException
import io.github.yogevm15.grafana.data.GrafanaUser
import io.github.yogevm15.grafana.data.OutsideFiring
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.ProbeResult
import io.github.yogevm15.grafana.data.RecentDashboard
import io.github.yogevm15.grafana.data.ServerProbe
import io.github.yogevm15.grafana.data.SessionCache
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.data.ThemeMode
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.data.WebViewCookieStore
import io.github.yogevm15.grafana.login.SignIn
import io.github.yogevm15.grafana.ui.nav.BackStack
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.PageState
import io.github.yogevm15.grafana.ui.nav.Tab
import io.github.yogevm15.grafana.util.GrafanaUrls
import io.github.yogevm15.grafana.util.queryParameter
import io.github.yogevm15.grafana.web.Downloads
import io.github.yogevm15.grafana.web.SessionCheck
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl

data class BrowseState(
    val filter: BrowseFilter = BrowseFilter(),
    val index: BrowseIndex? = null,
    val result: BrowseResult? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(
    application: Application,
    saved: SavedStateHandle,
    private val api: GrafanaApiClient,
    connectDashboards: (GrafanaRest) -> DashboardSource = { GrafanaDashboards(it) },
    connectAlerts: ConnectAlerts = { rest, scope, isInFront, dataSources, onSessionExpired ->
        LiveAlerts(rest, scope, isInFront, { application.resources }, dataSources, onSessionExpired = onSessionExpired)
    },
) : AndroidViewModel(application) {
    private val prefs = AppPreferences(application)
    private val cache = SessionCache(application.filesDir)
    private val probe = ServerProbe(api.http)

    private val _state = MutableStateFlow(
        AppState(themeMode = prefs.themeMode, wallpaperColors = prefs.wallpaperColors, outside = UNKNOWN_OUTSIDE),
    )
    val state: StateFlow<AppState> = _state.asStateFlow()

    private val restored = saved.get<Bundle>(SAVED_KEY)
    private val _backStack = MutableStateFlow(BackStack.fromJson(restored?.getString("back_stack")))
    val backStack: StateFlow<BackStack> = _backStack.asStateFlow()

    /** Whether the app is on the screen. */
    val isInFront = MutableStateFlow(false)
    private val dashboards = OpenDashboards(viewModelScope, isInFront, ::onMoved, ::onSessionExpired, connectDashboards)
    private val alerts = SessionAlerts(viewModelScope) { rest, scope ->
        connectAlerts(rest, scope, isInFront, { dashboards.source(rest.session).dataSources() }, ::onSessionExpired)
    }

    /** The sign-in screen's own state. Whether the app is signed in is up to [checkLogin]. */
    val signIn = SignIn(viewModelScope, api.http, onAccepted = ::enter)

    private val noticeChannel = Channel<Notice>(Channel.BUFFERED)
    val notices: Flow<Notice> = noticeChannel.receiveAsFlow()

    private val _assistantLaunch = MutableStateFlow<AssistantLaunch?>(null)
    val assistantLaunch: StateFlow<AssistantLaunch?> = _assistantLaunch.asStateFlow()

    /** The search box in Browse. */
    val searchText = TextFieldState(restored?.getString("search").orEmpty())
    private val filter = MutableStateFlow(
        BrowseFilter(
            folderUid = restored?.getString("folder"), tags = restored?.getStringArrayList("tags").orEmpty().toSet(),
            starredOnly = restored?.getBoolean("starred") == true, sort = prefs.browseSort,
        ),
    )

    val browse: StateFlow<BrowseState> = run {
        val index = _state.map { it.library }.distinctUntilChanged { a, b -> a === b }.map { it?.let(::BrowseIndex) }
        val query = snapshotFlow { searchText.text.toString() }
        val recents = _state.map { it.recents }.distinctUntilChanged()
        combine(index, query, filter, recents) { currentIndex, text, currentFilter, opened ->
            val full = currentFilter.copy(query = text)
            BrowseState(full, currentIndex, currentIndex?.browse(full, opened))
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BrowseState())
    }

    /** Changes with every sign-in, sign-out and server change, so that late answers can be told apart. */
    private var epoch = 0
    private var refreshJob: Job? = null
    private var sessionJob: Job? = null
    private var lastRefresh = 0L
    private var pendingLink: String? = restored?.getString("pending_link")

    /** Stars set here that a list loaded at the same time may not have yet. */
    private val starChanges = mutableMapOf<String, StarChange>()
    private val starRequests = Mutex()

    private class StarChange(val starred: Boolean, var isSaved: Boolean = false)

    /** What Grafana last said about the dashboards in [starChanges]. */
    private val savedStars = mutableMapOf<String, Boolean>()

    /** Dashboards that may have been edited on Grafana's own page since they were loaded, by their page. */
    private val outdated = mutableSetOf<Long>()

    init {
        saved.setSavedStateProvider(SAVED_KEY) {
            Bundle().apply {
                putString("back_stack", _backStack.value.toJson())
                putString("search", searchText.text.toString())
                putString("folder", filter.value.folderUid)
                putStringArrayList("tags", ArrayList(filter.value.tags))
                putBoolean("starred", filter.value.starredOnly)
                putString("pending_link", pendingLink)
            }
        }
        viewModelScope.launch {
            _backStack.collect { stack ->
                val pages = stack.entries.filterIsInstance<Destination.Page>().filterNot(stack::isWeb).map { it.id }.toSet()
                dashboards.retain(pages)
                outdated.retainAll(pages)
                (stack.current as? Destination.Page)?.let { if (outdated.remove(it.id)) dashboards[it.id]?.reload() }
            }
        }
        viewModelScope.launch {
            _state.map { it.phase to it.urls }.distinctUntilChanged().collect { (phase, urls) ->
                when (phase) {
                    Phase.LOGIN -> urls?.let(signIn::open)
                    // Someone who only looks at the other servers may come back.
                    Phase.CONNECT -> signIn.cancel()
                    else -> signIn.close()
                }
            }
        }
        viewModelScope.launch {
            // Home lists them and every tab counts them.
            combine(_state.map { state -> state.session.takeIf { state.phase == Phase.READY } }, _backStack.map { it.current is Destination.TopLevel }) { session, isTab ->
                session.takeIf { isTab }
            }.distinctUntilChanged().collectLatest { session ->
                if (session != null) alerts.of(session).outside.collect { found ->
                    _state.update { if (it.session === session) it.copy(outside = found.forHome()) else it }
                }
            }
        }
        start()
    }

    // Session

    private fun start() {
        val urls = prefs.serverUrl?.let(GrafanaUrls::of)
        if (urls == null) {
            _state.update { it.copy(phase = Phase.CONNECT) }
            return
        }
        _state.update { it.copy(urls = urls) }
        sessionJob = viewModelScope.launch {
            val cached = cache.read()?.takeIf { it.serverUrl == urls.base.toString() }
            if (cached != null) {
                _state.update {
                    it.copy(
                        phase = Phase.READY,
                        version = cached.version,
                        session = api.session(urls.base, cached.user),
                        library = cached.library,
                        recents = cached.recents,
                        assistant = cached.assistant,
                    )
                }
                openPendingLink()
                refresh(byUser = false)
            } else {
                checkSession(urls.base)
            }
        }
    }

    /** Finds out whether the saved server still knows this user. */
    private suspend fun checkSession(base: HttpUrl) {
        try {
            signedIn(base, api.currentUser(base))
        } catch (_: UnauthorizedException) {
            _state.update { it.copy(phase = Phase.LOGIN, login = LoginState()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(phase = Phase.UNREACHABLE, refreshProblem = problemOf(e, base)) }
        }
    }

    private fun problemOf(e: Exception, base: HttpUrl): RefreshProblem = when {
        e is IOException -> RefreshProblem.Offline(ServerProbe.problemOf(e, base.host))
        e is GrafanaApiException && e.statusCode in 502..504 ->
            RefreshProblem.Offline(ConnectProblem.ServerError(base.host, e.statusCode))
        else -> RefreshProblem.Refused(e.message.orEmpty())
    }

    fun retryStart() {
        val base = _state.value.urls?.base ?: return
        sessionJob?.cancel()
        _state.update { it.copy(phase = Phase.STARTING, refreshProblem = null) }
        sessionJob = viewModelScope.launch { checkSession(base) }
    }

    private suspend fun signedIn(base: HttpUrl, user: GrafanaUser) {
        val before = _state.value.user
        if (before != null && (before.id != user.id || before.orgId != user.orgId)) forgetUser()
        epoch++
        // What was open before the session ended. Home opens a new one as soon as it shows.
        alerts.refresh()
        // Its answers would count for nothing any more.
        refreshJob?.cancel()
        _state.update {
            it.copy(
                phase = Phase.READY,
                session = api.session(base, user),
                login = LoginState(),
                connect = ConnectState(),
                refreshProblem = null,
            )
        }
        dashboards.resume()
        saveCache()
        openPendingLink()
        refresh(byUser = false)
    }

    /** Drops everything that belongs to the user, but not the server. */
    private suspend fun forgetUser() {
        epoch++
        refreshJob?.cancel()
        // Or a running answer would go on for the wrong user or server.
        AssistantSessions.clear(getApplication())
        dashboards.clear()
        alerts.clear()
        _backStack.value = BackStack()
        _assistantLaunch.value = null
        searchText.clearText()
        filter.update { BrowseFilter(sort = it.sort) }
        lastRefresh = 0
        starChanges.clear()
        savedStars.clear()
        _state.update {
            it.copy(
                session = null, library = null, recents = emptyList(), alerts = null, outside = UNKNOWN_OUTSIDE,
                assistant = AssistantStatus.Unknown, isCheckingAssistant = false, isRefreshing = false, refreshProblem = null,
            )
        }
        withContext(NonCancellable) { cache.clear() }
    }

    fun openConnect() {
        // A check of the old server must not take the user away from here.
        sessionJob?.cancel()
        _state.update { state ->
            state.copy(
                phase = Phase.CONNECT,
                login = state.login.copy(isChecking = false),
                connect = ConnectState(returnTo = state.phase.takeIf { state.urls != null && it != Phase.CONNECT }),
            )
        }
    }

    fun cancelConnect() {
        val connect = _state.value.connect
        if (connect.isConnecting) {
            sessionJob?.cancel()
            _state.update { it.copy(connect = connect.copy(isConnecting = false)) }
            return
        }
        val target = connect.returnTo ?: return
        sessionJob?.cancel()
        _state.update { it.copy(phase = target, connect = ConnectState()) }
        if (target == Phase.READY) openPendingLink()
    }

    fun connect(input: String) {
        sessionJob?.cancel()
        _state.update { it.copy(connect = it.connect.copy(isConnecting = true, problem = null)) }
        sessionJob = viewModelScope.launch {
            when (val result = probe.find(input)) {
                is ProbeResult.Failed ->
                    _state.update { it.copy(connect = it.connect.copy(isConnecting = false, problem = result.problem)) }
                is ProbeResult.Found -> {
                    useServer(result.baseUrl, result.health.version)
                    checkSession(result.baseUrl)
                    _state.update { it.copy(connect = ConnectState()) }
                }
            }
        }
    }

    /** Goes to the sign-in page of whatever guards the server. */
    fun connectThrough(baseUrl: HttpUrl) {
        sessionJob?.cancel()
        sessionJob = viewModelScope.launch {
            useServer(baseUrl, version = "")
            _state.update { it.copy(phase = Phase.LOGIN, login = LoginState(), connect = ConnectState()) }
        }
    }

    private suspend fun useServer(base: HttpUrl, version: String) {
        val saved = base.toString().trimEnd('/')
        if (prefs.serverUrl != saved) {
            // Not half of it, when the user cancels just now.
            withContext(NonCancellable) {
                // There is nothing left to go back to.
                _state.update { it.copy(connect = it.connect.copy(returnTo = null)) }
                forgetUser()
                api.http.clearCookies()
                prefs.serverUrl = saved
            }
        }
        _state.update { it.copy(urls = GrafanaUrls(base), version = version) }
    }

    /** Called when the web page for signing in seems done ([byUser] false), or when the user says so. */
    fun checkLogin(byUser: Boolean) = checkLogin(byUser, LoginState.Reason.NOT_SIGNED_IN_YET)

    /** Grafana has just accepted the user. */
    private fun enter() = checkLogin(byUser = true, ifRefused = LoginState.Reason.SESSION_NOT_KEPT)

    /** Gives up waiting for the sign-in. */
    fun cancelSignIn() {
        signIn.cancel()
        if (_state.value.run { phase != Phase.LOGIN || !login.isChecking }) return
        sessionJob?.cancel()
        _state.update { it.copy(login = LoginState()) }
        signIn.onNotEntered()
    }

    private fun checkLogin(byUser: Boolean, ifRefused: LoginState.Reason) {
        val state = _state.value
        val base = state.urls?.base ?: return
        // The user's own request takes the place of one that runs unseen.
        if (state.phase != Phase.LOGIN || (state.login.isChecking && (state.login.byUser || !byUser))) return
        _state.update { it.copy(login = LoginState(isChecking = true, byUser = byUser, reason = it.login.reason.takeIf { !byUser })) }
        sessionJob?.cancel()
        sessionJob = viewModelScope.launch {
            val reason = try {
                signedIn(base, api.currentUser(base))
                return@launch
            } catch (_: UnauthorizedException) {
                ifRefused.takeIf { byUser }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                LoginState.Reason.UNREACHABLE
            }
            _state.update { it.copy(login = LoginState(reason = reason ?: it.login.reason)) }
            signIn.onNotEntered()
        }
    }

    /** Shows the sign-in page. The open screens stay as they are and come back afterwards. */
    fun onSessionExpired() {
        if (_state.value.phase != Phase.READY) return
        epoch++
        refreshJob?.cancel()
        _state.update {
            it.copy(
                phase = Phase.LOGIN,
                isRefreshing = false,
                isCheckingAssistant = false,
                login = LoginState(reason = LoginState.Reason.SESSION_EXPIRED),
            )
        }
    }

    fun signOut(clearWebData: suspend () -> Unit) {
        val base = _state.value.urls?.base ?: return
        val cookieHeader = api.http.cookies.getCookieHeader(base.toString())
        sessionJob?.cancel()
        // Off the screens of the user first, or they show for a moment without one.
        _state.update { it.copy(phase = Phase.STARTING) }
        val clearing = viewModelScope.launch {
            forgetUser()
            api.http.clearCookies()
            clearWebData()
            _state.update { it.copy(phase = Phase.LOGIN, login = LoginState()) }
        }
        sessionJob = clearing
        if (cookieHeader == null) return
        val signedOut = epoch
        // With its own copy of the cookies, so it can't disturb the next sign-in.
        val oldSession = GrafanaApiClient(api.http.withCookies(MemoryCookieStore(cookieHeader)))
        viewModelScope.launch {
            val ended = withTimeoutOrNull(SIGN_OUT_TIMEOUT_MS) {
                try {
                    oldSession.logout(base)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            clearing.join()
            if (ended != true && epoch == signedOut) {
                _state.update {
                    if (it.phase == Phase.LOGIN && it.login.reason == null) {
                        it.copy(login = it.login.copy(reason = LoginState.Reason.SIGN_OUT_INCOMPLETE))
                    } else {
                        it
                    }
                }
            }
        }
    }

    // Content

    fun refresh(byUser: Boolean = true) {
        val state = _state.value
        val base = state.urls?.base ?: return
        if (state.phase != Phase.READY) return
        if (byUser) alerts.refreshOutside()
        if (refreshJob?.isActive == true) {
            if (byUser) _state.update { it.copy(isRefreshing = true) }
            return
        }
        val started = epoch
        fun apply(change: (AppState) -> AppState) {
            if (epoch == started) _state.update(change)
        }
        _state.update { it.copy(isRefreshing = byUser, isCheckingAssistant = true) }
        refreshJob = viewModelScope.launch {
            try {
                coroutineScope {
                    launch {
                        val user = api.currentUser(base)
                        val known = _state.value.user
                        if (known == null || known.id == user.id) {
                            apply { it.withUser(base, user) }
                        } else if (epoch == started && _state.value.phase == Phase.READY) {
                            // The app ended between someone else's sign-in and saving it.
                            sessionJob = viewModelScope.launch { signedIn(base, user) }
                        }
                    }
                    launch {
                        val included = starChanges.filterValues { it.isSaved }
                        val library = api.library(base)
                        if (epoch == started) {
                            included.forEach { (uid, change) -> if (starChanges[uid] === change) starChanges.remove(uid) }
                            val current = starChanges.entries.fold(library) { list, (uid, change) -> list.withStar(uid, change.starred) }
                            apply { it.copy(library = current) }
                        }
                    }
                    launch {
                        // Without an answer the alerts known so far stay.
                        quietly {
                            val alerts = try {
                                api.firingAlerts(base)
                            } catch (e: GrafanaApiException) {
                                apply { it.withoutQuiet() }
                                throw e
                            }
                            apply { it.copy(alerts = alerts) }
                        }
                    }
                    launch {
                        val status = quietly { api.probeAssistant(base) }
                        apply { it.copy(assistant = keepKnown(it.assistant, status), isCheckingAssistant = false) }
                    }
                    launch {
                        quietly { api.health(base) }?.let { health -> apply { it.copy(version = health.version) } }
                    }
                }
                if (epoch == started) lastRefresh = System.currentTimeMillis()
                apply { it.copy(refreshProblem = null) }
                viewModelScope.launch { saveCache() }
            } catch (_: UnauthorizedException) {
                if (epoch == started) onSessionExpired()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                apply { it.copy(refreshProblem = problemOf(e, base)) }
                if (byUser && epoch == started && _state.value.library != null) {
                    notify(Notice(R.string.notice_refresh_failed, action = Notice.Action(R.string.action_retry) { refresh() }))
                }
            }
            apply { it.copy(isRefreshing = false, isCheckingAssistant = false) }
        }
    }

    /** Grafana can't tell what fires. Known alerts are worth showing, but not that there are none. */
    private fun AppState.withoutQuiet() = if (alerts?.isEmpty() == true) copy(alerts = null) else this

    /** Keeps the session as it is when nothing about the user is new, as screens depend on it. */
    private fun AppState.withUser(base: HttpUrl, new: GrafanaUser): AppState {
        val known = user
        // The role comes from a second request, which may fail on its own.
        val isSame = known != null && known.id == new.id && known.orgId == new.orgId
        val now = if (isSame && new.role.isEmpty()) new.copy(role = known.role, orgName = known.orgName) else new
        return if (now == known) this else copy(session = api.session(base, now))
    }

    /** A part of the refresh that may fail on its own without hiding the rest. */
    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: UnauthorizedException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun keepKnown(known: AssistantStatus, now: AssistantStatus?): AssistantStatus = when {
        now != null && now != AssistantStatus.Unreachable -> now
        known is AssistantStatus.Available -> known
        else -> AssistantStatus.Unreachable
    }

    /** Runs while the app is in front: reloads what is old, and keeps trying while Grafana can't be reached. */
    suspend fun keepFresh() {
        while (true) {
            val state = _state.value
            when {
                state.phase == Phase.UNREACHABLE -> state.urls?.base?.let { base ->
                    if (sessionJob?.isActive != true) sessionJob = viewModelScope.launch { checkSession(base) }
                    sessionJob?.join()
                }
                state.phase != Phase.READY -> Unit
                state.refreshProblem != null -> refresh(byUser = false)
                System.currentTimeMillis() - lastRefresh !in 0..STALE_MS -> refresh(byUser = false)
                else -> refreshAlerts()
            }
            delay(if (_state.value.refreshProblem != null) OFFLINE_RETRY_MS else ALERTS_EVERY_MS)
        }
    }

    /** The phone has a connection again. */
    fun onNetworkAvailable() {
        when {
            _state.value.phase == Phase.UNREACHABLE -> retryStart()
            _state.value.phase == Phase.LOGIN -> signIn.retry()
            _state.value.refreshProblem != null -> refresh(byUser = false)
        }
        dashboards.retryOffline()
    }

    private suspend fun refreshAlerts() {
        val base = _state.value.urls?.base?.takeIf { _state.value.phase == Phase.READY } ?: return
        val started = epoch
        try {
            val alerts = api.firingAlerts(base)
            if (epoch == started) _state.update { it.copy(alerts = alerts) }
        } catch (_: UnauthorizedException) {
            if (epoch == started) onSessionExpired()
        } catch (_: GrafanaApiException) {
            if (epoch == started) _state.update { it.withoutQuiet() }
        } catch (_: IOException) {
        }
    }

    fun toggleStar(uid: String) {
        val dashboard = dashboard(uid) ?: return
        setStar(dashboard, !dashboard.isStarred)
    }

    private fun setStar(dashboard: DashboardSummary, starred: Boolean) {
        val base = _state.value.urls?.base ?: return
        val started = epoch
        val change = StarChange(starred)
        if (dashboard.uid !in starChanges) savedStars[dashboard.uid] = dashboard.isStarred
        starChanges[dashboard.uid] = change
        fun isLatest() = epoch == started && starChanges[dashboard.uid] === change
        fun show(value: Boolean) = _state.update { it.copy(library = it.library?.withStar(dashboard.uid, value)) }
        /** Back to what Grafana has. Earlier taps may have failed as well. Returns false when that is what the user wants. */
        fun undo(): Boolean {
            if (!isLatest()) return false
            starChanges.remove(dashboard.uid)
            val saved = savedStars.remove(dashboard.uid) ?: !starred
            show(saved)
            return saved != starred
        }
        show(starred)
        viewModelScope.launch {
            try {
                // In the order of the taps, so that the last one counts.
                starRequests.withLock { if (epoch == started) api.setStarred(base, dashboard.uid, starred) }
                change.isSaved = true
                if (epoch == started && dashboard.uid in starChanges) savedStars[dashboard.uid] = starred
                if (isLatest()) saveCache()
            } catch (_: UnauthorizedException) {
                undo()
                if (epoch == started) onSessionExpired()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (undo()) {
                    notify(
                        Notice(
                            if (starred) R.string.notice_star_failed else R.string.notice_unstar_failed,
                            listOf(dashboard.title),
                            Notice.Action(R.string.action_retry) { dashboard(dashboard.uid)?.let { setStar(it, starred) } },
                        ),
                    )
                }
            }
        }
    }

    private suspend fun saveCache() = cache.write {
        val state = _state.value
        val user = state.user
        if (state.urls == null || user == null) {
            null
        } else {
            CachedSession(state.urls.base.toString(), user, state.version, state.library, state.recents, state.assistant)
        }
    }

    private fun dashboard(uid: String) = _state.value.library?.dashboards?.firstOrNull { it.uid == uid }

    // Browse

    fun openFolder(uid: String?) = filter.update { it.copy(folderUid = uid) }

    fun setTags(tags: Set<String>) = filter.update { it.copy(tags = tags) }

    fun setStarredOnly(value: Boolean) = filter.update { it.copy(starredOnly = value) }

    fun setSort(sort: BrowseSort) {
        prefs.browseSort = sort
        filter.update { it.copy(sort = sort) }
    }

    fun clearFilters() {
        searchText.clearText()
        filter.update { it.copy(tags = emptySet(), starredOnly = false) }
    }

    fun browseStarred() {
        clearFilters()
        filter.update { it.copy(folderUid = null, starredOnly = true) }
        selectTab(Tab.BROWSE)
    }

    /** For a page that the server sent to another site. */
    fun checkPageSession(onResult: (SessionCheck) -> Unit) {
        val base = _state.value.urls?.base ?: return
        viewModelScope.launch {
            onResult(
                try {
                    api.currentUser(base)
                    SessionCheck.Valid
                } catch (_: UnauthorizedException) {
                    SessionCheck.Ended
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SessionCheck.Unknown((problemOf(e, base) as? RefreshProblem.Offline)?.cause ?: ConnectProblem.Unreachable(base.host))
                },
            )
        }
    }

    // Navigation

    fun selectTab(tab: Tab) = _backStack.update { it.selectTab(tab) }

    fun back() {
        val stack = _backStack.value
        val from = stack.current
        val left = stack.pages[(from as? Destination.Page)?.id]?.takeIf { it.isWeb }
        // The page may have gone elsewhere after the dashboard was saved.
        val edited = if (left == null) emptySet() else setOfNotNull(left.path, (from as? Destination.Page)?.path).mapNotNull(GrafanaUrls::dashboardUidOfPath)
        if (edited.isNotEmpty() || from == Destination.WebAssistant) {
            stack.pages.forEach { (id, page) ->
                if (!page.isWeb && (from == Destination.WebAssistant || GrafanaUrls.dashboardUidOfPath(page.path) in edited)) outdated += id
            }
        }
        _backStack.update { it.back() }
        when {
            // A silence made there counts at home too.
            from is Destination.AlertRules || from is Destination.AlertRule -> viewModelScope.launch { refreshAlerts() }
            left != null && left.path.startsWith("alerting/") -> alerts.refresh()
        }
    }

    /** The dashboard on a page of the back stack; null when that page isn't one or is gone. */
    fun dashboard(page: Long): LiveDashboard? {
        val session = _state.value.session ?: return null
        val at = _backStack.value.pages[page]?.takeIf { !it.isWeb } ?: return null
        return dashboards.getOrOpen(page, at.path, session)
    }

    /** The alert rules of the signed-in user. */
    fun alerts(): AlertsController? = _state.value.session?.let(alerts::of)

    fun openAlertRules() = _backStack.update { it.openAlertRules() }

    fun openAlertRule(id: RuleId, replacesOpenRule: Boolean = false) = _backStack.update { it.openAlertRule(id, replacesOpenRule) }

    /** Grafana's own page of a rule, or of the list, for all that the app doesn't do itself. */
    fun openAlertWebPage(id: RuleId?) {
        val rule = id?.let { alerts()?.state?.value?.rules?.firstOrNull { it.id == id } }
        openPage(rule?.toPath() ?: id?.toPath() ?: "alerting/list", asWebPage = true)
    }

    /** The app's own screen for a page about alert rules. */
    private fun BackStack.openAlerts(path: String): BackStack? {
        val rule = ruleOfPath(path)
        return if (rule != null) openAlertRule(rule) else if (isRuleList(path)) openAlertRules(searchOfPath(path)) else null
    }

    fun openDashboard(uid: String, title: String?) = openPage(GrafanaUrls.dashboardPath(uid), title)

    /**
     * Opens any Grafana page inside the app, given as a path or as a full link. Dashboards and alert rules are drawn by
     * the app itself, unless [asWebPage] asks for Grafana's own page.
     */
    fun openPage(pathOrUrl: String, title: String? = null, asWebPage: Boolean = false) {
        val urls = _state.value.urls ?: return
        val path = urls.resolve(pathOrUrl)?.let { urls.pathOf(it.toString()) } ?: return
        if (path.substringBefore('?').trimEnd('/').let { it == "logout" || it == "login" }) return
        val uid = GrafanaUrls.dashboardUidOfPath(path)
        val mustBeWeb = asWebPage || isInOtherOrg(path)
        if (!mustBeWeb) _backStack.value.openAlerts(path)?.let {
            _backStack.value = it
            return
        }
        val isWeb = mustBeWeb || !GrafanaUrls.isNativeDashboard(path)
        _backStack.update { it.openPage(path, title ?: uid?.let(::titleOf), isWeb) }
        if (uid != null) {
            recordRecent(uid, title)
            findUnknown(uid)
        }
    }

    /** Only Grafana's own page can switch to another organization. */
    private fun isInOtherOrg(path: String) = queryParameter(path, "orgId")?.toLongOrNull()?.let { it != _state.value.user?.orgId } == true

    /**
     * A link on the dashboard of [page]. Another view of the same dashboard opens in place, and other pages of the
     * server open in the app. False when it leads to another site.
     */
    fun openLinkFrom(page: Long, link: String): Boolean {
        val urls = _state.value.urls ?: return false
        val dashboard = dashboards[page]
        val target = when {
            link.startsWith("//") -> "${urls.base.scheme}:$link"
            link.startsWith("?") && dashboard != null -> dashboard.path().substringBefore('?') + link
            link.startsWith("#") -> return true
            else -> link
        }
        val path = urls.resolve(target)?.let { urls.pathOf(it.toString()) } ?: return false
        if (dashboard != null && GrafanaUrls.dashboardUidOfPath(path) == dashboard.uid && GrafanaUrls.isNativeDashboard(path) && !isInOtherOrg(path)) {
            dashboard.go(path)
        } else {
            openPage(path)
        }
        return true
    }

    /**
     * A web page is about to go to [url]. True when that is a dashboard or an alert rule, which opens in the app itself
     * instead. One that was just made or changed on the page stays there, as the user is still at work on it.
     */
    fun takesOver(page: Long, url: String): Boolean {
        val urls = _state.value.urls ?: return false
        val path = urls.pathOf(urls.shareUrl(url)) ?: return false
        val stack = _backStack.value
        val isDashboard = GrafanaUrls.isNativeDashboard(path)
        if (!isDashboard && stack.openAlerts(path) == null) return false
        val from = stack.pages[page]?.path ?: return false
        // Also when it only comes back to it, from Explore for example.
        val start = stack.entries.firstNotNullOfOrNull { entry -> (entry as? Destination.Page)?.takeIf { it.id == page }?.path }
        val isAtWork = listOfNotNull(from, start).any {
            if (isDashboard) GrafanaUrls.dashboardUidOfPath(it) != null || it.startsWith("dashboard/") else it.startsWith("alerting/")
        }
        if (isAtWork) return false
        // A short link is no page to go back to.
        if (from.startsWith("goto/")) _backStack.update { it.removePage(page) }
        openPage(path)
        return true
    }

    /** A dashboard that isn't in the list may be new. The list knows its name, star and folder. */
    private fun findUnknown(uid: String) {
        if (_state.value.library != null && dashboard(uid) == null) refresh(byUser = false)
    }

    /** The page [id] moved to [url], for example through a link or a new time range. */
    fun onPageMoved(id: Long, url: String, webTitle: String?) {
        val urls = _state.value.urls ?: return
        val path = urls.pathOf(urls.shareUrl(url)) ?: return
        if (urls.isLoginPage(url)) return
        // While a dashboard loads, its page is just called "Dashboards".
        val shown = webTitle?.let(::cleanTitle)?.takeUnless { GrafanaUrls.dashboardUidOfPath(path) != null && it == "Dashboards" }
        onMoved(id, path, shown)
    }

    private fun onMoved(id: Long, path: String, shown: String?) {
        val before = _backStack.value.pages[id] ?: return
        val uid = GrafanaUrls.dashboardUidOfPath(path)
        val moved = uid != GrafanaUrls.dashboardUidOfPath(before.path)
        val title = uid?.let(::titleOf) ?: shown ?: before.title.takeIf { !moved }
        _backStack.update { it.updatePage(id, before.copy(path = path, title = title)) }
        if (uid != null && (moved || title != before.title)) recordRecent(uid, title)
        if (uid != null && moved) findUnknown(uid)
    }

    private fun titleOf(uid: String) = dashboard(uid)?.title

    private fun recordRecent(uid: String, title: String?) {
        val known = dashboard(uid)
        val name = known?.title ?: title ?: return
        val recent = RecentDashboard(uid, name, known?.folderTitle, System.currentTimeMillis())
        _state.update { state -> state.copy(recents = (listOf(recent) + state.recents.filterNot { it.uid == uid }).take(MAX_RECENTS)) }
        viewModelScope.launch { saveCache() }
    }

    /** Opens a link from outside the app, after sign-in when needed. */
    fun openLink(link: String) {
        if (_state.value.phase != Phase.READY) {
            pendingLink = link
            return
        }
        val urls = _state.value.urls ?: return
        if (urls.resolve(link) != null) openPage(link) else notify(Notice(R.string.notice_other_server))
    }

    /** Text shared from another app, with a link somewhere in it. */
    fun openSharedText(text: String) {
        val link = GrafanaUrls.findLink(text)
        if (link != null) openLink(link) else notify(Notice(R.string.notice_no_link))
    }

    private fun openPendingLink() {
        pendingLink?.let {
            pendingLink = null
            openLink(it)
        }
    }

    // Assistant

    fun askAssistant(
        context: AssistantPageContext? = null,
        prompt: String? = null,
        autoSend: Boolean = false,
        newConversation: Boolean = false,
        conversationId: String? = null,
    ) {
        if (context != null || prompt != null || conversationId != null) {
            _assistantLaunch.value = AssistantLaunch(System.nanoTime(), context, prompt, autoSend, newConversation, conversationId)
        }
        _backStack.update { it.openAssistant() }
    }

    fun onAssistantLaunchHandled() {
        _assistantLaunch.value = null
    }

    fun openWebAssistant() = _backStack.update { it.openWebAssistant() }

    // Settings

    fun setThemeMode(mode: ThemeMode) {
        prefs.themeMode = mode
        _state.update { it.copy(themeMode = mode) }
    }

    fun setWallpaperColors(value: Boolean) {
        prefs.wallpaperColors = value
        _state.update { it.copy(wallpaperColors = value) }
    }

    fun createDownloads(activity: Activity) = Downloads(activity, viewModelScope, api.http, ::notify)

    fun notify(notice: Notice) {
        noticeChannel.trySend(notice)
    }

    companion object {
        private const val SAVED_KEY = "app"
        private val UNKNOWN_OUTSIDE = OutsideFiring(isComplete = false)
        private const val SIGN_OUT_TIMEOUT_MS = 6_000L
        private const val STALE_MS = 5 * 60_000L
        private const val OFFLINE_RETRY_MS = 15_000L
        private const val ALERTS_EVERY_MS = 60_000L
        private const val MAX_RECENTS = 12

        /**
         * "Web servers - Production - Dashboards - Grafana" to "Web servers - Production".
         * Where the name ends and the folder begins can't be told, so this is only
         * for pages that aren't in the list of dashboards.
         */
        internal fun cleanTitle(webTitle: String): String? = webTitle
            .removeSuffix(" - Grafana").substringBefore(" - Dashboards")
            .takeIf { it.isNotBlank() && it != "Grafana" && !it.startsWith("http") && !it.contains("?") }
            ?.trim()

        val Factory = viewModelFactory {
            initializer {
                AppViewModel(this[APPLICATION_KEY]!!, createSavedStateHandle(), GrafanaApiClient(SessionHttp(WebViewCookieStore())))
            }
        }
    }
}
