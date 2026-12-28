package io.github.yogevm15.grafana.assistant.net

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.UnauthorizedException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONException
import org.json.JSONObject
import java.time.DateTimeException
import java.time.ZoneId

data class Datasource(val uid: String, val type: String, val name: String, val isDefault: Boolean)

/** What Grafana tells every signed-in user about itself and them. */
data class GrafanaInfo(
    /** The Kubernetes-style namespace of the organization, e.g. "default". */
    val namespace: String,
    val userUid: String,
    /** The user's time zone in Grafana, or the phone's when they follow the browser. */
    val zone: ZoneId,
    val datasources: List<Datasource>,
    val apps: Set<String>,
    /** Panels can be rendered to images. */
    val rendererAvailable: Boolean,
    /** Where the server thinks it is. Its admin may never have set that. */
    val ownUrl: String = "",
) {
    fun typeOf(uid: String): String? = datasources.firstOrNull { it.uid == uid }?.type

    companion object {
        /** Reads the settings the web app boots from: they need no permission, unlike the data source API. */
        suspend fun load(session: GrafanaSession): GrafanaInfo = coroutineScope {
            val settings = async { json(session.getOrThrow("api/frontend/settings")) }
            val user = async { json(session.getOrThrow("api/user")) }
            val timezone = async { timezone(session) }
            val s = settings.await()
            val u = user.await()
            val orgId = u.optLong("orgId", session.user.orgId)
            val list = s.obj("datasources")?.let { all ->
                all.keys().asSequence().mapNotNull { name ->
                    val d = all.obj(name) ?: return@mapNotNull null
                    val uid = d.str("uid")?.ifEmpty { null } ?: return@mapNotNull null
                    if (d.obj("meta")?.optBoolean("builtIn") == true) return@mapNotNull null
                    Datasource(uid, d.str("type").orEmpty(), d.str("name") ?: name, d.optBoolean("isDefault"))
                }.toList()
            }.orEmpty()
            GrafanaInfo(
                namespace = s.str("namespace")?.ifEmpty { null } ?: if (orgId <= 1) "default" else "org-$orgId",
                userUid = u.str("uid")?.ifEmpty { null } ?: u.optLong("id", session.user.id).toString(),
                zone = zoneOf(timezone.await()),
                datasources = list,
                apps = s.obj("apps")?.keys()?.asSequence()?.toSet().orEmpty(),
                rendererAvailable = s.optBoolean("rendererAvailable"),
                ownUrl = s.str("appUrl").orEmpty(),
            )
        }

        /** The user's own choice, else the default of their team, organization or server. */
        private suspend fun timezone(session: GrafanaSession): String? =
            ownPreferences(session)?.str("timezone")?.ifEmpty { null } ?: preferences(session)?.str("timezone")

        internal suspend fun ownPreferences(session: GrafanaSession): JSONObject? = session.get("api/user/preferences").takeIf { it.ok }?.let { parseObject(it.body) }

        /** Only what the web app starts from has the defaults applied. */
        internal suspend fun preferences(session: GrafanaSession): JSONObject? {
            val start = session.get("bootdata")
            if (start.ok) return parseObject(start.body)?.obj("user")
            // Before Grafana 12.2 it was only written into the page.
            val page = try {
                session.get("")
            } catch (_: UnauthorizedException) {
                // A proxy may send this address elsewhere.
                return null
            }
            return USER_IN_PAGE.find(page.body)?.let { parseObject(it.groupValues[1]) }
        }

        private val USER_IN_PAGE = Regex("""\buser: (\{.*\}),?\s*\n""")

        private fun json(body: String): JSONObject = parseObject(body) ?: throw JSONException("Grafana's answer could not be read.")

        private fun zoneOf(name: String?): ZoneId = try {
            if (name.isNullOrEmpty() || name == "browser") ZoneId.systemDefault() else ZoneId.of(if (name == "utc") "UTC" else name)
        } catch (_: DateTimeException) {
            ZoneId.systemDefault()
        }
    }
}

/**
 * The user's rules and preferences in Grafana's user storage, the same record
 * the web version reads and writes (@grafana/runtime's UserStorage).
 */
class UserStorage(
    private val session: () -> GrafanaSession,
    private val service: String = PLUGIN_ID,
) {
    private fun base(info: GrafanaInfo) = "apis/userstorage.grafana.app/v0alpha1/namespaces/${info.namespace}/user-storage"
    private fun name(info: GrafanaInfo) = "$service:${info.userUid}"

    /** The stored values, or null when the user has none yet. */
    suspend fun read(info: GrafanaInfo): Map<String, String>? {
        val res = session().get("${base(info)}/${name(info)}")
        if (res.code == 404) return null
        if (!res.ok) throw HttpStatusException(res.code, res.message ?: "Grafana answered ${res.code}.")
        // Anything else, such as a proxy's sign-in page, doesn't say what is stored.
        val spec = parseObject(res.body)?.obj("spec") ?: throw JSONException("The user storage could not be read.")
        val data = spec.obj("data") ?: return emptyMap()
        return data.keys().asSequence().mapNotNull { k -> data.str(k)?.let { k to it } }.toMap()
    }

    /** Stores one value and leaves the others as they are. */
    suspend fun write(info: GrafanaInfo, key: String, value: String) {
        val s = session()
        val spec = JSONObject().put("data", JSONObject().put(key, value))
        val patch = s.request("${base(info)}/${name(info)}")
            .patch(JSONObject().put("spec", spec).toBody("application/merge-patch+json"))
            .build()
        var res = s.fetch(patch)
        if (res.code == 404) {
            val metadata = JSONObject().put("name", name(info))
                .put("labels", JSONObject().put("user", info.userUid).put("service", service))
            res = s.fetch(
                s.request(base(info)).post(JSONObject().put("metadata", metadata).put("spec", spec).toBody()).build(),
            )
            // The web version created it in the meantime.
            if (res.code == 409) res = s.fetch(patch)
        }
        if (!res.ok) throw HttpStatusException(res.code, res.message ?: "Grafana answered ${res.code}.")
    }
}
