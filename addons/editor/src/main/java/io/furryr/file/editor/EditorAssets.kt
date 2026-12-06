package io.furryr.file.editor

import android.content.res.AssetManager

/**
 * The addon's assets (`editor/...`, `lsp/...`) plus the host APK's, merged by
 * the addon runtime. `context.assets` only sees the host, so grammar and
 * catalog reads go through this one manager.
 */
object EditorAssets {
    @Volatile
    private var assets: AssetManager? = null

    fun install(value: AssetManager) {
        assets = value
    }

    fun open(path: String): java.io.InputStream = manager().open(path)

    fun manager(): AssetManager =
        assets ?: error("Editor assets are not installed")
}
