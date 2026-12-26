package io.github.yogevm15.grafana.data

import java.text.Collator
import java.text.Normalizer

enum class BrowseSort { NAME, NAME_REVERSED, RECENT }

data class BrowseFilter(
    val query: String = "",
    val folderUid: String? = null,
    val tags: Set<String> = emptySet(),
    val starredOnly: Boolean = false,
    val sort: BrowseSort = BrowseSort.NAME,
) {
    /** Whether results come from everywhere instead of one folder. */
    val isSearching: Boolean get() = query.isNotBlank() || tags.isNotEmpty() || starredOnly
}

data class BrowseResult(
    val folders: List<FolderEntry>,
    val dashboards: List<DashboardSummary>,
)

data class FolderEntry(val folder: GrafanaFolder, val dashboardCount: Int, val location: String?)

/** Answers what to list in Browse. Built once per library, so typing stays fast with thousands of dashboards. */
class BrowseIndex(val library: Library) {
    private val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
    private val children = library.folders.groupBy { it.parentUid?.takeIf { uid -> library.folder(uid) != null } }
    private val entries = library.dashboards
        .map { Entry(it, normalize(it.title), normalize(folderPath(it.folderUid) ?: it.folderTitle.orEmpty()), it.tags.map(::normalize)) }
        .sortedWith { a, b -> collator.compare(a.dashboard.title, b.dashboard.title) }
    private val byFolder = entries.groupBy { it.dashboard.folderUid?.takeIf { uid -> library.folder(uid) != null } }

    val tags: List<Pair<String, Int>> = library.dashboards.flatMap { it.tags }.groupingBy { it }.eachCount()
        .toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first.lowercase() })

    private class Entry(val dashboard: DashboardSummary, val title: String, val folder: String, val tags: List<String>)

    /** From the top folder down to [uid]. */
    fun trail(uid: String?): List<GrafanaFolder> {
        val trail = ArrayDeque<GrafanaFolder>()
        var current = uid?.let(library::folder)
        while (current != null && current !in trail) {
            trail.addFirst(current)
            current = current.parentUid?.let(library::folder)
        }
        return trail
    }

    fun folderPath(uid: String?): String? = trail(uid).joinToString(" / ") { it.title }.ifEmpty { null }

    fun browse(filter: BrowseFilter, recents: List<RecentDashboard> = emptyList()): BrowseResult {
        val folderUid = filter.folderUid?.takeIf { library.folder(it) != null }
        val words = normalize(filter.query).split(' ').filter { it.isNotEmpty() }
        val inside = if (filter.isSearching) {
            if (folderUid == null) entries else subtree(folderUid).let { uids -> entries.filter { it.dashboard.folderUid in uids } }
        } else {
            byFolder[folderUid].orEmpty()
        }
        val found = inside.filter { entry ->
            (!filter.starredOnly || entry.dashboard.isStarred) &&
                filter.tags.all { it in entry.dashboard.tags } &&
                words.all { word -> word in entry.title || word in entry.folder || entry.tags.any { word in it } }
        }
        val folders = when {
            !filter.isSearching -> children[folderUid].orEmpty()
            words.isEmpty() || filter.starredOnly || filter.tags.isNotEmpty() -> emptyList()
            else -> {
                val scope = folderUid?.let(::subtree)
                library.folders.filter { folder ->
                    (scope == null || (folder.uid in scope && folder.uid != folderUid)) &&
                        normalize(folder.title).let { title -> words.all { it in title } }
                }
            }
        }
        return BrowseResult(
            folders = folders.sortedWith { a, b -> collator.compare(a.title, b.title) }
                .let { if (filter.sort == BrowseSort.NAME_REVERSED) it.reversed() else it }
                .map { FolderEntry(it, countIn(it.uid), if (filter.isSearching) folderPath(it.parentUid) else null) },
            dashboards = sort(found, words, filter.sort, recents).map { it.dashboard },
        )
    }

    private fun sort(found: List<Entry>, words: List<String>, sort: BrowseSort, recents: List<RecentDashboard>) = when (sort) {
        // The best matches first. sortedBy is stable, so equal matches stay in order of name.
        BrowseSort.NAME -> if (words.isEmpty()) found else found.sortedBy { rank(it, words) }
        BrowseSort.NAME_REVERSED -> found.reversed()
        BrowseSort.RECENT -> {
            val opened = recents.associate { it.uid to it.openedAt }
            found.sortedByDescending { opened[it.dashboard.uid] ?: 0L }
        }
    }

    private fun rank(entry: Entry, words: List<String>): Int {
        val query = words.joinToString(" ")
        return when {
            entry.title.startsWith(query) -> 0
            words.all { word -> entry.title.startsWith(word) || " $word" in entry.title } -> 1
            words.all { it in entry.title } -> 2
            else -> 3
        }
    }

    private val subtrees = mutableMapOf<String, Set<String>>()

    private fun subtree(uid: String): Set<String> = subtrees.getOrPut(uid) {
        val seen = mutableSetOf<String>()
        val queue = ArrayDeque(listOf(uid))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (seen.add(next)) children[next]?.forEach { queue += it.uid }
        }
        seen
    }

    private fun countIn(uid: String) = subtree(uid).sumOf { byFolder[it]?.size ?: 0 }

    companion object {
        private val MARKS = Regex("\\p{Mn}+")
        private val SEPARATORS = Regex("[\\s\\-_/.,:]+")

        /** Lower case, without accents or vowel points, with single spaces for separators. */
        internal fun normalize(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase().replace(SEPARATORS, " ").trim()
    }
}
