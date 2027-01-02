package io.furryr.addon.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.furryr.file.addon.api.ClipboardEntry
import io.furryr.file.addon.api.Factory
import io.furryr.file.addon.api.FactoryMetadata
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.addon.api.PageSession
import io.furryr.file.addon.api.PageState
import io.furryr.file.addon.api.RenderCapabilities
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.addon.api.RendererMenuItem
import io.furryr.file.addon.api.RendererPath
import io.furryr.file.addon.api.SessionView
import io.furryr.file.core.ContentTypes
import io.furryr.file.core.VFile
import io.furryr.file.core.exception.ErrorPresentation
import io.furryr.file.core.exception.PresentableException
import io.furryr.file.core.source.OpenMode
import io.furryr.file.home.HomeEntry
import io.furryr.file.home.HomeEntryKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MAX_IMAGE_BYTES = 512L * 1024 * 1024
private const val MAX_DECODE_SIDE = 4096
private const val FALLBACK_DECODE_SIDE = 2048
private const val NEIGHBOR_DECODE_SIDE = 1024
private const val THUMBNAIL_SIZE = 96
private const val READ_CHUNK = 128 * 1024

private fun screenMaxSide(context: Context): Int {
    val metrics = context.resources.displayMetrics
    return max(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)
}

private fun initialDecodeSide(context: Context): Int =
    screenMaxSide(context).coerceIn(512, MAX_DECODE_SIDE)

private fun neighborDecodeSide(context: Context): Int =
    (screenMaxSide(context) / 2).coerceIn(512, NEIGHBOR_DECODE_SIDE)

