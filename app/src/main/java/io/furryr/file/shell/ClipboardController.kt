package io.furryr.file.shell

import android.content.Context
import android.widget.Toast
import io.furryr.file.R
import io.furryr.file.addon.api.ClipboardAction
import io.furryr.file.clipboard.ClipboardStore
import io.furryr.file.clipboard.ClipboardTransfer
import io.furryr.file.core.NodeOps
import io.furryr.file.core.runCatchingCancellable
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.model.FileEntry
import io.furryr.file.model.OperationProgress
import io.furryr.file.model.Page
import io.furryr.file.addon.api.SelectCapabilities
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.ui.util.OperationNotification
import io.furryr.file.ui.util.errorText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Selection and clipboard operations for the active tab. The shell keeps the
 * progress state; this controller only runs the transfer and reports back.
 */
internal class ClipboardController(
    private val context: Context,
    private val nodeOps: NodeOps,
    private val scope: CoroutineScope,
    private val currentRenderer: () -> RendererBase<*>?,
    private val currentJob: () -> Job?,
    private val allPages: () -> Sequence<Page>,
    private val onHidden: (Boolean) -> Unit,
    private val onJob: (Job?) -> Unit,
    private val onProgress: (OperationProgress?) -> Unit,
    private val onTaskIds: (List<Long>?) -> Unit,
    private val onRefresh: () -> Unit,
) {
    fun listing(): SelectCapabilities? = currentRenderer()?.capabilities?.select

    fun selectedEntries(): List<FileEntry> = listing()?.selectedEntries.orEmpty()

    fun clearSelection() {
        listing()?.clearSelection()
        if (!ClipboardStore.state.inTransfer) ClipboardStore.clear()
    }

    /** Clear the pending payload and any plain selection left behind. */
    fun clear() {
        ClipboardStore.clear()
        allPages().forEach { page ->
            page.renderer?.capabilities?.select?.clearDisplayedSelection()
        }
    }

    private var transferJob: Job? = null

    /** Run the standard clipboard list into the current renderer's sink. */
    fun paste() {
        val state = ClipboardStore.state
        if (!state.inTransfer) return
        val sink = currentRenderer()?.clipboardSink ?: return
        if (!sink.accepts(state)) return
        val folder = sink.destinationFolder() ?: return
        val operation = state.operation
        val operationTitle = operation?.title
        val isCopy = state.action == ClipboardAction.COPY
        val sourceParent = state.sourceParent
        val targetPath = folder.path.toString()
        // Opening the progress dialog leaves copy/move mode immediately: the
        // frozen payload is in the job below, so the toolbar and selection
        // options must not stay active behind the modal.
        clear()
        onHidden(false)
        val previous = transferJob
        val shellJob = currentJob()
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            onProgress(
                OperationProgress(
                    0, 0, state.entries.firstOrNull()?.name.orEmpty(), isCopy,
                    sourceParent = sourceParent,
                    targetPath = targetPath,
                    title = operationTitle,
                )
            )
            var lastBytes = 0L
            var lastTime = System.currentTimeMillis()
            var speed = 0L
            var failure: Throwable? = null
            var cancelled = false
            fun report(progress: CopyProgress) {
                val now = System.currentTimeMillis()
                val elapsed = now - lastTime
                if (elapsed >= SPEED_SAMPLE_MS) {
                    val delta = progress.copiedBytes - lastBytes
                    if (delta >= 0) speed = delta * 1000 / elapsed
                    lastBytes = progress.copiedBytes
                    lastTime = now
                }
                onProgress(
                    OperationProgress(
                        progress.totalBytes,
                        progress.copiedBytes,
                        progress.currentName.ifBlank { state.entries.first().name },
                        isCopy,
                        speed,
                        sourceParent = sourceParent,
                        targetPath = targetPath,
                        title = operationTitle,
                    )
                )
            }
            try {
                val result = if (operation != null) {
                    runCatchingCancellable { operation.run(folder, ::report) }
                } else {
                    ClipboardTransfer.run(state, folder, nodeOps, ::report)
                }
                result.onFailure { failure = it }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (e: Exception) {
                failure = e
            } finally {
                if (transferJob === job) {
                    transferJob = null
                    OperationNotification.cancel(context)
                    onTaskIds(null)
                    onJob(null)
                    if (!cancelled) {
                        val error = failure
                        Toast.makeText(
                            context,
                            if (error == null) {
                                operation?.successMessage ?: context.getString(
                                    if (isCopy) R.string.toast_copied else R.string.toast_moved,
                                    state.entries.firstOrNull()?.name.orEmpty(),
                                )
                            } else {
                                context.errorText(error)
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    onProgress(null)
                    onRefresh()
                }
            }
        }
        transferJob = job
        onJob(job)
        previous?.cancel()
        if (shellJob != null && shellJob !== previous) shellJob.cancel()
        job.start()
    }

    private companion object {
        /** Minimum window between two transfer-rate samples shown in the copy dialog. */
        const val SPEED_SAMPLE_MS = 250L
    }
}
