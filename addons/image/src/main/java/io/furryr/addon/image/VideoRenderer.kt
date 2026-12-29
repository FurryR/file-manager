package io.furryr.addon.image

import android.content.Context
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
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
import kotlin.coroutines.coroutineContext
import kotlin.math.min

private const val VIDEO_READ_CHUNK = 256 * 1024

internal class VideoFailure(detail: String) : PresentableException(detail) {
    override val presentation: ErrorPresentation = ErrorPresentation.Message(detail)
}

internal class VideoPageState : PageState()

internal class VideoFactory : Factory {
    override val option: FactoryMetadata = FactoryMetadata(
        id = "video",
        label = ImageText.get("open_with_video"),
        icon = PageIcon.Vector(FolderIcons.VideoFile),
    )

    override suspend fun create(file: VFile): Result<RendererBase<*>> =
        Result.success(VideoRenderer(file))
}

internal class VideoRenderer(private val file: VFile) : RendererBase<VideoPageState>() {
    override val pagePath: String =
        runCatching { file.path.toString() }.getOrNull() ?: file.name
    override val pageIcon: PageIcon get() = PageIcon.Vector(FolderIcons.VideoFile)

    private val videoSession: VideoRendererSession get() = session as VideoRendererSession

    override fun createSession(state: VideoPageState?): PageSession<VideoPageState> =
        VideoRendererSession(file)

    override suspend fun enter(host: RendererContext) {
        val video = videoSession
        video.useHost(host)
        if (!video.loaded && !video.loading && !video.closed) {
            video.load(requireNotNull(host.context))
        }
        host.commit { h, _, modifier ->
            VideoSessionView(video).Content(h, false, modifier)
        }
    }
}

internal class VideoRendererSession(
    private val file: VFile,
) : PageSession<VideoPageState>() {
    private var host: RendererContext? = null
    private var loadJob: Job? = null
    private var staged: File? = null
    var closed = false
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var videoPath by mutableStateOf<String?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<Throwable?>(null)
        private set

    override val address: String get() = file.path.toString()
    override val title: String get() = file.name
    override val consumesEdgeGestures: Boolean get() = true

    override val visitEntry: HomeEntry?
        get() = if (videoPath != null && error == null) {
            val address = address
            HomeEntry(HomeEntryKind.FILE, address, file.name, address)
        } else null

    override val capabilities: RenderCapabilities
        get() {
            val folder = file.parent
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

    suspend fun load(context: Context) {
        if (loading || closed) return
        loading = true
        error = null
        host?.setProgress(0)
        try {
            val path = withContext(Dispatchers.IO) {
                val local = readableLocalFile(file)
                if (local != null) return@withContext local.absolutePath
                val directory = File(context.cacheDir, "video")
                if (!directory.exists() && !directory.mkdirs()) {
                    throw VideoFailure(ImageText.get("video_open_failed"))
                }
                val target = File.createTempFile("source-", ".video", directory)
                staged?.delete()
                staged = target
                try {
                    val stat = runCatching { file.stat().getOrNull() }.getOrNull()
                    val total = stat?.size?.takeIf { it > 0 } ?: -1L
                    var offset = 0L
                    var lastPercent = 0
                    FileOutputStream(target).use { output ->
                        file.open(OpenMode.READ).getOrThrow().use { source ->
                            val totalBytes = if (source.size > 0 && source.seekable) source.size else total
                            while (true) {
                                coroutineContext.ensureActive()
                                val want = if (totalBytes > 0) {
                                    min(VIDEO_READ_CHUNK.toLong(), totalBytes - offset).toInt()
                                } else VIDEO_READ_CHUNK
                                if (want <= 0) break
                                val chunk = source.readAt(offset, want)
                                if (chunk.isEmpty()) break
                                output.write(chunk)
                                offset += chunk.size
                                if (totalBytes > 0) {
                                    val percent = ((offset * 100) / totalBytes).toInt().coerceIn(0, 99)
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        reportProgress(percent)
                                    }
                                }
                            }
                        }
                    }
                    target.absolutePath
                } catch (failure: Throwable) {
                    target.delete()
                    staged = null
                    throw failure
                }
            }
            if (closed) return
            videoPath = path
            loaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            if (closed) return
            if (failure is VirtualMachineError) throw failure
            error = failure as? VideoFailure ?: VideoFailure(ImageText.get("video_open_failed"))
        } finally {
            loading = false
            host?.setProgress(null)
        }
    }

    private suspend fun reportProgress(percent: Int) {
        val host = host ?: return
        withContext(Dispatchers.Main.immediate) {
            if (this@VideoRendererSession.host === host) host.setProgress(percent)
        }
    }

    fun failPlayback() {
        error = VideoFailure(ImageText.get("video_open_failed"))
    }

    fun retry() {
        val host = host ?: return
        val context = host.context ?: return
        if (loading || closed) return
        error = null
        if (videoPath != null) return
        loaded = false
        loadJob?.cancel()
        loadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { load(context) }
    }

    override fun pathBar(context: Context): RendererPath = RendererPath(
        title = file.name,
        editText = address,
    )

    override fun menuItems(context: Context): List<RendererMenuItem> = buildList {
        val entry = visitEntry
        val bookmarks = host?.bookmarks
        if (entry != null && bookmarks != null) {
            val bookmarked = bookmarks.isBookmarked(entry)
            add(
                RendererMenuItem(
                    title = ImageText.get(if (bookmarked) "bookmark_remove" else "bookmark_add"),
                    icon = if (bookmarked) FolderIcons.Star else FolderIcons.StarBorder,
                    onClick = { bookmarks.toggle(entry) },
                ),
            )
        }
    }

    override fun reset() {
        host = null
        loadJob?.cancel()
        loadJob = null
        if (loading) loading = false
    }

    override fun dispose() {
        closed = true
        host = null
        loadJob?.cancel()
        loadJob = null
        staged?.delete()
        staged = null
        videoPath = null
        scope.cancel()
    }
}

internal class VideoSessionView(
    private val session: VideoRendererSession,
) : SessionView {
    @Composable
    override fun Content(host: RendererContext, darkTheme: Boolean, modifier: Modifier) {
        session.useHost(host)
        VideoContent(session, host, modifier)
    }
}

@Composable
private fun VideoContent(
    session: VideoRendererSession,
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
    val path = session.videoPath
    if (path == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    Box(modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { context ->
                VideoView(context).apply {
                    val controller = MediaController(context)
                    controller.setAnchorView(this)
                    setMediaController(controller)
                    setVideoPath(path)
                    setOnPreparedListener { player ->
                        player.isLooping = false
                        start()
                    }
                    setOnErrorListener { _, _, _ ->
                        session.failPlayback()
                        true
                    }
                }
            },
            update = { view ->
                if (view.tag != path) {
                    view.tag = path
                    view.setVideoPath(path)
                    view.start()
                }
            },
            onRelease = { view -> view.stopPlayback() },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
