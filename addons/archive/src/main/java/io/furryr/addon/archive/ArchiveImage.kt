package io.furryr.addon.archive

import io.furryr.file.core.exception.NodeNotFoundException
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.core.source.SeekableCacheFileSource
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal fun validName(name: String) = name.isNotBlank() && name != "." && name != ".." &&
    name.none { it == '/' || it == '\\' || it == '\u0000' }

internal data class Stamp(val size: Long, val modifiedAt: Long, val parent: Stamp? = null)

internal fun normalizePath(item: UpdateItem): String {
    val raw = item.path.replace('\\', '/')
    val segments = raw.split('/').filter { it.isNotEmpty() && it != "." }
    if (raw.startsWith('/') || segments.any { !validName(it) } || segments.size > 256 ||
        (segments.isEmpty() && !item.directory)) throw SevenZipFailure(false)
    return segments.joinToString("/")
}

/** An immutable directory index. Readers pin their own version across edits and LRU eviction. */
internal class ArchiveImage(
    val input: FileSource,
    val options: Compression,
    val stamp: Stamp,
    records: List<UpdateItem>,
) : Closeable {
    private var references = 1
    private val entries = linkedMapOf<String, UpdateItem>()
    private val children = mutableMapOf<String, MutableList<String>>()
    val items = records.map { item ->
        val path = normalizePath(item)
        val segments = if (path.isEmpty()) emptyList() else path.split('/')
        val normalized = item.copy(path = path)
        var parent = ""
        for (segment in segments) {
            val child = if (parent.isEmpty()) segment else "$parent/$segment"
            val previous = entries[child]
            val entry = if (child == path) normalized else UpdateItem(child, true, modifiedAt = 0)
            if (previous == null) {
                children.getOrPut(parent) { mutableListOf() }.add(child)
                entries[child] = entry
            } else if (previous.directory != entry.directory || !entry.directory) {
                // Ambiguous names cannot safely be addressed by the VFS.
                throw SevenZipFailure(false)
            } else if (child == path) entries[child] = normalized
            parent = child
        }
        normalized
    }

    fun find(path: String): UpdateItem? = entries[path]
    fun entry(path: String): UpdateItem = find(path) ?: throw NodeNotFoundException(path)
    fun list(path: String): List<UpdateItem> {
        if (path.isNotEmpty()) check(entry(path).directory)
        return children[path].orEmpty().map(::entry)
    }

    @Synchronized fun retain(): ArchiveImage {
        check(references > 0)
        references++
        return this
    }

    @Synchronized override fun close() {
        if (--references == 0) input.close()
    }
}

/**
 * 7-Zip pushes a sequential stream. Pause its decoder at the requested end,
 * keeping the decoded prefix in an unlinked file for backward seeks. Closing
 * an unfinished read wakes the decoder and aborts the SDK callback.
 */
internal class EntryReader(
    dir: File,
    private val image: ArchiveImage,
    private val item: UpdateItem,
    private val failure: (SevenZipFailure) -> Throwable,
) : FileSource() {
    override val readable = true
    override val writable = false
    override val seekable = true
    override val absolutePath: String? = null
    override val size = item.size
    private val cache = SeekableCacheFileSource(File.createTempFile("entry-", ".stage", dir), OpenMode.READ_WRITE)
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var requested = 0L
    private var produced = 0L
    private var closed = false
    private var started = false
    private var finished = false
    private var error: Throwable? = null

    init { image.retain() }

    override fun readAt(offset: Long, len: Int): ByteArray = lock.withLock {
        check(!closed)
        require(offset >= 0 && len >= 0)
        if (len == 0 || offset >= size) return ByteArray(0)
        val end = offset + minOf(size - offset, len.toLong())
        requested = maxOf(requested, end)
        if (!started) {
            Thread(::decode, "7zip-entry").start()
            started = true
        }
        changed.signalAll()
        // Wait for the SDK's final CRC/authentication result on the last read.
        while (!closed && !finished && (produced < end || end == size)) changed.await()
        check(!closed)
        error?.let { throw it }
        cache.readAt(offset, len)
    }

    private fun decode() {
        try {
            SevenZip(image.options, image.input).extract(item) { offset, bytes ->
                lock.withLock {
                    if (closed) throw IOException("Closed archive entry")
                    if (offset != produced || bytes.size > size - produced) throw SevenZipFailure(false)
                    cache.writeAt(offset, bytes)
                    produced += bytes.size
                    changed.signalAll()
                    // Pause before the SDK reads the next compressed block.
                    while (!closed && produced >= requested && produced < size) changed.await()
                    if (closed) throw IOException("Closed archive entry")
                }
            }
            if (produced != size) throw SevenZipFailure(false)
        } catch (e: Throwable) {
            // Reporting an error can evict a nested image and close its reader.
            // Do not hold the reader lock while taking the mount cache lock.
            val cause = if (e is SevenZipFailure && !lock.withLock { closed }) failure(e) else e
            lock.withLock { if (!closed) error = cause }
        } finally {
            lock.withLock {
                finished = true
                changed.signalAll()
            }
            image.close()
        }
    }

    override fun close() {
        val unused = lock.withLock {
            if (closed) return
            closed = true
            changed.signalAll()
            !started
        }
        try { cache.close() } finally { if (unused) image.close() }
    }

    override fun seek(position: Long) { require(position >= 0) }
    override fun writeAt(offset: Long, data: ByteArray): Nothing = throw UnsupportedOperationException()
    override fun truncate(newSize: Long): Nothing = throw UnsupportedOperationException()
}
