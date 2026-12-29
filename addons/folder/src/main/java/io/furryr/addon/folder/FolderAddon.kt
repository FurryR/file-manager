package io.furryr.addon.folder

import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FolderIcons
import io.furryr.addon.folder.api.FolderPageState

/**
 * The directory renderer as a addon.
 *
 * Every folder route uses this addon's registered factory. The addon owns the
 * listing session, selection, menus and dialogs; the shell owns navigation.
 */
class FolderAddon : Addon {
    override fun register(app: App) {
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
