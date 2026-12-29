package io.furryr.addon.archive

import io.furryr.file.addon.App
import io.furryr.file.addon.api.FolderFactory
import io.furryr.file.addon.api.FolderLoader
import io.furryr.file.addon.api.FolderRendererProvider
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.core.ContentTypes
import io.furryr.file.core.Path
import io.furryr.file.core.Proxy
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.Vfs
import io.furryr.file.core.runCatchingCancellable
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.core.source.SeekableCacheFileSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

/** World-local mount cache. Nodes resolve the current image on each operation. */
internal class ArchiveProxy(val app: App) : Proxy, FolderRendererProvider {
    private val dir = app.context.cacheDir
    private val cache = LinkedHashMap<Path, ArchiveImage>(4, .75f, true)
    private val passwords = LinkedHashMap<Path, Pair<Stamp, String>>(8, .75f, true)
    private val edits = Mutex()
    private var revision = 0L

    override suspend fun open(file: VFile): Result<VFolder> = io {
        val stat = file.stat().getOrThrow()
        check(stat.exists && !stat.isDirectory) { app.text("archive_changed") }
        val format = ArchiveFormat.candidates(stat.mime, file.name).firstOrNull() ?: ArchiveFormat.ZIP
        val caps = file.parent?.capabilities()
        val writable = format.canCreate && file.writable &&
            caps?.createFile != null && caps.rename != null &&
            caps.delete != null && !file.name.endsWith(".apk", ignoreCase = true)
        ArchiveFolder(this, file, writable)
    }

    override fun createFolderRenderer(
        vfs: Vfs,
        folder: VFolder,
        factory: FolderFactory,
    ): RendererBase<*>? {
        if (folder !is ArchiveFolder) return null
        val loader = FolderLoader { target, onProgress ->
            when (target) {
                is ArchiveFolder -> target.listWithNodes(onProgress)
                else -> target.listWithNodes()
            }
        }
        return factory.create(vfs, folder, loader)
    }

    suspend fun <T> io(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        runCatchingCancellable { block() }
    }

    /** Member timestamps may be missing or rounded to seconds. Include the
     * outer file's version when comparing snapshots of a nested archive. */
    private suspend fun metadata(file: VFile): Pair<Stamp, String?> {
        if (file is ArchiveFile) return image(file.backing, refresh = true).use { parent ->
            val entry = parent.entry(file.key)
            Stamp(entry.size, entry.modifiedAt, parent.stamp) to ContentTypes.fromName(file.name)
        }
        val stat = file.stat().getOrThrow()
        check(stat.exists && !stat.isDirectory) { app.text("archive_changed") }
        return Stamp(stat.size, stat.modifiedAt) to stat.mime
    }

    private fun rememberPassword(path: Path, stamp: Stamp, password: String) = synchronized(cache) {
        passwords[path] = stamp to password
        if (passwords.size > 8) passwords.remove(passwords.keys.first())
    }

    suspend fun image(
        file: VFile,
        refresh: Boolean = false,
        onProgress: ((Int) -> Unit)? = null,
    ): ArchiveImage {
        val path = file.path
        if (!refresh) synchronized(cache) { cache[path]?.let { return it.retain() } }
        val version = synchronized(cache) { revision }
        val (stamp, mime) = metadata(file)
        val password = synchronized(cache) {
            cache[path]?.takeIf { it.stamp == stamp }?.let { return it.retain() }
            cache.remove(path)?.close()
            passwords[path]?.takeIf { it.first == stamp }?.second.orEmpty()
        }
        val options = ArchiveFormat.candidates(mime, file.name)
        val job = coroutineContext[Job]
        val input = file.open(OpenMode.READ).getOrThrow().seekableInput(dir, job)
        val image = try {
            var found: ArchiveImage? = null
            var lastFailure: SevenZipFailure? = null
            for (format in options) {
                try {
                    val compression = Compression(format, password = password)
                    val fallback = if (format.singleStream) singleStreamName(file.name, format) else ""
                    val progress = if (onProgress != null) ProgressFileSource(input, onProgress) else input
                    val records = SevenZip(compression, progress, job, fallbackName = fallback).list(unlock = true)
                    found = ArchiveImage(input, compression, stamp, records)
                    break
                } catch (failure: SevenZipFailure) {
                    lastFailure = failure
                    if (failure.passwordRequired) break
                }
            }
            found ?: throw (lastFailure ?: SevenZipFailure(false))
        } catch (e: Throwable) {
            input.close()
            if (e is SevenZipFailure) throw failure(file, stamp, password, e)
            throw e
        }
        synchronized(cache) {
            if (version == revision) {
                cache.put(path, image.retain())?.close()
                if (cache.size > 4) cache.remove(cache.keys.first())?.close()
                return image
            }
        }
        image.close()
        return image(file, refresh = true)
    }

    private fun failure(file: VFile, stamp: Stamp, password: String, error: SevenZipFailure): Throwable {
        if (!error.passwordRequired) return IOException(app.text("archive_invalid"), error)
        synchronized(cache) {
            val path = file.path
            if (passwords[path] == (stamp to password)) passwords.remove(path)
            val image = cache[path]
            if (image?.stamp == stamp && image.options.password == password) cache.remove(path)?.close()
        }
        return ArchivePasswordRequired(app, file.name, password.isNotEmpty()) { value ->
            rememberPassword(file.path, stamp, value)
        }
    }

    private fun temp() = File.createTempFile("archive-", ".stage", dir)

