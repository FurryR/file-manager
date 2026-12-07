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
        val proxies = mutableListOf<ArchiveProxy>()
        app.onClose {
            for (proxy in proxies) proxy.close()
            proxies.clear()
        }
        app.world { files ->
            val proxy = ArchiveProxy(app.context.cacheDir)
            proxies += proxy
            files.proxies.register("application/zip", proxy)
        }
    }
}
