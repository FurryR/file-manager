package io.furryr.file.home
/** What a home entry points at. */
enum class HomeEntryKind { FILE, FOLDER, WEB }

/**
 * One row on the home page. [location] is a Vfs path or a web address; the
 * home screen never stores a provider object, so a stale entry can fail
 * gracefully when it is opened again.
 */
data class HomeEntry(
    val kind: HomeEntryKind,
    val location: String,
    val title: String,
    val detail: String = "",
    val visitedAt: Long = 0L,
) {
    val key: String get() = "${kind.name}:$location"
}
