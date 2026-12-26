package io.github.yogevm15.grafana.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseIndexTest {
    private fun dashboard(uid: String, title: String, folder: String? = null, tags: List<String> = emptyList(), starred: Boolean = false) =
        DashboardSummary(uid, title, "/d/$uid", folder, null, tags, starred)

    private val index = BrowseIndex(
        Library(
            dashboards = listOf(
                dashboard("1", "Web servers", "ops", listOf("linux")),
                dashboard("2", "PostgreSQL overview", "db", listOf("sql", "linux")),
                dashboard("3", "Café orders", starred = true),
                dashboard("4", "Overview of web", "ops"),
                dashboard("5", "מכירות", "gone"),
                dashboard("6", "web"),
            ),
            folders = listOf(
                GrafanaFolder("ops", "Operations"),
                GrafanaFolder("db", "Databases", "ops"),
                GrafanaFolder("empty", "Archive"),
            ),
        ),
    )

    private fun uids(filter: BrowseFilter, recents: List<RecentDashboard> = emptyList()) =
        index.browse(filter, recents).dashboards.map { it.uid }

    @Test
    fun `lists one level at a time`() {
        val top = index.browse(BrowseFilter())
        assertEquals(listOf("Archive" to 0, "Operations" to 3), top.folders.map { it.folder.title to it.dashboardCount })
        assertEquals("a dashboard in an unknown folder is still listed", setOf("3", "5", "6"), top.dashboards.map { it.uid }.toSet())
        val ops = index.browse(BrowseFilter(folderUid = "ops"))
        assertEquals(listOf("Databases"), ops.folders.map { it.folder.title })
        assertEquals(listOf("4", "1"), ops.dashboards.map { it.uid })
        assertEquals("Operations / Databases", index.folderPath("db"))
    }

    @Test
    fun `finds words in any order, in titles, folders and tags`() {
        assertEquals(listOf("6", "1", "4"), uids(BrowseFilter("web")))
        assertEquals(listOf("4"), uids(BrowseFilter("web over")))
        assertEquals(listOf("2"), uids(BrowseFilter("databases postgres")))
        assertEquals(listOf("2"), uids(BrowseFilter("sql")))
        assertEquals("accents don't matter", listOf("3"), uids(BrowseFilter("cafe")))
        assertEquals(listOf("5"), uids(BrowseFilter("מכיר")))
        assertEquals(listOf("Databases"), index.browse(BrowseFilter("datab")).folders.map { it.folder.title })
    }

    @Test
    fun `searches below the open folder`() {
        assertEquals(listOf("1", "2").toSet(), uids(BrowseFilter(tags = setOf("linux"), folderUid = "ops")).toSet())
        assertEquals(listOf("2"), uids(BrowseFilter("overview", folderUid = "db")))
        assertEquals(listOf("3"), uids(BrowseFilter(starredOnly = true)))
    }

    @Test
    fun `sorts by when dashboards were opened`() {
        val recents = listOf(RecentDashboard("6", "web", null, 20), RecentDashboard("3", "Café orders", null, 10))
        assertEquals(listOf("6", "3", "5"), uids(BrowseFilter(sort = BrowseSort.RECENT), recents))
    }

    @Test
    fun `survives folders that contain each other`() {
        val loop = BrowseIndex(Library(emptyList(), listOf(GrafanaFolder("a", "A", "b"), GrafanaFolder("b", "B", "a"))))
        assertTrue(loop.trail("a").size == 2)
        assertEquals(1, loop.browse(BrowseFilter(folderUid = "a")).folders.size)
    }
}
