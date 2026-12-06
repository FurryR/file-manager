package io.furryr.file.addon.api

import io.furryr.file.core.FileWorld

/**
 * Process-wide open-with registrations made by addons.
 *
 * A world's [RendererRouter] copies this list when it is built, so a addon
 * registers once at activation and every later world sees the same factories.
 */
data class FactoryBinding(
    /** null registers a chooser-only method instead of a MIME entry. */
    val mime: String? = null,
    val priority: Int = 0,
    val chooserOnly: Boolean = false,
    /** Factories can capture the world they will route in (HTML needs its Vfs). */
    val bind: (FileWorld) -> Factory,
)

object FactoryCatalog {
    private val entries = mutableListOf<FactoryBinding>()

    @Synchronized
    fun register(binding: FactoryBinding) {
        entries += binding
    }

    @Synchronized
    fun snapshot(): List<FactoryBinding> = entries.toList()
}

/** The directory renderer addon publishes its page factory here. */
object FolderPages {
    @Volatile
    var create: ((io.furryr.file.core.Vfs, io.furryr.file.core.VFolder) -> RendererBase<*>)? = null
}