/** Keep a replaced bitmap alive through the next frames, then release its native pixels. */
private fun recycleLater(bitmap: Bitmap?) {
    if (bitmap == null || bitmap.isRecycled) return
    val run = Runnable {
        Choreographer.getInstance().postFrameCallback {
            Choreographer.getInstance().postFrameCallback {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) run.run()
    else Handler(Looper.getMainLooper()).post(run)
}

internal class ImageFailure(
    detail: String,
    cause: Throwable? = null,
) : PresentableException(detail, cause) {
    override val presentation: ErrorPresentation = ErrorPresentation.Message(detail)
}

internal class ImagePageState(
    var rotation: Int = 0,
) : PageState()

private data class ImageMeta(
    val width: Int,
    val height: Int,
    val bytes: Long,
    val format: String,
)

private data class DecodedImage(
    val bitmap: Bitmap,
    val width: Int,
    val height: Int,
)

internal class LoadedImage(
    val bitmap: Bitmap,
    val thumbnail: Bitmap,
    val width: Int,
    val height: Int,
    val bytes: Long,
    val format: String,
)

internal class ImageFactory : Factory {
    override val option: FactoryMetadata = FactoryMetadata(
        id = "image",
        label = ImageText.get("open_with_image"),
        icon = PageIcon.Vector(ImageIcons.Image),
    )

    override suspend fun create(file: VFile): Result<RendererBase<*>> =
        Result.success(ImageRenderer(file))
}

internal class ImageRenderer(
    private val file: VFile,
    initialState: ImagePageState? = null,
) : RendererBase<ImagePageState>(initialState) {
    override val pagePath: String get() = imageSession.address
    override val pageIcon: PageIcon get() = PageIcon.Vector(ImageIcons.Image)

    private val imageSession: ImageRendererSession get() = session as ImageRendererSession

    override fun createSession(state: ImagePageState?): PageSession<ImagePageState> =
        ImageRendererSession(file, state)

    override suspend fun enter(host: RendererContext) {
        val image = imageSession
        image.useHost(host)
        if (!image.loaded && !image.loading && !image.closed) {
            image.load(requireNotNull(host.context))
        }
        host.commit { h, _, modifier ->
            ImageSessionView(image).Content(h, false, modifier)
        }
        image.startSiblings()
    }
}

internal class ImageRendererSession(
    initialFile: VFile,
    initialState: ImagePageState? = null,
) : PageSession<ImagePageState>(initialState) {
    private val state: ImagePageState = seedState ?: ImagePageState()
    private var host: RendererContext? = null
    private var loadJob: Job? = null
    private var siblingJob: Job? = null
    private var preloadJob: Job? = null
    private var siblingsLoaded = false
    private var loadGeneration = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var siblings by mutableStateOf<List<VFile>>(emptyList())
    private var siblingIndex by mutableIntStateOf(-1)
    private var currentFile by mutableStateOf(initialFile)
    private var neighborLoaded by mutableStateOf<Map<Int, LoadedImage>>(emptyMap())
    private var neighborPreviews by mutableStateOf<Map<Int, ImageBitmap>>(emptyMap())
    private var currentBitmap: Bitmap? = null
    private var currentThumbnail: Bitmap? = null

    var image by mutableStateOf<ImageBitmap?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<Throwable?>(null)
        private set
    var closed = false
        private set
    private var meta: ImageMeta? = null

    private var viewportWidth by mutableIntStateOf(0)
    private var viewportHeight by mutableIntStateOf(0)
    private var fitScale by mutableFloatStateOf(1f)
    private var minScale by mutableFloatStateOf(0.5f)
    private var maxScale by mutableFloatStateOf(1f)

    var scale by mutableFloatStateOf(1f)
        private set
    var offsetX by mutableFloatStateOf(0f)
        private set
    var offsetY by mutableFloatStateOf(0f)
        private set
    var rotation by mutableIntStateOf(normalizeRotation(state.rotation))
        private set

    override val address: String get() = currentFile.path.toString()
    override val title: String get() = currentFile.name
    override val consumesEdgeGestures: Boolean get() = true

    override val visitEntry: HomeEntry?
        get() = if (image != null && error == null) {
            val address = address
            HomeEntry(HomeEntryKind.FILE, address, currentFile.name, address)
        } else null

    override val capabilities: RenderCapabilities
        get() {
            val folder = currentFile.parent
            val host = host
            val up = if (folder == null || host == null) null else {
                {
                    host.scope.launch {
                        try {
                            host.open(host.opener.route(folder))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            host.reportError(failure)
                        }
                    }
                    Unit
                }
            }
            return RenderCapabilities(up = up)
        }

    fun useHost(value: RendererContext) {
        host = value
    }

    fun startSiblings() {
        if (siblingsLoaded || siblingJob?.isActive == true) return
        val parent = currentFile.parent ?: run {
            siblingsLoaded = true
            return
        }
        siblingJob = scope.launch {
            val nodes = withContext(Dispatchers.IO) {
                parent.listWithNodes().getOrNull()?.second.orEmpty()
            }
            val images = nodes.filterIsInstance<VFile>().filter { node ->
                ContentTypes.fromName(node.name) in IMAGE_MIMES
            }
            if (images.isNotEmpty()) {
                val currentAddress = currentFile.path.toString()
                siblings = images
                siblingIndex = images.indexOfFirst { it.path.toString() == currentAddress }
            }
            siblingsLoaded = true
        }
    }

    fun prepareNeighborsForSwipe() {
        if (closed || preloadJob?.isActive == true || neighborLoaded.isNotEmpty()) return
        if (!siblingsLoaded || siblingIndex < 0) return
        preloadNeighbors()
    }

    fun clearNeighborPreviews() {
        clearNeighbors()
    }

    private fun preloadNeighbors() {
        val context = host?.context?.applicationContext ?: return
        val index = siblingIndex
        if (index < 0) return
        val targets = listOf(-1, 1).mapNotNull { step ->
            siblings.getOrNull(index + step)?.let { step to it }
        }
        if (targets.isEmpty()) return
        val ownerAddress = currentFile.path.toString()
        val maxSide = neighborDecodeSide(context)
        preloadJob?.cancel()
        preloadJob = scope.launch {
            val loaded = LinkedHashMap<Int, LoadedImage>()
            for ((step, node) in targets) {
                val result = runCatching {
                    readImage(context, node, maxDecodeSide = maxSide, includeThumbnail = true)
                }.getOrNull() ?: continue
                if (closed || currentFile.path.toString() != ownerAddress) {
                    releaseLoadedImage(result)
                    return@launch
                }
                loaded[step] = result
                neighborLoaded = loaded.toMap()
                neighborPreviews = loaded.mapValues { it.value.bitmap.asImageBitmap() }
            }
        }
    }

    private fun clearNeighbors() {
        preloadJob?.cancel()
        preloadJob = null
        val loaded = neighborLoaded
        neighborLoaded = emptyMap()
        neighborPreviews = emptyMap()
        for (value in loaded.values) {
            if (value.bitmap !== currentBitmap && value.bitmap !== currentThumbnail) {
                recycleLater(value.bitmap)
            }
            if (value.thumbnail !== value.bitmap &&
                value.thumbnail !== currentBitmap &&
                value.thumbnail !== currentThumbnail
            ) {
                recycleLater(value.thumbnail)
            }
        }
    }

    private fun releaseLoadedImage(value: LoadedImage) {
        if (value.bitmap !== currentBitmap && value.bitmap !== currentThumbnail) {
            recycleLater(value.bitmap)
        }
        if (value.thumbnail !== value.bitmap &&
            value.thumbnail !== currentBitmap &&
            value.thumbnail !== currentThumbnail
        ) {
            recycleLater(value.thumbnail)
        }
    }

    private fun replaceCurrent(bitmap: Bitmap?, thumbnail: Bitmap?) {
        val oldBitmap = currentBitmap
        val oldThumbnail = currentThumbnail
        currentBitmap = bitmap
        currentThumbnail = thumbnail
        image = bitmap?.asImageBitmap()
        if (oldBitmap != null && oldBitmap !== oldThumbnail && oldBitmap !== bitmap) {
            recycleLater(oldBitmap)
        }
    }

    fun canStep(step: Int): Boolean {
        val index = siblings.indexOfFirst { it.path.toString() == currentFile.path.toString() }
        return index >= 0 && index + step in siblings.indices
    }

    fun neighborBitmap(step: Int): ImageBitmap? = neighborPreviews[step]

    fun setViewport(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (width == viewportWidth && height == viewportHeight) return
        viewportWidth = width
        viewportHeight = height
        fit()
    }

    suspend fun load(context: Context) {
        if (loading || closed) return
        val generation = ++loadGeneration
        loading = true
        error = null
        reportProgress(0)
        try {
            val loadedImage = readImage(
                context.applicationContext,
                currentFile,
                maxDecodeSide = initialDecodeSide(context),
            ) { percent ->
                reportProgress(percent)
            }
            if (closed || generation != loadGeneration) {
                releaseLoadedImage(loadedImage)
                return
            }
            replaceCurrent(loadedImage.bitmap, loadedImage.thumbnail)
            meta = ImageMeta(loadedImage.width, loadedImage.height, loadedImage.bytes, loadedImage.format)
            state.rotation = rotation
            loaded = true
            host?.updatePageIcon(PageIcon.Bitmap(loadedImage.thumbnail.asImageBitmap()))
            fit()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            if (generation != loadGeneration || closed) return
            if (failure is VirtualMachineError && failure !is OutOfMemoryError) throw failure
            replaceCurrent(null, null)
            error = failure as? ImageFailure ?: ImageFailure(ImageText.get("image_open_failed"), failure)
            loaded = true
            meta = null
        } finally {
            if (generation == loadGeneration) {
                loading = false
                host?.setProgress(null)
            }
        }
    }

    fun retry() {
        val host = host ?: return
        val context = host.context ?: return
        if (loading || closed) return
        loadJob?.cancel()
        error = null
        replaceCurrent(null, null)
        clearNeighbors()
        meta = null
        loaded = false
        loadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            load(context)
        }
    }

    val isAtFit: Boolean get() = scale <= fitScale * 1.05f

    fun finishSwipe(step: Int): Boolean {
        val oldAddress = currentFile.path.toString()
        val index = siblings.indexOfFirst { it.path.toString() == oldAddress }
        val targetIndex = index + step
        if (index < 0 || targetIndex !in siblings.indices) return false
        val host = host ?: return false
        val next = siblings[targetIndex]
        val held = neighborLoaded
        val preview = held[step]
        preloadJob?.cancel()
        preloadJob = null
        loadJob?.cancel()
        loadJob = null
        loadGeneration++
        siblingIndex = targetIndex
        currentFile = next
        neighborLoaded = emptyMap()
        neighborPreviews = emptyMap()
        for ((key, value) in held) {
            if (key != step || value !== preview) releaseLoadedImage(value)
        }
        state.rotation = 0
        rotation = 0
        error = null
        loading = false
        scale = 1f
        offsetX = 0f
        offsetY = 0f
        if (preview != null) {
            replaceCurrent(preview.bitmap, preview.thumbnail)
            meta = ImageMeta(preview.width, preview.height, preview.bytes, preview.format)
            loaded = true
            host.updatePageIcon(PageIcon.Bitmap(preview.thumbnail.asImageBitmap()))
            fit()
        } else {
            replaceCurrent(null, null)
            meta = null
            loaded = false
        }
        // Replace the current stop so Back still returns to the folder.
        host.onPageVisited(next.path.toString(), replacePrevious = oldAddress)
        host.updateTitle(next.name)
        loadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            load(host.context ?: return@launch)
        }
        return true
    }

    private suspend fun reportProgress(percent: Int) {
        val host = host ?: return
        withContext(Dispatchers.Main.immediate) {
            if (this@ImageRendererSession.host === host) host.setProgress(percent)
        }
    }

    private fun updateScaleLimits() {
        val image = image ?: return
        val width = image.width.toFloat()
        val height = image.height.toFloat()
        val rotatedWidth = if (rotation % 180 == 0) width else height
        val rotatedHeight = if (rotation % 180 == 0) height else width
        val vw = viewportWidth.toFloat()
        val vh = viewportHeight.toFloat()
        fitScale = if (vw > 0f && vh > 0f && rotatedWidth > 0f && rotatedHeight > 0f) {
            min(vw / rotatedWidth, vh / rotatedHeight)
        } else {
            1f
        }
        minScale = min(fitScale, 1f) * 0.5f
        maxScale = max(max(fitScale, 1f), fitScale * 8f).coerceAtMost(32f).coerceAtLeast(fitScale)
    }

    fun fit() {
        updateScaleLimits()
        scale = if (image != null && viewportWidth > 0 && viewportHeight > 0) fitScale else 1f
        offsetX = 0f
        offsetY = 0f
        clamp()
    }

    fun actualSize() {
        if (image == null) return
        updateScaleLimits()
        scale = 1f.coerceIn(minScale, maxScale)
        offsetX = 0f
        offsetY = 0f
        clamp()
    }

    fun rotate(delta: Int) {
        if (image == null) return
        val relative = if (fitScale > 0f) (scale / fitScale).coerceAtLeast(0.01f) else 1f
        val step = normalizeRotation(delta)
        val oldX = offsetX
        val oldY = offsetY
        when (step) {
            90 -> {
                offsetX = -oldY
                offsetY = oldX
            }
            180 -> {
                offsetX = -oldX
                offsetY = -oldY
            }
            270 -> {
                offsetX = oldY
                offsetY = -oldX
            }
        }
        rotation = normalizeRotation(rotation + delta)
        state.rotation = rotation
        updateScaleLimits()
        scale = (fitScale * relative).coerceIn(minScale, maxScale)
        clamp()
    }

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        if (image == null || viewportWidth == 0 || viewportHeight == 0) return
        if (!centroid.x.isFinite() || !centroid.y.isFinite()) return
        if (!zoom.isFinite() || zoom <= 0f || !pan.x.isFinite() || !pan.y.isFinite()) return
        val oldScale = scale
        val nextScale = (oldScale * zoom).coerceIn(minScale, maxScale)
        val ratio = if (oldScale > 0f) nextScale / oldScale else 1f
        val centerX = viewportWidth / 2f
        val centerY = viewportHeight / 2f
        val dx = centroid.x - centerX
        val dy = centroid.y - centerY
        scale = nextScale
        offsetX = dx + (offsetX - dx) * ratio + pan.x
        offsetY = dy + (offsetY - dy) * ratio + pan.y
        clamp()
    }

    fun toggleZoom(position: Offset) {
        val image = image ?: return
        if (scale <= fitScale * 1.05f) {
            val target = max(fitScale * 2.5f, 1f).coerceAtMost(maxScale)
            updateScaleLimits()
            val next = target.coerceIn(minScale, maxScale)
            val old = scale
            val ratio = if (old > 0f) next / old else 1f
            val centerX = viewportWidth / 2f
            val centerY = viewportHeight / 2f
            val dx = position.x - centerX
            val dy = position.y - centerY
            scale = next
            offsetX = dx + (offsetX - dx) * ratio
            offsetY = dy + (offsetY - dy) * ratio
            clamp()
        } else {
            fit()
        }
    }

    private fun clamp() {
        val image = image ?: return
        val rotatedWidth = if (rotation % 180 == 0) image.width.toFloat() else image.height.toFloat()
        val rotatedHeight = if (rotation % 180 == 0) image.height.toFloat() else image.width.toFloat()
        val maxX = max(0f, (rotatedWidth * scale - viewportWidth) / 2f)
        val maxY = max(0f, (rotatedHeight * scale - viewportHeight) / 2f)
        offsetX = offsetX.coerceIn(-maxX, maxX)
        offsetY = offsetY.coerceIn(-maxY, maxY)
    }

    override fun pathBar(context: Context): RendererPath {
        val meta = meta
        val detail = if (meta != null) {
            val zoom = (scale * 100f).roundToInt()
            "${meta.width} × ${meta.height} · ${meta.format} · ${formatBytes(meta.bytes)} · $zoom%"
        } else null
        return RendererPath(
            title = currentFile.name,
            caption = detail,
            editText = address,
        )
    }

    override fun menuItems(context: Context): List<RendererMenuItem> = buildList {
        val entry = visitEntry
        val host = host
        val bookmarks = host?.bookmarks
        if (host != null) {
            add(
                RendererMenuItem(
                    title = ImageText.get("select_here"),
                    icon = FolderIcons.SelectAll,
                    enabled = !host.clipboardInTransfer,
                    priority = 500,
                    onClick = {
                        host.showFileMenu(listOf(ClipboardEntry(currentFile, currentFile.name)))
                    },
                ),
            )
        }
        if (entry != null && bookmarks != null) {
            val bookmarked = bookmarks.isBookmarked(entry)
            add(
                RendererMenuItem(
                    title = ImageText.get(if (bookmarked) "bookmark_remove" else "bookmark_add"),
                    icon = if (bookmarked) FolderIcons.Star else FolderIcons.StarBorder,
                    priority = 700,
                    onClick = { bookmarks.toggle(entry) },
                ),
            )
        }
        if (image == null) return@buildList
        add(
            RendererMenuItem(
                title = ImageText.get("image_view"),
                icon = ImageIcons.Image,
                priority = 600,
                children = listOf(
                    RendererMenuItem(
                        title = ImageText.get("image_fit"),
                        icon = ImageIcons.FitScreen,
                        priority = 400,
                        onClick = ::fit,
                    ),
                    RendererMenuItem(
                        title = ImageText.get("image_actual_size"),
                        icon = ImageIcons.ActualSize,
                        priority = 300,
                        onClick = ::actualSize,
                    ),
                    RendererMenuItem(
                        title = ImageText.get("image_rotate_left"),
                        icon = ImageIcons.RotateLeft,
                        priority = 200,
                        onClick = { rotate(-90) },
                    ),
                    RendererMenuItem(
                        title = ImageText.get("image_rotate_right"),
                        icon = ImageIcons.RotateRight,
                        priority = 100,
                        onClick = { rotate(90) },
                    ),
                ),
            ),
        )
    }

    override fun reset() {
        host = null
        preloadJob?.cancel()
        preloadJob = null
        loadJob?.cancel()
        loadJob = null
        if (loading) loading = false
        clearNeighbors()
    }

    override fun dispose() {
        closed = true
        host = null
        loadGeneration++
        loadJob?.cancel()
        loadJob = null
        siblingJob?.cancel()
        siblingJob = null
        preloadJob?.cancel()
        preloadJob = null
        scope.cancel()
        clearNeighbors()
        replaceCurrent(null, null)
        meta = null
    }
}

