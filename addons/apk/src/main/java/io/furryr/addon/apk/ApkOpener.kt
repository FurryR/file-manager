package io.furryr.addon.apk

import io.furryr.file.addon.api.Factory

import io.furryr.file.addon.api.PageIcon
import io.furryr.file.addon.api.RendererBase
import io.furryr.addon.apk.api.ApkIcons
import io.furryr.file.addon.api.FactoryMetadata
import io.furryr.file.core.VFile

internal class ApkOpener(label: String) : Factory {
    override val option = FactoryMetadata(id = "apk", label = label, icon = PageIcon.Vector(ApkIcons.Android))
    override suspend fun create(file: VFile): Result<RendererBase<*>> = Result.success(ApkRenderer(file))
}
