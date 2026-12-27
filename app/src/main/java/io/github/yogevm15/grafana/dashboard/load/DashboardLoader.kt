package io.github.yogevm15.grafana.dashboard.load

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.net.HttpStatusException
import io.github.yogevm15.grafana.dashboard.model.Dashboard
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.net.GrafanaRest
import io.github.yogevm15.grafana.data.GrafanaApiException
import io.github.yogevm15.grafana.data.UnauthorizedException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** The dashboard is saved in a way this app can't read. */
class UnreadableDashboard(message: String) : Exception(message)

class DashboardLoader(private val rest: GrafanaRest) {
    private val server = "${rest.session.baseUrl} ${rest.orgId}"

    /** Loads a dashboard from the newest API the server has. */
    suspend fun load(uid: String): Dashboard {
        if (server !in classicServers) {
            try {
                newApi("v2", uid)?.let { return it }
            } catch (e: UnauthorizedException) {
                throw e
            } catch (e: HttpStatusException) {
                // A server without this API also says "not found", but not about the dashboard. For all other
                // refusals the older API has the last word: it's the one that works everywhere.
                if (e.code in listOf(400, 404, 406) && DASHBOARDS !in e.message.orEmpty()) classicServers += server
                else if (e.code in listOf(403, 404) && findNamespace()) return load(uid)
            } catch (_: GrafanaApiException) {
                // Old servers answer addresses they don't know with their web page.
                classicServers += server
            }
        }
        return classicApi(uid)
    }

    /** Hosted servers have a namespace of their own, which only the settings of the web page tell. Whether there's a new one to try. */
    private suspend fun findNamespace(): Boolean {
        if (server in namespaces) return false
        val found = orNull { rest.getObject("api/frontend/settings").text("namespace") } ?: rest.namespace
        namespaces[server] = found
        return found != rest.namespace
    }

    private suspend fun classicApi(uid: String): Dashboard {
        val answer = try {
            rest.getObject("api/dashboards/uid/${encoded(uid)}")
        } catch (e: HttpStatusException) {
            // Grafana 12 doesn't translate dashboards with tabs and such, which were saved in the first versions of the new API.
            if (e.code != 406) throw e
            return firstVersions(uid) ?: throw UnreadableDashboard(e.message.orEmpty())
        }
        val meta = answer.obj("meta") ?: JSONObject()
        if (meta.text("apiVersion").orEmpty().substringAfter('/').startsWith("v2")) firstVersions(uid)?.let { return it }
        val dashboard = answer.obj("dashboard") ?: throw UnreadableDashboard("No dashboard in the answer")
        val library = library(withContext(Dispatchers.Default) { libraryPanels(dashboard) })
        return parsed { parseClassic(uid, dashboard, library, meta.text("folderUid"), meta.optBoolean("canEdit")) }
    }

    private suspend fun firstVersions(uid: String): Dashboard? = listOf("v2beta1", "v2alpha1").firstNotNullOfOrNull { version -> orNull { newApi(version, uid) } }

    /** Null when Grafana refuses or says something odd. */
    private suspend fun <T> orNull(ask: suspend () -> T?): T? = try {
        ask()
    } catch (e: UnauthorizedException) {
        throw e
    } catch (_: HttpStatusException) {
        null
    } catch (_: GrafanaApiException) {
        null
    }

    /** Null when the server failed to translate the dashboard to this [version]. */
    private suspend fun newApi(version: String, uid: String): Dashboard? {
        // "dto" also says what the user may do with it.
        val answer = rest.getObject("apis/dashboard.grafana.app/$version/namespaces/${namespaces[server] ?: rest.namespace}/dashboards/${encoded(uid)}/dto")
        if (answer.obj("status")?.obj("conversion")?.optBoolean("failed") == true) return null
        val spec = answer.obj("spec")?.takeIf { it.obj("elements") != null && it.obj("layout") != null } ?: return null
        val elements = spec.child("elements")
        val library = library(elements.keys().asSequence().mapNotNull { elements.obj(it)?.obj("spec")?.obj("libraryPanel")?.text("uid") }.toSet())
        val folder = answer.obj("metadata")?.obj("annotations")?.text("grafana.app/folder")
        return parsed { parseV2(uid, spec, library, folder, answer.obj("access")?.optBoolean("canEdit") == true) }
    }

    /** The models of panels that live in the library, by uid. Without one, the panel says that it can't be shown. */
    private suspend fun library(uids: Set<String>): Map<String, JSONObject> = coroutineScope {
        uids.map { uid ->
            async { orNull { rest.getObject("api/library-elements/${encoded(uid)}").obj("result")?.obj("model")?.let { uid to it } } }
        }.awaitAll().filterNotNull().toMap()
    }

    private suspend fun parsed(parse: () -> Dashboard): Dashboard = withContext(Dispatchers.Default) {
        try {
            parse()
        } catch (e: RuntimeException) {
            throw UnreadableDashboard(e.message ?: e.javaClass.simpleName)
        } catch (e: JSONException) {
            throw UnreadableDashboard(e.message.orEmpty())
        }
    }

    private companion object {
        /** Servers without the new API, by address and organization. An update of one is noticed when the app starts again. */
        val classicServers: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val namespaces: MutableMap<String, String> = ConcurrentHashMap()

        /** What an answer about a missing dashboard has, and one about a missing API doesn't. */
        const val DASHBOARDS = "dashboards.dashboard.grafana.app"
    }
}

/** The uids of library panels that come without what they show. */
private fun libraryPanels(dashboard: JSONObject): Set<String> {
    val panels = (dashboard.arr("panels")?.objects().orEmpty() + dashboard.arr("rows")?.objects().orEmpty())
    return (panels + panels.flatMap { it.arr("panels")?.objects().orEmpty() })
        .filter { !it.has("options") && !it.has("targets") }
        .mapNotNull { panel -> panel.obj("libraryPanel")?.takeIf { it.obj("model") == null }?.text("uid") }.toSet()
}

internal fun encoded(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