internal class ImageSessionView(
    private val session: ImageRendererSession,
) : SessionView {
    @Composable
    override fun Content(host: RendererContext, darkTheme: Boolean, modifier: Modifier) {
        session.useHost(host)
        ImageContent(session, host, modifier)
    }
}

private suspend fun animateSwipeOffset(
    from: Float,
    to: Float,
    durationMs: Long,
    update: (Float) -> Unit,
) {
    val start = withFrameNanos { it }
    if (durationMs <= 0L) {
        update(to)
        return
    }
    while (true) {
        val now = withFrameNanos { it }
        val fraction = ((now - start) / 1_000_000f / durationMs).coerceIn(0f, 1f)
        val eased = 1f - (1f - fraction) * (1f - fraction) * (1f - fraction)
        update(from + (to - from) * eased)
        if (fraction >= 1f) break
    }
}

@Composable
private fun ImageContent(
    session: ImageRendererSession,
    host: RendererContext,
    modifier: Modifier,
) {
    val error = session.error
    if (error != null) {
        Box(modifier.fillMaxSize()) {
            host.ErrorContent(error) { session.retry() }
        }
        return
    }
    val image = session.image
    if (image == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    val background = MaterialTheme.colorScheme.surface
    var dragOffset by remember(session) { mutableFloatStateOf(0f) }
    var swipeJob by remember(session) { mutableStateOf<Job?>(null) }
    val uiScope = rememberCoroutineScope()
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(background)
            .onSizeChanged { session.setViewport(it.width, it.height) }
            .pointerInput(session) {
                detectTapGestures(onDoubleTap = { session.toggleZoom(it) })
            }
            .pointerInput(session) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    swipeJob?.cancel()
                    swipeJob = null
                    dragOffset = 0f
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    var multiTouch = false
                    var moved = false
                    var swiping = false
                    var neighborRequested = false
                    var totalPan = Offset.Zero
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size > 1) multiTouch = true
                        val pan = event.calculatePan()
                        val zoom = event.calculateZoom()
                        val centroid = event.calculateCentroid(useCurrent = false)
                        totalPan += pan
                        if (pressed.isNotEmpty() && !moved && (multiTouch || zoom != 1f ||
                                totalPan.getDistance() > viewConfiguration.touchSlop)
                        ) moved = true
                        if (moved && pressed.isNotEmpty()) {
                            if (!multiTouch && pressed.size <= 1 && session.isAtFit) {
                                swiping = true
                                if (!neighborRequested) {
                                    neighborRequested = true
                                    session.prepareNeighborsForSwipe()
                                }
                                val limit = width * 0.4f
                                dragOffset = totalPan.x.coerceIn(-limit, limit)
                            } else {
                                swiping = false
                                if (dragOffset != 0f) dragOffset = 0f
                                session.transform(centroid, pan, zoom)
                            }
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    val released = dragOffset
                    val step = when {
                        released <= -width * 0.18f -> 1
                        released >= width * 0.18f -> -1
                        else -> 0
                    }
                    if (moved && swiping && !multiTouch && step != 0 && session.canStep(step)) {
                        swipeJob = uiScope.launch {
                            animateSwipeOffset(released, -step * width, 180L) { dragOffset = it }
                            if (!session.finishSwipe(step)) session.clearNeighborPreviews()
                            dragOffset = 0f
                        }
                    } else if (released != 0f) {
                        swipeJob = uiScope.launch {
                            animateSwipeOffset(released, 0f, 160L) { dragOffset = it }
                            if (neighborRequested) session.clearNeighborPreviews()
                        }
                    } else if (neighborRequested) {
                        session.clearNeighborPreviews()
                    }
                }
            },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .graphicsLayer { translationX = dragOffset },
        ) {
            val drag = dragOffset
            val scale = session.scale
            val centerX = size.width / 2f + session.offsetX
            val centerY = size.height / 2f + session.offsetY
            withTransform({
                translate(centerX, centerY)
                rotate(session.rotation.toFloat(), pivot = Offset.Zero)
            }) {
                val width = image.width * scale
                val height = image.height * scale
                drawImage(
                    image = image,
                    dstOffset = IntOffset((-width / 2f).roundToInt(), (-height / 2f).roundToInt()),
                    dstSize = IntSize(max(1, width.roundToInt()), max(1, height.roundToInt())),
                    filterQuality = FilterQuality.Medium,
                )
            }
            if (drag != 0f) {
                val step = if (drag < 0f) 1 else -1
                val neighbor = session.neighborBitmap(step)
                if (neighbor != null) {
                    val fit = min(size.width / neighbor.width, size.height / neighbor.height)
                    val width = neighbor.width * fit
                    val height = neighbor.height * fit
                    val neighborCenterX = size.width / 2f + step * size.width
                    drawImage(
                        image = neighbor,
                        dstOffset = IntOffset(
                            (neighborCenterX - width / 2f).roundToInt(),
                            (size.height / 2f - height / 2f).roundToInt(),
                        ),
                        dstSize = IntSize(max(1, width.roundToInt()), max(1, height.roundToInt())),
                        filterQuality = FilterQuality.Medium,
                    )
                }
            }
        }
    }
}

