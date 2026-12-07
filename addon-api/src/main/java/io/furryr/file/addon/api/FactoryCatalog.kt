package io.furryr.file.addon.api

import io.furryr.file.core.FileWorld

/** A generation-owned open-with declaration bound independently for each world. */
data class FactoryBinding(
    /** null registers a chooser-only method instead of a MIME entry. */
    val mime: String? = null,
    val priority: Int = 0,
    val chooserOnly: Boolean = false,
    /** Factories can capture the world they will route in (HTML needs its Vfs). */
    val bind: (FileWorld) -> Factory,
)
