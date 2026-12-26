package io.github.yogevm15.grafana.ui

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.assistant.AssistantPageContext
import io.github.yogevm15.grafana.data.AppPreferences
import io.github.yogevm15.grafana.data.AssistantStatus
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.Tab
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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
        return AppViewModel(application, saved, GrafanaApiClient(SessionHttp(cookies, client))).also { vm ->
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
        grafana.isSignedIn = true
        cookies.setCookie("", "grafana_session=ok")
        vm.checkLogin(byUser = false)
        waitFor("ready") { vm.state.value.phase == Phase.READY }
        assertEquals(stack, vm.backStack.value)
    }

    @Test
    fun `another user doesn't see the screens of the first`() {
        val vm = signedIn()
        vm.openDashboard("a", null)
        vm.searchText.edit { append("web") }
        vm.onSessionExpired()
        grafana.userId = 2
        vm.checkLogin(byUser = false)
        waitFor("ready") { vm.state.value.phase == Phase.READY }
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
        vm.openPage("/d/a/web-servers?from=now-6h")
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
        val other = MockWebServer().apply {
            dispatcher = grafana
            start()
        }
        vm.openConnect()
        vm.connect("http://${other.hostName}:${other.port}")
        // The cookies of the first server don't go to the second.
        waitFor("sign-in") { vm.state.value.phase == Phase.LOGIN }
        assertNull(vm.state.value.library)
        waitFor("filters") { vm.browse.value.filter.run { folderUid == null && tags.isEmpty() } }
        assertNull(runBlocking { cookies.getCookieHeader("") })
        other.shutdown()
    }
}
