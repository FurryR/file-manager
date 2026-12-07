package io.furryr.addon.archive

import io.furryr.file.core.Path
import io.furryr.file.core.Proxy
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.runCatchingCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * The structural view behind a zip-compatible file. It draws nothing; both
 * `a.zip!/x` resolution and the app's folder renderer call [open].
 *
 * The mount cache lives here: a source is keyed by the backing file's [Path]
 * plus its size and mtime, so opening the same zip twice reuses the index while
 * replacing the zip invalidates it. The cache is bounded: the least recently
 * used mount is closed when a fifth archive is opened.
 */
class ArchiveProxy(
    private val stagingDir: File,
) : Proxy {
    private data class Key(val path: Path, val size: Long, val modifiedAt: Long)

    private val mutex = Mutex()
    private val sources = LinkedHashMap<Key, ArchiveSource>()

    override suspend fun open(file: VFile): Result<VFolder> = runCatchingCancellable {
        val stat = file.stat().getOrThrow()
        val key = Key(file.path, stat.size, stat.modifiedAt)
        val result: Pair<ArchiveSource, List<ArchiveSource>> = mutex.withLock {
            val cached = sources.remove(key)?.also { sources[key] = it }
            if (cached != null) {
                cached to emptyList<ArchiveSource>()
            } else {
                val opened = ZipArchiveSource.open(stagingDir, file).getOrThrow()
                sources[key] = opened
                val stale = mutableListOf<ArchiveSource>()
                while (sources.size > MAX_MOUNTS) {
                    val oldest = sources.keys.first()
                    sources.remove(oldest)?.let(stale::add)
                }
                opened to stale
            }
        }
        val (source, evicted) = result
        for (stale in evicted) {
            try {
                stale.close()
            } catch (_: Throwable) {
                // A failed close must not keep the new mount from being used.
            }
        }
        ArchiveFolder(backing = file, source = source)
    }

    suspend fun close() {
        mutex.withLock {
            var failure: Throwable? = null
            for (source in sources.values) {
                try {
                    source.close()
                } catch (error: Throwable) {
                    if (failure == null) failure = error else failure.addSuppressed(error)
                }
            }
            sources.clear()
            failure?.let { throw it }
        }
    }

    private companion object {
        private const val MAX_MOUNTS = 4
    }
}
