package io.github.yogevm15.grafana.util

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object UrlUtils {
    const val ASSISTANT_PLUGIN_ID = "grafana-assistant-app"
    const val ASSISTANT_CHAT_PATH = "/a/$ASSISTANT_PLUGIN_ID/chat"

    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

    /**
     * Validates and normalizes a self-hosted Grafana base URL (no trailing slash).
     * Requires HTTPS for non-loopback hosts; permits HTTP only on loopback dev hosts.
     */
    fun normalizeServerUrl(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter a Grafana server URL."))
        }
        val withScheme = if (trimmed.contains("://")) {
            trimmed
        } else {
            val hostPart = trimmed.substringBefore('/').substringBefore(':')
            if (hostPart.lowercase() in LOCAL_HOSTS) "http://$trimmed" else "https://$trimmed"
        }

        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("Invalid URL format."))
        }

        val scheme = uri.scheme?.lowercase() ?: return Result.failure(IllegalArgumentException("Missing URL scheme."))
        val host = uri.host?.lowercase() ?: return Result.failure(IllegalArgumentException("Missing hostname."))

        if (uri.userInfo != null) {
            return Result.failure(IllegalArgumentException("Remove credentials from the server URL."))
        }
        if (uri.rawQuery != null || uri.rawFragment != null) {
            return Result.failure(IllegalArgumentException("Remove query parameters or fragments from the URL."))
        }
        if (scheme == "http" && host !in LOCAL_HOSTS) {
            return Result.failure(IllegalArgumentException("Use HTTPS for remote Grafana servers."))
        }
        if (scheme != "https" && scheme != "http") {
            return Result.failure(IllegalArgumentException("Only HTTPS URLs are supported."))
        }

        val portPart = when {
            uri.port == -1 -> ""
            scheme == "https" && uri.port == 443 -> ""
            scheme == "http" && uri.port == 80 -> ""
            else -> ":${uri.port}"
        }
        val path = (uri.rawPath ?: "").trimEnd('/')
        if (path.contains("..")) {
            return Result.failure(IllegalArgumentException("Invalid path in server URL."))
        }
        return Result.success("$scheme://$host$portPart$path")
    }

    fun originOf(serverUrl: String): String {
        val uri = URI(serverUrl)
        val scheme = uri.scheme?.lowercase() ?: return serverUrl
        val host = uri.host?.lowercase() ?: return serverUrl
        val port = when {
            uri.port == -1 -> ""
            scheme == "https" && uri.port == 443 -> ""
            scheme == "http" && uri.port == 80 -> ""
            else -> ":${uri.port}"
        }
        return "$scheme://$host$port"
    }

    fun isSameOrigin(serverUrl: String, candidateUrl: String): Boolean {
        val candidate = try {
            URI(candidateUrl)
        } catch (_: Exception) {
            return false
        }
        val scheme = candidate.scheme?.lowercase() ?: return false
        val host = candidate.host?.lowercase() ?: return false
        val base = try {
            URI(serverUrl)
        } catch (_: Exception) {
            return false
        }
        val baseScheme = base.scheme?.lowercase() ?: return false
        val baseHost = base.host?.lowercase() ?: return false
        val effectivePort = { u: URI, s: String ->
            when {
                u.port != -1 -> u.port
                s == "https" -> 443
                else -> 80
            }
        }
        return scheme == baseScheme &&
            host == baseHost &&
            effectivePort(candidate, scheme) == effectivePort(base, baseScheme)
    }

    fun isLoginPath(serverUrl: String, candidateUrl: String): Boolean {
        if (!isSameOrigin(serverUrl, candidateUrl)) return false
        val basePath = try {
            (URI(serverUrl).rawPath ?: "").trimEnd('/')
        } catch (_: Exception) {
            ""
        }
        val candidatePath = try {
            URI(candidateUrl).rawPath ?: ""
        } catch (_: Exception) {
            ""
        }
        val relative = if (basePath.isNotEmpty() && candidatePath.startsWith(basePath)) {
            candidatePath.removePrefix(basePath)
        } else {
            candidatePath
        }
        return relative == "/login" || relative.startsWith("/login/")
    }

    fun dashboardUrl(
        serverUrl: String,
        uid: String,
        orgId: Long?,
        darkTheme: Boolean,
        kiosk: Boolean = true,
        panelId: String? = null,
    ): String {
        val params = mutableListOf<String>()
        if (orgId != null && orgId > 0) params += "orgId=$orgId"
        params += "theme=${if (darkTheme) "dark" else "light"}"
        if (kiosk) params += "kiosk"
        if (!panelId.isNullOrBlank()) {
            val encoded = URLEncoder.encode(panelId, StandardCharsets.UTF_8.name())
            params += "viewPanel=$encoded"
        }
        val encodedUid = URLEncoder.encode(uid, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return "$serverUrl/d/$encodedUid?${params.joinToString("&")}"
    }

    fun assistantChatUrl(serverUrl: String, orgId: Long?, darkTheme: Boolean): String {
        val params = mutableListOf<String>()
        if (orgId != null && orgId > 0) params += "orgId=$orgId"
        params += "theme=${if (darkTheme) "dark" else "light"}"
        return "$serverUrl$ASSISTANT_CHAT_PATH?${params.joinToString("&")}"
    }

    fun loginUrl(serverUrl: String): String = "$serverUrl/login"

    fun isSafeExternalUrl(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase()
        return (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()
    }
}