    private fun singleStreamName(name: String, format: ArchiveFormat): String {
        val lower = name.lowercase(java.util.Locale.ROOT)
        val (suffix, replacement) = when (format) {
            ArchiveFormat.GZIP -> when {
                lower.endsWith(".tgz") -> ".tgz" to ".tar"
                lower.endsWith(".gzip") -> ".gzip" to ""
                lower.endsWith(".gz") -> ".gz" to ""
                else -> return name
            }
            ArchiveFormat.BZIP2 -> when {
                lower.endsWith(".tbz2") -> ".tbz2" to ".tar"
                lower.endsWith(".tbz") -> ".tbz" to ".tar"
                lower.endsWith(".bzip2") -> ".bzip2" to ""
                lower.endsWith(".bz2") -> ".bz2" to ""
                else -> return name
            }
            ArchiveFormat.XZ -> when {
                lower.endsWith(".txz") -> ".txz" to ".tar"
                lower.endsWith(".xz") -> ".xz" to ""
                else -> return name
            }
            else -> return name
        }
        val stem = name.dropLast(suffix.length).ifEmpty { "data" }
        return stem + replacement
    }

    suspend fun openEntry(file: VFile, path: String, mode: OpenMode, create: Boolean): FileSource =
        image(file, refresh = mode != OpenMode.READ).use { current ->
            val item = current.find(path)
            if (!create) current.entry(path)
            check(item?.directory != true)
            fun reader() = EntryReader(dir, current, checkNotNull(item)) {
                failure(file, current.stamp, current.options.password, it)
            }
            if (mode == OpenMode.READ) return reader()
            val job = coroutineContext[Job]
            SeekableCacheFileSource(temp(), mode, commit = { stream, size ->
                // ZIP may rewind the input to store incompressible bytes. Borrow
                // the staging descriptor until the synchronous commit returns.
                val replacement = UpdateItem(path, false, size, read = { offset, count ->
                    val bytes = ByteArray(count)
                    val n = stream.channel.read(ByteBuffer.wrap(bytes), offset)
                    if (n == count) bytes else bytes.copyOf(n.coerceAtLeast(0))
                })
                runBlocking {
                    edit(file, current.stamp) { old ->
                        if (create) check(old.find(path) == null) { app.text("archive_exists") }
                        else check(!old.entry(path).directory)
                        old.items.filterNot { it.path == path } + replacement
                    }
                }
            }, preload = if (mode == OpenMode.READ_WRITE && item != null) { target ->
                reader().use { copyBytes(it, target, job) }
            } else null)
        }

    suspend fun edit(file: VFile, expected: Stamp? = null, change: (ArchiveImage) -> List<UpdateItem>) =
        edits.withLock { rewrite(file, expected, change) }

    /** Work from the innermost archive outwards, publishing only the final outer file. */
    private suspend fun rewrite(file: VFile, expected: Stamp?, change: (ArchiveImage) -> List<UpdateItem>) {
        image(file, refresh = true).use { old ->
            if (expected != null && old.stamp != expected) error(app.text("archive_changed"))
            val items = change(old)
            // ZIP directories are public. Authenticate an encrypted member before
            // adding data so a mistyped password cannot create a mixed-key ZIP.
            val encrypted = old.items.filter { it.encrypted && !it.directory }.minByOrNull { it.size }
            if (encrypted != null) {
                try {
                    SevenZip(old.options, old.input, coroutineContext[Job]).extract(encrypted) { _, _ -> }
                } catch (e: SevenZipFailure) {
                    throw failure(file, old.stamp, old.options.password, e)
                }
            }
            buildArchive(app, old.options, items, old.input) { result ->
                suspend fun checkUnchanged() {
                    if (metadata(file).first != old.stamp) error(app.text("archive_changed"))
                }
                checkUnchanged()
                if (file is ArchiveFile) {
                    val replacement = UpdateItem(file.key, false, result.size, read = result::readAt)
                    rewrite(file.backing, old.stamp.parent) { parent ->
                        parent.entry(file.key)
                        parent.items.filterNot { it.path == file.key } + replacement
                    }
                } else {
                    publish(app, checkNotNull(file.parent), file.name, result, ::checkUnchanged)
                }
                synchronized(cache) {
                    revision++
                    // Even a same-size replacement in a coarse timestamp tick
                    // must evict every nested view of the replaced outer file.
                    val root = file.path.providerPath()
                    if (file !is ArchiveFile) {
                        for (path in cache.keys.filter { it.providerPath() == root }) cache.remove(path)?.close()
                    } else cache.remove(file.path)?.close()
                }
                if (old.options.password.isNotEmpty()) {
                    rememberPassword(file.path, metadata(file).first, old.options.password)
                }
            }
        }
    }

    fun close() = synchronized(cache) {
        cache.values.forEach { it.close() }
        cache.clear()
        passwords.clear()
    }
}

/** Reports the bytes pulled from a sequential source while the SDK parses it. */
private class ProgressFileSource(
    private val source: FileSource,
    private val onProgress: (Int) -> Unit,
) : FileSource() {
    private var last = -1
    override val readable get() = source.readable
    override val writable get() = source.writable
    override val seekable get() = source.seekable
    override val size get() = source.size
    override val absolutePath: String? get() = source.absolutePath

    override fun readAt(offset: Long, len: Int): ByteArray {
        val bytes = source.readAt(offset, len)
        if (bytes.isNotEmpty()) {
            val total = source.size
            if (total > 0) {
                val percent = (((offset + bytes.size) * 100) / total).toInt().coerceIn(0, 100)
                if (percent != last) {
                    last = percent
                    onProgress(percent)
                }
            }
        }
        return bytes
    }

    override fun writeAt(offset: Long, data: ByteArray) = source.writeAt(offset, data)
    override fun seek(position: Long) = source.seek(position)
    override fun truncate(newSize: Long) = source.truncate(newSize)
    override fun close() = source.close()
    override fun abort() = source.abort()
    override fun borrow(): FileSource? = source.borrow()
    override fun detach(): FileSource? = source.detach()
}
