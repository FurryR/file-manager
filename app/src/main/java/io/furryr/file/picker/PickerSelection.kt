package io.furryr.file.picker

import io.furryr.file.addon.api.Factory
import io.furryr.file.addon.api.FactoryMetadata
import io.furryr.file.addon.api.PickerSelection
import io.furryr.file.core.VFile
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.ui.icons.Icons
import io.furryr.file.addon.api.PageSession
import io.furryr.file.addon.api.PageState
import io.furryr.file.addon.api.RendererContext

internal class PickerSelectFactory(
    private val selection: PickerSelection,
) : Factory {
    override val option: FactoryMetadata = FactoryMetadata(
        id = "picker_select",
        label = "Select",
        icon = PageIcon.Vector(Icons.AutoMirrored.Filled.InsertDriveFile),
    )

    override suspend fun create(file: VFile): Result<RendererBase<*>> {
        selection.select(file)
        return Result.success(PickerSelectRenderer())
    }
}

/** A placeholder renderer: the factory already recorded the selection. */
private class PickerSelectRenderer : RendererBase<PageState>(null) {
    override val pagePath: String = "picker://"
    override val pageIcon: PageIcon get() = PageIcon.Vector(Icons.Default.Language)

    override fun createSession(state: PageState?): PageSession<PageState> =
        object : PageSession<PageState>(null) {
            override fun dispose() = Unit
        }

    override suspend fun enter(host: RendererContext) {
        host.dismissPending()
    }
}
