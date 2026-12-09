package io.furryr.addon.browser

/**
 * Decides whether typed address-bar text is a web address and turns it into a
 * full URL. Bare hosts (`github.com`, `localhost:8080`) get HTTPS; explicit
 * non-web schemes stay with Vfs.
 */
internal object BrowseAddress {
    private val hostPattern = Regex(
        """^(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z]{2,}(?::\d{1,5})?(?:[/?#].*)?$""",
    )
    private val ipPattern = Regex("""^\d{1,3}(?:\.\d{1,3}){3}(?::\d{1,5})?(?:[/?#].*)?$""")

    fun normalize(input: String): String? {
        val text = input.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        val lower = text.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) return text
        // A real Vfs scheme must not be rewritten into a web URL.
        if (text.contains("://")) return null
        return when {
            hostPattern.matches(text) -> "https://$text"
            ipPattern.matches(text) -> "http://$text"
            lower == "localhost" || lower.startsWith("localhost:") -> "http://$text"
            else -> null
        }
    }
}
