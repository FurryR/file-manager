package io.furryr.addon.remote

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import io.furryr.addon.remote.api.SshLocation
import io.furryr.addon.remote.api.interrupted
import io.furryr.addon.remote.api.mutablePath
import io.furryr.addon.remote.api.parentPath
import io.furryr.addon.remote.api.validName
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.provider.model.SftpServer
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class SftpProvider(store: LocationStore, cacheDir: File) : ServerProvider(store, cacheDir, "sftp") {
    override val label get() = RemoteStrings.text("provider_sftp")
    override fun locationWizard() = RemoteLocations.sftpWizard()
    override fun encodeLocation(location: Any) = (location as? SftpServer)?.let(RemoteLocations::encodeSftp)
    override fun decodeLocation(payload: ByteArray) = RemoteLocations.decodeSftp(payload)

    private val connections = ConcurrentHashMap.newKeySet<String>()

    override suspend fun disconnect() {
        connections.forEach(SshConnections::disconnect)
        connections.clear()
    }

    override fun connection(server: FileServer): FileServer {
        val host = server.host.removeSurrounding("[", "]")
        return server.copy(host = host, hostKey = RemoteSecrets.trustedHost(host, server.port)?.key.orEmpty())
    }

    private fun channel(server: FileServer): SftpChannel {
        val location = SshLocation(
            id = "sftp:${server.id}", host = server.host, port = server.port, username = server.username,
            password = server.password, hostKey = server.hostKey,
        )
        connections.add(location.id)
        val lease = SshConnections.open(location)
        try {
            return SftpChannel(lease, lease.connection.open<ChannelSftp>("sftp") { it.connect(30_000) })
        } catch (failure: Throwable) {
            lease.close()
            throw failure
        }
    }

    override fun list(server: FileServer, path: String) = channel(server).use { handle ->
        handle.channel.ls(literal(path)).filter { it.filename != "." && it.filename != ".." }.map { entry ->
            val name = validName(entry.filename)
            val child = "${path.trimEnd('/')}/$name"
            val attrs = entry.attrs
            FileEntry(
                name, server.uri(child), attrs.isDir, attrs.modifiedAt(), isSymlink = attrs.isLink,
                mode = attrs.permissions, size = if (attrs.isDir) 0 else attrs.size,
                uid = attrs.getUId(), gid = attrs.getGId(),
            )
        }
    }

    override fun stat(server: FileServer, path: String) = channel(server).use { handle ->
        val ch = handle.channel
        val remote = literal(path)
        val attrs = ch.attributes(remote) ?: return@use ProviderStat()
        val volume = if (attrs.isDir) runCatching { ch.statVFS(remote) }.getOrNull() else null
        ProviderStat(
            exists = true, isDirectory = attrs.isDir, canCreateChildren = attrs.isDir,
            totalBytes = volume?.let { it.fragmentSize * it.blocks } ?: 0,
            usableBytes = volume?.let { it.fragmentSize * it.availForNonRoot } ?: 0,
            size = if (attrs.isDir) 0 else attrs.size, modifiedAt = attrs.modifiedAt(),
        )
    }

    private fun ChannelSftp.attributes(path: String): SftpATTRS? = try {
        lstat(path)
    } catch (failure: SftpException) {
        if (failure.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw failure
        null
    }

    private suspend fun mutate(path: String, operation: ChannelSftp.(String) -> Unit) = io {
        val (server, remote) = resolve(path)
        mutablePath(remote)
        channel(server).use { it.channel.operation(remote) }
    }

    override suspend fun createFile(path: String) = mutate(path) { remote ->
        val name = literal(remote)
        check(attributes(name) == null) { "File already exists" }
        put(name).close()
    }

    // Unlike rm, rename and the file operations, JSch mkdir takes a raw path.
    override suspend fun createDirectory(path: String) = mutate(path) { mkdir(it) }

    override suspend fun delete(path: String) = mutate(path) { remote ->
        val name = literal(remote)
        removeEntry(name, lstat(name).isDir)
    }

    override fun remove(server: FileServer, path: String, directory: Boolean) =
        channel(server).use { it.channel.removeEntry(literal(path), directory) }

    private fun ChannelSftp.removeEntry(name: String, directory: Boolean) {
        if (directory) rmdir(name) else rm(name)
    }

    override suspend fun rename(path: String, newName: String) = mutate(path) { remote ->
        val to = literal(parentPath(remote).trimEnd('/') + "/" + validName(newName))
        check(attributes(to) == null) { "Destination already exists" }
        rename(literal(remote), to)
    }

    override fun upload(server: FileServer, path: String, input: InputStream, length: Long) = channel(server).use {
        val ch = it.channel
        val target = literal(path)
        val existing = ch.attributes(target)
        require(existing == null || existing.isReg) { "Cannot replace a directory or symbolic link" }
        val temp = literal(parentPath(path).trimEnd('/') + "/.upload-${UUID.randomUUID()}")
        try {
            ch.put(input, temp)
            if (ch.stat(temp).size != length) throw IOException("Incomplete SFTP upload")
            if (existing != null) ch.chmod(existing.permissions and 0x1ff, temp)
            interrupted()
            if (existing == null || ch.getExtension("posix-rename@openssh.com") == "1") {
                ch.rename(temp, target)
            } else {
                replaceWithBackup(temp, target, ch::rename, ch::rm)
            }
        } catch (failure: Throwable) {
            runCatching { ch.rm(temp) }.onFailure(failure::addSuppressed)
            throw failure
        }
    }

    override fun read(server: FileServer, path: String): FileSource {
        val handle = channel(server)
        try {
            val name = literal(path)
            // The read follows a link, so its length must also come from the target.
            val attrs = handle.channel.stat(name)
            require(!attrs.isDir) { "Cannot open a directory" }
            return SftpReadSource(handle, name, attrs.size)
        } catch (failure: Throwable) {
            handle.close()
            throw failure
        }
    }

    private fun SftpATTRS.modifiedAt() = (mTime.toLong() and 0xffffffffL) * 1000

    /** JSch expands remote globs, even for rm. Quote every segment of the exact filename. */
    private fun literal(path: String) = path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")
}

private class SftpChannel(private val lease: SshLease, val channel: ChannelSftp) : Closeable {
    override fun close() {
        try { channel.disconnect() } finally { lease.close() }
    }
}

/** Sequential reads keep the stream; a seek reopens it at the requested offset. */
private class SftpReadSource(
    private val handle: SftpChannel,
    private val path: String,
    override val size: Long,
) : FileSource() {
    override val readable get() = true
    override val writable get() = false
    override val seekable get() = true
    override val absolutePath: String? = null

    private var stream: InputStream? = null
    private var streamOffset = -1L
    private var closed = false

    @Synchronized
    override fun readAt(offset: Long, len: Int): ByteArray {
        check(!closed) { "SFTP file source is closed" }
        require(offset >= 0 && len >= 0)
        if (len == 0 || offset >= size) {
            if (offset >= size) releaseStream()
            return ByteArray(0)
        }
        val wanted = minOf(len.toLong(), size - offset).toInt()
        if (streamOffset != offset) releaseStream()
        val input = stream ?: handle.channel.get(path, null, offset).also { stream = it }
        val buffer = ByteArray(wanted)
        try {
            var read = 0
            while (read < wanted) {
                val count = input.read(buffer, read, wanted - read)
                if (count <= 0) throw IOException("Incomplete SFTP file response")
                read += count
            }
            streamOffset = offset + read
            if (streamOffset == size && input.read() != -1) throw IOException("SFTP file grew during download")
            return buffer
        } catch (failure: Throwable) {
            releaseStream()
            throw failure
        }
    }

    private fun releaseStream() {
        runCatching { stream?.close() }
        stream = null
        streamOffset = -1L
    }

    @Synchronized
    override fun seek(position: Long) {
        check(!closed) { "SFTP file source is closed" }
        require(position >= 0)
        releaseStream()
    }

    override fun writeAt(offset: Long, data: ByteArray) =
        throw UnsupportedOperationException("SFTP file source is read-only")

    override fun truncate(newSize: Long) =
        throw UnsupportedOperationException("SFTP file source is read-only")

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        releaseStream()
        handle.close()
    }
}
