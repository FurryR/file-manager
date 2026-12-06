package io.furryr.file.addon.api

import io.furryr.file.core.VFile

/**
 * The picker world's one action: a routed file becomes a selection.
 *
 * The picker shell owns the callback; the world only carries it so a picker
 * world is complete without a second app-side registry.
 */
class PickerSelection {
    @Volatile
    var onSelect: ((VFile) -> Unit)? = null

    fun select(file: VFile) {
        onSelect?.invoke(file)
    }
}
