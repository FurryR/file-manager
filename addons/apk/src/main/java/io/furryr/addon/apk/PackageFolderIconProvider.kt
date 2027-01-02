package io.furryr.addon.apk

import android.content.Context
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import io.furryr.file.addon.api.FileIconOverlayProvider
import io.furryr.file.addon.api.FileIconOverlayRequest
import io.furryr.file.core.Path

/**
 * Adds the owning application's launcher icon to an app's own data, install
 * and external storage folders. The package name comes from the folder path,
 * so no directory listing or extra I/O is needed to identify it.
 */
internal class PackageFolderIconProvider(private val context: Context) : FileIconOverlayProvider {
    private val missing = LruCache<String, Boolean>(64)

    override fun cacheKey(request: FileIconOverlayRequest): String? {
        val entry = request.entry
        if (!entry.isDirectory) return null
        return packageNameForPath(entry.path)
    }

    override suspend fun overlay(request: FileIconOverlayRequest): ImageBitmap? {
        val entry = request.entry
        if (!entry.isDirectory) return null
        val packageName = packageNameForPath(entry.path) ?: return null
        if (missing.get(packageName) == true) return null
        val icon = loadIcon(packageName)
        if (icon == null) missing.put(packageName, true)
        return icon
    }

    private fun loadIcon(packageName: String): ImageBitmap? {
        val drawable = runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()
            ?: return null
        return runCatching { drawable.toBitmap(64, 64).asImageBitmap() }.getOrNull()
    }
}

private val ANDROID_PACKAGE_DIRS = setOf("data", "obb", "media", "sandbox")
private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")

/** The package owning an exact local app folder, or null for any other path. */
internal fun packageNameForPath(path: String): String? {
    val parsed = runCatching { Path.parse(path) }.getOrNull() ?: return null
    if (parsed.scheme != null || parsed.isViewed) return null
    val parts = parsed.segmentList
    if (parts.isEmpty()) return null
    return when {
        // /data/user/<user>/<package> and /data/user_de/<user>/<package>
        parts.size == 4 && parts[0] == "data" &&
            (parts[1] == "user" || parts[1] == "user_de") &&
            parts[2].all { it.isDigit() } -> packageName(parts[3])
        // /data/data/<package>
        parts.size == 3 && parts[0] == "data" && parts[1] == "data" ->
            packageName(parts[2])
        // /data/app/<package-dir> and /data/app/~~<hash>==/<package-dir>
        parts.size == 3 && parts[0] == "data" && parts[1] == "app" ->
            packageNameFromAppDir(parts[2])
        parts.size == 4 && parts[0] == "data" && parts[1] == "app" &&
            parts[2].startsWith("~~") -> packageNameFromAppDir(parts[3])
        // /storage/emulated/<user>/Android/{data,obb,media,sandbox}/<package>
        parts.size == 6 && parts[0] == "storage" && parts[1] == "emulated" &&
            parts[2].all { it.isDigit() } && parts[3] == "Android" &&
            parts[4] in ANDROID_PACKAGE_DIRS -> packageName(parts[5])
        else -> null
    }
}

/** `/data/app` folder names carry a build hash suffix after the package name. */
private fun packageNameFromAppDir(folder: String): String? =
    packageName(folder.substringBefore('-'))

private fun packageName(candidate: String): String? =
    candidate.takeIf { PACKAGE_NAME.matches(it) }
