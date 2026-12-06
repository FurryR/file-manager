package io.furryr.addon.folder.api


/**
 * Inputs the shell supplies to the directory renderer. Entries, selection,
 * sort, filter and scroll live in [FolderListing] (the session); the shell
 * only supplies the location and the navigation highlights.
 */
data class FolderRendererState(
    val path: String,
    val committedPath: String = path,
    val scrollToPath: String? = null,
    val highlightPath: String? = null,
    val highlightDirectory: String? = null,
    val opening: Boolean = false,
)
