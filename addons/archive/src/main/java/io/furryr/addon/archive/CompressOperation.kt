package io.furryr.addon.archive

import io.furryr.file.addon.App
import io.furryr.file.addon.api.ClipboardOperation
import io.furryr.file.core.DirectoryCapabilities
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.runCatchingCancellable
import io.furryr.file.core.source.OpenMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal class CompressOperation(
    private val app: App,
    private val nodes: List<VNode>,
    private val name: String,
    private val options: Compression,
) : ClipboardOperation {
    override val title get() = app.text("archive_compressing")
    override val successMessage get() = app.text("archive_compressed", name)

    override fun accepts(folder: VFolder, capabilities: DirectoryCapabilities): Boolean =
        folder.provider?.writable != false &&
            capabilities.createFile != null &&
            capabilities.rename != null &&
            capabilities.delete != null &&
            (folder !is ArchiveFolder || folder.writable)

    override suspend fun run(folder: VFolder, onProgress: (CopyProgress) -> Unit) {
        val items = withContext(Dispatchers.IO) {
            check(folder.existing(name) == null) { app.text("archive_exists") }
            collectItems(app, nodes)
        }
        val total = items.sumOf { if (it.directory) 0L else it.size }
        onProgress(CopyProgress(total, 0L, name, finished = false, isCopy = true))
        coroutineScope {
            val progress = Channel<Long>(Channel.CONFLATED)
            val pump = launch {
                for (bytes in progress) {
                    onProgress(
                        CopyProgress(
                            total,
                            if (total > 0L) bytes.coerceAtMost(total) else bytes,
                            name,
                            finished = false,
                            isCopy = true,
                        ),
                    )
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    buildArchive(
                        app,
                        options,
                        items,
                        onProgress = { bytes -> progress.trySend(bytes) },
                    ) { result -> publish(app, folder, name, result) }
                }
            } finally {
                progress.close()
                withContext(NonCancellable) { pump.join() }
            }
        }
        onProgress(CopyProgress(total, total, name, finished = false, isCopy = true))
    }
}

private suspend fun collectItems(app: App, nodes: List<VNode>): List<UpdateItem> {
    val items = mutableListOf<UpdateItem>()
    val names = mutableSetOf<String>()
    val job = coroutineContext[Job]
    val parentRows = mutableMapOf<String, Map<String, FileEntry>>()
    suspend fun entryFor(node: VNode): FileEntry? {
        val parent = node.parent ?: return null
        val rows = parentRows.getOrPut(parent.path.toString()) {
            runCatchingCancellable { parent.list().getOrThrow() }.getOrDefault(emptyList())
                .associateBy { it.name }
        }
        return rows[node.name]
    }
    suspend fun visit(node: VNode, parent: String, entry: FileEntry?, depth: Int) {
        job?.ensureActive()
        require(depth <= 256 && validName(node.name)) { app.text("archive_bad_name") }
        require(entry?.isSymlink != true) { app.text("archive_symlink", node.name) }
        val path = parent + node.name
        check(names.add(path)) { app.text("archive_exists") }
        when (node) {
            is VFolder -> {
                items += UpdateItem(path, true, modifiedAt = entry?.modifiedAt ?: 0)
                val (children, resolved) = node.listWithNodes().getOrThrow()
                for ((index, child) in resolved.withIndex()) visit(child, "$path/", children[index], depth + 1)
            }
            is VFile -> {
                // Some providers only know the length after opening the stream.
                val size = entry?.size?.takeIf { it > 0 } ?: node.open(OpenMode.READ).getOrThrow()
                    .seekableInput(app.context.cacheDir, job).use { it.size }
                items += UpdateItem(path, false, size, entry?.modifiedAt ?: 0, file = node)
            }
            else -> error(app.text("archive_write_failed"))
        }
    }
    for (node in nodes) visit(node, "", entryFor(node), 1)
    return items
}
