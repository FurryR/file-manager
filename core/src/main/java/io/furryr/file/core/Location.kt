package io.furryr.file.core

/**
 * One user-visible location backed by a [provider] and a canonical [root].
 *
 * This is neutral library data: no addon type, no UI. A provider mints entries
 * from its own store and the shell renders them; grouping and ordering belong to
 * the drawer, never to the entry.
 */
data class LocationEntry(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val root: String,
    val provider: FileProvider,
    /** True when the location needs no network; used by local-only shells. */
    val local: Boolean = false,
    /** Live numbers for a row that draws a usage bar; null draws none. */
    val storage: StorageInfo? = null,
    val actions: LocationActions? = null,
)

/** Used and total bytes for a row that draws a storage bar. */
data class StorageInfo(val usableBytes: Long, val totalBytes: Long)

/** Library-level location actions; UI renders dialogs and invokes these. */
interface LocationActions {
    suspend fun rename(name: String): Result<Unit>
    suspend fun delete(): Result<Unit>

    /** True when the location is stopped and can be started. */
    val canStart: Boolean get() = false

    /** Start this live location (a container's daemon). */
    suspend fun start(): Result<Unit> =
        Result.failure(UnsupportedOperationException("This location cannot be started"))

    /** True when the provider can stop this live location without deleting it. */
    val canStop: Boolean get() = false

    /** Stop a live runtime without deleting its persisted record. */
    suspend fun stop(): Result<Unit> =
        Result.failure(UnsupportedOperationException("This location cannot be stopped"))
}
