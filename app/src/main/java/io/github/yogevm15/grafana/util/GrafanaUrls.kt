package io.github.yogevm15.grafana.util

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Addresses of one Grafana server. [base] ends in "/" and includes any sub-path.
 *
 * A "path" here is a page and its query below [base], such as `d/abc/title?from=now-6h`,
 * without a leading slash.
 */
class GrafanaUrls(val base: HttpUrl) {
    val login: String = base.resolve("login").toString()

    /** Scheme, host and port, as WebView's origin rules want it. */
    val origin: String = base.newBuilder().encodedPath("/").build().toString().trimEnd('/')

    /** The host as people know it, with the port and sub-path when there are any. */
    val label: String = base.toString().substringAfter("://").trimEnd('/')

    fun isSameOrigin(url: String): Boolean = url.toHttpUrlOrNull()?.let(::sameOrigin) == true

    private fun sameOrigin(url: HttpUrl) =
        url.scheme == base.scheme && url.host == base.host && url.port == base.port

    /** The path of a page on this server, or null for any other address. */
    fun pathOf(url: String): String? {
        val parsed = url.toHttpUrlOrNull()?.takeIf(::sameOrigin) ?: return null
        val full = parsed.encodedPath
        if (!full.startsWith(base.encodedPath)) {
            return if ("$full/" == base.encodedPath) "" else null
        }
        val query = parsed.encodedQuery?.let { "?$it" }.orEmpty()
        val fragment = parsed.encodedFragment?.let { "#$it" }.orEmpty()
        return full.removePrefix(base.encodedPath) + query + fragment
    }

