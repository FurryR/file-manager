package io.furryr.addon.apk

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import io.furryr.file.core.VFile
import java.io.File

/**
 * Lets the platform resolve adaptive and vector launcher icons for an APK
 * that is directly readable on the local filesystem. Remote/archive files
 * keep using [ApkManifest]'s resource-table reader.
 */
internal fun platformApkIcon(context: Context, file: VFile): ImageBitmap? {
    val path = file.path
    if (path.scheme != null || path.isViewed) return null
    val local = File(path.toLocalPath())
    if (!local.isFile || !local.canRead()) return null
    val packageManager = context.packageManager
    val archive = runCatching {
        packageManager.getPackageArchiveInfo(local.absolutePath, 0)
    }.getOrNull() ?: return null
    val application = archive.applicationInfo ?: return null
    application.sourceDir = local.absolutePath
    application.publicSourceDir = local.absolutePath
    return runCatching {
        application.loadIcon(packageManager).toBitmap(96, 96).asImageBitmap()
    }.getOrNull()
}
