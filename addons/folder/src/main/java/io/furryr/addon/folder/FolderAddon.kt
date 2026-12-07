package io.furryr.addon.folder

import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.addon.folder.api.FolderPageState

/**
 * The directory renderer as a addon.
 *
 * Every folder route uses this addon's registered factory. The addon owns the
 * listing session, selection, menus and dialogs; the shell owns navigation.
 */
class FolderAddon : Addon {
    override fun register(app: App) {
        app.folder { vfs, folder ->
            FolderRenderer(vfs, initialState = FolderPageState(folder))
        }
    }
}
