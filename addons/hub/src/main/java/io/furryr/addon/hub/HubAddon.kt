package io.furryr.addon.hub

import io.furryr.file.core.FileWorld
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.addon.hub.api.HubApi
import kotlinx.coroutines.launch

/**
 * The run0/agent hub.
 *
 * The hub owns its abstract socket, the daemon start its clients need, and the
 * per-request translation onto the selected daemon. The app supplies only the
 * manager world through `App.world`.
 */
class HubAddon : Addon {
    override fun register(app: App) {
        val daemon = app.require(DaemonApi::class.java)
        Hub.daemon = daemon
        app.export(HubApi::class.java, Api(app))
        app.world { world ->
            app.scope.launch {
                runCatching {
                    daemon.ensureHost().getOrThrow()
                    Hub.start(app.context, world.files)
                }
            }
        }
    }

    private class Api(private val app: App) : HubApi {
        override fun start(world: FileWorld): Result<Unit> = runCatching {
            Hub.start(app.context, world)
        }

        override fun stop() = Hub.stop()
    }
}
