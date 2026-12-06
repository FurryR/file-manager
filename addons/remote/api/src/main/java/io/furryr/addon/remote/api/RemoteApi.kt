package io.furryr.addon.remote.api

import io.furryr.file.core.FileProvider

/** Read-only AList/SSH connection records supplied by the app. */
interface RemoteLocationSource {
    fun remoteLocations(): List<RemoteLocation>
}

/**
 * The remote providers, exported by the remote addon.
 *
 * The shell asks for the provider list once per world and for verification or
 * eviction when a connection is edited or removed; the records themselves stay
 * in the app-owned encrypted store.
 */
interface RemoteProviderApi {
    /** One provider per remote protocol, constructed for [RemoteLocationSource]. */
    fun providers(): List<FileProvider>

    /** Probe one saved connection with its current credentials. */
    suspend fun verify(location: RemoteLocation): Result<Unit>

    /** Drop pooled transports for a connection that was edited or deleted. */
    fun forget(id: String)

    /** Remember a directory password the user typed; it is never persisted. */
    fun putDirectoryPassword(locationId: String, directory: String, password: String)
}
