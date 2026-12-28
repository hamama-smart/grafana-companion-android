package io.github.yogevm15.grafana.data

import android.webkit.CookieManager
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Where the session cookies live. In the app this is WebView's cookie store, so
 * signing in on Grafana's own page also signs in the native screens.
 *
 * Cookies go in and out as raw header text: parsing and re-printing them would
 * drop attributes such as SameSite.
 */
interface SessionCookieStore {
    fun getCookieHeader(url: String): String?
    fun setCookie(url: String, setCookieHeader: String)
    fun flush()
    suspend fun clearAll()
}

class WebViewCookieStore : SessionCookieStore {
    // Created lazily: the first use loads the WebView provider.
    private val cookieManager by lazy {
        try {
            CookieManager.getInstance()
        } catch (_: RuntimeException) {
            // Turned off, or being updated right now.
            null
        }
    }

    /** Takes over where there is no WebView. The app draws nearly everything itself, so it still works, but has to sign in again after a restart. */
    private val memory = ConcurrentHashMap<String, MemoryCookieStore>()

    /** Every server has its own: the one that someone is just trying out must not get the session of another. */
    private fun memoryOf(url: String) = memory.getOrPut(url.toHttpUrl().run { "$scheme://$host:$port" }) { MemoryCookieStore() }

    override fun getCookieHeader(url: String): String? = cookieManager.let { if (it == null) memoryOf(url).getCookieHeader(url) else it.getCookie(url) }

    override fun setCookie(url: String, setCookieHeader: String) {
        val manager = cookieManager ?: return memoryOf(url).setCookie(url, setCookieHeader)
        manager.setCookie(url, setCookieHeader)
        // WebViews before version 75 keep cookies with SameSite, but don't give them to the app. Grafana's session is one.
        val name = setCookieHeader.substringBefore('=').trim()
        val kept = manager.getCookie(url).orEmpty().split(';').any { it.substringBefore('=').trim() == name }
        if (!kept && SAME_SITE.containsMatchIn(setCookieHeader)) manager.setCookie(url, setCookieHeader.replace(SAME_SITE, ""))
    }

    override fun flush() {
        cookieManager?.flush()
    }

    override suspend fun clearAll() = withContext(Dispatchers.Main) {
        val manager = cookieManager ?: return@withContext memory.clear()
        suspendCancellableCoroutine { cont ->
            manager.removeAllCookies { if (cont.isActive) cont.resume(Unit) }
        }
        manager.flush()
    }
}

private val SAME_SITE = Regex(";\\s*SameSite\\s*=[^;]*", RegexOption.IGNORE_CASE)

/** Holds the cookies of a session that is being signed out, apart from the shared store. */
internal class MemoryCookieStore(cookieHeader: String? = null) : SessionCookieStore {
    private val cookies = linkedMapOf<String, String>()

    init {
        cookieHeader?.split(';')?.forEach { put(it) }
    }

    @Synchronized
    override fun getCookieHeader(url: String): String? =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }.ifEmpty { null }

    @Synchronized
    override fun setCookie(url: String, setCookieHeader: String) {
        val expired = setCookieHeader.split(';').drop(1).any {
            it.trim().equals("Max-Age=0", ignoreCase = true) || it.trim().startsWith("Max-Age=-", ignoreCase = true)
        }
        if (expired) cookies.remove(setCookieHeader.substringBefore('=').trim()) else put(setCookieHeader.substringBefore(';'))
    }

    @Synchronized
    override fun flush() = Unit

    @Synchronized
    private fun removeAll() = cookies.clear()

    override suspend fun clearAll() = removeAll()

    private fun put(pair: String) {
        val name = pair.substringBefore('=', "").trim()
        if (name.isNotEmpty()) cookies[name] = pair.substringAfter('=').trim()
    }
}
