package io.furryr.addon.image

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.furryr.file.addon.api.FilePreviewProvider
import io.furryr.file.addon.api.FilePreviewRequest

/** Decodes a small raster preview for directory rows; the full viewer loads separately. */
internal class ImagePreviewProvider : FilePreviewProvider {
    override suspend fun preview(request: FilePreviewRequest): ImageBitmap? {
        val size = request.requestedSize.coerceIn(16, 512)
        val loaded = readImage(
            context = request.context,
            file = request.file,
            maxDecodeSide = size,
            maxBytes = PREVIEW_MAX_BYTES,
            includeThumbnail = false,
        )
        return loaded.bitmap.asImageBitmap()
    }

    private companion object {
        const val PREVIEW_MAX_BYTES = 256L * 1024 * 1024
    }
}
