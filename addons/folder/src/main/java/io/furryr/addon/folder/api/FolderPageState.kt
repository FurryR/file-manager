package io.furryr.addon.folder.api

import io.furryr.file.core.DirectoryStats
import io.furryr.file.core.Path
import io.furryr.file.core.VFolder
import io.furryr.file.addon.api.PageState

class FolderPageState(
    var path: Path,
    var title: String? = null,
    @Transient var cachedInfo: DirectoryStats? = null,
    @Transient var folder: VFolder? = null,
) : PageState() {
    constructor(path: String, title: String? = null) : this(Path.parse(path), title)

    /** A state seeded from its node: path and title come from the folder. */
    constructor(folder: VFolder) : this(
        path = folder.path,
        title = folder.name,
        folder = folder,
    )
}
