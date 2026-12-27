package io.github.yogevm15.grafana.ui

import android.annotation.SuppressLint
import android.app.Application
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.alerts.FakeAlerts
import io.github.yogevm15.grafana.alerts.OutsideAlerts
import io.github.yogevm15.grafana.alerts.SampleAlerts
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.assistant.AssistantSessions
import io.github.yogevm15.grafana.dashboard.FakeDashboards
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.queryVariable
import io.github.yogevm15.grafana.data.AppPreferences
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.login.Offer
import io.github.yogevm15.grafana.login.SignInProblem
import io.github.yogevm15.grafana.login.SignInProvider
import io.github.yogevm15.grafana.login.SignInState
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.Tab
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppViewModelTest {
    private val grafana = FakeGrafana()
    private val server = MockWebServer().apply { dispatcher = grafana }
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val cookies = MemoryCookieStore("grafana_session=ok")
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private val notices = mutableListOf<Notice>()
    private val dashboards = FakeDashboards { Dashboard(it, "Web servers", variables = listOf(queryVariable("host", "a"))) }.apply {
        delayMs = 0
        variableDelayMs = 0
    }

    private var connections = 0
    private val alerts = FakeAlerts()
    private val alertScopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        server.start()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun create(saved: SavedStateHandle = SavedStateHandle()): AppViewModel {
        val client = OkHttpClient.Builder().readTimeout(3, TimeUnit.SECONDS).build()
        return AppViewModel(application, saved, GrafanaApiClient(SessionHttp(cookies, client)), { connections++; dashboards }, { _, scope, _, _, _ -> alerts.also { alertScopes += scope } }).also { vm ->
            scope.launch { vm.notices.collect { notices += it } }
            scope.launch { vm.browse.collect {} }
        }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        repeat(500) {
            ShadowLooper.idleMainLooper()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out: $what")
    }

    private fun settle() = repeat(20) {
        ShadowLooper.idleMainLooper()
        Thread.sleep(10)
    }

    private fun signedIn(): AppViewModel {
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        return create().also { vm ->
            waitFor("ready") { vm.state.value.run { phase == Phase.READY && library != null && !isCheckingAssistant } }
            settle()
        }
    }

    private fun AppViewModel.isStarred(uid: String) = state.value.library!!.dashboards.first { it.uid == uid }.isStarred

    @Test
    fun `connects, signs in and loads`() {
        val vm = create()
        waitFor("connect screen") { vm.state.value.phase == Phase.CONNECT }
        grafana.isSignedIn = false
        vm.connect("http://${server.hostName}:${server.port}/d/abc?from=now-6h")
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN }
        assertNull(vm.state.value.login.reason)
        vm.checkLogin(byUser = true)
        waitFor("told that it isn't done") { vm.state.value.login.reason == LoginState.Reason.NOT_SIGNED_IN_YET }
        grafana.isSignedIn = true
        cookies.setCookie("", "grafana_session=ok")
        vm.checkLogin(byUser = false)
        waitFor("dashboards") { vm.state.value.library?.dashboards?.size == 2 }
        assertEquals(Phase.READY, vm.state.value.phase)
        waitFor("assistant") { vm.state.value.assistant == AssistantStatus.Available(true, "m", 0) }
    }

    @Test
    fun `an address that doesn't answer leaves the current server alone`() {
        val vm = signedIn()
        val before = vm.state.value.urls
        vm.openConnect()
        vm.connect("http://127.0.0.1:1")
        waitFor("problem") { vm.state.value.connect.problem != null }
        vm.cancelConnect()
        assertEquals(Phase.READY, vm.state.value.phase)
        assertEquals(before, vm.state.value.urls)
        assertEquals(2, vm.state.value.library?.dashboards?.size)
    }

    @Test
    fun `starts offline with what was saved`() {
        val first = signedIn()
        first.openDashboard("a", null)
        settle()
        server.shutdown()
        val vm = create()
        waitFor("offline") { vm.state.value.run { phase == Phase.READY && refreshProblem is RefreshProblem.Offline } }
        assertEquals(2, vm.state.value.library?.dashboards?.size)
        assertEquals(listOf("Web servers"), vm.state.value.recents.map { it.title })
        assertEquals(AssistantStatus.Available(true, "m", 0), vm.state.value.assistant)
    }

    @Test
    fun `an ended session keeps the open screens`() {
        val vm = signedIn()
        vm.openDashboard("a", null)
        val stack = vm.backStack.value
        grafana.isSignedIn = false
        vm.refresh()
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN }
        assertEquals(LoginState.Reason.SESSION_EXPIRED, vm.state.value.login.reason)
        val live = vm.dashboard(vm.currentPage)
        grafana.isSignedIn = true
        cookies.setCookie("", "grafana_session=ok")
        vm.checkLogin(byUser = false)
        waitFor("ready") { vm.state.value.phase == Phase.READY }
        assertEquals(stack.entries, vm.backStack.value.entries)
        assertSame(live, vm.dashboard(vm.currentPage))
    }

    @Test
    fun `another user doesn't see the screens of the first`() {
        val vm = signedIn()
        vm.openDashboard("a", null)
        vm.searchText.edit { append("web") }
        val assistant = AssistantSessions.get(application, vm.state.value.session!!)
        vm.onSessionExpired()
        // Until it is known who signs in next, its answer may go on.
        assertSame(assistant, AssistantSessions.controller)
        grafana.userId = 2
        vm.checkLogin(byUser = false)
        waitFor("ready") { vm.state.value.phase == Phase.READY }
        assertNull(AssistantSessions.controller)
        assertEquals(1, vm.backStack.value.entries.size)
        assertEquals("", vm.searchText.text.toString())
        assertTrue(vm.state.value.recents.isEmpty())
    }

    @Test
    fun `signing out forgets everything at once`() {
        val vm = signedIn()
        vm.openDashboard("a", null)
        var cleared = false
        vm.signOut { cleared = true }
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN }
        assertTrue(cleared)
        assertNull(cookies.getCookieHeader(""))
        assertNull(vm.state.value.session)
        assertNull(vm.state.value.library)
        assertTrue(vm.state.value.recents.isEmpty())
        waitFor("sign-out on the server") {
            generateSequence { server.takeRequest(0, TimeUnit.MILLISECONDS) }.any { it.path == "/logout" && it.method == "GET" }
        }
        settle()
        assertNull(vm.state.value.login.reason)
    }

    @Test
    fun `a star shows at once and is taken back when Grafana refuses`() {
        val vm = signedIn()
        vm.toggleStar("a")
        assertTrue(vm.isStarred("a"))
        settle()
        assertTrue(vm.isStarred("a"))

        grafana.starAnswer = 500
        vm.toggleStar("a")
        assertFalse(vm.isStarred("a"))
        waitFor("undo") { vm.isStarred("a") }
        waitFor("notice") { notices.any { it.text == R.string.notice_unstar_failed } }
    }

    @Test
    fun `a list loaded meanwhile doesn't undo a star`() {
        val vm = signedIn()
        grafana.searchDelayMs = 300
        vm.refresh()
        settle()
        vm.toggleStar("a")
        waitFor("refresh") { !vm.state.value.isRefreshing }
        assertTrue(vm.isStarred("a"))
        // From the next load on the server's answer counts again.
        grafana.searchDelayMs = 0
        vm.refresh()
        waitFor("refresh") { !vm.state.value.isRefreshing }
        assertFalse(vm.isStarred("a"))
    }

    @Test
    fun `a page keeps where it is and names itself`() {
        val vm = signedIn()
        val base = server.url("/").toString()
        vm.openPage("/d/a/web-servers?from=now-6h", asWebPage = true)
        val page = vm.backStack.value.current as Destination.Page
        assertEquals("Web servers", vm.backStack.value.pages[page.id]?.title)
        vm.onPageMoved(page.id, "${base}d/b/orders?from=now-1h&kiosk=true&theme=dark&var-x=1", "ignored")
        val moved = vm.backStack.value.pages[page.id]!!
        assertEquals("Orders", moved.title)
        assertEquals("d/b/orders?from=now-1h&var-x=1", moved.path)
        assertEquals(listOf("Orders", "Web servers"), vm.state.value.recents.map { it.title })
        vm.onPageMoved(page.id, "${base}explore", "Explore - Prometheus - Grafana")
        assertEquals("Explore - Prometheus", vm.backStack.value.pages[page.id]?.title)
    }

    private val AppViewModel.currentPage get() = (backStack.value.current as Destination.Page).id
    private val AppViewModel.currentPath get() = backStack.value.pages.getValue(currentPage).path

    @Test
    fun `a dashboard lives as long as its page`() {
        val vm = signedIn()
        vm.openPage("d/a?from=now-1h")
        val live = vm.dashboard(vm.currentPage)!!
        waitFor("address") { vm.currentPath == "d/a/web-servers?from=now-1h&to=now&var-host=a" }
        vm.selectTab(Tab.HOME)
        settle()
        assertNull(vm.dashboard(1))

        vm.openPage("d/a?from=now-1h")
        val second = vm.dashboard(vm.currentPage)!!
        assertNotSame(live, second)
        vm.askAssistant()
        assertSame(second, vm.dashboard(2))
        vm.back()
        waitFor("dashboard") { second.state.value.dashboard != null }
        val loads = dashboards.loads
        vm.openPage(second.path(), asWebPage = true)
        assertNull("Grafana's own page", vm.dashboard(vm.currentPage))
        assertEquals(second.path(), vm.currentPath)
        vm.back()
        waitFor("what may have been edited") { dashboards.loads == loads + 1 }
        assertSame(second, vm.dashboard(vm.currentPage))

        vm.signOut {}
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN }
        assertNull(vm.dashboard(2))
    }

    @Test
    fun `links on a dashboard open where they belong`() {
        val vm = signedIn()
        vm.openPage("d/a")
        val page = vm.currentPage
        val live = vm.dashboard(page)!!
        waitFor("dashboard") { live.state.value.dashboard != null }
        settle()
        val stack = vm.backStack.value.entries
        assertTrue(vm.openLinkFrom(page, "/d/a/web?var-host=b"))
        assertTrue(vm.openLinkFrom(page, "?from=now-5m"))
        waitFor("in place") { vm.currentPath == "d/a/web-servers?from=now-5m&to=now&var-host=b" }
        assertEquals(stack, vm.backStack.value.entries)
        assertTrue(live.canGoBack.value)

        assertFalse(vm.openLinkFrom(page, "https://example.com/d/a"))
        assertFalse(vm.openLinkFrom(page, "//example.com/d/a"))
        assertFalse(vm.openLinkFrom(page, "mailto:sam@example.com"))
        assertEquals(stack, vm.backStack.value.entries)

        assertTrue(vm.openLinkFrom(page, server.url("/d/b?var-host=x").toString()))
        assertEquals("d/b?var-host=x", vm.currentPath)
        assertNotNull(vm.dashboard(vm.currentPage))
        assertTrue(vm.openLinkFrom(page, "alerting/silences"))
        assertEquals("alerting/silences", vm.currentPath)
        assertNull(vm.dashboard(vm.currentPage))
        assertTrue(vm.openLinkFrom(page, "d/a?editPanel=1"))
        assertNull("only Grafana can do that", vm.dashboard(vm.currentPage))
        vm.openPage("d/a?orgId=7")
        assertNull("another organization", vm.dashboard(vm.currentPage))
        assertTrue(vm.openLinkFrom(page, "/d/a?orgId=7&var-host=z"))
        assertEquals("d/a?orgId=7&var-host=z", vm.currentPath)
        assertNull("the same uid there is another dashboard", vm.dashboard(vm.currentPage))
    }

    @Test
    fun `another organization has its own dashboards and data sources`() {
        val vm = signedIn()
        vm.openPage("d/a")
        val first = vm.dashboard(vm.currentPage)
        vm.openPage("d/b")
        vm.dashboard(vm.currentPage)
        assertEquals(1, connections)
        // Switched on Grafana's own page.
        grafana.orgId = 2
        vm.refresh()
        waitFor("organization") { vm.state.value.user?.orgId == 2L }
        vm.back()
        assertNotSame(first, vm.dashboard(vm.currentPage))
        assertEquals(2, connections)
    }

    @Test
    fun `web pages hand dashboards over to the app`() {
        val vm = signedIn()
        val base = server.url("/").toString()
        vm.openPage("alerting/silences")
        assertFalse(vm.takesOver(vm.currentPage, "${base}explore"))
        assertTrue(vm.takesOver(vm.currentPage, "${base}d/b/orders?kiosk=true&theme=dark&from=now-1h"))
        assertEquals("d/b/orders?from=now-1h", vm.currentPath)
        assertNotNull(vm.dashboard(vm.currentPage))
        vm.back()
        assertEquals("alerting/silences", vm.currentPath)

        vm.openPage("goto/xyz")
        assertTrue(vm.takesOver(vm.currentPage, "${base}d/b"))
        vm.back()
        assertEquals("the short link is gone", "alerting/silences", vm.currentPath)

        vm.openPage("dashboard/new")
        assertFalse("still being made", vm.takesOver(vm.currentPage, "${base}d/n/new"))
        vm.openPage("d/a", asWebPage = true)
        assertFalse(vm.takesOver(vm.currentPage, "${base}d/b"))
        vm.onPageMoved(vm.currentPage, "${base}explore?left=x", "Explore")
        assertFalse("back from Explore", vm.takesOver(vm.currentPage, "${base}d/a?editPanel=0&kiosk=true"))
        assertFalse("back from Explore", vm.takesOver(vm.currentPage, "${base}d/a"))
    }

    @Test
    fun `alert rules open in the app from everywhere`() {
        val vm = signedIn()
        val base = server.url("/").toString()
        fun current() = vm.backStack.value.current
        val disk = Destination.AlertRule(RuleId("grafana", "disk"))
        vm.openSharedText("Look: ${base}alerting/grafana/disk/view?orgId=1")
        assertEquals(disk, current())
        vm.openLink("alerting/list?search=state%3Afiring")
        assertEquals(Destination.AlertRules("state:firing"), current())
        vm.openPage("d/a")
        val dashboard = vm.currentPage
        assertTrue(vm.openLinkFrom(dashboard, "/alerting/grafana/disk/view"))
        assertEquals(disk, current())
        assertTrue(vm.openLinkFrom(-1, "${base}d/a"))
        assertFalse("a runbook elsewhere", vm.openLinkFrom(-1, "https://example.com/runbook"))
        // The rest of alerting stays Grafana's own, as does what belongs to another organization.
        listOf("alerting/silences", "alerting/disk/edit", "alerting/new", "alerting/grafana/disk/view?orgId=7").forEach {
            vm.openPage(it)
            assertEquals(it, vm.currentPath)
        }
    }

    @Test
    fun `web pages hand alert rules over, unless they are being changed there`() {
        val vm = signedIn()
        val base = server.url("/").toString()
        val disk = Destination.AlertRule(RuleId("grafana", "disk"))
        vm.openPage("explore")
        assertTrue(vm.takesOver(vm.currentPage, "${base}alerting/grafana/disk/view?kiosk=true&theme=dark"))
        assertEquals(disk, vm.backStack.value.current)
        vm.openAlertWebPage(disk.id)
        assertEquals("alerting/grafana/disk/view", vm.currentPath)
        assertFalse(vm.takesOver(vm.currentPage, "${base}alerting/disk/edit"))
        vm.onPageMoved(vm.currentPage, "${base}alerting/disk/edit", "Edit rule")
        assertFalse("saved", vm.takesOver(vm.currentPage, "${base}alerting/grafana/disk/view"))
        assertTrue(vm.takesOver(vm.currentPage, "${base}d/b"))
        vm.back()
        vm.back()
        assertEquals("coming back shows the change", listOf("refresh"), alerts.calls)
        assertEquals(disk, vm.backStack.value.current)
    }

    @Test
    fun `alert rules belong to one user of one organization`() {
        val vm = signedIn()
        assertSame(vm.alerts(), vm.alerts())
        assertEquals(1, alertScopes.size)
        vm.onSessionExpired()
        vm.checkLogin(byUser = true)
        waitFor("signed in again") { vm.state.value.phase == Phase.READY }
        vm.alerts()
        assertEquals("the same user goes on", 1, alertScopes.size)
        assertEquals(listOf("refresh"), alerts.calls)
        grafana.orgId = 2
        vm.refresh()
        waitFor("organization") { vm.state.value.user?.orgId == 2L }
        vm.alerts()
        assertEquals(listOf(false, true), alertScopes.map { it.isActive })
        vm.openAlertRules()
        vm.signOut {}
        waitFor("signed out") { vm.state.value.phase == Phase.LOGIN }
        assertFalse(alertScopes.last().isActive)
        assertNull(vm.alerts())
        assertEquals(1, vm.backStack.value.entries.size)
    }

    @Test
    fun `a silence shows at home when coming back from the rules`() {
        val vm = signedIn()
        vm.openAlertRules()
        val before = grafana.alertRequests.get()
        vm.back()
        waitFor("alerts") { grafana.alertRequests.get() > before }
    }

    @Test
    fun `opens links after signing in and refuses other servers`() {
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        val vm = create()
        vm.openSharedText("Have a look: ${server.url("/d/b/orders?from=now-1h")}")
        waitFor("page") { vm.backStack.value.current is Destination.Page }
        assertEquals("d/b/orders?from=now-1h", (vm.backStack.value.current as Destination.Page).path)
        vm.openSharedText("https://grafana.example.org/d/b")
        waitFor("notice") { notices.any { it.text == R.string.notice_other_server } }
        vm.openSharedText("no link")
        waitFor("notice") { notices.any { it.text == R.string.notice_no_link } }
    }

    @Test
    fun `asks the assistant about the open dashboard`() {
        val vm = signedIn()
        vm.openDashboard("a", null)
        val context = AssistantPageContext("a", "Web servers", "d/a?from=now-1h", null)
        vm.askAssistant(context)
        assertEquals(context, vm.assistantLaunch.value?.context)
        assertEquals(Tab.ASSISTANT, vm.backStack.value.currentTab)
        vm.onAssistantLaunchHandled()
        assertNull(vm.assistantLaunch.value)
        vm.back()
        assertTrue(vm.backStack.value.current is Destination.Page)
    }

    @Test
    fun `a different server starts clean`() {
        val vm = signedIn()
        vm.openFolder("ops")
        vm.setTags(setOf("linux"))
        AssistantSessions.get(application, vm.state.value.session!!)
        val other = MockWebServer().apply {
            dispatcher = grafana
            start()
        }
        vm.openConnect()
        vm.connect("http://${other.hostName}:${other.port}")
        // The cookies of the first server don't go to the second.
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN }
        assertNull(vm.state.value.library)
        assertNull(AssistantSessions.controller)
        waitFor("filters") { vm.browse.value.filter.run { folderUid == null && tags.isEmpty() } }
        assertNull(runBlocking { cookies.getCookieHeader("") })
        other.shutdown()
    }

    private fun unreachable(): AppViewModel {
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        grafana.userAnswer = 503
        return create().also { vm -> waitFor("unreachable") { vm.state.value.phase == Phase.UNREACHABLE } }
    }

    @Test
    fun `a check that runs by itself doesn't take the user off the connect screen`() {
        val vm = unreachable()
        for (answer in listOf(503, 200)) {
            grafana.userAnswer = answer
            grafana.userDelayMs = 300
            val before = server.requestCount
            val fresh = scope.launch { vm.keepFresh() }
            waitFor("check") { server.requestCount > before }
            vm.openConnect()
            repeat(3) { settle() }
            assertEquals(Phase.CONNECT, vm.state.value.phase)
            assertNull(vm.state.value.session)
            fresh.cancel()
            vm.cancelConnect()
            assertEquals(Phase.UNREACHABLE, vm.state.value.phase)
        }
    }

    @Test
    fun `changing the server ends a sign-in check`() {
        val vm = signedIn()
        vm.onSessionExpired()
        grafana.userDelayMs = 300
        vm.checkLogin(byUser = true)
        settle()
        vm.openConnect()
        repeat(3) { settle() }
        assertEquals(Phase.CONNECT, vm.state.value.phase)
        vm.cancelConnect()
        assertEquals(Phase.LOGIN, vm.state.value.phase)
        assertFalse(vm.state.value.login.isChecking)
    }

    @Test
    fun `a check asked for by the user takes the place of an unseen one`() {
        val vm = signedIn()
        vm.onSessionExpired()
        grafana.userDelayMs = 200
        grafana.isSignedIn = false
        vm.checkLogin(byUser = false)
        assertFalse(vm.state.value.login.byUser)
        vm.checkLogin(byUser = true)
        assertTrue(vm.state.value.login.byUser)
        waitFor("answer") { vm.state.value.login.reason == LoginState.Reason.NOT_SIGNED_IN_YET }
    }

    @SuppressLint("RestrictedApi")
    @Test
    fun `a link that waits for the sign-in survives the end of the process`() {
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        grafana.isSignedIn = false
        val saved = SavedStateHandle()
        val first = create(saved)
        waitFor("sign-in") { first.state.value.phase == Phase.LOGIN }
        first.openLink("d/b")
        val vm = create(SavedStateHandle.createHandle(saved.savedStateProvider().saveState(), null))
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN }
        grafana.isSignedIn = true
        vm.checkLogin(byUser = true)
        waitFor("page") { (vm.backStack.value.current as? Destination.Page)?.path == "d/b" }
    }

    @Test
    fun `doesn't go on saying that nothing fires when Grafana can't tell`() {
        grafana.isFiring = false
        val vm = signedIn()
        assertEquals(0, vm.state.value.alerts?.size)
        grafana.alertsAnswer = 500
        vm.refresh()
        waitFor("no word about alerts") { vm.state.value.run { !isRefreshing && alerts == null } }
        grafana.alertsAnswer = 200
        vm.refresh()
        waitFor("all fine again") { vm.state.value.alerts?.size == 0 }
    }

    @Test
    fun `a link that comes while changing the server opens when that is given up`() {
        val vm = signedIn()
        vm.openConnect()
        vm.openLink("d/b")
        vm.cancelConnect()
        assertEquals(Phase.READY, vm.state.value.phase)
        assertEquals("d/b", vm.currentPath)
    }

    @Test
    fun `connecting to the same server in the middle of a refresh doesn't check forever`() {
        val vm = signedIn()
        grafana.searchDelayMs = 700
        vm.refresh()
        vm.openConnect()
        vm.connect(server.url("/").toString())
        waitFor("ready") { vm.state.value.phase == Phase.READY }
        waitFor("done") { vm.state.value.run { !isRefreshing && !isCheckingAssistant } }
    }

    @SuppressLint("RestrictedApi")
    @Test
    fun `the filters of the list survive the end of the process`() {
        val saved = SavedStateHandle()
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        val first = create(saved)
        waitFor("ready") { first.state.value.library != null }
        first.setTags(setOf("linux"))
        first.setStarredOnly(true)
        val vm = create(SavedStateHandle.createHandle(saved.savedStateProvider().saveState(), null))
        waitFor("list") { vm.browse.value.result != null }
        assertEquals(setOf("linux"), vm.browse.value.filter.tags)
        assertTrue(vm.browse.value.filter.starredOnly)
    }

    @Test
    fun `an edited dashboard loads again, wherever Grafana's page has gone since`() {
        val vm = signedIn()
        vm.openPage("d/a")
        val live = vm.dashboard(vm.currentPage)!!
        waitFor("dashboard") { live.state.value.dashboard != null }
        val loads = dashboards.loads
        vm.openPage(live.path(), asWebPage = true)
        vm.onPageMoved(vm.currentPage, server.url("/explore").toString(), "Explore")
        vm.back()
        waitFor("what may have been edited") { dashboards.loads == loads + 1 }

        // Grafana's own assistant can edit them too.
        vm.askAssistant()
        vm.openWebAssistant()
        vm.back()
        settle()
        assertEquals("not before it shows", loads + 1, dashboards.loads)
        vm.back()
        waitFor("what the assistant may have edited") { dashboards.loads == loads + 2 }
    }

    @Test
    fun `alerts stay when one request for them fails, and are asked for again`() {
        val vm = signedIn()
        assertEquals(listOf("Disk full"), vm.state.value.alerts?.map { it.name })
        grafana.alertsAnswer = 500
        vm.refresh()
        waitFor("refresh") { !vm.state.value.isRefreshing }
        assertEquals(1, vm.state.value.alerts?.size)
        grafana.alertsAnswer = 403
        vm.refresh()
        waitFor("refresh") { !vm.state.value.isRefreshing }
        assertNull(vm.state.value.alerts)

        grafana.alertsAnswer = 200
        scope.launch { vm.keepFresh() }
        waitFor("alerts") { vm.state.value.alerts?.size == 1 }
    }

    @Test
    fun `two failed taps leave the star as Grafana has it`() {
        val vm = signedIn()
        grafana.starAnswer = 500
        grafana.starDelayMs = 100
        vm.toggleStar("a")
        vm.toggleStar("a")
        assertFalse(vm.isStarred("a"))
        repeat(3) { settle() }
        assertFalse(vm.isStarred("a"))
        assertTrue("the user has what they wanted", notices.isEmpty())
    }

    @Test
    fun `a failed tap goes back to an earlier one that was saved`() {
        val vm = signedIn()
        grafana.starDelayMs = 200
        vm.toggleStar("a")
        Thread.sleep(100)
        grafana.starAnswer = 500
        vm.toggleStar("a")
        assertFalse(vm.isStarred("a"))
        waitFor("notice") { notices.any { it.text == R.string.notice_unstar_failed } }
        assertTrue(vm.isStarred("a"))
    }

    @Test
    fun `finds the name of a dashboard that is newer than the list`() {
        val vm = signedIn()
        val base = server.url("/").toString()
        grafana.hasNewDashboard = true
        vm.openPage("d/n")
        val page = vm.backStack.value.current as Destination.Page
        vm.onPageMoved(page.id, "${base}d/n/new", "Dashboards - Grafana")
        assertNull(vm.backStack.value.pages[page.id]?.title)
        waitFor("list") { vm.state.value.library!!.dashboards.any { it.uid == "n" } }
        vm.onPageMoved(page.id, "${base}d/n/new", "New - one - Ops - Dashboards - Grafana")
        assertEquals("New - one", vm.backStack.value.pages[page.id]?.title)
    }

    @Test
    fun `leaves the screens of the user before forgetting them`() {
        val vm = signedIn()
        vm.selectTab(Tab.SETTINGS)
        val seen = mutableListOf<AppState>()
        vm.signOut { seen += vm.state.value }
        seen += vm.state.value
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN }
        assertTrue(seen.none { it.phase == Phase.READY })
    }

    @Test
    fun `says that the old session goes on when the server can't be told`() {
        val vm = signedIn()
        server.shutdown()
        // The refusal comes back before everything here is cleared.
        vm.signOut { withContext(Dispatchers.IO) { Thread.sleep(500) } }
        waitFor("notice") { vm.state.value.login.reason == LoginState.Reason.SIGN_OUT_INCOMPLETE }
        assertEquals(Phase.LOGIN, vm.state.value.phase)
    }

    // Signing in with the app's own form

    private fun atSignIn(settings: String? = "{}", saved: SavedStateHandle = SavedStateHandle()): AppViewModel {
        grafana.isSignedIn = false
        grafana.loginSettings = settings
        AppPreferences(application).serverUrl = server.url("/").toString().trimEnd('/')
        return create(saved).also { vm ->
            waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN && vm.signIn.state.value.run { offer != Offer.Loading || web != null } }
        }
    }

    @Test
    fun `a password opens the app and what was waiting for it`() {
        cookies.setCookie("", "grafana_session=old")
        val vm = atSignIn("""{"oauth":{"github":{"name":"GitHub"}}}""")
        vm.openLink(server.url("/d/a").toString())
        assertEquals(listOf("GitHub"), vm.signIn.state.value.options.providers.map { it.name })
        vm.signIn.signIn("sam", "wrong")
        assertTrue(vm.signIn.state.value.isBusy)
        waitFor("refusal") { vm.signIn.state.value.problem == SignInProblem.WrongPassword(1, false) }
        assertFalse(vm.signIn.state.value.isBusy)
        assertEquals("grafana_session=old", cookies.getCookieHeader(""))
        vm.signIn.signIn("sam", "right")
        waitFor("ready") { vm.state.value.run { phase == Phase.READY && library != null } }
        assertTrue(vm.backStack.value.current is Destination.Page)
        assertEquals("grafana_session=ok", cookies.getCookieHeader(""))
    }

    @Test
    fun `after several wrong tries the app says that Grafana may be refusing all`() {
        val vm = atSignIn()
        repeat(5) { n ->
            vm.signIn.signIn("sam", "wrong")
            waitFor("refusal") { vm.signIn.state.value.problem == SignInProblem.WrongPassword(n + 1, isMaybeBlocked = n == 4) }
        }
        vm.signIn.signIn("alex", "wrong")
        waitFor("refusal") { vm.signIn.state.value.problem == SignInProblem.WrongPassword(1, false) }
    }

    @Test
    fun `the first password of a new server can be changed, or not`() {
        val vm = atSignIn()
        vm.signIn.signIn("admin", "admin")
        waitFor("suggestion") { vm.signIn.state.value.step == SignInState.Step.NEW_PASSWORD }
        assertEquals(Phase.LOGIN, vm.state.value.phase)
        vm.signIn.changePassword("longer")
        waitFor("ready") { vm.state.value.phase == Phase.READY }

        vm.signOut {}
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN && vm.signIn.state.value.offer is Offer.Known }
        assertEquals(SignInState.Step.SIGN_IN, vm.signIn.state.value.step)
        vm.signIn.signIn("admin", "admin")
        waitFor("suggestion") { vm.signIn.state.value.step == SignInState.Step.NEW_PASSWORD }
        vm.signIn.back()
        waitFor("ready") { vm.state.value.phase == Phase.READY }

        val ldap = atSignIn("""{"ldapEnabled":true}""")
        ldap.signIn.signIn("admin", "admin")
        waitFor("ready") { ldap.state.value.phase == Phase.READY }
    }

    @Test
    fun `a session that doesn't arrive is explained`() {
        val vm = atSignIn()
        cookies.setCookie("", "grafana_session=; Max-Age=0")
        grafana.givesCookie = false
        vm.signIn.signIn("sam", "right")
        waitFor("explanation") { vm.state.value.login.reason == LoginState.Reason.SESSION_NOT_KEPT }
        assertFalse(vm.signIn.state.value.isBusy)
        assertEquals(Phase.LOGIN, vm.state.value.phase)
    }

    @Test
    fun `an attempt can be given up, also by leaving for another server`() {
        val vm = atSignIn()
        grafana.loginDelayMs = 400
        vm.signIn.signIn("sam", "right")
        waitFor("request") { grafana.logins.get() == 1 }
        vm.cancelSignIn()
        assertFalse(vm.signIn.state.value.isBusy)
        vm.signIn.signIn("sam", "right")
        waitFor("request") { grafana.logins.get() == 2 }
        vm.openConnect()
        Thread.sleep(500)
        settle()
        assertEquals(Phase.CONNECT, vm.state.value.phase)
        vm.cancelConnect()
        settle()
        assertEquals(Phase.LOGIN, vm.state.value.phase)
        assertFalse(vm.signIn.state.value.isBusy)
        assertTrue("what is known stays", vm.signIn.state.value.offer is Offer.Known)
    }

    @Test
    fun `the page of a sign-in service comes back with an explanation`() {
        val vm = atSignIn("""{"oauth":{"github":{"name":"GitHub"}}}""")
        vm.signIn.openProvider(vm.signIn.state.value.options.providers.single())
        val web = vm.signIn.state.value.web!!
        assertEquals(server.url("/login/github").toString(), web.url)
        grafana.loginSettings = """{"loginError":"oauth.login.error"}"""
        vm.signIn.onWebReturned()
        assertNull(vm.signIn.state.value.web)
        waitFor("explanation") { vm.signIn.state.value.problem == SignInProblem.Provider("GitHub", "oauth.login.error") }
        vm.signIn.openProvider(SignInProvider("github", "GitHub"))
        assertTrue("another page than before", vm.signIn.state.value.web!!.key != web.key)
        grafana.isSignedIn = true
        cookies.setCookie("", "grafana_session=ok")
        vm.checkLogin(byUser = false)
        waitFor("ready") { vm.state.value.phase == Phase.READY }
    }

    @Test
    fun `a guard gets its own page, and the form comes after it`() {
        val vm = atSignIn(settings = null)
        assertTrue(vm.signIn.state.value.web!!.isGuard)
        val asked = server.requestCount
        vm.signIn.onGuardPassed()
        waitFor("both questions") { server.requestCount == asked + 2 }
        settle()
        val page = vm.signIn.state.value.web
        assertNotNull("still guarded", page)
        vm.openConnect()
        vm.cancelConnect()
        settle()
        assertEquals("the page is as it was", page, vm.signIn.state.value.web)
        grafana.loginSettings = "{}"
        vm.signIn.onGuardPassed()
        waitFor("form") { vm.signIn.state.value.run { web == null && offer is Offer.Known } }
    }

    @Test
    fun `the ways to sign in are asked for again when the phone is back online`() {
        val vm = signedIn()
        val port = server.port
        server.shutdown()
        vm.onSessionExpired()
        waitFor("no answer") { vm.signIn.state.value.offer is Offer.Unreachable }
        val again = MockWebServer().apply { dispatcher = grafana }
        again.start(port)
        vm.onNetworkAvailable()
        waitFor("answer") { vm.signIn.state.value.offer is Offer.Known }
        again.shutdown()
    }

    @SuppressLint("RestrictedApi")
    @Test
    fun `no password is in what is saved or shown`() {
        val saved = SavedStateHandle()
        val vm = atSignIn(saved = saved)
        val seen = mutableListOf<String>()
        val watching = scope.launch(Dispatchers.Main.immediate) { vm.signIn.state.collect { seen += it.toString() } }
        vm.signIn.signIn("sam", "wrong-but-secret")
        waitFor("refusal") { vm.signIn.state.value.problem != null }
        watching.cancel()
        val bundle = Parcel.obtain().run {
            writeBundle(saved.savedStateProvider().saveState())
            String(marshall(), Charsets.UTF_16LE) + String(marshall())
        }
        assertFalse((seen + bundle + vm.state.value).any { it.toString().contains("secret") })
        assertTrue("there was something to look at", seen.size > 2)
        assertTrue(ShadowLog.getLogs().none { "secret" in "${it.msg} ${it.throwable}" })
    }

    @Test
    fun `someone who signed in just before the app ended doesn't get what the last user saw`() {
        signedIn().openDashboard("a", null)
        settle()
        // The session on the phone is another user's by now, but nothing was saved for them yet.
        grafana.userId = 2
        val vm = create()
        waitFor("the other user") { vm.state.value.run { user?.id == 2L && library != null && !isCheckingAssistant } }
        assertTrue(vm.state.value.recents.isEmpty())
        settle()
        assertEquals("also not after the next start", emptyList<Any>(), create().also { next -> waitFor("ready") { next.state.value.phase == Phase.READY } }.state.value.recents)
    }

    @Test
    fun `an answer nested without end doesn't end the app`() {
        val vm = atSignIn("{\"a\":".repeat(100_000) + "1" + "}".repeat(100_000))
        assertEquals(Offer.Unknown, vm.signIn.state.value.offer)
    }

    @Test
    fun `what fires in a data source counts, and is only known for the user it belongs to`() {
        grafana.isFiring = false
        alerts.outside.value = OutsideAlerts()
        val vm = signedIn()
        assertFalse("not before all have answered", vm.state.value.isQuiet)
        val rule = SampleAlerts.rules.single { it.name == "KubePodCrashLooping" }
        alerts.outside.value = OutsideAlerts(listOf(rule))
        waitFor("the rule") { vm.state.value.firing?.size == 1 }
        val row = vm.state.value.firing!!.single()
        assertEquals(listOf("KubePodCrashLooping", "warning", "Mimir EU"), listOf(row.name, row.severity, row.source))
        assertEquals(1, row.count)
        vm.openPage(row.path!!)
        assertEquals("KubePodCrashLooping", (vm.backStack.value.current as Destination.AlertRule).id.name)
        vm.back()

        alerts.outside.value = OutsideAlerts(isComplete = true, isMissing = true)
        waitFor("one that failed") { vm.state.value.areAlertsMissing }
        assertFalse(vm.state.value.isQuiet)
        alerts.outside.value = OutsideAlerts(isComplete = true)
        waitFor("quiet") { vm.state.value.isQuiet }

        alerts.outside.value = OutsideAlerts(listOf(rule), isComplete = true)
        waitFor("the rule") { vm.state.value.firing?.size == 1 }
        vm.signOut {}
        waitFor("signed out") { vm.state.value.phase == Phase.LOGIN }
        assertNull(vm.state.value.firing)
        alerts.outside.value = OutsideAlerts(listOf(rule, rule))
        settle()
        assertNull("too late", vm.state.value.firing)
    }

    @Test
    fun `alerts of data sources are asked for while a tab shows them`() {
        val vm = signedIn()
        assertEquals(1, alerts.outside.subscriptionCount.value)
        vm.refresh()
        waitFor("asked") { "refresh outside" in alerts.calls }
        vm.openPage("d/a")
        waitFor("nobody looks") { alerts.outside.subscriptionCount.value == 0 }
        vm.back()
        waitFor("back") { alerts.outside.subscriptionCount.value == 1 }
    }
}
