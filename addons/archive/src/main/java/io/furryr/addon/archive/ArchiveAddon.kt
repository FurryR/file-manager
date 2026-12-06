package io.furryr.addon.archive

import io.furryr.file.addon.App
import io.furryr.file.addon.Addon

/**
 * Structural archive view.
 *
 * The proxy mounts a zip-compatible file as a folder; the shell's archive opener
 * reaches it through the world's `Proxies` registry, so no app code names this
 * addon. One proxy per world keeps the mount cache world-local, exactly as the
 * host-owned proxy was.
 */
class ArchiveAddon : Addon {
    override fun register(app: App) {
        app.world { files ->
            files.proxies.register("application/zip", ArchiveProxy(app.context.cacheDir))
        }
    }
}
