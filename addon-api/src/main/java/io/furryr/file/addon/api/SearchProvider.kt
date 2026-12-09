package io.furryr.file.addon.api

/** A navigable result; [target] is a complete address, never a query for the host to interpret. */
data class SearchResult(
    val title: String,
    val target: String,
    val subtitle: String = "",
)

/**
 * Contributes address-bar search without exposing engines, preferences or protocols.
 * Providers are consulted in registration order. The host passes only non-address,
 * nonblank text; without a provider, unresolved input remains a navigation error.
 */
interface SearchProvider {
    /**
     * The provider's canonical address for [query], or null when the text is
     * not its address. The host tries this before [resolve], so a bare host
     * becomes a URL without the shell knowing any web syntax.
     */
    fun normalize(query: String): String? = null

    /** Resolve an explicit submission locally, or return null to let the next provider try. */
    fun resolve(query: String): SearchResult?

    /** Optional completions, called on an IO dispatcher after debounce; cancellation must propagate. */
    suspend fun suggest(query: String): List<SearchResult> = emptyList()
}
