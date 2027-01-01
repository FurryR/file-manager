package io.furryr.file.addon.api

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.furryr.file.addon.AddonRegistry

/** SDK binding lookup always follows the currently published generation root. */
object AddonBindings {
    @Volatile
    private var registry: AddonRegistry? = null

    /** Compose-observable generation stamp for file icons and previews. */
    var revision by mutableIntStateOf(0)
        private set

    /** Publish only after the runtime has installed the generation successfully. */
    fun publish(registry: AddonRegistry) {
        this.registry = registry
        revision++
        FileIconRegistry.clearPreviewCache()
    }

    /** Drop generation-owned bindings before shutting down its runtime resources. */
    fun clear() {
        registry = null
        revision++
        FileIconRegistry.clearPreviewCache()
    }

    fun <T : Any> get(type: Class<T>): T? = registry?.binding(type)

    fun fileIcons(): List<Pair<String, FileIconBinding>> = registry?.fileIcons().orEmpty()

    fun filePreviews(): List<Pair<String, FilePreviewBinding>> = registry?.filePreviews().orEmpty()

    fun fileIconOverlays(): List<Pair<String, FileIconOverlayBinding>> =
        registry?.fileIconOverlays().orEmpty()

    val folderFactory: FolderFactory?
        get() = registry?.folderFactory
}
