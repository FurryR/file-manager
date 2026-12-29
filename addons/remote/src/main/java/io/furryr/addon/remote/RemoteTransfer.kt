package io.furryr.addon.remote

import io.furryr.addon.remote.api.interrupted
import io.furryr.file.core.FileProvider
import io.furryr.file.core.Path
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runInterruptible
import java.io.EOFException
import java.io.IOException

private const val CHUNK = 256 * 1024

/** Cancellation can discard the result while dispatching back from IO. Never commit that handle. */
internal suspend fun openRemote(block: () -> FileSource): Result<FileSource> {
    var opened: FileSource? = null
    return try {
        runInterruptible(Dispatchers.IO) { runCatching { block().also { opened = it } } }
    } catch (failure: Throwable) {
        runCatching { opened?.abort() }.onFailure(failure::addSuppressed)
        throw failure
    }
}

internal fun sshTransferPath(host: String, port: Int, remote: String) =
    Path.of("ssh", host = uriHost(host).lowercase(), port = port, segments = remote.split('/'))

/** Servers without rename-overwrite need a second name for the old file during publication. */
internal inline fun replaceWithBackup(
    temp: String,
    target: String,
    rename: (String, String) -> Unit,
    remove: (String) -> Unit,
) {
    val backup = "$temp.old"
    rename(target, backup)
    try {
        rename(temp, target)
    } catch (failure: Throwable) {
        try {
            rename(backup, target)
        } catch (rollback: Throwable) {
            failure.addSuppressed(rollback)
            throw IOException("Could not restore original file from $backup", failure)
        }
        throw failure
    }
    remove(backup)
}

/** Check the connection and the server's file metadata again before removing a move source. */
internal suspend fun <T> FileProvider.remoteRemoval(
    path: String,
    directory: Boolean,
    resolve: (String) -> Pair<T, String>,
    remove: (T, String) -> Unit,
): suspend () -> Unit {
    val source = resolve(path)
    val before = if (directory) null else stat(path).getOrThrow().also {
        check(it.exists && !it.isDirectory) { "Move source is no longer a file" }
    }
    return {
        check(resolve(path) == source) { "Connection changed during transfer" }
        if (before != null) {
            val after = stat(path).getOrThrow()
            check(after.exists && !after.isDirectory && after.size == before.size && after.modifiedAt == before.modifiedAt) {
                "Source changed during transfer"
            }
        }
        runInterruptible(Dispatchers.IO) {
            check(resolve(path) == source) { "Connection changed during transfer" }
            remove(source.first, source.second)
        }
    }
}

/** Hold the completion event until both the upload and any requested removal succeed. */
internal fun <T> FileProvider.copyRemote(
    from: String,
    to: String,
    isCopy: Boolean,
    resolve: (String) -> Pair<T, String>,
    sameServer: (T, T) -> Boolean,
): Flow<CopyProgress> = flow {
    val source = resolve(from)
    val destination = resolve(to)
    require(source.second != destination.second || !sameServer(source.first, destination.first)) {
        "Source and destination are the same file"
    }
    val remove = if (isCopy) null else checkNotNull(prepareMoveSource(from, directory = false))
    var completion: CopyProgress? = null
    open(from, OpenMode.READ).getOrThrow().use { input ->
        copy(input, to, isCopy).collect { progress ->
            if (progress.finished) completion = progress else emit(progress)
        }
    }
    val result = checkNotNull(completion) { "Upload did not complete" }
    if (remove != null) {
        currentCoroutineContext().ensureActive()
        check(resolve(from) == source && resolve(to) == destination) { "Connection changed during transfer" }
        remove()
    }
    emit(result)
}.flowOn(Dispatchers.IO)

/** Read to EOF even for a sequential source with unknown size (including FTP's final reply). */
internal inline fun FileSource.copyBytes(target: FileSource, progress: (Long) -> Unit): Long {
    val expected = size
    var offset = 0L
    while (true) {
        interrupted()
        val chunk = readChunk(offset, CHUNK)
        if (chunk.isEmpty()) break
        target.writeAt(offset, chunk)
        offset += chunk.size
        progress(offset)
    }
    if (expected > 0 && offset != expected) throw EOFException("Expected $expected bytes, received $offset")
    return offset
}

internal fun FileProvider.copyStaged(src: FileSource, to: String, isCopy: Boolean) = flow {
    val target = open(to, OpenMode.WRITE).getOrThrow()
    val count = try {
        val bytes = src.copyBytes(target) { offset ->
            emit(CopyProgress(src.size, offset, to, false, isCopy))
        }
        currentCoroutineContext().ensureActive()
        runInterruptible { target.close() }
        bytes
    } catch (failure: Throwable) {
        runCatching { target.abort() }.onFailure(failure::addSuppressed)
        throw failure
    }
    emit(CopyProgress(count, count, to, true, isCopy))
}.flowOn(Dispatchers.IO)
