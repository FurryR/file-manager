package io.furryr.file.home

import io.furryr.file.home.HomeEntry
import io.furryr.file.addon.api.BookmarkAccess

/**
 * Renderer-facing bookmark manager.
 *
 * The renderer owns the menu and entry metadata; this adapter owns persistence.
 * Reads subscribe the caller to HomeStore changes without exposing the store to
 * addon implementations.
 */
object Bookmarks : BookmarkAccess {
    override fun recent(): List<HomeEntry> {
        HomeStore.revision()
        return HomeStore.recent()
    }

    override fun bookmarks(): List<HomeEntry> {
        HomeStore.revision()
        return HomeStore.bookmarks()
    }

    override fun isBookmarked(entry: HomeEntry): Boolean {
        HomeStore.revision()
        return HomeStore.isBookmarked(entry.kind, entry.location)
    }

    override fun toggle(entry: HomeEntry): Boolean = HomeStore.toggleBookmark(entry)

    override fun record(entry: HomeEntry) {
        HomeStore.record(entry.kind, entry.location, entry.title, entry.detail)
    }

    fun remove(entry: HomeEntry) {
        HomeStore.removeBookmark(entry.key)
    }

    fun removeRecent(entry: HomeEntry) {
        HomeStore.removeRecent(entry.key)
    }

    fun clearRecent() {
        HomeStore.clearRecent()
    }

    fun clearBookmarks() {
        HomeStore.clearBookmarks()
    }
}
