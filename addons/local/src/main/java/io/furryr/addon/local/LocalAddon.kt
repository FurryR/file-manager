package io.furryr.addon.local

import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.file.addon.Addon
import io.furryr.file.addon.App
import io.furryr.file.addon.api.location.LocationStore

class LocalAddon : Addon {
    override fun register(app: App) {
        val daemon = app.require(DaemonApi::class.java)
        val store = app.require(LocationStore::class.java)
        val local = LocalAddonProvider(app.context, daemon, store) { key -> app.text(key) }
        app.lifecycle(start = { local.start() }, stop = { local.close() })
        app.clearData {
            for (record in store.records("file")) store.delete(record.provider, record.id)
        }
        app.drawerSection("local", { app.text("drawer_group_local") }, order = 10)
        app.world { files ->
            files.vfs.register("file", local)
            files.vfs.setDefault(local)
        }
    }
}
