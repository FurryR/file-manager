package io.furryr.addon.archive

import io.furryr.file.addon.App
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.exception.NodeNotFoundException
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.core.source.SeekableCacheFileSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal fun copyBytes(source: FileSource, target: FileSource, job: Job?) {
    val size = source.size
    var offset = 0L
    while (true) {
        job?.ensureActive()
        val bytes = source.readAt(offset, 256 * 1024)
        if (bytes.isEmpty()) break
        target.writeAt(offset, bytes)
        offset += bytes.size
    }
    if (size > 0 && offset != size) throw EOFException()
    if (target.seekable) target.truncate(offset)
}

/** Takes ownership. Only sequential or unknown-length sources need a local copy. */
internal fun FileSource.seekableInput(dir: File, job: Job?): FileSource {
    if (seekable && size > 0) return this
    return use { stream ->
        SeekableCacheFileSource(File.createTempFile("archive-", ".stage", dir), OpenMode.READ,
            preload = { copyBytes(stream, it, job) })
    }
}

/** Reopen and compare directory records before writing anything at the destination.
 * 7z can reorder items. Existing names may also have a leading ./ in the archive. */
internal suspend fun buildArchive(
    app: App,
    options: Compression,
    items: List<UpdateItem>,
    original: FileSource? = null,
    onProgress: ((Long) -> Unit)? = null,
    consume: suspend (FileSource) -> Unit,
) {
    val dir = app.context.cacheDir
    val job = coroutineContext[Job]
    SeekableCacheFileSource(File.createTempFile("archive-", ".stage", dir), OpenMode.READ_WRITE).use { result ->
        try {
            SevenZip(options, original, job, onProgress).update(items, result, dir)
            val records = SevenZip(options, result, job).list()
            val remaining = items.groupingBy { Triple(it.path, it.directory, it.size) }.eachCount().toMutableMap()
            for (record in records) {
                val key = Triple(normalizePath(record), record.directory, record.size)
                val count = remaining[key] ?: throw SevenZipFailure(false)
                if (count == 1) remaining.remove(key) else remaining[key] = count - 1
            }
            if (remaining.isNotEmpty()) throw SevenZipFailure(false)
        } catch (e: SevenZipFailure) {
            throw IOException(app.text("archive_write_failed"), e)
        }
        coroutineContext.ensureActive()
        consume(result)
    }
}

private val publishing = Mutex()

internal suspend fun VFolder.existing(name: String) = child(name).getOrElse {
    if (it !is NodeNotFoundException) throw it
    null
}

/** Never open the original for writing. A provider may refuse to replace a
 * sibling on rename, so keep a recovery copy until the second rename succeeds. */
internal suspend fun publish(
    app: App,
    folder: VFolder,
    name: String,
    data: FileSource,
    checkOriginal: (suspend () -> Unit)? = null,
) {
    if (folder is ArchiveFolder) return folder.addArchive(name, data)
    val stem = ".archive-${UUID.randomUUID()}"
    val temp = folder.create("$stem.tmp").getOrThrow()
    var published = false
    try {
        val output = temp.open(OpenMode.WRITE).getOrThrow()
        try {
            copyBytes(data, output, coroutineContext[Job])
        } catch (failure: Throwable) {
            runCatching { output.abort() }.onFailure(failure::addSuppressed)
            throw failure
        }
        output.close()
        val staged = temp.stat().getOrThrow()
        if (!staged.exists || (staged.size > 0 && staged.size != data.size)) throw IOException(app.text("archive_write_failed"))
        publishing.withLock {
            val current = folder.existing(name)
            if (checkOriginal == null) check(current == null) { app.text("archive_exists") }
            else {
                check(current is VFile) { app.text("archive_changed") }
                current.provider?.let { provider ->
                    provider.prepareReplacement(provider.innerPath(current.path), provider.innerPath(temp.path)).getOrThrow()
                }
                checkOriginal()
            }
            coroutineContext.ensureActive()
            withContext(NonCancellable) {
                val backup = current?.rename("$stem.bak")?.getOrThrow()
                try {
                    temp.rename(name).getOrThrow()
                    published = true
                } catch (failure: Throwable) {
                    if (backup != null) try {
                        check(folder.existing(name) == null)
                        backup.rename(name).getOrThrow()
                    } catch (restore: Throwable) {
                        failure.addSuppressed(restore)
                        throw IOException(app.text("archive_recovery", backup.name), failure)
                    }
                    throw failure
                }
                backup?.delete()?.getOrThrow()
            }
        }
    } catch (failure: Throwable) {
        if (!published) withContext(NonCancellable) {
            runCatching { temp.delete().getOrThrow() }.onFailure(failure::addSuppressed)
        }
        throw failure
    }
}
