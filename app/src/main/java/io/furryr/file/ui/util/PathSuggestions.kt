package io.furryr.file.ui.util

import io.furryr.file.addon.api.SearchProvider
import io.furryr.file.core.FileWorld
import io.furryr.file.core.Path
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.home.HomeEntry
import io.furryr.file.home.HomeEntryKind
import java.util.Locale


/** Where a path-bar suggestion came from. */
enum class SuggestionSource { PATH, BOOKMARK, RECENT, SEARCH }

/**
 * One row in the address-bar overlay. [target] is what selecting the row
 * navigates to: an address under the typed folder, a stored location for a
 * bookmark/recent entry, or a complete target contributed by a search provider.
 */
data class PathSuggestion(
    val source: SuggestionSource,
    val title: String,
    val subtitle: String = "",
    val target: String = title,
    /** Path rows use this to pick a folder or file icon. */
    val isDirectory: Boolean = false,
)

/**
 * Where the address bar gets rows while the user types: saved/visited
 * locations are synchronous, entries under the typed path and internet
 * completions suspend. One source keeps every half behind the same call site.
 */
interface PathSuggestionSource {
    fun local(query: String): List<PathSuggestion>
    suspend fun remote(query: String): List<PathSuggestion>

    /** Entries in the folder the typed address names, best match first. */
    suspend fun listing(query: String): List<PathSuggestion> = emptyList()
}

/**
 * Local and remote address-bar suggestions.
 *
 * Bookmarks and recent locations are filtered from the same lists the home
 * page shows, so nothing here owns persistence. Plugins contribute search
 * results; an address-like query is never sent to a search provider.
 */
object PathSuggestions {
    private const val MAX_PATH = 8
    private const val MAX_LOCAL = 8
    private const val MAX_REMOTE = 8

    fun local(
        query: String,
        bookmarks: List<HomeEntry>,
        recent: List<HomeEntry>,
    ): List<PathSuggestion> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        fun matches(entry: HomeEntry): Boolean =
            entry.title.contains(needle, ignoreCase = true) ||
                entry.location.contains(needle, ignoreCase = true) ||
                entry.detail.contains(needle, ignoreCase = true)

        fun HomeEntry.toSuggestion(source: SuggestionSource): PathSuggestion {
            val displayTitle = title.ifBlank { location }
            return PathSuggestion(
                source = source,
                title = displayTitle,
                subtitle = when {
                    location != displayTitle -> location
                    detail.isNotBlank() && detail != displayTitle -> detail
                    else -> ""
                },
                target = location,
            )
        }

        val saved = bookmarks.filter(::matches)
            .map { it.toSuggestion(SuggestionSource.BOOKMARK) }
        val savedLocations = saved.mapTo(HashSet()) { it.target }
        val visited = recent
            .filter { it.kind != HomeEntryKind.FILE }
            .filter(::matches)
            .filterNot { it.location in savedLocations }
            .map { it.toSuggestion(SuggestionSource.RECENT) }
        return (saved + visited).take(MAX_LOCAL)
    }

    /**
     * Entries in the folder the typed address points at.
     *
     * `/storage/emulated/0/Doc` lists `/storage/emulated/0` and keeps names
     * starting with `Doc`; a trailing slash lists every child. The folder is
     * resolved through [FileWorld], so local, SAF, FTP, SFTP, remote,
     * container and archive view paths all suggest their own entries. Rows
     * are directories first, then by name, so completion beats bookmark and
     * search rows. Text a provider owns (`owned`) is its address, not a
     * folder to list.
     */
    suspend fun listing(
        files: FileWorld,
        query: String,
        includeFiles: Boolean = true,
        owned: (String) -> Boolean = { false },
    ): List<PathSuggestion> {
        val text = query.trim()
        if (!isListingAddress(text) || owned(text)) return emptyList()
        val (parent, prefix) = splitListingAddress(text) ?: return emptyList()
        val parentPath = runCatching { Path.parse(parent) }.getOrNull() ?: return emptyList()
        val folder = files.vfs.folder(parentPath).getOrElse { return emptyList() }
        val nodes = folder.listNodes().getOrElse { return emptyList() }
        val needle = prefix.trim()
        return nodes.asSequence()
            .filter { includeFiles || it is VFolder }
            .filter { needle.isEmpty() || it.name.startsWith(needle, ignoreCase = true) }
            .sortedWith(
                compareByDescending<VNode> { it is VFolder }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            )
            .take(MAX_PATH)
            .map { node ->
                val address = node.path.toString()
                PathSuggestion(
                    source = SuggestionSource.PATH,
                    title = node.name,
                    subtitle = address,
                    target = address,
                    isDirectory = node is VFolder,
                )
            }
            .toList()
    }

    /**
     * Only Vfs-addressed text lists its folder. A provider-owned address
     * (including a bare host) is excluded by the caller's `owned` check.
     */
    private fun isListingAddress(text: String): Boolean =
        text.isNotEmpty() && (text.startsWith('/') || text.contains("://"))

    /**
     * Split typed text into the folder to list and the name being completed.
     * A trailing slash means "list this folder"; a bare authority has no
     * folder to list yet.
     */
    private fun splitListingAddress(text: String): Pair<String, String>? {
        val authority = text.indexOf("://")
        val searchFrom = if (authority >= 0) authority + 3 else 0
        val slash = text.lastIndexOf('/')
        if (slash < searchFrom) return null
        return if (slash == text.lastIndex) {
            text to ""
        } else {
            text.substring(0, slash + 1) to text.substring(slash + 1)
        }
    }

    suspend fun remote(query: String, providers: List<SearchProvider>): List<PathSuggestion> {
        val text = query.trim()
        if (text.isEmpty() || text.startsWith('/') || text.contains("://")) return emptyList()
        // An address a provider owns is opened, not searched.
        if (providers.any { it.normalize(text) != null }) return emptyList()
        val results = ArrayList<PathSuggestion>()
        val targets = HashSet<String>()
        for (provider in providers) {
            for (result in provider.suggest(text)) {
                if (!targets.add(result.target)) continue
                results += PathSuggestion(
                    source = SuggestionSource.SEARCH,
                    title = result.title,
                    subtitle = result.subtitle,
                    target = result.target,
                )
                if (results.size == MAX_REMOTE) return results
            }
        }
        return results
    }

}
