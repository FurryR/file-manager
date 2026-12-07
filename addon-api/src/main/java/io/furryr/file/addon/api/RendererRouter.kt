package io.furryr.file.addon.api

import io.furryr.file.core.MimeType
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode

/** Routing belongs to one world; implementations must not read file bodies to choose MIME. */
interface RendererRouter {
    val options: List<Factory>
    suspend fun route(node: VNode, mimeHint: MimeType? = null): RendererBase<*>
    fun chooser(file: VFile): RendererBase<*>
    suspend fun archive(file: VFile): Result<VFolder>

    /** Adds one open method; a null MIME or [chooserOnly] means "chooser only". */
    fun register(mime: MimeType?, factory: Factory, priority: Int = 0, chooserOnly: Boolean = false)
}

interface Factory {
    val option: FactoryMetadata
    suspend fun create(file: VFile): Result<RendererBase<*>>
}

data class FactoryMetadata(val id: String, val label: String, val icon: PageIcon)
