package io.furryr.addon.daemon.source

import android.system.Os
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.addon.api.source.DescriptorSource
import io.furryr.addon.daemon.ipc.*
import java.io.FileDescriptor
import java.io.FileInputStream

/** Daemon-virtual handle. All I/O goes through [DaemonConnection] handle protocol. */
class HandleFileSource internal constructor(
    val handleId: Long,
    override val size: Long,
    override val absolutePath: String?,
    internal val connection: DaemonConnection,
    private val mode: OpenMode,
    private val onClose: () -> Unit = {},
) : FileSource() {
    override val readable get() = mode == OpenMode.READ || mode == OpenMode.READ_WRITE
    override val writable get() = mode == OpenMode.WRITE || mode == OpenMode.READ_WRITE
    override val seekable get() = true
    private var position: Long = 0
    private var closed = false

    override fun readAt(offset: Long, len: Int): ByteArray {
        check(!closed) { "handle closed" }
        val r = connection.readHandle(handleId, offset, len).getOrThrow()
        return r.data.toByteArray()
    }

    override fun writeAt(offset: Long, data: ByteArray) {
        check(!closed) { "handle closed" }
        connection.writeHandle(handleId, offset, data).getOrThrow()
    }

    override fun seek(position: Long) {
        this.position = position
    }

    override fun truncate(newSize: Long) {
        check(!closed) { "handle closed" }
        connection.truncateHandle(handleId, newSize).getOrThrow()
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { connection.closeHandle(handleId) }
        onClose()
    }

    override fun borrow(): FileSource? {
        check(!closed) { "handle closed" }
        return connection.dupHandle(handleId).getOrNull()?.let { result ->
            HandleFileSource(result.handleId, result.size, absolutePath, connection, mode)
        }
    }

    override fun detach(): FileSource {
        check(!closed) { "handle closed" }
        closed = true
        return HandleFileSource(handleId, size, absolutePath, connection, mode)
    }
}

/** Native file descriptor, typically received from a daemon via SCM_RIGHTS. */
class FdFileSource(
    val fileDescriptor: FileDescriptor,
    override val size: Long,
    override val absolutePath: String?,
    private val mode: OpenMode,
    private val onClose: () -> Unit = {},
) : FileSource(), DescriptorSource {
    override val readable get() = mode == OpenMode.READ || mode == OpenMode.READ_WRITE
    override val writable get() = mode == OpenMode.WRITE || mode == OpenMode.READ_WRITE
    override val seekable get() = true
    private var closed = false
    private val inputStream = FileInputStream(fileDescriptor)
    private val channel = inputStream.channel
    private var position = 0L
    override fun duplicateDescriptor(): android.os.ParcelFileDescriptor {
        check(!closed) { "fd closed" }
        return android.os.ParcelFileDescriptor.dup(fileDescriptor)
    }

    override fun readAt(offset: Long, len: Int): ByteArray {
        check(!closed) { "fd closed" }
        if (len <= 0) return ByteArray(0)
        // A reported size of 0 means "unknown" for special files (/proc),
        // so only clamp when the size is real.
        val end = if (size > 0L) minOf(offset + len, size) else offset + len
        if (offset >= end) return ByteArray(0)
        val buffer = java.nio.ByteBuffer.allocate((end - offset).toInt())
        var total = 0
        while (buffer.hasRemaining()) {
            // Positional read: does not disturb any other reader of the same fd.
            val read = channel.read(buffer, offset + total)
            if (read <= 0) break
            total += read
        }
        position = offset + total
        return buffer.array().copyOf(total)
    }

    override fun writeAt(offset: Long, data: ByteArray) {
        check(!closed) { "fd closed" }
        throw UnsupportedOperationException("write not supported on bare fd; use HandleFileSource")
    }

    override fun seek(position: Long) {
        check(!closed) { "fd closed" }
        this.position = position
    }

    override fun truncate(newSize: Long) {
        check(!closed) { "fd closed" }
        throw UnsupportedOperationException("truncate not supported on fd; use HandleFileSource")
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { channel.close() }
        onClose()
    }
}

/** Map [OpenMode] to the daemon protocol enum. */
internal fun OpenMode.toProto(): io.furryr.file.proto.HandleMode = when (this) {
    OpenMode.READ -> io.furryr.file.proto.HandleMode.READ
    OpenMode.WRITE -> io.furryr.file.proto.HandleMode.WRITE
    OpenMode.READ_WRITE -> io.furryr.file.proto.HandleMode.READ_WRITE
}

/** Open [path] on a daemon, preferring a real kernel descriptor. */
internal fun openDaemonSource(
    path: String,
    mode: OpenMode,
    openConnection: () -> DaemonConnection,
): FileSource {
    val connection = openConnection()
    val result = connection.openHandle(path, mode.toProto(), wantFd = true).getOrThrow()
    val fd = result.fileDescriptor?.takeIf { mode == OpenMode.READ }
    return if (fd != null) {
        FdFileSource(fd, result.size, path, mode) {
            runCatching { connection.closeHandle(result.handleId) }
        }
    } else {
        HandleFileSource(result.handleId, result.size, path, connection, mode)
    }
}