internal suspend fun readImage(
    context: Context,
    file: VFile,
    maxDecodeSide: Int = MAX_DECODE_SIDE,
    maxBytes: Long = MAX_IMAGE_BYTES,
    includeThumbnail: Boolean = true,
    onProgress: suspend (Int) -> Unit = {},
): LoadedImage = withContext(Dispatchers.IO) {
    val stat = try {
        file.stat().getOrNull()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }
    val knownSize = stat?.size?.takeIf { it > 0 }
    val local = readableLocalFile(file)
    if (local != null && local.length() > maxBytes) {
        throw ImageFailure(ImageText.get("image_too_large"))
    }
    if (local == null && knownSize != null && knownSize > maxBytes) {
        throw ImageFailure(ImageText.get("image_too_large"))
    }
    val directory = File(context.cacheDir, "image")
    if (local == null && !directory.exists() && !directory.mkdirs()) {
        throw ImageFailure(ImageText.get("image_open_failed"))
    }
    val staged = if (local == null) File.createTempFile("source-", ".img", directory) else null
    try {
        var bytes = 0L
        val sourceFile = if (local != null) {
            bytes = local.length()
            if (bytes == 0L) throw ImageFailure(ImageText.get("image_decode_failed"))
            local
        } else {
            val temp = requireNotNull(staged)
            var total = knownSize ?: -1L
            FileOutputStream(temp).use { output ->
                file.open(OpenMode.READ).getOrThrow().use { source ->
                    if (source.size > 0 && (total <= 0 || source.seekable)) total = source.size
                    if (total > maxBytes) throw ImageFailure(ImageText.get("image_too_large"))
                    var offset = 0L
                    var lastPercent = 0
                    while (true) {
                        coroutineContext.ensureActive()
                        val want = if (total > 0) {
                            min(READ_CHUNK.toLong(), total - offset).toInt()
                        } else {
                            READ_CHUNK
                        }
                        if (want <= 0) break
                        val chunk = source.readAt(offset, want)
                        if (chunk.isEmpty()) break
                        if (offset + chunk.size > maxBytes) {
                            throw ImageFailure(ImageText.get("image_too_large"))
                        }
                        output.write(chunk)
                        offset += chunk.size
                        bytes = offset
                        if (total > 0) {
                            val percent = ((offset * 100) / total).toInt().coerceIn(0, 99)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            if (bytes == 0L) throw ImageFailure(ImageText.get("image_decode_failed"))
            temp
        }
        val decoded = decodeImage(sourceFile, maxDecodeSide)
        onProgress(100)
        val mime = stat?.mime ?: ContentTypes.fromName(file.name)
        LoadedImage(
            bitmap = decoded.bitmap,
            thumbnail = if (includeThumbnail) makeThumbnail(decoded.bitmap) else decoded.bitmap,
            width = decoded.width,
            height = decoded.height,
            bytes = bytes,
            format = formatLabel(mime, file.name),
        )
    } finally {
        staged?.delete()
    }
}

internal fun readableLocalFile(file: VFile): File? {
    val path = file.path
    if (path.scheme != null || path.isViewed) return null
    val local = File(path.toLocalPath())
    return local.takeIf { it.isFile && it.canRead() }
}

private fun decodeImage(file: File, maxDecodeSide: Int): DecodedImage {
    val limit = maxDecodeSide.coerceAtLeast(1)
    val fallback = min(limit, FALLBACK_DECODE_SIDE)
    fun attempt(maxSide: Int): DecodedImage = try {
        decodeBest(file, maxSide)
    } catch (failure: OutOfMemoryError) {
        if (maxSide <= fallback) throw failure
        attempt(fallback)
    }
    return attempt(limit)
}

private fun decodeBest(file: File, maxSide: Int): DecodedImage {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        try {
            return decodeWithImageDecoder(file, maxSide)
        } catch (failure: ImageFailure) {
            return try {
                decodeWithBitmapFactory(file, maxSide)
            } catch (_: ImageFailure) {
                throw failure
            }
        }
    }
    return decodeWithBitmapFactory(file, maxSide)
}

@RequiresApi(Build.VERSION_CODES.P)
private fun decodeWithImageDecoder(file: File, maxSide: Int): DecodedImage {
    var width = 0
    var height = 0
    val source = ImageDecoder.createSource(file)
    val bitmap = try {
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { false }
            val size = info.size
            width = size.width
            height = size.height
            if (width <= 0 || height <= 0) throw ImageFailure(ImageText.get("image_decode_failed"))
            val largest = max(width, height)
            if (largest > maxSide) {
                val ratio = maxSide.toFloat() / largest
                decoder.setTargetSize(
                    max(1, (width * ratio).roundToInt()),
                    max(1, (height * ratio).roundToInt()),
                )
            }
        }
    } catch (failure: ImageFailure) {
        throw failure
    } catch (failure: Exception) {
        throw ImageFailure(ImageText.get("image_decode_failed"), failure)
    }
    return DecodedImage(bitmap, width, height)
}

private fun decodeWithBitmapFactory(file: File, maxSide: Int): DecodedImage {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    val rawWidth = bounds.outWidth
    val rawHeight = bounds.outHeight
    if (rawWidth <= 0 || rawHeight <= 0) throw ImageFailure(ImageText.get("image_decode_failed"))
    val orientation = runCatching {
        ExifInterface(file.path).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    var sample = 1
    var largest = max(rawWidth, rawHeight)
    while (largest / sample > maxSide) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = BitmapFactory.decodeFile(file.path, options)
        ?: throw ImageFailure(ImageText.get("image_decode_failed"))
    val bitmap = applyOrientation(decoded, orientation)
    val swapped = orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
        orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        orientation == ExifInterface.ORIENTATION_TRANSVERSE ||
        orientation == ExifInterface.ORIENTATION_ROTATE_270
    return DecodedImage(
        bitmap = bitmap,
        width = if (swapped) rawHeight else rawWidth,
        height = if (swapped) rawWidth else rawHeight,
    )
}

private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(270f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
        else -> return bitmap
    }
    val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (transformed !== bitmap) bitmap.recycle()
    return transformed
}

private fun makeThumbnail(bitmap: Bitmap): Bitmap {
    val largest = max(bitmap.width, bitmap.height)
    if (largest <= THUMBNAIL_SIZE) return bitmap
    val ratio = THUMBNAIL_SIZE.toFloat() / largest
    return Bitmap.createScaledBitmap(
        bitmap,
        max(1, (bitmap.width * ratio).roundToInt()),
        max(1, (bitmap.height * ratio).roundToInt()),
        true,
    )
}

private fun formatLabel(mime: String?, name: String): String {
    val value = mime?.takeUnless { ContentTypes.isGenericMime(it) } ?: ContentTypes.fromName(name)
    val subtype = value?.substringAfter('/', "")?.substringBefore('+')?.trim()
    if (!subtype.isNullOrEmpty()) return subtype.uppercase(Locale.ROOT)
    val extension = name.substringAfterLast('.', "").trim()
    return extension.uppercase(Locale.ROOT).ifEmpty { "IMAGE" }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    val pattern = if (value >= 100.0) "%.0f %s" else "%.1f %s"
    return String.format(Locale.getDefault(), pattern, value, units[index])
}

private fun normalizeRotation(degrees: Int): Int = ((degrees % 360) + 360) % 360
