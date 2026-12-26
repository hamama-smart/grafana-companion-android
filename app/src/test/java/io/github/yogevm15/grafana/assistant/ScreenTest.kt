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
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.assistant.data.*
import io.github.yogevm15.grafana.assistant.engine.*
import io.github.yogevm15.grafana.assistant.ui.ContentActions
import io.github.yogevm15.grafana.assistant.ui.LocalContentActions
import io.github.yogevm15.grafana.assistant.ui.StepDetailsContent
import io.github.yogevm15.grafana.assistant.ui.UsageDetails
import io.github.yogevm15.grafana.assistant.ui.chart.ChartCard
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
    @get:JUnitRule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val grafana = FakeGrafana()
    private val opened = mutableListOf<String>()
    private var signedOut = 0
    private var web = 0

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        rule.mainClock.autoAdvance = false
        AssistantSessions.clear()
    }

    @After
    fun tearDown() {
        AssistantSessions.clear()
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
        if (dark) darkColorScheme() else lightColorScheme(), content = content,
    )

    private fun show(dark: Boolean = false, launch: AssistantLaunch? = null) {
        val session = grafana.session()
        rule.setContent {
            Theme(dark) {
                AssistantScreen(session, launch, {}, { opened += it }, { web++ }, { signedOut++ }, PaddingValues(top = 28.dp, bottom = 20.dp))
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
        AssistantSessions.clear()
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
}
