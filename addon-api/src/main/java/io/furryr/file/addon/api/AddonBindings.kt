package io.furryr.file.addon.api

import io.furryr.file.addon.AddonRegistry
import io.furryr.file.core.VFolder
import io.furryr.file.core.Vfs

/** SDK binding lookup always follows the currently published generation root. */
object AddonBindings {
    @Volatile
    private var registry: AddonRegistry? = null

    /** Publish only after the runtime has installed the generation successfully. */
    fun publish(registry: AddonRegistry) {
        this.registry = registry
    }

    /** Drop generation-owned bindings before shutting down its runtime resources. */
    fun clear() {
        registry = null
    }

    fun <T : Any> get(type: Class<T>): T? = registry?.binding(type)

    val folderFactory: ((Vfs, VFolder) -> RendererBase<*>)?
        get() = registry?.folderFactory
}

internal class TransferStarter(val start: () -> Unit)
