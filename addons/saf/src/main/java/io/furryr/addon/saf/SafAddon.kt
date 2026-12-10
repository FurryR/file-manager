package io.furryr.addon.saf

import io.furryr.file.core.FileProvider
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.api.location.LocationStore

/**
 * Storage Access Framework feature.
 *
 * The host supplies [LocationStore]; the addon owns its SAF records and registers
 * its provider into each world's route table.
 */
class SafAddon : Addon {
    override fun register(app: App) {
        val store = app.require(LocationStore::class.java)
        val saf = SAFProvider(app.context, store) { key -> app.text(key) }
        app.clearData {
            for (record in store.records("saf")) store.delete(record.provider, record.id)
        }
        app.world { files ->
            for (scheme in saf.schemes) files.vfs.register(scheme, saf)
        }
    }
}
