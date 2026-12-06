package io.furryr.file.addon.api.execution

import java.io.Closeable
import java.io.FileDescriptor
import java.io.InputStream
import java.io.OutputStream

/** A live child with separate stdout/stderr pipes. */
interface PipeChannel : Closeable {
    val id: Long
    val pid: Int
    val stdout: InputStream
    val stderr: InputStream
    /** Write end of the child's stdin; a null sink when it was not piped. */
    val output: OutputStream

    /** Descriptors for a transport that hands the pipes to another process. */
    val stdoutFd: FileDescriptor
    val stderrFd: FileDescriptor

    suspend fun waitFor(): Result<Int>
    suspend fun closeProcess()
}

/**
 * A live child process wired back through a PTY master. The single abstraction
 * shared by the terminal (which owns [fileDescriptor]) and by command
 * execution, including external clients attaching to a running daemon.
 */
interface ProcessChannel : Closeable {
    /** Daemon-side handle id (PTY id). */
    val id: Long

    /** Child pid. */
    val pid: Int

    /** Raw PTY master fd, when the kernel handed one over. */
    val fileDescriptor: FileDescriptor?

    /** Process stdout (PTY master read side). */
    val input: InputStream

    /** Process stdin (PTY master write side). */
    val output: OutputStream

    suspend fun resize(rows: Int, cols: Int): Result<Unit>

    /** Deliver [signal] to the process group. */
    suspend fun signal(signal: Int): Result<Unit>

    suspend fun waitFor(): Result<Int>
}
