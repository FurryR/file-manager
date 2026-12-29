package io.furryr.file.core.source

import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile

/**
 * Private local staging file. The directory entry is removed as soon as the
 * handle is open, so the inode lives only while this source does and a killed
 * process cannot leave a staging file behind.
 *
 * A writable close commits synchronously from the still-open handle and
 * propagates failure. [preload] fills a freshly unlinked handle before the
 * source is returned.
 */
class SeekableCacheFileSource(
    private val cacheFile: File,
    private val mode: OpenMode,
    override val absolutePath: String? = null,
    private val commit: ((FileInputStream, Long) -> Unit)? = null,
    preload: ((SeekableCacheFileSource) -> Unit)? = null,
) : FileSource() {
    private val file = RandomAccessFile(cacheFile, "rw")
    private val unlinked = cacheFile.delete()
    private var closed = false
    private var dirty = mode == OpenMode.WRITE
    private var failed = false
    private var preloading = false

    init {
        if (preload != null) {
            preloading = true
            try {
                preload(this)
            } catch (failure: Throwable) {
                failed = true
                runCatching { file.close() }
                if (!unlinked) cacheFile.delete()
                throw failure
            } finally {
                preloading = false
            }
            if (mode != OpenMode.WRITE) dirty = false
        }
    }

    override val readable get() = mode != OpenMode.WRITE
    override val writable get() = mode != OpenMode.READ
    override val seekable get() = true
    override val size: Long @Synchronized get() { check(!closed); return file.length() }

    @Synchronized override fun readAt(offset: Long, len: Int): ByteArray {
        check(!closed && readable) { "source is not readable" }
        require(offset >= 0 && len >= 0)
        file.seek(offset)
        val bytes = ByteArray(minOf(len.toLong(), (file.length() - offset).coerceAtLeast(0)).toInt())
        file.readFully(bytes)
        return bytes
    }
    @Synchronized override fun writeAt(offset: Long, data: ByteArray) {
        check(!closed && (writable || preloading)) { "source is not writable" }
        require(offset >= 0)
        try {
            file.seek(offset)
            file.write(data)
        } catch (failure: Throwable) {
            failed = true
            throw failure
        }
        dirty = true
    }
    @Synchronized override fun seek(position: Long) { check(!closed); require(position >= 0); file.seek(position) }
    @Synchronized override fun truncate(newSize: Long) {
        check(!closed && (writable || preloading)) { "source is not writable" }
        require(newSize >= 0)
        try { file.setLength(newSize) } catch (failure: Throwable) { failed = true; throw failure }
        dirty = true
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        try {
            try {
                if (dirty && !failed && commit != null) file.fd.sync()
                if (dirty && !failed) {
                    val sink = commit
                    if (sink != null) {
                        file.seek(0)
                        // The commit reader shares the open descriptor; its
                        // close must not close the handle this source owns.
                        val input = object : FileInputStream(file.fd) {
                            override fun close() = Unit
                        }
                        sink(input, file.length())
                    }
                }
            } finally {
                file.close()
            }
        } finally {
            if (!unlinked) cacheFile.delete()
        }
    }
    /** Discard a partial operation without publishing its staged bytes. */
    @Synchronized override fun abort() { failed = true; close() }
}
