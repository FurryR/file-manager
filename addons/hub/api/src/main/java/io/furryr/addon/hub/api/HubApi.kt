package io.furryr.addon.hub.api

import io.furryr.file.core.FileWorld

/**
 * The run0/agent hub, exported by the hub addon.
 *
 * The hub speaks its own protocol over an abstract UDS socket and translates
 * each request onto the selected daemon; the shell only starts it once the
 * manager world exists, because a spawned shell inherits the socket name.
 */
interface HubApi {
    /** Bring the hub up; idempotent until stopped. */
    fun start(world: FileWorld): Result<Unit>

    fun stop()
}
