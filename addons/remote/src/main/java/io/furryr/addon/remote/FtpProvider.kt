package io.furryr.addon.remote

import io.furryr.addon.remote.api.interrupted
import io.furryr.addon.remote.api.mutablePath
import io.furryr.addon.remote.api.parentPath
import io.furryr.addon.remote.api.validName
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.StreamFileSource
import io.furryr.file.provider.model.FtpServer
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class FtpProvider(store: LocationStore, cacheDir: File) : ServerProvider(store, cacheDir, "ftp") {
    override val label get() = RemoteStrings.text("provider_ftp")
    override fun locationWizard() = RemoteLocations.ftpWizard()
    override fun encodeLocation(location: Any) = (location as? FtpServer)?.let(RemoteLocations::encodeFtp)
    override fun decodeLocation(payload: ByteArray) = RemoteLocations.decodeFtp(payload)

    // An FTP control socket belongs exclusively to one operation through its final reply.
    private val active = ConcurrentHashMap.newKeySet<FTPClient>()

    override suspend fun disconnect() {
        active.toList().forEach { release(it) }
    }

    private fun release(ftp: FTPClient) {
        active.remove(ftp)
        runCatching { ftp.disconnect() }
    }

    private fun FTPClient.expect(ok: Boolean, operation: String) {
        if (!ok) throw IOException("FTP $operation failed ($replyCode)")
    }

    private fun client(server: FileServer): FTPClient {
        val ftp = FTPClient()
        active.add(ftp)
        try {
            ftp.connectTimeout = 30_000
            ftp.defaultTimeout = 30_000
            ftp.setDataTimeout(Duration.ofSeconds(30))
            ftp.controlEncoding = "UTF-8"
            ftp.connect(server.host.removeSurrounding("[", "]"), server.port)
            ftp.expect(FTPReply.isPositiveCompletion(ftp.replyCode), "connect")
            val user = server.username.ifBlank { "anonymous" }
            ftp.expect(ftp.login(user, server.password), "login")
            ftp.expect(ftp.setFileType(FTP.BINARY_FILE_TYPE), "TYPE")
            ftp.enterLocalPassiveMode()
            return ftp
        } catch (failure: Throwable) {
            release(ftp)
            throw failure
        }
    }

    private inline fun <T> withClient(server: FileServer, action: FTPClient.() -> T): T {
        val ftp = client(server)
        return try { ftp.action() } finally { release(ftp) }
    }

    private fun commandPath(path: String): String {
        require('\r' !in path && '\n' !in path) { "Invalid FTP path" }
        return path
    }

    private fun FTPClient.entries(path: String): Array<FTPFile> {
        commandPath(path)
        // MLSD provides exact byte sizes and UTC timestamps, including hidden files.
        if (hasFeature("MLST")) {
            val files = mlistDir(path)
            if (FTPReply.isPositiveCompletion(replyCode)) return files
            expect(replyCode in setOf(500, 501, 502, 504), "MLSD")
        }
        val files = listFiles(path)
        expect(FTPReply.isPositiveCompletion(replyCode), "LIST")
        return files
    }

    private fun FTPClient.entry(path: String): FTPFile? {
        mlistFile(commandPath(path))?.let { return it }
        // Many servers implement LIST but not MLST. LIST / returns children, never the root itself.
        if (path == "/") {
            expect(changeWorkingDirectory("/"), "CWD")
            return FTPFile().apply { type = FTPFile.DIRECTORY_TYPE; name = "/" }
        }
        return entries(parentPath(path)).firstOrNull { it.name == path.substringAfterLast('/') }
    }

    override fun list(server: FileServer, path: String) = withClient(server) {
        entries(path).filter { it.name !in setOf("", ".", "..") }.map { file ->
            val name = commandPath(validName(file.name))
            FileEntry(
                name, server.uri("${path.trimEnd('/')}/$name"), file.isDirectory,
                file.timestamp?.timeInMillis ?: 0, isSymlink = file.isSymbolicLink,
                mode = if (file.isDirectory) 0x41ED else 0x81A4,
                size = if (file.isDirectory) 0 else file.size,
            )
        }
    }

    override fun stat(server: FileServer, path: String) = withClient(server) {
        val file = entry(path) ?: return@withClient ProviderStat()
        ProviderStat(
            exists = true, isDirectory = file.isDirectory, canCreateChildren = file.isDirectory,
            size = if (file.isDirectory) 0 else file.size, modifiedAt = file.timestamp?.timeInMillis ?: 0,
        )
    }

    private suspend fun mutate(path: String, operation: FTPClient.(String) -> Unit) = io {
        val (server, remote) = resolve(path)
        withClient(server) { operation(commandPath(mutablePath(remote))) }
    }

    override suspend fun createFile(path: String) = mutate(path) { remote ->
        check(entry(remote) == null) { "File already exists" }
        expect(storeFile(remote, ByteArray(0).inputStream()), "STOR")
    }

    override suspend fun createDirectory(path: String) = mutate(path) { expect(makeDirectory(it), "MKD") }

    override suspend fun delete(path: String) = mutate(path) { remote ->
        val file = entry(remote) ?: throw FileNotFoundException(remote)
        removeEntry(remote, file.isDirectory)
    }

    override fun remove(server: FileServer, path: String, directory: Boolean) =
        withClient(server) { removeEntry(commandPath(path), directory) }

    private fun FTPClient.removeEntry(path: String, directory: Boolean) {
        if (directory) expect(removeDirectory(path), "RMD") else expect(deleteFile(path), "DELE")
    }

    override suspend fun rename(path: String, newName: String) = mutate(path) { remote ->
        val to = parentPath(remote).trimEnd('/') + "/" + commandPath(validName(newName))
        check(entry(to) == null) { "Destination already exists" }
        expect(rename(remote, to), "RNTO")
    }

    override fun upload(server: FileServer, path: String, input: InputStream, length: Long) = withClient(server) {
        val target = commandPath(path)
        val temp = parentPath(target).trimEnd('/') + "/.upload-${UUID.randomUUID()}"
        try {
            expect(storeFile(temp, input), "STOR")
            val stored = getSize(temp)?.toLongOrNull() ?: entry(temp)?.size?.takeIf { it >= 0 }
            if (stored != null && stored != length) throw IOException("Incomplete FTP upload")
            interrupted()
            if (!rename(temp, target)) {
                // Some FTP servers reject RNTO when the destination already exists.
                val code = replyCode
                if (code !in setOf(550, 553) || entry(target)?.isFile != true) {
                    throw IOException("FTP RNTO failed ($code)")
                }
                interrupted()
                replaceWithBackup(temp, target,
                    rename = { from, to -> expect(rename(from, to), "RNTO") },
                    remove = { expect(deleteFile(it), "DELE") },
                )
            }
        } catch (failure: Throwable) {
            runCatching { deleteFile(temp) }.onFailure(failure::addSuppressed)
            throw failure
        }
    }

    override fun read(server: FileServer, path: String): FileSource {
        val ftp = client(server)
        try {
            val file = ftp.entry(path)
            require(file?.isDirectory != true) { "Cannot open a directory" }
            val size = file?.takeUnless { it.isSymbolicLink }?.size ?: -1L
            val raw = ftp.retrieveFileStream(path) ?: throw IOException("FTP RETR failed (${ftp.replyCode})")
            val stream = object : FilterInputStream(raw) {
                private var received = 0L
                private var finished = false

                override fun read(): Int {
                    val byte = ByteArray(1)
                    return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 255
                }

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (finished) return -1
                    val n = super.read(bytes, offset, length)
                    if (n >= 0) {
                        received += n
                        return n
                    }
                    // StreamFileSource.close is best effort. Check the final reply before publishing EOF.
                    super.close()
                    ftp.expect(ftp.completePendingCommand(), "RETR")
                    if (size >= 0 && received != size) throw IOException("FTP file size changed during download")
                    finished = true
                    return -1
                }

                override fun close() {
                    try { super.close() } finally { release(ftp) }
                }
            }
            return StreamFileSource(stream, size)
        } catch (failure: Throwable) {
            release(ftp)
            throw failure
        }
    }
}
