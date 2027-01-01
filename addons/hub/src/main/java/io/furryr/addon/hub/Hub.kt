package io.furryr.addon.hub

import android.content.Context
import io.furryr.file.core.FileWorld
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.file.uds.UdsEndpoint
import java.io.File
import java.util.UUID

/**
 * Hub lifecycle and the environment contract its clients need.
 *
 * App-spawned shells inherit a fresh abstract socket name for each hub start
 * and the directory containing packaged native client utilities. The socket
 * value is `<hub-name>@<daemon-key>`; the key authenticates a client to the
 * daemon that spawned its shell.
 */
object Hub {
    internal lateinit var daemon: DaemonApi

    /** Environment variable carrying the hub's abstract socket name and key. */
    const val SOCKET_ENV = DaemonApi.HUB_SOCKET_ENV

    /** Separates the open hub address from its per-daemon credential. */
    const val KEY_SEPARATOR = DaemonApi.HUB_KEY_SEPARATOR

    @Volatile private var directory: File? = null
    @Volatile private var server: HubServer? = null

    /** Hub socket name, or null until [start] has run. */
    val socketName: String? get() = daemon.hubSocketName

    /** Directory containing the packaged native utilities. */
    val binDir: File? get() = directory

    /** App-owned discovery information, independent of the client environment. */
    suspend fun environment(target: DaemonTarget): Map<String, String> =
        daemon.hubEnvironment(target)

    /** Bring the hub up. Idempotent until the hub is stopped. */
    fun start(context: Context, world: FileWorld) {
        synchronized(this) {
            directory = daemon.binDir?.let(::File)
            if (server != null) return
            val endpointName = "file-hub-${UUID.randomUUID()}"
            server = HubServer.listen(UdsEndpoint.Abstract(endpointName), world)
            daemon.attachHub(endpointName)
        }
    }

    /** Stop the hub server and clear the published socket name. */
    fun stop() {
        synchronized(this) {
            server?.close()
            server = null
            daemon.detachHub()
        }
    }
}
