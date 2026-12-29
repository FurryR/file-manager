package io.furryr.addon.apk

import androidx.compose.ui.graphics.ImageBitmap
import io.furryr.file.addon.api.FilePreviewProvider
import io.furryr.file.addon.api.FilePreviewRequest

/** Reads the launcher icon through the archive view without copying the APK. */
internal class ApkPreviewProvider : FilePreviewProvider {
    override suspend fun preview(request: FilePreviewRequest): ImageBitmap? {
        platformApkIcon(request.context, request.file)?.let { return it }
        val world = request.world ?: return null
        val folder = world.opener.archive(request.file).getOrNull() ?: return null
        return ApkManifest.read(folder).icon
    }
}
