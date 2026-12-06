package io.furryr.addon.daemon.process

import io.furryr.addon.daemon.ipc.*
import io.furryr.file.addon.api.execution.CommandSpec
import io.furryr.file.addon.api.execution.PipeChannel
import io.furryr.file.addon.api.execution.ProcessChannel

import io.furryr.addon.daemon.ipc.DaemonConnection
import io.furryr.addon.daemon.model.ExecResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream


/**
 * Executes commands against one daemon target. Returned by
 * [io.furryr.addon.daemon.DaemonManager.execService].
 */
class ExecService internal constructor(
    private val resolve: () -> DaemonConnection,
) {
    /** Start a process and return its live [ProcessChannel]. */
    suspend fun spawn(spec: CommandSpec): Result<ProcessChannel> = withContext(Dispatchers.IO) {
        runCatching {
            val connection = resolve()
            val pty = connection.spawnPty(
                command = spec.command, args = spec.args, env = spec.env,
                termType = spec.termType, rows = spec.rows, cols = spec.cols,
                cwd = spec.cwd, user = spec.user, nice = spec.nice,
            ).getOrThrow()
            PtyProcessChannel(connection, pty.ptyId, pty.childPid, pty.fileDescriptor)
        }
    }

    /** Start a pipe-mode command with separate stdout/stderr streams. */
    suspend fun spawnPipes(spec: CommandSpec): Result<PipeChannel> = withContext(Dispatchers.IO) {
        runCatching {
            val connection = resolve()
            val stream = connection.spawnExec(
                command = spec.command,
                args = spec.args,
                cwd = spec.cwd,
                env = spec.env,
                stdin = spec.stdin,
            ).getOrThrow()
            PipeProcessChannel(connection, stream)
        }
    }

    /** Run [spec] to completion and buffer its output (non-interactive). */
    suspend fun run(spec: CommandSpec): Result<ExecResult> = withContext(Dispatchers.IO) {
        runCatching {
            val connection = resolve()
            connection.exec(
                command = spec.command, args = spec.args, cwd = spec.cwd, env = spec.env,
            ).getOrThrow()
        }
    }
}

private class PtyProcessChannel(
    private val connection: DaemonConnection,
    override val id: Long,
    override val pid: Int,
    override val fileDescriptor: FileDescriptor,
) : ProcessChannel {
    override val input: InputStream = FileInputStream(fileDescriptor)
    override val output: OutputStream = FileOutputStream(fileDescriptor)

    override suspend fun resize(rows: Int, cols: Int): Result<Unit> =
        connection.resizePty(id, rows, cols)

    override suspend fun signal(signal: Int): Result<Unit> =
        connection.signalPty(id, signal)

    override suspend fun waitFor(): Result<Int> = connection.waitPty(id)

    override fun close() {
        runCatching { input.close() }
        runCatching { output.close() }
        runCatching { connection.closePty(id) }
    }
}

private class PipeProcessChannel(
    private val connection: DaemonConnection,
    private val stream: ExecStreamFd,
) : PipeChannel {
    override val id: Long = stream.execId
    override val pid: Int = stream.childPid
    override val stdout: InputStream = FileInputStream(stream.stdout)
    override val stderr: InputStream = FileInputStream(stream.stderr)
    override val stdoutFd: FileDescriptor = stream.stdout
    override val stderrFd: FileDescriptor = stream.stderr
    override val output: OutputStream = stream.stdin?.let(::FileOutputStream)
        ?: object : OutputStream() {
            override fun write(b: Int) = Unit
        }

    override suspend fun waitFor(): Result<Int> = connection.waitExec(id)

    override suspend fun closeProcess() {
        runCatching { connection.closeExec(id) }
    }

    override fun close() {
        runCatching { output.close() }
        runCatching { stdout.close() }
        runCatching { stderr.close() }
    }
}
