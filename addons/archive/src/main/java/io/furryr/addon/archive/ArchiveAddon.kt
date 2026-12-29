package io.furryr.addon.archive

import io.furryr.file.addon.Addon
import io.furryr.file.addon.App
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FolderIcons

/** The UI action and the per-world structural views share the same encoder. */
class ArchiveAddon : Addon {
    override fun register(app: App) {
        System.load(requireNotNull(app.nativeDir()).resolve("libsevenzip.so").absolutePath)
        app.fileMenu(CompressAction(app))
        for (format in ArchiveFormat.entries.distinctBy { it.mime }) {
            app.fileIcon(
                FileIconBinding(
                    mime = format.mime,
                    icon = FolderIcons.Archive,
                    tint = FileIconTint.Secondary,
                ),
            )
        }
        val proxies = mutableListOf<ArchiveProxy>()
        app.onClose {
            for (proxy in proxies) proxy.close()
            proxies.clear()
        }
        app.world { files ->
            val proxy = ArchiveProxy(app)
            proxies += proxy
            for (format in ArchiveFormat.entries.distinctBy { it.mime }) {
                files.proxies.register(format.mime, proxy)
            }
        }
    }
}
