package io.github.yogevm15.grafana.data

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What the app last knew about the signed-in user's Grafana, so it opens at once and works offline. */
data class CachedSession(
    val serverUrl: String,
    val user: GrafanaUser,
    val version: String,
    val library: Library?,
    val recents: List<RecentDashboard>,
    val assistant: AssistantStatus,
)

class SessionCache(directory: File) {
    private val file = AtomicFile(File(directory, "session.json"))
    private val lock = Mutex()

    suspend fun read(): CachedSession? = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                parse(JSONObject(file.readFully().decodeToString()))
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Saves what [snapshot] gives when its turn comes, so that a slow write can't bring back something older. */
    suspend fun write(snapshot: () -> CachedSession?) = withContext(Dispatchers.IO) {
        lock.withLock {
            val session = snapshot() ?: return@withLock
            val bytes = toJson(session).toString().encodeToByteArray()
            var out: java.io.FileOutputStream? = null
            try {
                out = file.startWrite()
                out.write(bytes)
                file.finishWrite(out)
            } catch (_: IOException) {
                // Out of space: the app works without the cache.
                file.failWrite(out)
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) { lock.withLock { file.delete() } }

    private fun toJson(s: CachedSession) = JSONObject()
        .put("server", s.serverUrl)
        .put("version", s.version)
        .put(
            "user",
            JSONObject().put("id", s.user.id).put("orgId", s.user.orgId).put("login", s.user.login).put("name", s.user.name)
                .put("email", s.user.email).put("role", s.user.role).put("admin", s.user.isGrafanaAdmin).put("org", s.user.orgName),
        )
        .put(
            "dashboards",
            s.library?.dashboards?.let { list ->
                JSONArray(list.map { d ->
                    JSONObject().put("uid", d.uid).put("title", d.title).put("url", d.url).put("folderUid", d.folderUid)
                        .put("folderTitle", d.folderTitle).put("tags", JSONArray(d.tags)).put("isStarred", d.isStarred)
                })
            },
        )
        .put(
            "folders",
            s.library?.folders?.let { list ->
                JSONArray(list.map { JSONObject().put("uid", it.uid).put("title", it.title).put("folderUid", it.parentUid) })
            },
        )
        .put(
            "recents",
            JSONArray(s.recents.map {
                JSONObject().put("uid", it.uid).put("title", it.title).put("folder", it.folderTitle).put("at", it.openedAt)
            }),
        )
        .put(
            "assistant",
            when (val a = s.assistant) {
                is AssistantStatus.Available -> JSONObject().put("configured", a.configured).put("model", a.defaultModel).put("models", a.modelCount)
                AssistantStatus.NotInstalled -> JSONObject().put("missing", true)
                else -> null
            },
        )

    private fun parse(json: JSONObject): CachedSession {
        val u = json.getJSONObject("user")
        return CachedSession(
            serverUrl = json.getString("server"),
            version = json.optString("version"),
            user = GrafanaUser(
                id = u.optLong("id"), orgId = u.optLong("orgId"), login = u.optString("login"), name = u.optString("name"),
                email = u.optString("email"), role = u.optString("role"), isGrafanaAdmin = u.optBoolean("admin"), orgName = u.optString("org"),
            ),
            library = json.optJSONArray("dashboards")?.let { dashboards ->
                Library(
                    dashboards.objects().mapNotNull(GrafanaApiClient::parseDashboard),
                    json.optJSONArray("folders")?.objects().orEmpty().mapNotNull(GrafanaApiClient::parseFolder),
                )
            },
            recents = json.optJSONArray("recents")?.objects().orEmpty().map {
                RecentDashboard(it.getString("uid"), it.optString("title"), it.optString("folder").ifBlank { null }, it.optLong("at"))
            },
            assistant = json.optJSONObject("assistant")?.let {
                if (it.optBoolean("missing")) AssistantStatus.NotInstalled
                else AssistantStatus.Available(it.optBoolean("configured"), it.optString("model"), it.optInt("models"))
            } ?: AssistantStatus.Unknown,
        )
    }
}
