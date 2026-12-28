package io.github.yogevm15.grafana.assistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.nativeClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.data.*
import io.github.yogevm15.grafana.assistant.engine.*
import io.github.yogevm15.grafana.assistant.ui.ContentActions
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.assistant.ui.StepDetailsContent
import io.github.yogevm15.grafana.assistant.ui.UsageDetails
import io.github.yogevm15.grafana.assistant.ui.chart.ChartCard
import io.github.yogevm15.grafana.LeaveNothingBehind
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule as JUnitRule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.TimeZone

/**
 * Runs the whole screen against a fake Grafana and draws it to
 * build/assistant-screens, to look at. Every screen also has its touch targets
 * and labels checked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenTest {
    @get:JUnitRule(order = 0)
    val leaveNothingBehind = LeaveNothingBehind()

    @get:JUnitRule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val grafana = FakeGrafana()
    private val opened = mutableListOf<String>()
    private var signedOut = 0
    private var web = 0

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        rule.mainClock.autoAdvance = false
        AssistantSessions.clear(rule.activity)
    }

    @After
    fun tearDown() {
        AssistantSessions.clear(rule.activity)
        grafana.close()
    }

    private fun store() = ConversationStore(
        ConversationStore.folder(rule.activity.noBackupFilesDir, grafana.url.toString(), TEST_USER.orgId, TEST_USER.login),
    )

    private fun device(qualifiers: String, dark: Boolean = false, fontScale: Float = 1f) {
        RuntimeEnvironment.setQualifiers(qualifiers.replace(Regex("-(\\d+dpi)"), (if (dark) "-night" else "-notnight") + "-$1"))
        RuntimeEnvironment.setFontScale(fontScale)
        rule.activityRule.scenario.recreate()
    }

    @Composable
    private fun Theme(dark: Boolean, content: @Composable () -> Unit) = MaterialTheme(
        // The app's own light theme has a very pale outline.
        if (dark) darkColorScheme() else lightColorScheme(outline = Color(0xFFD0D6E0)), content = content,
    )

    /** What the system bars and the keyboard cover. */
    private var padding by mutableStateOf(PaddingValues(top = 28.dp, bottom = 20.dp))

    private fun show(dark: Boolean = false, launch: AssistantLaunch? = null) {
        val session = grafana.session()
        rule.setContent {
            Theme(dark) {
                AssistantScreen(session, launch, {}, { opened += it }, { web++ }, { signedOut++ }, padding)
            }
        }
        settle(1200)
    }

    private fun showContent(dark: Boolean = false, content: @Composable () -> Unit) {
        rule.setContent {
            Theme(dark) {
                Surface(color = MaterialTheme.colorScheme.surface) { Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) { content() } }
            }
        }
        settle(600)
    }

    /** Lets background work and animations go on; the clock doesn't run by itself because spinners never end. */
    private fun settle(ms: Long = 600) {
        repeat((ms / 32).toInt().coerceAtLeast(1)) {
            Thread.sleep(8)
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(32)
        }
    }

    private fun until(what: SemanticsMatcher) {
        val end = System.nanoTime() + 30_000_000_000
        while (System.nanoTime() < end) {
            if (rule.onAllNodes(what, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) return
            settle(100)
        }
        error("Not shown: ${what.description}")
    }

    private fun click(what: SemanticsMatcher) {
        until(what)
        rule.onAllNodes(what).onFirst().performClick()
        settle()
    }

    private val list get() = rule.onAllNodes(hasScrollToIndexAction())

    private fun scrollTo(what: SemanticsMatcher) {
        for (i in 0..60) {
            if (runCatching { list[0].performScrollToIndex(i) }.isFailure) break
            settle(64)
            if (rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()) return
        }
        error("Not in the list: ${what.description}")
    }

    /** Draws every window (sheets and menus are their own) and checks what can be pressed. */
    private fun shot(name: String, targets: Boolean = true) {
        settle(500)
        @Suppress("PrivateApi", "UNCHECKED_CAST", "DiscouragedPrivateApi")
        val views = Class.forName("android.view.WindowManagerGlobal").let { g ->
            val global = g.getMethod("getInstance").invoke(null)
            g.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<View>
        }.filter { it.width > 0 && it.isShown }
        val main = views.first()
        val bitmap = Bitmap.createBitmap(main.width, main.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread {
            val canvas = Canvas(bitmap)
            views.forEach { v ->
                val at = IntArray(2).also(v::getLocationOnScreen)
                canvas.save()
                canvas.translate(at[0].toFloat(), at[1].toFloat())
                v.draw(canvas)
                canvas.restore()
            }
        }
        val dir = File("build/assistant-screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (targets) checkTargets(name)
    }

    private fun checkTargets(name: String) {
        val density = rule.activity.resources.displayMetrics.density
        val problems = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes().mapNotNull { n ->
            val label = (n.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }.orEmpty() +
                n.config.getOrElseNullable(SemanticsProperties.Text) { null }.orEmpty().map { it.text }).joinToString(" ")
            val b = n.touchBoundsInRoot
            when {
                n.config.contains(SemanticsProperties.EditableText) -> null
                // Links in a text: TalkBack reads them from the text itself.
                n.config.any { it.key.name == "LinkTestMarker" } -> null
                // Scrolled out of sight.
                b.width <= 0 || b.height <= 0 -> null
                label.isBlank() -> "no label at $b"
                // Cut by the edge of a list.
                b.width / density < 47.5f || b.height / density < 47.5f && !n.isAtEdge() -> "small target: \"$label\" ${b.width / density} x ${b.height / density}"
                else -> null
            }
        }
        assertEquals("$name:\n${problems.joinToString("\n")}", 0, problems.size)
    }

    /** Partly scrolled out of its list. */
    private fun androidx.compose.ui.semantics.SemanticsNode.isAtEdge() = boundsInRoot.height < size.height - 1

    // --- content -------------------------------------------------------------------

    private fun spec(title: String, type: String, unit: String?, stacked: Boolean = false, uid: String = "prom") = ChartSpec(
        title, ChartType.of(type), uid, "prometheus", """[{"refId":"A","expr":"process_resident_memory_bytes"}]""",
        System.currentTimeMillis() - 6 * 3600_000L, System.currentTimeMillis(), unit, null, stacked,
    )

    private fun tool(name: String, args: String, result: String = "ok", status: ToolStatus = ToolStatus.Done, chart: ChartSpec? = null, link: StepLink? = null) =
        Step.Tool(name + args.length, name, args, status, result, chart = chart, link = link)

    private val context = AssistantPageContext("abc", "Server health", "/d/abc?from=now-6h")

    private val english = Exchange(
        user = "Why did memory jump on api-1 this morning?",
        context = context,
        model = "example/large",
        usage = Usage(23400, 612, 140, 0.0231, 5200, 840, 12400, 128000),
        steps = listOf(
            Step.Thinking("The user is asking about the memory panel. I'll read the dashboard first, then query the metric for each instance.", 4200),
            tool("get_current", "{}"),
            tool("query_prometheus", """{"expr":"process_resident_memory_bytes{job=\"api\"}"}"""),
            tool("show_chart", """{"title":"Memory by server"}""", chart = spec("Memory by server", "timeseries", "bytes")),
            Step.Text(
                """**api-1** rose from 2 GiB to about 4 GiB between 10:00 and 10:30, then went back. The others didn't move.

                |### What happened
                |1. A deploy started at **09:58**
                |2. Two copies of the service ran at the same time
                |3. The old one stopped at 10:31
                |
                || Server | Before | Peak |
                || --- | ---: | ---: |
                || api-1 | 2.0 GiB | 3.9 GiB |
                || api-2 | 2.8 GiB | 3.1 GiB |
                || worker-1 | 3.7 GiB | 4.0 GiB |
                |
                |```promql
                |max by (instance) (process_resident_memory_bytes{job="api"})
                |```
                |
                |- [x] Checked for restarts: `changes(process_start_time_seconds[1h])`
                |- [ ] Check the next deploy
                |
                |> This looks normal for a rolling deploy.
                |
                |See [Server health](/d/abc) for more.
                """.trimMargin(),
            ),
        ),
    )

    private val hebrew = Exchange(
        user = "למה הזיכרון של api-1 קפץ הבוקר?",
        context = context,
        model = "example/large",
        usage = Usage(23400, 612, 140, 0.0231, 5200, 840, 12400, 128000),
        steps = listOf(
            Step.Thinking("אבדוק את הדשבורד", 4200),
            tool("get_current", "{}"),
            tool("show_chart", """{"title":"זיכרון לפי שרת"}""", chart = spec("זיכרון לפי שרת", "timeseries", "bytes")),
            Step.Text(
                """השרת **api-1** עלה מ-2 GiB ל-4 GiB בערך בין 10:00 ל-10:30, ואז חזר לרמה הרגילה.

                |### מה קרה
                |1. פריסה התחילה ב-**09:58**
                |2. שני עותקים של השירות רצו במקביל
                |
                || שרת | לפני | שיא |
                || --- | ---: | ---: |
                || api-1 | 2.0 GiB | 3.9 GiB |
                || api-2 | 2.8 GiB | 3.1 GiB |
                |
                |`process_resident_memory_bytes{job="api"}` הוא המדד שבדקתי, עם `max by (instance)`.
                |
                |```promql
                |max by (instance) (process_resident_memory_bytes{job="api"})
                |```
                |
                |- [x] בדיקה של הפעלות מחדש
                |- [ ] לבדוק את הפריסה הבאה
                |
                |The panel is called Memory.
                """.trimMargin(),
            ),
        ),
    )

    private fun save(vararg exchanges: Exchange, id: String = "main", title: String = titleFrom(exchanges[0].user), ago: Long = 0, active: Boolean = true) {
        store().apply {
            save(Conversation(id, title, System.currentTimeMillis() - ago, exchanges.flatMap { listOf(ChatMessage.User(it.user), ChatMessage.Assistant(it.answer)) }, exchanges.mapIndexed { i, e -> e.copy(messagesBefore = i * 2) }))
            if (active) setSetting("active", id)
        }
    }

    private fun others(vararg titles: String) = titles.forEachIndexed { i, t ->
        save(Exchange(t, listOf(Step.Text("x"))), id = "other$i", ago = longArrayOf(3, 26, 28, 90, 24 * 30, 24 * 70)[i % 6] * 3600_000L, active = false)
    }

    private val titles = arrayOf(
        "Which alerts fired last night?", "Compare CPU between regions", "Slow queries on the orders database",
        "Disk space on the backup server", "Requests per second by route", "Network errors in the staging cluster",
    )

    private val phone = "w412dp-h892dp-port-420dpi"

    // --- screens -------------------------------------------------------------------

    @Test
    fun `answer on a phone`() {
        device(phone)
        save(english)
        show()
        until(hasText("api-1", substring = true))
        shot("answer-light-end")
        list[0].performScrollToIndex(0)
        until(hasText("worker-1"))
        shot("answer-light-top")
        scrollTo(hasText("What happened"))
        shot("answer-light-middle")
        // Tapping a link opens Grafana's page in the app.
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `answer in the dark`() {
        device(phone, dark = true)
        save(english)
        show(dark = true)
        list[0].performScrollToIndex(0)
        until(hasText("worker-1"))
        shot("answer-dark-top")
        scrollTo(hasText("What happened"))
        shot("answer-dark-middle")
        click(hasContentDescription("Scroll", substring = true) or hasContentDescription("Go to the latest message"))
        shot("answer-dark-end")
    }

    @Test
    fun `answer in Hebrew`() {
        device("iw-rIL-ldrtl-$phone")
        save(hebrew)
        show()
        until(hasText("api-1", substring = true))
        shot("hebrew-end")
        list[0].performScrollToIndex(0)
        until(hasText("worker-1"))
        shot("hebrew-top")
    }

    @Test
    fun `large text`() {
        device(phone, fontScale = 1.6f)
        save(english)
        show()
        until(hasText("api-1", substring = true))
        shot("large-text-end")
        list[0].performScrollToIndex(0)
        until(hasText("worker-1"))
        shot("large-text-top")
        click(hasContentDescription("Model and mode", substring = true))
        shot("large-text-options")
    }

    @Test
    fun `tablet and landscape`() {
        device("w1280dp-h800dp-land-240dpi")
        others(*titles)
        save(english)
        show()
        until(hasText("api-1", substring = true))
        list[1].performScrollToIndex(0)
        until(hasText("worker-1"))
        shot("tablet")
    }

    @Test
    fun `landscape phone`() {
        device("w892dp-h412dp-land-420dpi", dark = true)
        others(*titles)
        save(english)
        show(dark = true)
        until(hasText("api-1", substring = true))
        shot("landscape")
    }

    @Test
    fun `empty chat`() {
        device(phone)
        show()
        until(hasContentDescription("Example Large", substring = true))
        shot("welcome")
        assertTrue(rule.onAllNodes(hasText("What do you want to know?")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `empty chat from a panel`() {
        device(phone, dark = true)
        show(dark = true, launch = AssistantLaunch(1, context.copy(panelId = "2"), newConversation = true))
        until(hasText("Memory · Server health"))
        shot("welcome-panel")
        click(hasContentDescription("Don't send this dashboard"))
        assertTrue(rule.onAllNodes(hasText("Memory · Server health")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `empty chat in Hebrew`() {
        device("iw-rIL-ldrtl-$phone", dark = true)
        show(dark = true, launch = AssistantLaunch(1, context))
        until(hasContentDescription("Example Large", substring = true))
        shot("welcome-hebrew")
    }

    @Test
    fun `streaming, tools and stop`() {
        device(phone)
        show()
        until(hasContentDescription("Example Large", substring = true))
        grafana.replies += Reply.calls("list_datasources" to "{}", reasoning = "First I need to know what data there is.")
        grafana.replies += Reply.hanging("There is one data source, **Prometheus**. It has metrics of three servers:\n\n- `api-1`\n- `api-2`\n- **worker", "The list is short.")
        rule.onNode(hasSetTextAction()).performTextInput("What data do I have here?")
        settle()
        shot("typing")
        click(hasContentDescription("Send"))
        until(hasText("worker", substring = true))
        shot("streaming")
        click(hasContentDescription("Stop"))
        until(hasText("You stopped this answer."))
        // Bold that was never closed is still bold.
        assertTrue(rule.onAllNodes(hasText("**", substring = true)).fetchSemanticsNodes().isEmpty())
        shot("stopped")
        grafana.replies.clear()
        grafana.replies += Reply.text("All three are up.")
        click(hasText("Continue"))
        until(hasText("All three are up."))
        shot("continued")
    }

    @Test
    fun `waiting for a busy provider`() {
        device(phone)
        show()
        until(hasContentDescription("Example Large", substring = true))
        grafana.replies += Reply.error(502, "Busy (429)", 429, 20.0)
        rule.onNode(hasSetTextAction()).performTextInput("Hello")
        click(hasContentDescription("Send"))
        until(hasText("Trying again", substring = true))
        shot("retrying")
    }

    @Test
    fun `failures say what to do`() {
        device(phone)
        save(
            Exchange("First", listOf(Step.Text("Half an answer")), Failure(FailureKind.Lost)),
            Exchange(
                "Create a dashboard for the API servers",
                listOf(tool("offer_web_version", "{}", link = StepLink(StepLink.Kind.WebAssistant, "Create a dashboard named \"API servers\" with memory, CPU and request rate per instance, from the Prometheus data source.", ""))) +
                    Step.Text("Dashboards are made in Grafana's editor. The web version can do it with this request."),
            ),
            Exchange("Open the server dashboard", listOf(tool("open_dashboard", "{}", link = StepLink(StepLink.Kind.Dashboard, "Server health", "/d/abc")), Step.Text("Here it is."))),
            Exchange("And now?", listOf(tool("query_prometheus", """{"expr":"up"}""", "ERROR: no such data source", ToolStatus.Error)), Failure(FailureKind.Provider, "The API key was refused (401). Provider's message: No auth credentials found")),
        )
        show()
        until(hasText("Open configuration"))
        shot("failures-end")
        click(hasText("Open configuration"))
        assertEquals("/plugins/grafana-assistant-app?page=configuration", opened.last())
        list[0].performScrollToIndex(0)
        shot("failures-top")
        scrollTo(hasText("Open web version"))
        click(hasText("Open web version"))
        assertEquals(1, web)
    }

    @Test
    fun `an interrupted answer and a cut-off one`() {
        device(phone)
        save(Exchange("Go", listOf(Step.Text("I was here")), cutOff = true), Exchange("Go on", listOf(Step.Text("I was")), pending = true))
        show()
        until(hasText("This answer was interrupted."))
        shot("interrupted")
    }

    @Test
    fun `signing out during an answer leaves nothing behind`() {
        device(phone)
        save(english)
        show()
        until(hasContentDescription("Example Large", substring = true))
        grafana.replies += Reply.hanging("Half an answer")
        rule.onNode(hasSetTextAction()).performTextInput("Hello")
        click(hasContentDescription("Send"))
        until(hasText("Half an answer"))
        val folder = File(rule.activity.noBackupFilesDir, "assistant")
        assertTrue(folder.exists())
        kotlinx.coroutines.runBlocking { AssistantSessions.deleteAll(rule.activity) }
        settle(1000)
        assertEquals(emptyList<File>(), folder.walk().filter { it.isFile }.toList())
        AssistantSessions.clear(rule.activity)
    }

    @Test
    fun `not set up`() {
        device(phone)
        grafana.config = { grafana.json(JSONObject(FakeGrafana.CONFIG).put("configured", false).toString()) }
        show()
        until(hasText("Almost ready"))
        shot("not-configured")
        click(hasText("Open configuration"))
        assertEquals(1, opened.size)
    }

    @Test
    fun `plugin missing, in Hebrew`() {
        device("iw-rIL-ldrtl-$phone")
        grafana.config = { MockResponse().setResponseCode(404).setBody("{}") }
        show()
        until(hasText("העוזר לא מותקן"))
        shot("missing-hebrew")
    }

    @Test
    fun `session ended`() {
        device(phone, dark = true)
        grafana.signedOut = true
        show(dark = true)
        until(hasText("Session ended"))
        shot("session-ended")
        click(hasText("Sign in"))
        assertEquals(1, signedOut)
    }

    @Test
    fun `no Grafana tools`() {
        device(phone)
        grafana.llmSettings = { MockResponse().setResponseCode(404) }
        show()
        until(hasText("Set up"))
        shot("no-tools")
    }

    @Test
    fun `history`() {
        device(phone)
        others(*titles)
        save(english)
        show()
        click(hasContentDescription("Chats"))
        until(hasText("Yesterday"))
        shot("history")
        click(hasContentDescription("Options for ${titles[1]}"))
        shot("history-menu")
        click(hasText("Delete"))
        until(hasText("Chat deleted"))
        shot("history-deleted")
        click(hasText("Undo"))
        until(hasText(titles[1]))
        rule.onNode(hasSetTextAction()).performTextInput("orders")
        settle(1000)
        shot("history-search")
        assertEquals(1, rule.onAllNodes(hasText(titles[2])).fetchSemanticsNodes().size)
        click(hasText(titles[2]))
        until(hasContentDescription("Send"))
    }

    @Test
    fun `rules`() {
        device(phone)
        grafana.usage = { grafana.usage(20.0, 7.42) }
        grafana.storage["rules"] = """[{"id":"1","text":"Show temperatures in Celsius","enabled":true},{"id":"2","text":"Call the servers by their location, not by their number","enabled":false}]"""
        show()
        until(hasContentDescription("Example Large", substring = true))
        click(hasContentDescription("More options"))
        shot("menu")
        click(hasText("Settings"))
        until(hasText("Show temperatures in Celsius"))
        shot("settings")
        click(hasText("Show temperatures in Celsius"))
        shot("rule-edit")
    }

    @Test
    fun `sheets`() {
        device(phone, dark = true)
        save(english)
        show(dark = true)
        until(hasContentDescription("Example Large", substring = true))
        click(hasContentDescription("Model and mode", substring = true))
        shot("options")
        click(hasText("Investigation"))
        grafana.models = { grafana.json(FakeGrafana.MODELS) }
        click(hasText("Example Large"))
        until(hasText("Vendor Model 1"))
        shot("models")
        list[list.fetchSemanticsNodes().lastIndex].performScrollToIndex(102)
        until(hasText("55 more", substring = true))
        shot("models-end")
        rule.onNode(hasContentDescription("Search models")).performTextInput("acme FREE")
        settle()
        shot("models-search")
        click(hasText("Open Mini (free)"))
        until(hasContentDescription("Open Mini (free)", substring = true))
        shot("options-chosen")
    }

    @Test
    fun `models in Hebrew with large text`() {
        device("iw-rIL-ldrtl-$phone", fontScale = 1.5f)
        grafana.models = { grafana.json(FakeGrafana.MODELS) }
        show()
        click(hasContentDescription("Example Large", substring = true))
        click(hasText("Example Large"))
        until(hasText("Acme Writer"))
        shot("models-hebrew")
    }

    @Test
    fun `monthly limit`() {
        device(phone)
        save(english)
        grafana.usage = { grafana.usage(20.0, 17.3) }
        show()
        until(hasText("You've used 86%", substring = true))
        shot("limit-near")
        click(hasContentDescription("Dismiss"))
        assertTrue(rule.onAllNodes(hasText("You've used 86%", substring = true)).fetchSemanticsNodes().isEmpty())
        grafana.usage = { grafana.usage(20.0, 20.4) }
        grafana.replies += Reply.refusal(402, "usage_limit", "You have reached your monthly limit of $20.00")
        rule.onNode(hasSetTextAction()).performTextInput("One more")
        click(hasContentDescription("Send"))
        until(hasText("Check again"))
        shot("limit-reached")
        rule.onNode(hasContentDescription("Send")).assertIsNotEnabled()
        grafana.usage = { grafana.usage(50.0, 20.4) }
        click(hasText("Check again"))
        settle(1000)
        assertTrue(rule.onAllNodes(hasText("Check again")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `no access, in Hebrew`() {
        device("iw-rIL-ldrtl-$phone", dark = true, fontScale = 1.5f)
        grafana.usage = { grafana.usage(0.0, 0.0) }
        show(dark = true)
        until(hasText("בדיקה חוזרת"))
        shot("limit-zero-hebrew")
    }

    @Test
    fun `limit reached in an empty chat`() {
        device(phone, dark = true)
        grafana.usage = { grafana.usage(20.0, 20.0) }
        show(dark = true)
        until(hasText("Check again"))
        shot("limit-empty")
    }

    @Test
    fun `context sheet`() {
        device(phone)
        save(english, english, english)
        show()
        until(hasContentDescription("Context", substring = true))
        click(hasContentDescription("% full", substring = true))
        shot("context")
    }

    @Test
    fun `steps opened`() {
        device(phone)
        save(english)
        show()
        list[0].performScrollToIndex(0)
        click(hasText("3 steps"))
        shot("steps")
        click(hasText("Queried metrics"))
        shot("step-details")
    }

    @Test
    fun `usage details`() {
        device(phone)
        showContent { UsageDetails(english.usage!!, "Example Large") }
        shot("usage")
    }

    @Test
    fun `every kind of chart`() {
        val data = { names: List<String>, base: Double -> ChartData(parseFrames(FakeGrafana.TIME_SERIES(names, base))) }
        val actions = ContentActions(chartData = { s, _ ->
            when (s.datasourceUid) {
                "one" -> data(listOf("api-1"), 23.0)
                "many" -> data((1..10).map { "server-$it" }, 40.0)
                "bad" -> throw QueryFailedException("bad_data: parse error: unexpected character")
                else -> data(listOf("api-1", "api-2", "worker-1"), 24.0)
            }
        })
        for (dark in listOf(false, true)) {
            device("w412dp-h1700dp-port-420dpi", dark)
            showContent(dark) {
                CompositionLocalProvider(LocalContentActions provides actions) {
                    ChartCard(spec("CPU by server", "bargauge", "percent"))
                    ChartCard(spec("Temperature", "stat", "celsius", uid = "one"))
                    ChartCard(spec("Share of requests", "piechart", "short"))
                    ChartCard(spec("Requests", "timeseries", "reqps", stacked = true, uid = "many"))
                }
            }
            settle(1500)
            shot("charts-${if (dark) "dark" else "light"}")
        }
        device("w412dp-h1300dp-port-420dpi")
        showContent {
            CompositionLocalProvider(LocalContentActions provides actions) {
                ChartCard(spec("Three numbers", "stat", "percent"))
                ChartCard(spec("Latest values", "table", "bytes"))
                ChartCard(spec("Broken", "timeseries", null, uid = "bad"))
            }
        }
        settle(1500)
        shot("charts-more")
    }

    @Test
    fun `details of a call`() {
        device(phone, dark = true)
        showContent(true) { StepDetailsContent(tool("query_prometheus", """{"expr":"up{job=\"api\"}","queryType":"range"}""", """[{"metric":{"instance":"api-1"},"value":[1,"1"]}]""")) }
        shot("call-details")
    }

    // --- found in review -------------------------------------------------------------

    private fun shown(what: SemanticsMatcher) = rule.onAllNodes(what, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private val quoted = """> The table was:
        |>
        |> | Server | Peak |
        |> |---|---:|
        |> | api-1 | 4 GiB |
        |>
        |> - and `a list`
        |
        |After it.
    """.trimMargin()

    @Test
    fun `a table in a quote`() {
        device(phone)
        save(Exchange("What did it say?", listOf(Step.Text(quoted))))
        show()
        until(hasText("api-1"))
        shot("quote")
        device("iw-rIL-ldrtl-$phone", dark = true)
        save(Exchange("מה היה כתוב?", listOf(Step.Text("> הטבלה הייתה:\n>\n> | שרת | שיא |\n> |---|---:|\n> | api-1 | 4 GiB |\n\nזה הכול."))))
        AssistantSessions.clear(rule.activity)
        show(dark = true)
        until(hasText("api-1"))
        shot("quote-hebrew")
    }

    @Test
    fun `leaving the chat keeps the place and closed notices`() {
        device(phone)
        save(english, english)
        grafana.usage = { grafana.usage(20.0, 17.3) }
        show()
        until(hasText("You've used 86%", substring = true))
        click(hasContentDescription("Dismiss"))
        list[0].performScrollToIndex(3)
        settle()
        val before = rule.onAllNodes(hasText("What happened")).fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue(before.isNotEmpty())
        click(hasContentDescription("Chats"))
        until(hasText("Today"))
        click(hasContentDescription("Back"))
        settle(1000)
        assertEquals(before, rule.onAllNodes(hasText("What happened")).fetchSemanticsNodes().map { it.boundsInRoot })
        assertTrue(!shown(hasText("You've used 86%", substring = true)))
    }

    @Test
    fun `windows stay open when their row scrolls away`() {
        device(phone)
        save(english, english, english)
        show()
        list[0].performScrollToIndex(0)
        until(hasContentDescription("Enlarge chart"))
        click(hasContentDescription("Enlarge chart"))
        until(hasContentDescription("Close"))
        list[0].performScrollToIndex(30)
        settle(1000)
        assertTrue(shown(hasContentDescription("Close")))
        click(hasContentDescription("Close"))
        assertTrue(!shown(hasContentDescription("Close")))
        list[0].performScrollToIndex(0)
        click(hasText("3 steps"))
        click(hasText("Queried metrics"))
        until(hasText("Request"))
        list[0].performScrollToIndex(30)
        settle(1000)
        assertTrue(shown(hasText("Request")))
    }

    @Test
    fun `a chart that loads late moves nothing`() {
        device(phone)
        val first = java.util.concurrent.CountDownLatch(1)
        grafana.query = { first.await(20, java.util.concurrent.TimeUnit.SECONDS); FakeGrafana.TIME_SERIES() }
        val chart = tool("show_chart", "{}", chart = spec("Memory by server", "timeseries", "bytes"))
        val long = Step.Text((1..40).joinToString("\n\n") { "Paragraph $it" })
        save(Exchange("Show me", listOf(Step.Text("Before"), chart)), Exchange("Go on", listOf(chart.copy(id = "2"), long)), Exchange("Show me", listOf(long, chart.copy(id = "3"))))
        show()
        until(hasContentDescription("Copy answer"))
        // In the middle: the second chart is half out of view at the top.
        val text = hasText("Paragraph 1")
        for (i in 0..10) { list[0].performScrollToIndex(i); settle(64); if (shown(hasText("Go on")) && i > 3) break }
        list[0].performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 900f) }
        settle()
        val before = rule.onNode(text).fetchSemanticsNode().boundsInRoot.top
        first.countDown()
        until(hasText("api-1"))
        settle(1000)
        assertEquals(before, rule.onNode(text).fetchSemanticsNode().boundsInRoot.top, 2f)
        // At the end: it stays the end.
        click(hasContentDescription("Go to the latest message"))
        settle(2000)
        assertTrue(shown(hasContentDescription("Share")))
        assertTrue(!shown(hasContentDescription("Go to the latest message")))
    }

    @Test
    fun `sending closes the keyboard and keeps the focus`() {
        var hidden = 0
        var shown = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() { shown++ }
            override fun hide() { hidden++ }
        }
        val session = grafana.session()
        rule.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                Theme(false) { AssistantScreen(session, null, {}, {}, {}, {}, padding) }
            }
        }
        until(hasSetTextAction())
        rule.onNode(hasSetTextAction()).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("How are things?")
        settle()
        assertEquals(0, hidden)
        click(hasContentDescription("Send"))
        assertEquals(1, hidden)
        rule.onNode(hasSetTextAction()).assertIsFocused()
        // The focus alone wouldn't open it again.
        val before = shown
        click(hasContentDescription("Edit message"))
        assertEquals(before + 1, shown)
    }

    @Test
    fun `no button to the end when only a line is hidden`() {
        device(phone)
        save(Exchange("Go on", listOf(Step.Text((1..40).joinToString("\n\n") { "Paragraph $it" }))))
        show()
        until(hasContentDescription("Copy answer"))
        val density = rule.activity.resources.displayMetrics.density
        fun up(dp: Int) {
            list[0].performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -dp * density) }
            settle(1000)
        }
        up(30)
        assertTrue(!shown(hasContentDescription("Go to the latest message")))
        up(300)
        assertTrue(shown(hasContentDescription("Go to the latest message")))
    }

    @Test
    fun `a chart that loads at the end keeps the end in view`() {
        device(phone)
        val first = java.util.concurrent.CountDownLatch(1)
        grafana.query = { first.await(20, java.util.concurrent.TimeUnit.SECONDS); FakeGrafana.TIME_SERIES() }
        save(english.copy(steps = english.steps.take(3) + Step.Text("One\n\nTwo\n\nThree\n\nFour\n\nFive\n\nSix") + tool("show_chart", "{}", chart = spec("Memory by server", "timeseries", "bytes"))))
        show()
        until(hasContentDescription("Copy answer"))
        first.countDown()
        until(hasText("worker-1"))
        settle(1000)
        assertTrue(shown(hasContentDescription("Copy answer")))
        assertTrue(!shown(hasContentDescription("Go to the latest message")))
    }

    @Test
    fun `waiting for the provider after a tool call says so`() {
        device(phone, dark = true)
        show(dark = true)
        until(hasContentDescription("Example Large", substring = true))
        grafana.replies += Reply.calls("list_datasources" to "{}")
        grafana.replies += Reply.error(502, "Busy (429)", 429, 20.0)
        rule.onNode(hasSetTextAction()).performTextInput("Hello")
        click(hasContentDescription("Send"))
        until(hasText("The AI provider is busy.", substring = true))
        shot("retrying-tools")
        click(hasContentDescription("Stop"))
        grafana.replies.clear()
        grafana.replies += Reply { grafana.json("""{"error":"Too many answers","code":"usage_busy","status":429,"retryAfter":20}""").setResponseCode(429) }
        rule.onNode(hasSetTextAction()).performTextInput("And now?")
        click(hasContentDescription("Send"))
        until(hasText("Your other answers are still running. Trying again", substring = true))
        shot("retrying-own")
    }

    @Test
    fun `writing on a phone on its side`() {
        for (language in listOf("", "iw-rIL-ldrtl-")) {
            device("${language}w892dp-h412dp-land-420dpi")
            padding = PaddingValues(top = 28.dp, bottom = 80.dp)
            save(if (language.isEmpty()) english else hebrew)
            AssistantSessions.clear(rule.activity)
            grafana.usage = { grafana.usage(20.0, 17.3) }
            show()
            val field = hasSetTextAction() and hasContentDescription(if (language.isEmpty()) "Message" else "הודעה", substring = true)
            until(field)
            settle(1000)
            rule.onNode(field).performClick()
            rule.onNode(field).performTextInput(if (language.isEmpty()) "And why did the second server not move at all?" else "ולמה השרת השני לא זז?")
            // The keyboard comes up.
            padding = PaddingValues(top = 28.dp, bottom = 240.dp)
            settle(1000)
            rule.onNode(field).assertIsFocused()
            val send = rule.onNode(hasContentDescription(if (language.isEmpty()) "Send" else "שליחה")).fetchSemanticsNode()
            val density = rule.activity.resources.displayMetrics.density
            assertEquals(48f, send.boundsInRoot.height / density, 0.6f)
            assertTrue("${send.boundsInRoot}", send.boundsInRoot.bottom / density <= 412 - 240)
            shot("landscape-keyboard${if (language.isEmpty()) "" else "-hebrew"}")
        }
    }

    private fun series(names: List<String>, points: Int, value: (Int, Int) -> Double?, from: Long = System.currentTimeMillis() - 6 * 3600_000L, step: Long = 6 * 3600_000L / points): ChartData {
        val times = (0 until points).map { from + it * step }
        return ChartData(names.mapIndexed { n, name ->
            Frame(null, "A", listOf(Field("Time", FieldKind.Time, emptyMap(), null, null, times), Field("Value", FieldKind.Number, mapOf("instance" to name), null, null, times.indices.map { value(n, it) })))
        })
    }

    @Test
    fun `charts of every awkward kind`() {
        val servers = listOf("api-1", "api-2", "worker-1")
        val actions = ContentActions(chartData = { s, _ ->
            when (s.datasourceUid) {
                "empty" -> ChartData(emptyList())
                "zeros" -> series(servers, 1, { _, _ -> 0.0 })
                "bars" -> series(servers, 12, { n, i -> 20.0 + n * 12 + (i * 7 + n * 5) % 17 })
                "flat" -> series(listOf("api-1"), 60, { _, i -> 99.52 + (i % 9) * 0.012 })
                "many" -> series((1..300).map { "server-$it" }, 40, { n, i -> n + (i % 7).toDouble() })
                "wide" -> series(listOf("api-1"), 120, { _, i -> if (i < 50) 900.0 else 10.0 + i % 5 }, from = System.currentTimeMillis() - 12 * 3600_000L, step = 6 * 60_000L)
                "signed" -> series(servers, 3, { n, i -> -3.5 * n + i })
                "out" -> throw io.github.yogevm15.grafana.data.UnauthorizedException("Session ended")
                else -> series(servers, 2, { n, _ -> -12.5 * (n - 1) })
            }
        })
        for ((name, dark, hebrew) in listOf(Triple("light", false, false), Triple("dark", true, false), Triple("hebrew", false, true))) {
            device((if (hebrew) "iw-rIL-ldrtl-" else "") + "w412dp-h2100dp-port-420dpi", dark)
            showContent(dark) {
                CompositionLocalProvider(LocalContentActions provides actions) {
                    ChartCard(spec("Requests by hour", "barchart", "short", uid = "bars"))
                    ChartCard(spec("Requests, stacked", "barchart", "short", stacked = true, uid = "bars"))
                    ChartCard(spec("Availability", "timeseries", "percent", uid = "flat"))
                    ChartCard(spec("Older points", "timeseries", null, uid = "wide"))
                    ChartCard(spec("Many servers", "timeseries", null, uid = "many"))
                }
            }
            settle(1500)
            shot("awkward-$name-1")
            device((if (hebrew) "iw-rIL-ldrtl-" else "") + "w412dp-h2100dp-port-420dpi", dark)
            showContent(dark) {
                CompositionLocalProvider(LocalContentActions provides actions) {
                    ChartCard(spec("Nothing", "timeseries", null, uid = "empty"))
                    ChartCard(spec("Zeros", "piechart", null, uid = "zeros"))
                    ChartCard(spec("Change", "stat", "celsius", uid = "signed"))
                    ChartCard(spec("Change", "table", "bytes", uid = "signed"))
                    ChartCard(spec("Shares", "piechart", "short", uid = "many"))
                    ChartCard(spec("Signed out", "timeseries", null, uid = "out"))
                }
            }
            settle(1500)
            shot("awkward-$name-2")
            if (name == "light") {
                assertTrue(shown(hasText("No data for this time range")))
                assertTrue(shown(hasText("Your Grafana session has ended.")))
                assertTrue(!shown(hasText("Try again")))
            }
        }
    }

    @Test
    fun `bars over time are drawn over time`() {
        device(phone)
        val actions = ContentActions(chartData = { _, _ -> series(listOf("api-1", "api-2"), 12, { n, i -> n + i.toDouble() }) })
        showContent { CompositionLocalProvider(LocalContentActions provides actions) { ChartCard(spec("Requests by hour", "barchart", null)) } }
        // The legend that a time axis has; a bar for each series has none.
        until(hasText("Latest"))
        val chart = rule.onNode(hasContentDescription("Requests by hour. 2 series", substring = true)).fetchSemanticsNode().boundsInRoot
        assertTrue("$chart", chart.height > 100)
    }

    @Test
    fun `numbers keep their order in Hebrew`() {
        device("iw-rIL-ldrtl-$phone")
        val actions = ContentActions(chartData = { _, _ -> series(listOf("api-1", "api-2"), 3, { n, _ -> -3.5 * (n + 1) }) })
        showContent {
            CompositionLocalProvider(LocalContentActions provides actions) {
                ChartCard(spec("Change", "table", "percent"))
                ChartCard(spec("Now", "stat", "celsius"))
            }
        }
        until(hasText("-3.5%"))
        fun left(node: SemanticsNode, at: Int): Float {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            return layouts.single().getBoundingBox(at).left
        }
        val cell = rule.onAllNodes(hasText("-3.5%"), useUnmergedTree = true).onFirst().fetchSemanticsNode()
        assertTrue(left(cell, 0) < left(cell, 1))
        assertTrue(left(cell, 3) < left(cell, 4))
        val number = rule.onNode(hasText("-3.5"), useUnmergedTree = true).fetchSemanticsNode()
        val unit = rule.onAllNodes(hasText("°C"), useUnmergedTree = true).onFirst().fetchSemanticsNode()
        assertTrue(left(number, 0) < left(number, 1))
        assertTrue(number.boundsInRoot.left < unit.boundsInRoot.left)
    }

    @Test
    fun `an enlarged chart fits a phone on its side`() {
        device("w892dp-h412dp-land-420dpi")
        val actions = ContentActions(chartData = { _, _ -> series((1..80).map { "server-$it" }, 40, { n, i -> n + (i % 7).toDouble() }) })
        showContent {
            CompositionLocalProvider(LocalContentActions provides actions) {
                io.github.yogevm15.grafana.assistant.ui.chart.ChartDialog(spec("Servers", "timeseries", null), {}, {})
            }
        }
        until(hasText("server-1"))
        shot("chart-dialog-landscape")
        val chart = rule.onNode(hasContentDescription("Servers. 80 series", substring = true)).fetchSemanticsNode().boundsInRoot
        assertTrue("$chart", chart.height / rule.activity.resources.displayMetrics.density < 412 * 0.7f)
        assertTrue(rule.onAllNodes(hasText("Showing 50 of 80"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `selecting text covers the whole answer`() {
        device(phone)
        save(english)
        show()
        until(hasText("api-1", substring = true))
        click(hasContentDescription("Share"))
        click(hasContentDescription("More options") and androidx.compose.ui.test.hasAnyAncestor(hasScrollToIndexAction()))
        click(hasText("Select text"))
        until(hasText("What happened", substring = true) and hasText("See Server health for more.", substring = true))
        shot("select-text")
        device("iw-rIL-ldrtl-$phone", dark = true)
        save(hebrew)
        AssistantSessions.clear(rule.activity)
        show(dark = true)
        until(hasText("api-1", substring = true))
        click(hasContentDescription("אפשרויות נוספות") and androidx.compose.ui.test.hasAnyAncestor(hasScrollToIndexAction()))
        click(hasText("בחירת טקסט"))
        until(hasText("מה קרה", substring = true) and hasText("The panel is called Memory.", substring = true))
        shot("select-text-hebrew")
    }

    @Test
    fun `copied text has no hidden marks`() {
        var copied: androidx.compose.ui.platform.ClipEntry? = null
        val real = object : androidx.compose.ui.platform.Clipboard {
            override val nativeClipboard get() = error("not used")
            override suspend fun getClipEntry() = copied
            override suspend fun setClipEntry(clipEntry: androidx.compose.ui.platform.ClipEntry?) { copied = clipEntry }
        }
        kotlinx.coroutines.runBlocking {
            val clean = io.github.yogevm15.grafana.assistant.ui.CleanClipboard(real)
            clean.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText(null, "\u2066up{a=\"b\"}\u2069 זה \u2066x\u2069")))
            assertEquals("up{a=\"b\"} זה x", copied!!.clipData.getItemAt(0).text.toString())
            clean.setClipEntry(null)
            assertEquals(null, copied)
        }
    }

    @Test
    fun `text fields can ask the clipboard whether there is something to paste`() {
        val manager = rule.activity.getSystemService(android.content.ClipboardManager::class.java)
        val real = object : androidx.compose.ui.platform.AndroidClipboard {
            override val clipboardManager get() = manager
            override suspend fun getClipEntry() = null
            override suspend fun setClipEntry(clipEntry: androidx.compose.ui.platform.ClipEntry?) = Unit
        }
        val clean: androidx.compose.ui.platform.Clipboard = io.github.yogevm15.grafana.assistant.ui.CleanClipboard(real)
        // Anything but Android's own kind ends the app here, as soon as a word in a text field is picked.
        assertEquals(manager, clean.nativeClipboardManager)
    }

    @Test
    fun `the footer wraps on a narrow screen with large text`() {
        for (language in listOf("", "iw-rIL-ldrtl-")) {
            device("${language}w320dp-h640dp-port-320dpi", fontScale = 1.5f)
            val asked = ChatMessage.User("Why?")
            val e = Exchange("Why?", listOf(Step.Text(if (language.isEmpty()) "Because." else "כי ככה.")), usage = english.usage, model = "example/large")
            val versions = listOf(1, 2).map { Version(e, listOf(asked, ChatMessage.Assistant("Because."))) }
            save(e.copy(versions = versions, version = 0))
            AssistantSessions.clear(rule.activity)
            show()
            until(hasContentDescription(if (language.isEmpty()) "Next answer" else "התשובה הבאה"))
            shot("footer-narrow${if (language.isEmpty()) "" else "-hebrew"}")
        }
    }

    @Test
    fun `usage details on a low screen can be scrolled`() {
        device("w640dp-h320dp-land-320dpi")
        save(Exchange("Why?", listOf(Step.Text("Because.")), usage = english.usage, model = "a-provider/a-model-with-a-very-long-name-that-takes-more-than-half-of-the-line"))
        show()
        until(hasContentDescription("Copy answer"))
        click(hasContentDescription("More options") and androidx.compose.ui.test.hasAnyAncestor(hasScrollToIndexAction()))
        click(hasText("Usage"))
        until(hasText("Input tokens"))
        shot("usage-low")
        assertTrue(shown(SemanticsMatcher("scrolls") { n -> n.config.getOrElseNullable(SemanticsProperties.VerticalScrollAxisRange) { null }?.let { it.maxValue() > 0 && !n.config.contains(SemanticsActions.ScrollToIndex) } == true }))
    }

    @Test
    fun `typed text in dialogs survives a restart of the screen`() {
        device(phone)
        val tester = StateRestorationTester(rule)
        val rules = listOf(io.github.yogevm15.grafana.assistant.engine.Rule("1", "Use Celsius"))
        tester.setContent { Theme(false) { io.github.yogevm15.grafana.assistant.ui.Settings(null, rules, emptyList(), {}) } }
        settle()
        click(hasText("Use Celsius"))
        rule.onNode(hasSetTextAction()).performTextReplacement("Use Kelvin")
        settle()
        tester.emulateSavedInstanceStateRestore()
        settle()
        until(hasText("Use Kelvin"))
        assertTrue(shown(hasText("Edit rule")))
    }

    @Test
    fun `renaming survives a restart of the screen`() {
        device(phone)
        val tester = StateRestorationTester(rule)
        val chats = listOf(ConversationSummary("a", "First", System.currentTimeMillis()))
        tester.setContent { Theme(false) { io.github.yogevm15.grafana.assistant.ui.History(chats, "a", null, io.github.yogevm15.grafana.assistant.ui.HistoryActions()) } }
        settle()
        click(hasContentDescription("Options for First"))
        click(hasText("Rename"))
        rule.onNode(hasText("First") and hasSetTextAction()).performTextReplacement("Second")
        settle()
        tester.emulateSavedInstanceStateRestore()
        settle()
        until(hasText("Second"))
    }

    @Test
    fun `nothing can be edited without a message field`() {
        device(phone)
        save(english)
        show()
        until(hasContentDescription("Example Large", substring = true))
        list[0].performScrollToIndex(0)
        until(hasContentDescription("Edit message"))
        AssistantSessions.clear(rule.activity)
        grafana.signedOut = true
        device(phone)
        show()
        until(hasText("Sign in"))
        list[0].performScrollToIndex(0)
        settle()
        assertTrue(!shown(hasContentDescription("Edit message")))
    }

    @Test
    fun `a summary being made is shown`() {
        for (language in listOf("", "iw-rIL-ldrtl-")) {
            device(language + phone, dark = language.isNotEmpty())
            save(english, english)
            AssistantSessions.clear(rule.activity)
            show(dark = language.isNotEmpty())
            grafana.replies.clear()
            grafana.replies += Reply.late(20_000, Reply.text("Summary"))
            click(hasContentDescription(if (language.isEmpty()) "Context" else "הקשר", substring = true))
            click(hasText(if (language.isEmpty()) "Summarize now" else "סיכום עכשיו"))
            until(hasText(if (language.isEmpty()) "Summarizing older messages" else "מסכם הודעות ישנות"))
            settle(1500)
            shot("compacting${if (language.isEmpty()) "" else "-hebrew"}")
        }
    }

    @Test
    fun `opened steps belong to their conversation`() {
        device("w1280dp-h800dp-land-240dpi")
        save(english, id = "second", title = "Second chat", active = false)
        save(english)
        show()
        until(hasText("api-1", substring = true))
        list[1].performScrollToIndex(0)
        click(hasText("3 steps"))
        until(hasText("Queried metrics"))
        click(hasText("Second chat"))
        settle(1000)
        list[1].performScrollToIndex(0)
        until(hasText("3 steps"))
        assertTrue(!shown(hasText("Queried metrics")))
    }

    @Test
    fun `refusals are said in the user's language`() {
        device("iw-rIL-ldrtl-$phone")
        fun failed(kind: FailureKind) = Exchange("שאלה", listOf(Step.Text("תחילת תשובה")), Failure(kind, "The server's own words"))
        save(failed(FailureKind.UsageLimit), failed(FailureKind.OwnAnswers), failed(FailureKind.UnknownCost))
        show()
        until(hasText("המחיר של המודל הזה לא ידוע", substring = true))
        shot("refusals-hebrew")
        assertTrue(!shown(hasText("The server's own words", substring = true)))
    }

    @Test
    fun `continue is said in the language of the question`() {
        fun of(user: String, answer: String = "") = continueText(Exchange(user, listOf(Step.Text(answer))))
        assertEquals("Continue", of("Summarize the dashboard שרתים please", "It has memory and CPU panels."))
        assertEquals("Continue", of("What changed?", "הפאנל Memory השתנה"))
        assertEquals("המשך", of("למה api-1 קפץ?"))
        assertEquals("تابع", of("ما الذي تغير؟"))
        assertEquals("המשך", of("123", "הכול תקין"))
        assertEquals("Continue", of("?"))
    }

    @Test
    fun `signing out takes the notification away`() {
        device(phone)
        shadowOf(rule.activity.application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        save(english)
        show()
        val manager = shadowOf(rule.activity.getSystemService(android.app.NotificationManager::class.java))
        io.github.yogevm15.grafana.assistant.background.AnswerNotifications.showFinished(
            rule.activity, io.github.yogevm15.grafana.assistant.state.AssistantEvent.Finished("main", "A private title", english),
        )
        assertEquals(1, manager.size())
        AssistantSessions.clear(rule.activity)
        assertEquals(0, manager.size())
    }

    @Test
    fun `models and rules that are listed twice`() {
        device(phone)
        fun model(id: String, recommended: Boolean) = """{"id":"$id","label":"Label $id","contextLength":128000,"defaultContext":128000,"recommended":$recommended}"""
        val text = """{"id":"o1","text":"Times are in UTC.","enabled":true}"""
        grafana.config = {
            grafana.json(
                """{"configured":true,"models":[${model("a", true)},${model("a", true)}],"defaultModel":"a","efforts":[],"defaultEffort":"",
                "orgRules":[$text,$text],"isAdmin":true}""",
            )
        }
        grafana.models = { grafana.json("""{"models":[${model("a", true)},${model("b", false)},${model("b", false)}]}""") }
        grafana.storage["rules"] = "[$text,$text]"
        show()
        click(hasContentDescription("Model and mode", substring = true))
        click(hasText("Label a"))
        until(hasText("Label b"))
        device(phone, dark = true)
        AssistantSessions.clear(rule.activity)
        show()
        click(hasContentDescription("More options"))
        click(hasText("Settings"))
        until(hasText("Times are in UTC."))
    }

    @Test
    fun `the wait for another try ends when it is sent`() {
        device(phone)
        show()
        until(hasContentDescription("Example Large", substring = true))
        grafana.replies += Reply.error(502, "Busy (429)", 429, 3.0)
        grafana.replies += Reply.late(20_000, Reply.text("Here"))
        rule.onNode(hasSetTextAction()).performTextInput("Hello")
        click(hasContentDescription("Send"))
        until(hasText("Trying again", substring = true))
        val end = System.nanoTime() + 10_000_000_000
        while (grafana.completions.size < 2 && System.nanoTime() < end) settle(100)
        assertEquals(2, grafana.completions.size)
        repeat(8) { Thread.sleep(100); settle(200) }
        assertTrue("still says it will try", !shown(hasText("Trying again", substring = true)))
        assertTrue(shown(hasText("Thinking", substring = true)))
    }

    @Test
    fun `a full phone says so once`() {
        device(phone)
        repeat(6) { grafana.replies += Reply.calls("list_datasources" to """{"n":$it}""") }
        grafana.replies += Reply.text("All done now")
        show()
        // Nothing can be written there any more.
        val dir = ConversationStore.folder(rule.activity.noBackupFilesDir, grafana.url.toString(), TEST_USER.orgId, TEST_USER.login)
        dir.deleteRecursively()
        dir.parentFile!!.mkdirs()
        dir.writeText("full")
        until(hasSetTextAction())
        rule.onNode(hasSetTextAction()).performTextInput("Look around")
        click(hasContentDescription("Send"))
        until(hasText("All done now"))
        val full = hasText("Couldn't save the chat. The phone may be full.")
        until(full)
        settle(12_000)
        assertTrue("still said", !shown(full))
    }

    @Test
    fun `odd Markdown`() {
        device(phone)
        val odd = """
            |1. First step
            |   - nested bullet with a **bold** word
            |     1. deeper `code`
            |        - deepest
            |2. Second step
            |
            |   ```sql
            |   SELECT host, avg(value) FROM metrics WHERE __timeFilter(time) GROUP BY host ORDER BY 2 DESC
            |   ```
            |3. שלב שלישי עם `rate(http_requests_total[5m])` ו-https://example.org/a_(b)
            |
            || Host | CPU | Memory | Disk | Network in | Network out | Region |
            || :-- | --: | :-: | --- | --- | --- | --- |
            || api-1.internal.example.com | 93.2% | 12 GiB | `/dev/nvme0n1p1` | 12 MB/s | 9 MB/s | eu-west-1 |
            || שרת ראשי | 3% | | | | | |
            |
            |##### Small heading with `code` and a [link](/d/abc)
            |
            |A line with a hard break  
            |and the next. ~~Gone~~ <br> *it* __bold__ snake_case_name 2 * 3 * 4
            |
            |> quoted
            |> - with list
            |
            |```
            |unclosed | code
        """.trimMargin()
        save(Exchange("Odd?", listOf(Step.Text(odd))))
        show()
        settle(800)
        list[0].performScrollToIndex(0)
        shot("odd-1")
        list[0].performScrollToIndex(5)
        shot("odd-2")
        device("w320dp-h640dp-port-420dpi", fontScale = 1.8f)
        AssistantSessions.clear(rule.activity)
        show()
        settle(800)
        list[0].performScrollToIndex(0)
        shot("odd-3", targets = false)
        list[0].performScrollToIndex(3)
        shot("odd-4", targets = false)
    }

    @Test
    fun `a very long chat`() {
        device(phone)
        save(*Array(1000) { english.copy(user = "Question $it", steps = english.steps.map { s -> if (s is Step.Text) s.copy(text = s.text + it) else s }) })
        show()
        until(hasText("What happened"))
        shot("long-chat")
    }

    @Test
    fun `a long result on one line`() {
        device(phone, fontScale = 2f)
        // JSON that was cut off isn't JSON any more, so nothing breaks it into lines.
        val line = """{"dashboard":{"panels":[""" + """{"id":1,"title":"Memory"},""".repeat(800)
        showContent { StepDetailsContent(tool("get_current", "{}", line)) }
        shot("long-line")
    }

    @Test
    fun `a long line of code`() {
        device(phone)
        save(Exchange("Code?", listOf(Step.Text("```json\n{" + "\"some_key\": 12345, ".repeat(2500) + "}\n```"))))
        show()
        until(hasText("some_key", substring = true))
        shot("long-code")
    }
}
