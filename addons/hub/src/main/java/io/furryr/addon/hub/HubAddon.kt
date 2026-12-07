package io.furryr.addon.hub

import io.furryr.file.core.FileWorld
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.addon.hub.api.HubApi
import kotlinx.coroutines.Dispatchers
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
        var currentWorld: FileWorld? = null
        app.world { world -> currentWorld = world.files }
        app.lifecycle(
            start = {
                val world = checkNotNull(currentWorld)
                app.scope.launch(Dispatchers.IO) {
                    daemon.ensureHost().onSuccess { Hub.start(app.context, world) }
                        .onFailure { android.util.Log.e("HubAddon", "Cannot start hub", it) }
                }
            },
            stop = { Hub.stop() },
        )
    }

    private class Api(private val app: App) : HubApi {
        override fun start(world: FileWorld): Result<Unit> = runCatching {
            Hub.start(app.context, world)
        }

        override fun stop() = Hub.stop()
    }
}
