package io.furryr.file

import io.furryr.file.addon.api.Factory
import io.furryr.file.addon.AddonRegistry

import io.furryr.file.core.FileWorld
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.ui.icons.Icons
import io.furryr.file.addon.api.FactoryMetadata
import io.furryr.file.core.VFile

/**
 * The archive opener: one generic-chooser method that explicitly requests the
 * world's ZIP-compatible view and hands the resulting folder renderer back to
 * the opener. Unlike automatic MIME routing, this also lets the user browse
 * an APK without changing its default renderer.
 */
internal class ArchiveOpener(
    private val files: FileWorld,
    private val registry: AddonRegistry?,
    label: String,
) : Factory {
    override val option: FactoryMetadata =
        FactoryMetadata(id = "archive", label = label, icon = PageIcon.Vector(Icons.Default.Archive))

    override suspend fun create(file: VFile): Result<RendererBase<*>> {
        val archive = files.proxies.forMime("application/zip")
            ?: return Result.failure(IllegalStateException("No archive view registered"))
        return archive.open(file).map { folder ->
            requireNotNull(registry?.folderFactory) {
                "folder renderer is not installed"
            }.invoke(files.vfs, folder)
        }
    }
}
