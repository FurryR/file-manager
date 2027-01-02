package io.furryr.file.addon.api

import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import io.furryr.file.core.ContentKind
import io.furryr.file.core.ContentTypes
import io.furryr.file.core.MimeType
import io.furryr.file.core.VFile
import io.furryr.file.core.VNode
import io.furryr.file.core.model.FileEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PREVIEW_CACHE_BYTES = 2 * 1024 * 1024
private const val OVERLAY_CACHE_BYTES = 1 * 1024 * 1024

private fun imageBitmapBytes(value: ImageBitmap): Int =
    value.width.coerceAtLeast(0) * value.height.coerceAtLeast(0) * 4

/** Semantic color role a file icon uses; resolved against the active Material theme. */
enum class FileIconTint {
    Primary,
    Secondary,
    Tertiary,
    OnSurfaceVariant,
}

@Composable
fun FileIconTint.color(): Color {
    val scheme = MaterialTheme.colorScheme
    return when (this) {
        FileIconTint.Primary -> scheme.primary
        FileIconTint.Secondary -> scheme.secondary
        FileIconTint.Tertiary -> scheme.tertiary
        FileIconTint.OnSurfaceVariant -> scheme.onSurfaceVariant
    }
}

/** The default glyph and tone for one file (or folder). */
data class FileIconSpec(
    val icon: ImageVector,
    val tint: FileIconTint,
)

/**
 * An addon's icon override. File icons match [mime]; directory icons match
 * [directory] and, when [scheme] is set, a folder source scheme. Higher
 * [priority] wins; a later registration wins a tie.
 */
data class FileIconBinding(
    val mime: String? = null,
    val directory: Boolean = false,
    val scheme: String? = null,
    val priority: Int = 0,
    val icon: ImageVector,
    val tint: FileIconTint = FileIconTint.OnSurfaceVariant,
)

/** One asynchronous preview request for a file row or another file surface. */
data class FilePreviewRequest(
    val context: Context,
    val world: AppWorld?,
    val file: VFile,
    val mime: MimeType,
    val requestedSize: Int,
    val modifiedAt: Long = 0L,
    val fileSize: Long = -1L,
)

/** Produces an optional raster preview; throwing or returning null keeps the fallback icon. */
fun interface FilePreviewProvider {
    suspend fun preview(request: FilePreviewRequest): ImageBitmap?
}

/** A preview provider registered for one exact MIME type. */
data class FilePreviewBinding(
    val mime: MimeType,
    val priority: Int = 0,
    val provider: FilePreviewProvider,
)

/** One asynchronous corner-badge request for a file or folder row icon. */
data class FileIconOverlayRequest(
    val context: Context,
    val world: AppWorld?,
    val entry: FileEntry,
)

/** Produces an optional corner badge; throwing or returning null keeps the icon unchanged. */
fun interface FileIconOverlayProvider {
    suspend fun overlay(request: FileIconOverlayRequest): ImageBitmap?

    /** Stable cache key for sharing one badge across entries; null falls back to the path. */
    fun cacheKey(request: FileIconOverlayRequest): String? = null
}

/** A corner-badge provider hosted by an addon; higher [priority] is tried first. */
data class FileIconOverlayBinding(
    val priority: Int = 0,
    val provider: FileIconOverlayProvider,
)

/**
 * The one file-visual registry shared by the shell and addons.
 *
 * Built-in icons are selected by MIME (folders use the directory key and
 * their source scheme), while addons may override either an icon or register
 * an async preview provider for a MIME. Callers show [FileIconSpec] first and
 * let [FilePreviewIcon] replace it when a preview arrives from
 * [loadPreview]; previews are cached per file version.
 */
object FileIconRegistry {
    const val DIRECTORY_MIME: String = "inode/directory"

    private val previewCache = object : LruCache<String, ImageBitmap>(PREVIEW_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = imageBitmapBytes(value)
    }
    private val overlayCache = object : LruCache<String, ImageBitmap>(OVERLAY_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = imageBitmapBytes(value)
    }

    internal fun clearPreviewCache() {
        previewCache.evictAll()
        overlayCache.evictAll()
    }

    /** Resolve the default/override icon for a file or folder. */
    fun resolve(
        mime: MimeType? = null,
        name: String? = null,
        isDirectory: Boolean = false,
        scheme: String? = null,
    ): FileIconSpec {
        val normalized = ContentTypes.normalizeMime(mime)
        if (isDirectory || normalized == DIRECTORY_MIME) return resolveDirectory(scheme)
        val resolvedMime = normalized ?: name?.let(ContentTypes::fromName)
        addonIcon(resolvedMime, directory = false, scheme = null)?.let { return it }
        return defaultFileIcon(resolvedMime, name)
    }

