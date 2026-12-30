package io.furryr.addon.folder.api

import android.content.Context

/** File-manager navigation exported by the folder addon. */
interface FolderApi {
    /** Open a VFS address in the file manager; [reveal] selects a file in its folder. */
    fun open(context: Context, address: String, reveal: Boolean): Result<Unit>
}
