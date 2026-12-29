package io.furryr.file.addon.api

import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.Vfs
import io.furryr.file.core.model.FileEntry

/**
 * Lists a folder while reporting 0..100 progress. A structural proxy whose
 * folder listing needs a slow preload (for example a sequential archive)
 * supplies this loader; the folder renderer only consumes it as an argument.
 */
fun interface FolderLoader {
    suspend fun list(
        folder: VFolder,
        onProgress: (Int) -> Unit,
    ): Result<Pair<List<FileEntry>, List<VNode>>>
}

/** Constructs the shell's one folder renderer for [vfs] and [folder]. */
fun interface FolderFactory {
    fun create(
        vfs: Vfs,
        folder: VFolder,
        loader: FolderLoader?,
    ): RendererBase<*>
}

/**
 * Optional proxy extension that creates the folder renderer with its own
 * [FolderLoader]. Returning null falls back to the plain factory.
 */
interface FolderRendererProvider {
    fun createFolderRenderer(
        vfs: Vfs,
        folder: VFolder,
        factory: FolderFactory,
    ): RendererBase<*>?
}
