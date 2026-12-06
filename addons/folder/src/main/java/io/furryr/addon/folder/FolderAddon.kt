package io.furryr.addon.folder

import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.api.FolderPages
import io.furryr.addon.folder.api.FolderPageState

/**
 * The directory renderer as a addon.
 *
 * Every folder route the shell opens goes through [FolderPages]; the addon
 * owns the listing session, selection, menus and dialogs. The app keeps the
 * listing state in `:addons:folder-api` because the file picker shares it.
 */
class FolderAddon : Addon {
    override fun register(app: App) {
        FolderPages.create = { vfs, folder ->
            FolderRenderer(vfs, initialState = FolderPageState(folder))
        }
    }
}