    /** Resolves a path or a full link, with or without the sub-path. Null when it leads anywhere else. */
    fun resolve(pathOrUrl: String): HttpUrl? {
        val text = pathOrUrl.trim()
        val url = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(text.substringBefore('/').substringBefore('?'))) {
            text.toHttpUrlOrNull()
        } else {
            val subPath = base.encodedPath.trim('/')
            var path = text.trimStart('/')
            if (text.startsWith("/") && subPath.isNotEmpty() && (path == subPath || path.startsWith("$subPath/"))) {
                path = path.removePrefix(subPath).trimStart('/')
            }
            base.resolve("./$path")
        }
        return url?.takeIf { pathOf(it.toString()) != null }
    }

    /** The page [url] names, at the address in use here. Grafana may believe that it lives somewhere else. */
    fun onThisServer(url: String): String? =
        url.toHttpUrlOrNull()?.newBuilder()?.scheme(base.scheme)?.host(base.host)?.port(base.port)?.build()?.toString()
            ?.takeIf { pathOf(it) != null }

    fun isLoginPage(url: String): Boolean {
        val page = pathOf(url)?.substringBefore('?')?.substringBefore('#') ?: return false
        return page == "login" || page.startsWith("login/")
    }

    /** The address to load a page at inside the app. */
    fun pageUrl(path: String, dark: Boolean, kiosk: Boolean, orgId: Long?): String? {
        val url = resolve(path) ?: return null
        return withChrome(url, dark, kiosk).newBuilder()
            .apply { if (orgId != null && orgId > 0 && url.queryParameter("orgId") == null) addQueryParameter("orgId", "$orgId") }
            .build().toString()
    }

    /** The link to share for a page the app draws itself. */
    fun pageLink(path: String, orgId: Long): String {
        val url = resolve(path) ?: base
        if (orgId <= 0 || url.queryParameter("orgId") != null) return url.toString()
        return url.newBuilder().addQueryParameter("orgId", "$orgId").build().toString()
    }

    /** The same page and state with another theme or with Grafana's own menu shown or hidden. */
    fun withChrome(url: String, dark: Boolean, kiosk: Boolean): String? =
        url.toHttpUrlOrNull()?.takeIf(::sameOrigin)?.let { withChrome(it, dark, kiosk).toString() }

    private fun withChrome(url: HttpUrl, dark: Boolean, kiosk: Boolean): HttpUrl = url.newBuilder()
        .removeAppParameters()
        .addQueryParameter("theme", if (dark) "dark" else "light")
        .apply { if (kiosk) addQueryParameter("kiosk", "true") }
        .build()

    /** What to share or open in a browser: the page without what the app added for itself. */
    fun shareUrl(url: String): String =
        url.toHttpUrlOrNull()?.newBuilder()?.removeAppParameters()?.build()?.toString() ?: url

    private fun HttpUrl.Builder.removeAppParameters() = apply {
        removeAllQueryParameters("theme")
        removeAllQueryParameters("kiosk")
    }

    fun isKiosk(url: String): Boolean = url.toHttpUrlOrNull()?.queryParameterNames?.contains("kiosk") == true

    fun dashboardUid(url: String): String? = dashboardUidOfPath(pathOf(url) ?: return null)

    fun assistantChat(dark: Boolean, orgId: Long?): String =
        pageUrl("a/$ASSISTANT_PLUGIN_ID/chat", dark, kiosk = false, orgId = orgId)!!

    companion object {
        const val ASSISTANT_PLUGIN_ID = "grafana-assistant-app"

        /** [serverUrl] as saved, with or without a trailing slash. */
        fun of(serverUrl: String): GrafanaUrls? {
            val url = serverUrl.toHttpUrlOrNull() ?: return null
            return GrafanaUrls(if (url.encodedPath.endsWith("/")) url else url.newBuilder().addPathSegment("").build())
        }

        fun dashboardPath(uid: String): String =
            "https://x/".toHttpUrlOrNull()!!.newBuilder().addPathSegment("d").addPathSegment(uid).build().encodedPath.trimStart('/')

        fun dashboardUidOfPath(path: String): String? {
            val url = "https://x/${path.trimStart('/')}".toHttpUrlOrNull() ?: return null
            val segments = url.pathSegments
            return segments.getOrNull(1)?.takeIf { segments[0] == "d" && it.isNotEmpty() }
        }

        /** The title in a dashboard's path, as in `d/uid/title`. */
        fun dashboardSlugOfPath(path: String): String? =
            "https://x/${path.trimStart('/')}".toHttpUrlOrNull()?.pathSegments?.takeIf { it[0] == "d" }?.getOrNull(2)?.ifEmpty { null }

        /** Whether the app draws the page itself. Editing a dashboard, for one, needs Grafana's own page. */
        fun isNativeDashboard(path: String): Boolean {
            val uid = dashboardUidOfPath(path) ?: return false
            return uid != "new" && parametersOf(path).none { it.first in WEB_ONLY }
        }

        private val WEB_ONLY = setOf("editview", "editPanel", "inspect", "addPanel", "edit")

        /** The first link in shared text. */
        fun findLink(text: String): String? =
            Regex("https?://[^\\s<>\"]+").find(text)?.value?.trimEnd('.', ',', ')', ';', '!')
    }
}

/** Reads one query parameter of a path or address. */
fun queryParameter(pathOrUrl: String, name: String): String? =
    "https://x/?${pathOrUrl.substringAfter('?', "").substringBefore('#')}".toHttpUrlOrNull()?.queryParameter(name)

/** All query parameters of a path or address, in their order. Those with several values are there several times. */
fun parametersOf(pathOrUrl: String): List<Pair<String, String>> {
    val url = "https://x/?${pathOrUrl.substringAfter('?', "").substringBefore('#')}".toHttpUrlOrNull() ?: return emptyList()
    return (0 until url.querySize).map { url.queryParameterName(it) to url.queryParameterValue(it).orEmpty() }.filter { it.first.isNotEmpty() }
}

/** Sets query parameters, removing those that are null. */
fun withParameters(url: String, values: Map<String, String?>): String? {
    val builder = url.toHttpUrlOrNull()?.newBuilder() ?: return null
    values.forEach { (name, value) ->
        if (value == null) builder.removeAllQueryParameters(name) else builder.setQueryParameter(name, value)
    }
    return builder.build().toString()
}
