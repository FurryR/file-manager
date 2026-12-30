package io.furryr.addon.folder

import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FolderIcons
import io.furryr.addon.folder.api.FolderApi
import io.furryr.addon.folder.api.FolderPageState
import io.furryr.file.addon.api.HostPages
import io.furryr.file.core.Path

/**
 * The directory renderer as a addon.
 *
 * Every folder route uses this addon's registered factory. The addon owns the
 * listing session, selection, menus and dialogs; the shell owns navigation.
 */
class FolderAddon : Addon {
    override fun register(app: App) {
        app.export(FolderApi::class.java, object : FolderApi {
            override fun open(
                context: android.content.Context,
                address: String,
                reveal: Boolean,
            ): Result<Unit> = runCatching {
                if (!reveal) {
                    HostPages.open(context, address, newTab = false)
                } else {
                    val parsed = Path.parse(address)
                    val parent = parsed.parent()
                    if (parent == null) HostPages.open(context, address, newTab = false)
                    else HostPages.reveal(context, parent.toFullUri(), address)
                }
            }
        })
        app.fileIcon(
            FileIconBinding(
                directory = true,
                icon = FolderIcons.Folder,
                tint = FileIconTint.Primary,
            ),
        )
        app.folder { vfs, folder, loader ->
            FolderRenderer(
                vfs,
                initialState = FolderPageState(folder),
                loader = loader,
            )
        }
    }
}
