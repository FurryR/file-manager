package io.furryr.addon.browser.http

import android.webkit.CookieManager
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale

/**
 * HTTP plumbing shared by every request the app makes for a remote resource.
 *
 * Links are followed from inside a WebView, so the bytes behind them often
 * depend on the page's session: the `Range` probes and the fd handed to an
 * external viewer must carry the same cookies and referer as the page, or a
 * logged-in download answers 401/403.
 */
internal object WebRequest {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android) file-manager"

    fun headers(url: String, referer: String?): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        // CookieManager needs a WebView provider; a plain URL open (home page
        // entry, agent) still works when it is unavailable.
        runCatching { CookieManager.getInstance().getCookie(url) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { headers["Cookie"] = it }
        if (!referer.isNullOrBlank() && referer != url) headers["Referer"] = referer
        return headers
    }

    /** Do not retain cookies or signed URLs in cache keys. */
    fun cacheKey(url: String, headers: Map<String, String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(url.toByteArray())
        for ((name, value) in headers.toSortedMap()) {
            digest.update("\u0000$name\u0000$value".toByteArray())
        }
        return java.util.Base64.getEncoder().encodeToString(digest.digest())
    }

    fun connection(
        url: String,
        method: String,
        headers: Map<String, String>,
        range: String? = null,
        onConnecting: (HttpURLConnection) -> Unit = {},
    ): HttpURLConnection {
        var current = URL(url)
        var requestHeaders = headers
        repeat(11) {
            val connection = current.openConnection() as HttpURLConnection
            var handedOff = false
            try {
                connection.requestMethod = method
                connection.instanceFollowRedirects = false
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept-Encoding", "identity")
                for ((name, value) in requestHeaders) connection.setRequestProperty(name, value)
                if (range != null) connection.setRequestProperty("Range", range)
                onConnecting(connection)
                if (connection.responseCode !in listOf(301, 302, 303, 307, 308)) {
                    handedOff = true
                    return connection
                }
                val next = URL(current, connection.getHeaderField("Location") ?: throw IOException("Missing redirect URL"))
                if (next.protocol !in setOf("http", "https") || next.userInfo != null ||
                    (current.protocol == "https" && next.protocol != "https")) throw IOException("Invalid download redirect")
                if (current.protocol != next.protocol || !current.host.equals(next.host, true) || current.port != next.port) {
                    // Only the new origin's cookies may ride the redirected request.
                    requestHeaders = requestHeaders.filterKeys { it == "If-Range" } + WebRequest.headers(next.toString(), null)
                }
                current = next
            } finally {
                if (!handedOff) connection.disconnect()
            }
        }
        throw IOException("Too many download redirects")
    }

    fun normalizeMime(raw: String?): String? =
        raw?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    /** `filename`/`filename*` from a Content-Disposition header, if any. */
    fun fileName(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        val extended = Regex("filename\\*\\s*=\\s*([^']*)''([^;]+)", RegexOption.IGNORE_CASE)
            .find(disposition)
        if (extended != null) {
            val decoded = runCatching {
                URLDecoder.decode(extended.groupValues[2].trim().trim('"').replace("+", "%2B"), "UTF-8")
            }.getOrNull()
            if (!decoded.isNullOrBlank()) return safeName(decoded)
        }
        val plain = Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
            .find(disposition)
            ?.groupValues?.get(1)
            ?.trim()
            ?.trim('"')
        return plain?.takeIf { it.isNotBlank() }?.let(::safeName)
    }

    /** Last path segment of a URL, used when the server names no file. */
    fun displayName(url: String): String {
        val fromPath = runCatching {
            URI(url).path.orEmpty().trimEnd('/').substringAfterLast('/')
        }.getOrNull().orEmpty()
        if (fromPath.isNotBlank()) return safeName(fromPath)
        return runCatching { URI(url).host }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: url
    }

    /** A response header must never turn into a path traversal. */
    fun safeName(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\').filterNot(Char::isISOControl)
            .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "download"
}
