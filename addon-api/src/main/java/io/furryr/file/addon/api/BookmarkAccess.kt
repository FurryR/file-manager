package io.furryr.file.addon.api

import io.furryr.file.home.HomeEntry

/** Host persistence shared by renderers without exposing the Home UI or store. */
interface BookmarkAccess {
    /** Snapshots of host-owned visits and bookmarks, without exposing their store. */
    fun recent(): List<HomeEntry>
    fun bookmarks(): List<HomeEntry>

    /** Reads observable state, so a composed menu follows edits from any page. */
    fun isBookmarked(entry: HomeEntry): Boolean

    /** Add or remove this renderer-owned entry; returns its new bookmark state. */
    fun toggle(entry: HomeEntry): Boolean

    /** Record a successful visit, refreshing matching bookmark metadata as well. */
    fun record(entry: HomeEntry)
}
