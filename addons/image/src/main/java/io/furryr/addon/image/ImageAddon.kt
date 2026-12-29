package io.furryr.addon.image

import android.os.Build
import io.furryr.file.addon.Addon
import io.furryr.file.addon.App
import io.furryr.file.addon.api.FactoryBinding
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FilePreviewBinding
import io.furryr.file.addon.api.FolderIcons
import java.io.File

/** Image MIME types the viewer and its preview provider can decode. */
internal val IMAGE_MIMES: List<String> = buildList {
    addAll(listOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp"))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        add("image/heic")
        add("image/heif")
    }
}

/** Video MIME types handed to Android's VideoView / MediaPlayer. */
internal val VIDEO_MIMES: List<String> = listOf(
    "video/mp4",
    "video/x-matroska",
    "video/webm",
    "video/quicktime",
    "video/x-msvideo",
    "video/x-ms-wmv",
    "video/x-flv",
    "video/3gpp",
    "video/mpeg",
)

/**
 * Raster image viewing as an open-with addon. The renderer decodes through
 * Android's image stack and never copies file bytes into app storage; only a
 * short-lived cache file bridges sequential and seekable sources.
 */
class ImageAddon : Addon {
    override fun register(app: App) {
        ImageText.install(app)
        val preview = ImagePreviewProvider()
        for (mime in IMAGE_MIMES) {
            app.fileIcon(
                FileIconBinding(
                    mime = mime,
                    icon = ImageIcons.Image,
                    tint = FileIconTint.Tertiary,
                ),
            )
            app.factory(
                FactoryBinding(
                    mime = mime,
                    bind = { ImageFactory() },
                ),
            )
            app.filePreview(FilePreviewBinding(mime = mime, provider = preview))
        }
        for (mime in VIDEO_MIMES) {
            app.fileIcon(
                FileIconBinding(
                    mime = mime,
                    icon = FolderIcons.VideoFile,
                    tint = FileIconTint.Tertiary,
                ),
            )
            app.factory(
                FactoryBinding(
                    mime = mime,
                    bind = { VideoFactory() },
                ),
            )
        }
        app.clearData {
            File(app.context.cacheDir, "image").deleteRecursively()
            File(app.context.cacheDir, "video").deleteRecursively()
        }
    }
}
