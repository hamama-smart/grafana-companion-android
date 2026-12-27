package io.github.yogevm15.grafana.assistant.data

import io.github.yogevm15.grafana.assistant.engine.Step
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.long
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.toJsonArray
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

const val MAX_CONVERSATIONS = 200

/**
 * Conversations on this phone, one file each plus a list of their titles, in a
 * folder per server, organization and user. The parent folder is one Android
 * leaves out of backups. Used from one thread at a time.
 */
class ConversationStore(private val dir: File) {
    private val index = File(dir, "index.json")
    private val settings = File(dir, "settings.json")
    private var texts: MutableMap<String, String>? = null

    /** Newest first. */
    fun list(): List<ConversationSummary> {
        val listed = read(index)?.let { text ->
            try { JSONArray(text) } catch (_: JSONException) { null }
        }?.objects()?.mapNotNull { o -> o.str("id")?.let { ConversationSummary(it, o.str("title").orEmpty(), o.long("updatedAt") ?: 0) } }
        val files = ids()
        if (listed != null && listed.mapTo(HashSet()) { it.id } == files) return listed.sortedByDescending { it.updatedAt }
        // The list is missing or out of step with the files (the app was killed between two writes).
        return files.mapNotNull(::load).map { it.summary() }.sortedByDescending { it.updatedAt }.also(::writeIndex)
    }

    /** Null when there is none, or when its file is damaged: that is put aside, so the list goes on without it. */
    fun load(id: String): Conversation? {
        val text = read(file(id)) ?: return null
        return parseObject(text)?.let(::conversationFrom).also { if (it == null) file(id).renameTo(File(dir, "damaged-$id.json")) }
    }

    /** Saves the conversation, drops the oldest beyond [MAX_CONVERSATIONS] and returns the list. */
    fun save(c: Conversation): List<ConversationSummary> {
        if (c.exchanges.isEmpty()) return list()
        val before = list()
        write(file(c.id), c.toJson().toString())
        texts?.put(c.id, searchText(c))
        val all = (before.filter { it.id != c.id } + c.summary()).sortedByDescending { it.updatedAt }
        all.drop(MAX_CONVERSATIONS).filter { it.id != c.id }.forEach { file(it.id).delete() }
        return all.filterIndexed { i, s -> i < MAX_CONVERSATIONS || s.id == c.id }.also(::writeIndex)
    }

    fun delete(id: String): List<ConversationSummary> {
        val left = list().filter { it.id != id }
        file(id).delete()
        texts?.remove(id)
        writeIndex(left)
        return left
    }

    /** The conversations whose title or text has every word of [query]. */
    fun search(query: String): List<ConversationSummary> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val all = list()
        if (words.isEmpty()) return all
        val cache = texts ?: HashMap<String, String>().also { texts = it }
        return all.filter { s ->
            val text = cache.getOrPut(s.id) { load(s.id)?.let(::searchText).orEmpty() }
            words.all { it in text }
        }
    }

    /** Small values of this user on this phone: the open conversation, the draft, the last known rules. */
    fun settings(): JSONObject = read(settings)?.let(::parseObject) ?: JSONObject()

    fun setSetting(key: String, value: Any?) = setSettings(mapOf(key to value))

    fun setSettings(values: Map<String, Any?>) {
        val all = settings()
        values.forEach { (key, value) -> all.put(key, value ?: JSONObject.NULL) }
        write(settings, all.toString())
    }

    private fun ids(): Set<String> =
        dir.listFiles().orEmpty().filter { it.name.startsWith(PREFIX) && it.name.endsWith(".json") }
            .mapTo(HashSet()) { it.name.removePrefix(PREFIX).removeSuffix(".json") }

    private fun file(id: String) = File(dir, PREFIX + id.filter { it.isLetterOrDigit() || it == '-' } + ".json")

    /** The list can always be made from the files again, so failing to write it isn't an error. */
    private fun writeIndex(list: List<ConversationSummary>) {
        try {
            write(index, list.toJsonArray { JSONObject().put("id", it.id).put("title", it.title).put("updatedAt", it.updatedAt) }.toString())
        } catch (_: IOException) {
            index.delete()
        }
    }

    private fun read(file: File): String? = try {
        if (file.exists()) file.readText() else null
    } catch (_: IOException) {
        null
    }

    /** Replaces the file in one step, so a crash leaves the old or the new one. */
    private fun write(file: File, text: String) {
        dir.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(file)) throw IOException("${file.name} can't be replaced.")
        } finally {
            tmp.delete()
        }
    }

    companion object {
        private const val PREFIX = "c-"
        private const val FOLDER = "assistant"

        /** Deletes what is kept of every user on every server. */
        fun deleteAll(root: File) = File(root, FOLDER).deleteRecursively()

        fun Conversation.summary() = ConversationSummary(id, title, updatedAt)

        private fun searchText(c: Conversation): String =
            (listOf(c.title) + c.exchanges.flatMap { e -> listOf(e.user) + e.steps.filterIsInstance<Step.Text>().map { it.text } })
                .joinToString("\n").lowercase()

        /** The folder for one user on one server; its name says nothing about either. */
        fun folder(root: File, baseUrl: String, orgId: Long, login: String): File {
            val hash = MessageDigest.getInstance("SHA-256").digest("$baseUrl\n$orgId\n$login".toByteArray())
            return File(root, "$FOLDER/" + hash.take(12).joinToString("") { "%02x".format(it) })
        }
    }
}
