package io.github.yogevm15.grafana.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private val session = CachedSession(
        serverUrl = "https://grafana.example.com/",
        user = GrafanaUser(1, 2, "sam", "Sam", "sam@example.com", "Editor", true, "Lab"),
        version = "13.4.0",
        library = Library(
            listOf(DashboardSummary("a", "Web", "/d/a", "ops", "Ops", listOf("x", "y"), true)),
            listOf(GrafanaFolder("ops", "Ops"), GrafanaFolder("db", "DB", "ops")),
        ),
        recents = listOf(RecentDashboard("a", "Web", null, 5)),
        assistant = AssistantStatus.Available(true, "m", 3),
    )

    @Test
    fun `keeps everything`() = runBlocking {
        val cache = SessionCache(folder.root)
        assertNull(cache.read())
        cache.write { session }
        assertEquals(session, SessionCache(folder.root).read())
        val empty = session.copy(library = null, recents = emptyList(), assistant = AssistantStatus.NotInstalled)
        cache.write { empty }
        assertEquals(empty, cache.read())
        cache.clear()
        assertNull(cache.read())
    }

    @Test
    fun `ignores a damaged file`() = runBlocking {
        folder.newFile("session.json").writeText("{\"server\":")
        assertNull(SessionCache(folder.root).read())
    }

    @Test
    fun `writes nothing for a user who has left`() = runBlocking {
        val cache = SessionCache(folder.root)
        cache.write { null }
        assertNull(cache.read())
    }
}
