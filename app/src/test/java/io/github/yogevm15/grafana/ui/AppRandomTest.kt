package io.github.yogevm15.grafana.ui

import android.annotation.SuppressLint
import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import io.github.yogevm15.grafana.alerts.FakeAlerts
import io.github.yogevm15.grafana.alerts.RuleId
import io.github.yogevm15.grafana.assistant.AssistantSessions
import io.github.yogevm15.grafana.dashboard.FakeDashboards
import io.github.yogevm15.grafana.dashboard.model.Choice
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.queryVariable
import io.github.yogevm15.grafana.data.AppPreferences
import io.github.yogevm15.grafana.data.GrafanaApiClient
import io.github.yogevm15.grafana.data.MemoryCookieStore
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.ui.nav.BackStack
import io.github.yogevm15.grafana.ui.nav.Destination
import io.github.yogevm15.grafana.ui.nav.Tab
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Whatever a user does in whatever order, and however slow or broken Grafana is meanwhile, the app ends up right. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppRandomTest {
    /** Everything it tells has the name of the server and the user in it. */
    private class Grafana(private val name: String) : Dispatcher() {
        @Volatile var delayMs = 0L
        @Volatile var failing = 0
        @Volatile var ended = emptySet<String>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path!!
            val user = request.getHeader("Cookie")?.let { Regex("grafana_session=u(\\d)").find(it) }?.groupValues?.get(1)
            val tag = "$name$user"
            return when {
                failing > 0 -> json("{}").setResponseCode(failing)
                path == "/api/health" -> json("""{"database":"ok","version":"13.4.0"}""")
                path.startsWith("/login") -> json("<script>window.grafanaBootData = { settings: {} };</script>")
                path == "/logout" -> MockResponse().setResponseCode(302).addHeader("Location", "/login")
                user == null || user in ended -> json("""{"message":"Unauthorized"}""").setResponseCode(401)
                path == "/api/user" -> json("""{"id":$user,"login":"$tag","orgId":1}""")
                path == "/api/user/orgs" -> json("""[{"orgId":1,"name":"$tag","role":"Viewer"}]""")
                path.contains("dash-folder") -> json("""[{"uid":"ops","title":"$tag Ops"}]""")
                path.contains("dash-db") -> json("""[{"uid":"a","title":"$tag A","folderUid":"ops"},{"uid":"b","title":"$tag B"}]""")
                path.contains("alertmanager") -> json("""[{"labels":{"alertname":"$tag Disk"},"annotations":{},"status":{"state":"active"}}]""")
                path.contains("grafana-assistant-app") -> json("""{"configured":true,"defaultModel":"m","models":[]}""")
                else -> json("{}")
            }.setHeadersDelay(delayMs, TimeUnit.MILLISECONDS)
        }

        private fun json(body: String) = MockResponse().setBody(body)
    }

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @SuppressLint("RestrictedApi")
    private fun play(seed: Int) {
        val random = Random(seed)
        val log = mutableListOf<String>()
        val sites = listOf("x", "y").map { name -> Grafana(name).let { it to MockWebServer().apply { dispatcher = it; start() } } }
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val cookies = MemoryCookieStore("grafana_session=u1")
        AppPreferences(application).serverUrl = sites[0].second.url("/").toString().trimEnd('/')

        fun nameOf(state: AppState) = sites.first { it.second.port == state.urls!!.base.port }.first
            .let { site -> if (site === sites[0].first) "x" else "y" } + state.user!!.id
        fun create(saved: SavedStateHandle) = AppViewModel(
            application, saved, GrafanaApiClient(SessionHttp(cookies, OkHttpClient.Builder().readTimeout(3, TimeUnit.SECONDS).build())),
            { rest ->
                val tag = (if (rest.session.baseUrl.port == sites[0].second.port) "x" else "y") + rest.session.user.id
                FakeDashboards { Dashboard(it, "$tag ${it.uppercase()}", variables = listOf(queryVariable("host", "h"))) }
                    .apply { delayMs = listOf(0L, 50L, 500L).random(random) }
            },
            { _, _, _, _, _ -> FakeAlerts() },
        ).also { it.isInFront.value = true }

        var saved = SavedStateHandle()
        var vm = create(saved)
        var fresh = scope.launch { vm.keepFresh() }
        fun idle(ms: Long) = repeat((ms / 5).toInt() + 1) {
            ShadowLooper.idleMainLooper(5, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }

        fun check() {
            ShadowLooper.idleMainLooper()
            val state = vm.state.value
            val stack = vm.backStack.value
            assertEquals(Destination.TopLevel(Tab.HOME), stack.entries.first())
            assertEquals("each place once", stack.entries.size, stack.entries.map { it.key }.toSet().size)
            val pages = stack.entries.filterIsInstance<Destination.Page>()
            assertEquals(pages.map { it.id }.toSet(), stack.pages.keys)
            assertEquals(stack.entries.map { it.key }, BackStack.fromJson(stack.toJson()).entries.map { it.key })
            assertEquals(stack.pages, BackStack.fromJson(stack.toJson()).pages)
            if (state.phase == Phase.READY) {
                assertNotNull("ready for nobody", state.session)
                val tag = nameOf(state)
                (state.library?.dashboards.orEmpty().map { it.title } + state.library?.folders.orEmpty().map { it.title } +
                    state.recents.map { it.title } + state.alerts.orEmpty().map { it.name }).forEach { assertTrue("$it isn't of $tag", it.startsWith("$tag ")) }
                pages.filterNot(stack::isWeb).forEach { page ->
                    val live = vm.dashboard(page.id)
                    assertNotNull("${stack.pages[page.id]} has no dashboard", live)
                    live!!.state.value.dashboard?.title?.let { assertTrue("$it isn't of $tag", it.startsWith("$tag ")) }
                }
            }
            if (state.session == null) {
                assertNull(state.library)
                assertTrue(state.recents.isEmpty() && state.alerts == null)
            }
        }

        fun page() = (vm.backStack.value.current as? Destination.Page)?.id
        fun live() = page()?.let { vm.dashboard(it) }
        val links = listOf(
            "d/a", "d/b", "d/a?from=now-1h", "d/b?var-host=z", "explore", "d/a?editPanel=1", "alerting/list", "alerting/grafana/r1/view", "goto/q", "d/new?var-host=1",
        )
        val actions = listOf<Pair<String, () -> Unit>>(
            "refresh" to { vm.refresh() },
            "tab" to { vm.selectTab(Tab.entries.random(random)) },
            "back" to { vm.back() },
            "page" to { vm.openPage(links.random(random)) },
            "page" to { vm.openPage(links.random(random)) },
            "link" to { vm.openLink(links.random(random)) },
            "web page" to { live()?.let { vm.openPage(it.path(), asWebPage = true) } },
            "follow" to { page()?.let { vm.openLinkFrom(it, listOf("?from=now-5m", "/d/a?var-host=q", "d/b", "explore").random(random)) } },
            "take over" to { page()?.let { vm.takesOver(it, sites.random(random).second.url("/d/b").toString()) } },
            "move" to {
                val state = vm.state.value
                page()?.takeIf { state.session != null && vm.dashboard(it) == null }?.let {
                    vm.onPageMoved(it, state.urls!!.base.resolve("d/a?from=now-3h").toString(), "${nameOf(state)} A")
                }
            },
            "pick" to { live()?.pick("host", Choice.of("p")) },
            "zoom" to { live()?.zoomOut() },
            "go back" to { live()?.goBack() },
            "star" to { vm.toggleStar(listOf("a", "b").random(random)) },
            "rules" to { vm.openAlertRules() },
            "rule" to { vm.openAlertRule(RuleId("grafana", listOf("r1", "r2").random(random)), random.nextBoolean()) },
            "assistant" to { vm.askAssistant(prompt = "Why?") },
            "web assistant" to { vm.openWebAssistant() },
            "search" to { vm.searchText.edit { append("a") } },
            "sign out" to { vm.signOut { } },
            "connect" to { vm.openConnect() },
            "to a server" to { if (vm.state.value.phase == Phase.CONNECT) vm.connect(sites.random(random).second.url("/").toString()) },
            "to a server" to { if (vm.state.value.phase == Phase.CONNECT) vm.connect(sites.random(random).second.url("/").toString()) },
            "cancel connect" to { if (vm.state.value.phase == Phase.CONNECT) vm.cancelConnect() },
            "retry" to { if (vm.state.value.phase == Phase.UNREACHABLE) vm.retryStart() },
            "sign in" to {
                if (vm.state.value.phase == Phase.LOGIN) {
                    cookies.setCookie("", "grafana_session=u${random.nextInt(1, 3)}")
                    sites.forEach { it.first.ended = emptySet() }
                    vm.checkLogin(byUser = random.nextBoolean())
                }
            },
            "sign in" to {
                if (vm.state.value.phase == Phase.LOGIN) {
                    sites.forEach { it.first.ended = emptySet() }
                    if (cookies.getCookieHeader("") == null) cookies.setCookie("", "grafana_session=u1")
                    vm.checkLogin(byUser = true)
                }
            },
            "cancel sign in" to { vm.cancelSignIn() },
            "expire" to { sites.forEach { it.first.ended = setOf("1", "2") } },
            "network" to { vm.onNetworkAvailable() },
            "slow" to { sites.forEach { it.first.delayMs = listOf(0L, 30L, 150L).random(random) } },
            "broken" to { sites.forEach { it.first.failing = listOf(0, 0, 500, 503).random(random) } },
            "front" to { vm.isInFront.value = !vm.isInFront.value },
            "end of the process" to {
                AssistantSessions.clear(application)
                val state = saved.savedStateProvider().saveState()
                // Only the process' end stops what runs in it. The view model's own scope stands in for that.
                val old = vm
                saved = SavedStateHandle.createHandle(state, null)
                androidx.lifecycle.ViewModelStore().apply { put("old", old) }.clear()
                vm = create(saved)
                fresh.cancel()
                fresh = scope.launch { vm.keepFresh() }
            },
        )
        try {
            idle(50)
            check()
            repeat(50) {
                val (name, action) = actions.random(random)
                log += name
                action()
                check()
                if (random.nextInt(2) == 0) listOf(5L, 40L, 250L).random(random).let { log += "+$it"; idle(it) }
                check()
            }

            log += "all is well"
            sites.forEach { (site, _) -> site.failing = 0; site.delayMs = 0; site.ended = emptySet() }
            vm.isInFront.value = true
            repeat(400) {
                val state = vm.state.value
                if (state.phase == Phase.CONNECT && !state.connect.isConnecting) {
                    if (state.connect.returnTo != null) vm.cancelConnect() else vm.connect(sites[0].second.url("/").toString())
                }
                if (state.phase == Phase.LOGIN && !state.login.isChecking) {
                    if (cookies.getCookieHeader("") == null) cookies.setCookie("", "grafana_session=u1")
                    vm.checkLogin(byUser = true)
                }
                if (state.phase == Phase.UNREACHABLE) vm.onNetworkAvailable()
                if (state.phase == Phase.READY && state.library != null && !state.isCheckingAssistant && state.refreshProblem == null) return@repeat idle(1)
                idle(10)
            }
            vm.onNetworkAvailable()
            idle(1_000)
            check()
            val state = vm.state.value
            assertEquals(Phase.READY, state.phase)
            assertNotNull(state.library)
            assertFalse("refreshes", state.isRefreshing)
            assertFalse("checks", state.isCheckingAssistant)
            assertFalse("signs in", state.login.isChecking)
            assertNull(state.refreshProblem)
            vm.backStack.value.entries.filterIsInstance<Destination.Page>().filterNot(vm.backStack.value::isWeb).forEach {
                val live = vm.dashboard(it.id)!!
                if (live.state.value.problem != null) live.reload()
                idle(600)
                live.state.value.run {
                    assertFalse("a dashboard loads", isLoading)
                    assertNull(problem)
                    assertNotNull(dashboard)
                }
                assertEquals(live.path(), vm.backStack.value.pages.getValue(it.id).path)
            }
            repeat(40) { vm.back() }
            assertEquals(BackStack().entries, vm.backStack.value.entries)
        } catch (e: Throwable) {
            throw AssertionError("Seed $seed: ${e.message}\n${log.joinToString()}\n${vm.state.value.copy(library = null)}\n${vm.backStack.value.toJson()}", e)
        } finally {
            fresh.cancel()
            scope.cancel()
            AssistantSessions.clear(application)
            androidx.lifecycle.ViewModelStore().apply { put("vm", vm) }.clear()
            ShadowLooper.idleMainLooper()
            sites.forEach { it.second.shutdown() }
        }
    }

    @Test
    fun `ends up right whatever happens`() = listOf(35, 1, 2).forEach(::play)
}
