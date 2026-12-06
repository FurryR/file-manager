package io.furryr.file.addon.api.execution

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * A terminal backed by a live daemon [ProcessChannel].
 *
 * The channel owns the fd, resize and exit status; this adapter exposes the
 * byte stream Termux needs. Kept next to [ProcessChannel] so a host provider
 * and a provider addon share one implementation.
 */
class ChannelTerminalProcess(
    private val channel: ProcessChannel,
    override val containerName: String? = null,
) : TerminalProcess {
    private val input = channel.input
    private val output = channel.output

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        input.read(buffer, offset, length)

    override fun write(buffer: ByteArray, offset: Int, length: Int) =
        output.write(buffer, offset, length)

    override fun resize(rows: Int, cols: Int) {
        runBlocking(Dispatchers.IO) { channel.resize(rows, cols) }
    }

    override fun awaitExit(): Int =
        runBlocking(Dispatchers.IO) { channel.waitFor().getOrElse { -1 } }

    override fun close() {
        channel.close()
    }
}