    /** Resolve the icon for a directory at [scheme], including plugin-contributed folder icons. */
    fun resolveDirectory(scheme: String? = null): FileIconSpec {
        addonIcon(null, directory = true, scheme = scheme)?.let { return it }
        return FileIconSpec(FolderIcons.Folder, FileIconTint.Primary)
    }

    /** True when any loaded addon currently offers a preview for [mime]. */
    fun hasPreview(mime: MimeType?): Boolean = previewEntry(ContentTypes.normalizeMime(mime)) != null

    /** True when any loaded addon currently offers an icon corner badge. */
    fun hasOverlay(): Boolean = AddonBindings.fileIconOverlays().isNotEmpty()

    /**
     * Load (or reuse) an addon overlay. Cancellation propagates; provider
     * errors are treated as "no overlay" so the fallback icon stays visible.
     */
    suspend fun loadOverlay(request: FileIconOverlayRequest): ImageBitmap? {
        val bindings = AddonBindings.fileIconOverlays()
        if (bindings.isEmpty()) return null
        val application = request.context.applicationContext ?: request.context
        val effective = if (application === request.context) request else request.copy(context = application)
        for ((_, binding) in bindings.sortedByDescending { it.second.priority }) {
            val sharedKey = binding.provider.cacheKey(effective)
            val entryKey = sharedKey ?: buildString {
                append(request.entry.path)
                append(':').append(request.entry.isDirectory)
            }
            val cacheKey = buildString {
                append(System.identityHashCode(binding.provider))
                append(':').append(request.world?.id)
                append(':').append(entryKey)
            }
            overlayCache.get(cacheKey)?.let { return it }
            val result = try {
                withContext(Dispatchers.IO) { binding.provider.overlay(effective) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (error is VirtualMachineError || error is ThreadDeath) throw error
                null
            }
            if (result != null) {
                overlayCache.put(cacheKey, result)
                return result
            }
        }
        return null
    }

    /**
     * Load (or reuse) an addon preview. Cancellation propagates; provider
     * errors are treated as "no preview" so the fallback icon stays visible.
     */
    suspend fun loadPreview(request: FilePreviewRequest): ImageBitmap? {
        val mime = ContentTypes.normalizeMime(request.mime) ?: return null
        val entry = previewEntry(mime) ?: return null
        val cacheKey = buildString {
            append(System.identityHashCode(entry.second.provider))
            append(':').append(mime)
            append(':').append(request.world?.id)
            append(':').append(request.file.path)
            append(':').append(request.modifiedAt)
            append(':').append(request.fileSize)
            append(':').append(request.requestedSize)
        }
        previewCache.get(cacheKey)?.let { return it }
        val application = request.context.applicationContext ?: request.context
        val effective = if (application === request.context) request else request.copy(context = application)
        val result = try {
            withContext(Dispatchers.IO) { entry.second.provider.preview(effective) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (error is VirtualMachineError || error is ThreadDeath) throw error
            null
        }
        if (result != null) previewCache.put(cacheKey, result)
        return result
    }

    private fun previewEntry(mime: String?): Pair<String, FilePreviewBinding>? {
        if (mime == null) return null
        var best: Pair<String, FilePreviewBinding>? = null
        var bestPriority = Int.MIN_VALUE
        for (entry in AddonBindings.filePreviews()) {
            val key = ContentTypes.normalizeMime(entry.second.mime) ?: continue
            if (key != mime) continue
            if (entry.second.priority >= bestPriority) {
                best = entry
                bestPriority = entry.second.priority
            }
        }
        return best
    }

    private fun addonIcon(mime: String?, directory: Boolean, scheme: String?): FileIconSpec? {
        var best: FileIconBinding? = null
        var bestPriority = Int.MIN_VALUE
        var bestSpecific = false
        for ((_, binding) in AddonBindings.fileIcons()) {
            val bindingDirectory = binding.directory ||
                ContentTypes.normalizeMime(binding.mime) == DIRECTORY_MIME
            if (bindingDirectory != directory) continue
            if (directory) {
                if (binding.scheme != null && binding.scheme != scheme) continue
                val specific = binding.scheme != null
                if (binding.priority < bestPriority) continue
                if (binding.priority == bestPriority && bestSpecific && !specific) continue
                best = binding
                bestPriority = binding.priority
                bestSpecific = specific
            } else {
                val key = ContentTypes.normalizeMime(binding.mime) ?: continue
                if (key != mime) continue
                if (binding.priority >= bestPriority) {
                    best = binding
                    bestPriority = binding.priority
                }
            }
        }
        return best?.let { FileIconSpec(it.icon, it.tint) }
    }

    /**
     * Only icons that belong to no addon stay here: media/PDF fallbacks and the
     * generic file/folder glyph. Code, text, archives, images and APKs are
     * registered by the addons that own those formats.
     */
    private fun defaultFileIcon(mime: String?, name: String?): FileIconSpec {
        val normalized = mime ?: name?.let(ContentTypes::fromName)
        return when (ContentTypes.kindOf(normalized, name.orEmpty())) {
            ContentKind.VIDEO -> FileIconSpec(FolderIcons.VideoFile, FileIconTint.Tertiary)
            ContentKind.AUDIO -> FileIconSpec(FolderIcons.AudioFile, FileIconTint.Tertiary)
            ContentKind.PDF -> FileIconSpec(FolderIcons.PictureAsPdf, FileIconTint.OnSurfaceVariant)
            else -> FileIconSpec(FolderIcons.Description, FileIconTint.OnSurfaceVariant)
        }
    }
}

private data class PreviewKey(
    val path: String,
    val modifiedAt: Long,
    val size: Long,
    val worldId: String,
    val revision: Int,
    val node: VNode?,
    val previewSize: Int,
)

/**
 * A file row icon that shows the registry's default glyph immediately, then
 * swaps to an asynchronously produced preview when one is available.
 */
@Composable
fun FilePreviewIcon(
    entry: FileEntry,
    node: VNode?,
    worldId: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val revision = AddonBindings.revision
    val context = LocalContext.current
    val density = LocalDensity.current
    val previewSize = with(density) { 24.dp.roundToPx() }.coerceAtLeast(16)
    val mime = remember(entry.name, revision) { ContentTypes.fromName(entry.name) }
    val spec = remember(entry.name, entry.isDirectory, mime, revision) {
        FileIconRegistry.resolve(
            mime = mime,
            name = entry.name,
            isDirectory = entry.isDirectory,
        )
    }
    val world = remember(worldId, revision) { FileWorlds.find(worldId) }
    val previewKey = PreviewKey(
        entry.path,
        entry.modifiedAt,
        entry.size,
        worldId,
        revision,
        node,
        previewSize,
    )
    val preview by produceState<ImageBitmap?>(initialValue = null, key1 = previewKey) {
        if (entry.isDirectory) return@produceState
        val file = node as? VFile ?: return@produceState
        val resolvedMime = mime ?: return@produceState
        if (!FileIconRegistry.hasPreview(resolvedMime)) return@produceState
        value = FileIconRegistry.loadPreview(
            FilePreviewRequest(
                context = context.applicationContext ?: context,
                world = world,
                file = file,
                mime = resolvedMime,
                requestedSize = previewSize,
                modifiedAt = entry.modifiedAt,
                fileSize = entry.size,
            ),
        )
    }
    val overlay by produceState<ImageBitmap?>(initialValue = null, key1 = previewKey) {
        if (!entry.isDirectory || !FileIconRegistry.hasOverlay()) return@produceState
        value = FileIconRegistry.loadOverlay(
            FileIconOverlayRequest(
                context = context.applicationContext ?: context,
                world = world,
                entry = entry,
            ),
        )
    }
    val badgeBackground = MaterialTheme.colorScheme.surface
    Box(
        modifier = modifier
            .size(24.dp)
            .drawWithContent {
                drawContent()
                val badge = overlay
                if (badge != null) {
                    val outer = 12.dp.toPx()
                    val inset = 1.dp.toPx()
                    val left = size.width - outer
                    val top = size.height - outer
                    drawRoundRect(
                        color = badgeBackground,
                        topLeft = Offset(left, top),
                        size = Size(outer, outer),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                    val imageSize = (outer - inset * 2).coerceAtLeast(1f)
                    val imageRect = Rect(left + inset, top + inset, left + outer - inset, top + outer - inset)
                    val clip = Path().apply {
                        addRoundRect(RoundRect(imageRect, CornerRadius(2.dp.toPx())))
                    }
                    clipPath(clip) {
                        drawImage(
                            image = badge,
                            dstOffset = IntOffset(imageRect.left.roundToInt(), imageRect.top.roundToInt()),
                            dstSize = IntSize(imageSize.roundToInt().coerceAtLeast(1), imageSize.roundToInt().coerceAtLeast(1)),
                            filterQuality = FilterQuality.High,
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = preview
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp)),
            )
        } else {
            Icon(
                imageVector = spec.icon,
                contentDescription = contentDescription,
                tint = spec.tint.color(),
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
