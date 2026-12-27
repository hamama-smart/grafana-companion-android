package io.github.yogevm15.grafana.util

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Turns what people type or paste into addresses Grafana may be found at. */
object ServerAddress {
    sealed interface Parsed {
        /** Base URLs to try in order, each ending in "/". */
        data class Candidates(val urls: List<HttpUrl>) : Parsed
        data object Invalid : Parsed
        /** Plain http to a host that isn't on a private network. */
        data class PublicHttp(val host: String) : Parsed
    }

    /** First path segments of Grafana's own pages. What comes before them is the sub-path Grafana is served from. */
    private val GRAFANA_PAGES = setOf(
        "d", "d-solo", "dashboard", "dashboards", "login", "logout", "explore", "a", "admin", "alerting",
        "api", "connections", "datasources", "drilldown", "goto", "monitoring", "org", "playlists", "plugins",
        "profile", "public-dashboards", "scenes", "user", "users", "bookmarks", "home",
    )

    /** Those of them that people also choose for a path of their own. */
    private val COMMON_WORDS = setOf(
        "dashboard", "dashboards", "a", "admin", "alerting", "monitoring", "org", "user", "users", "home",
    )

    private val SCHEME = Regex("https?://", RegexOption.IGNORE_CASE)

    private const val MAX_PATHS = 6
    private const val GRAFANA_PORT = 3000

    fun parse(raw: String): Parsed {
        val typed = raw.trim().trim('<', '>', '"')
        if (typed.isEmpty() || typed.any { it.isWhitespace() }) return Parsed.Invalid
        // Pasted behind what was there already, the last address is the one that is meant.
        val start = SCHEME.findAll(typed.substringBefore('?').substringBefore('#')).lastOrNull()?.range?.first ?: 0
        val text = typed.substring(start).let { if (IPV6.matches(it)) "[$it]" else it }
        val scheme = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://").find(text)?.groupValues?.get(1)?.lowercase()
        if (scheme != null && scheme != "http" && scheme != "https") return Parsed.Invalid

        val url = (if (scheme == null) "https://$text" else text).toHttpUrlOrNull() ?: return Parsed.Invalid
        if (!looksLikeHost(url.host)) return Parsed.Invalid
        val local = isLocalHost(url.host)
        if (scheme == "http" && !local) return Parsed.PublicHttp(url.host)

        val bases = basePaths(url).map { path ->
            url.newBuilder().username("").password("").query(null).fragment(null).encodedPath(path).build()
        }
        return Parsed.Candidates(
            when {
                scheme != null || !local -> bases
                // Typed without http:// or https://. A local server may use either.
                Regex("^[^/]*:\\d+").containsMatchIn(text.substringAfterLast(']', text)) -> bases + bases.over("http", null)
                else -> bases + bases.over("http", 80) + bases.over("http", GRAFANA_PORT)
            }
        )
    }

    private fun List<HttpUrl>.over(scheme: String, port: Int?) = map { base ->
        base.newBuilder().scheme(scheme).apply { if (port != null) port(port) }.build()
    }

    private fun basePaths(url: HttpUrl): List<String> {
        val segments = url.encodedPathSegments.filter { it.isNotEmpty() }
        fun path(count: Int) = segments.take(count).joinToString("") { "/$it" } + "/"
        val guesses = buildList {
            segments.forEachIndexed { i, segment ->
                if (segment !in GRAFANA_PAGES) return@forEachIndexed
                add(i)
                if (segment !in COMMON_WORDS) return@buildList
            }
            add(segments.size)
        }
        return (guesses + (guesses.first() - 1 downTo 0)).map(::path).distinct().take(MAX_PATHS)
    }

    private fun looksLikeHost(host: String) =
        host.contains(':') || Regex("[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?(\\.[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?)*\\.?").matches(host)

    /** Whether [host] can only be reached from a private network or this device. */
    fun isLocalHost(host: String): Boolean {
        val name = host.lowercase().trim('[', ']').trimEnd('.')
        if (name.contains(':')) {
            return name == "::1" || name.startsWith("fc") || name.startsWith("fd") || Regex("fe[89ab].*").matches(name)
        }
        val octets = name.split('.').map { it.toIntOrNull() }
        if (octets.size == 4 && octets.all { it != null && it in 0..255 }) {
            val (a, b) = octets.map { it!! }
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
                (a == 169 && b == 254) || (a == 100 && b in 64..127)
        }
        return !name.contains('.') || LOCAL_SUFFIXES.any { name.endsWith(it) }
    }

    /** At least two colons, so that it isn't a name with a port. */
    private val IPV6 = Regex("[0-9a-fA-F]*:[0-9a-fA-F]*:[0-9a-fA-F:.]*")

    private val LOCAL_SUFFIXES = listOf(
        ".local", ".localhost", ".lan", ".home", ".home.arpa", ".internal", ".intranet", ".private", ".corp", ".ts.net",
    )
}
