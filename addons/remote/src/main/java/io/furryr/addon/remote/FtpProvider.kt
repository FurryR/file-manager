package io.furryr.addon.remote

import io.furryr.file.addon.api.location.*
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.core.*
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.provider.ProviderSchemes
import io.furryr.file.provider.model.FtpServer
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.core.source.SeekableCacheFileSource
import io.furryr.file.core.source.StreamFileSource
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * FileProvider for remote FTP servers.
 *
 * Maps `ftp://<host>/<path>` URIs to remote paths on a registered server.
 * The host segment is used as the routing key — the server connection
 * (port, credentials) is supplied by the app through [FtpServerSource].
 * `ftp:///` lists all registered servers.
 *
 * ## Usage
 * ```kotlin
 * // The app registers servers in its own store and passes the source to init().
 * // Then access files via: ftp://192.168.1.1/srv/ftp/file.txt
 * ```
 */
class FtpProvider(
    private val store: LocationStore,
    private val cacheDir: File,
) : FileProvider, LocationSupport, io.furryr.file.addon.api.location.LocationEditing {
    override val schemes: Set<String> get() = setOf(ProviderSchemes.FTP)
    override val label: String get() = RemoteStrings.text("provider_ftp")
    override val writable: Boolean get() = true
    override val features: Set<ProviderFeature> get() = setOf(
        ProviderFeature.LIST, ProviderFeature.STAT,
        ProviderFeature.CREATE_FILE, ProviderFeature.CREATE_DIR,
        ProviderFeature.DELETE, ProviderFeature.RENAME,
        ProviderFeature.OPEN, ProviderFeature.STREAM_COPY,
    )

    private val TIMEOUT_MS = 30_000
    private val COPY_BUFFER_SIZE = 256 * 1024

    private val connLock = Any()
    private val clients = mutableMapOf<String, Pair<FtpServer, FTPClient>>()

    private fun ftpServers(): List<FtpServer> =
        store.records("ftp").mapNotNull { RemoteLocations.decodeFtp(it.payload) }

    private fun ftpServer(host: String): FtpServer? = ftpServers().firstOrNull { it.host == host }

    override fun locationWizard(): LocationWizard = RemoteLocations.ftpWizard()
    override fun encodeLocation(location: Any): ByteArray? =
        (location as? FtpServer)?.let(RemoteLocations::encodeFtp)
    override fun decodeLocation(payload: ByteArray): Any? = RemoteLocations.decodeFtp(payload)
    override fun locationId(location: Any): String? = (location as? FtpServer)?.host

    override fun presentTitle(location: Any): String? =
        (location as? FtpServer)?.name?.takeIf { it.isNotBlank() }

    override val locationSection: String get() = "network"
    override val locationIcon: PageIcon = PageIcon.Vector(FolderIcons.Cloud)

    override fun entries(context: android.content.Context): List<io.furryr.file.core.LocationEntry> =
        ftpServers().map { location ->
            io.furryr.file.core.LocationEntry(
                id = location.host,
                title = location.name.ifBlank { location.host },
                subtitle = "FTP · ${location.username.ifBlank { "anonymous" }}@${location.host}:${location.port}",
                root = "ftp://${location.host}/",
                provider = this,
                actions = object : io.furryr.file.core.LocationActions {
                    override suspend fun rename(name: String): Result<Unit> = runCatching {
                        val stored = store.record("ftp", location.host) ?: error("No location")
                        val current = RemoteLocations.decodeFtp(stored.payload) ?: error("Cannot decode")
                        val renamed = current.copy(name = name)
                        store.save(
                            stored.copy(title = name, payload = RemoteLocations.encodeFtp(renamed)),
                        ).getOrThrow()
                    }

                    override suspend fun delete(): Result<Unit> =
                        store.delete("ftp", location.host)
                },
            )
        }


    // ── LocationEditing ──────────────────────────────────────────────
    override suspend fun editForm(locationId: String): io.furryr.file.addon.api.location.LocationEdit? {
        return RemoteEditor(
            wizard = RemoteLocations.ftpWizard(),
            store = store,
            providerId = "ftp",
            locationId = locationId,
            decode = { RemoteLocations.decodeFtp(it) },
            encode = { RemoteLocations.encodeFtp(it as FtpServer) },
            rebuild = ::rebuildRemote,
        ).asEdit()
    }

    override suspend fun saveEdit(locationId: String, values: Map<String, String?>): Result<Unit> {
        val editor = RemoteEditor(
            wizard = RemoteLocations.ftpWizard(),
            store = store,
            providerId = "ftp",
            locationId = locationId,
            decode = { RemoteLocations.decodeFtp(it) },
            encode = { RemoteLocations.encodeFtp(it as FtpServer) },
            rebuild = ::rebuildRemote,
        )
        return editor.save(values)
    }

    override fun isAvailable(): Boolean = true

    override suspend fun connect(): Result<Unit> = Result.success(Unit)

    override suspend fun disconnect() {
        synchronized(connLock) {
            clients.values.forEach { (_, client) -> runCatching { client.disconnect() } }
            clients.clear()
        }
    }

    override suspend fun list(path: String): Result<List<FileEntry>> = runCatching {
        if (path == "/") {
            return@runCatching ftpServers().map { server ->
                FileEntry(
                    name = server.name,
                    path = "ftp://${server.host}/",
                    isDirectory = true,
                    modifiedAt = 0,
                    size = 0,
                    mode = 0x41ED.toInt(), // drwxrwxr-x
                )
            }
        }
        val (server, remotePath) = resolveServerPath(path)
        val ftp = client(server)
        val files = ftp.listFiles(remotePath) ?: emptyArray()
        val baseUri = "ftp://${server.host}${if (remotePath == "/") "" else remotePath}"
        files.filter { it.name.isNotEmpty() }.map { f ->
            FileEntry(
                name = f.name,
                path = "$baseUri/${f.name}",
                isDirectory = f.isDirectory,
                modifiedAt = f.timestamp?.timeInMillis ?: 0,
                mode = if (f.isDirectory) 0x41ED.toInt() else 0x81A4.toInt(),
                size = if (f.isDirectory) 0L else f.size,
            )
        }
    }

    override suspend fun stat(path: String): Result<ProviderStat> = runCatching {
        val (server, remotePath) = resolveServerPath(path)
        val ftp = client(server)
        val entry = mlistFile(ftp, remotePath)
        if (entry == null) {
            ProviderStat(exists = false)
        } else {
            ProviderStat(
                exists = true,
                isDirectory = entry.isDirectory,
                totalBytes = if (entry.isDirectory) 0L else entry.size,
            )
        }
    }

    override suspend fun createFile(path: String): Result<Unit> = runCatching {
        val (server, remotePath) = resolveServerPath(path)
        val ftp = client(server)
        if (!ftp.storeFile(remotePath, object : InputStream() {
            override fun read(): Int = -1
        })) {
            throw IllegalStateException("Failed to create file: $path")
        }
    }

    override suspend fun createDirectory(path: String): Result<Unit> = runCatching {
        val (server, remotePath) = resolveServerPath(path)
        val ftp = client(server)
        if (!ftp.makeDirectory(remotePath)) {
            throw IllegalStateException("Failed to create directory: $path")
        }
    }

    override suspend fun delete(path: String): Result<Unit> = runCatching {
        if (path == "/") throw IllegalArgumentException("Cannot delete ftp:/// root")
        val (server, remotePath) = resolveServerPath(path)
        val ftp = client(server)
        val entry = mlistFile(ftp, remotePath)
        val ok = when {
            entry == null -> false
            entry.isDirectory -> ftp.removeDirectory(remotePath)
            else -> ftp.deleteFile(remotePath)
        }
        if (!ok) throw IllegalStateException("Failed to delete: $path")
    }

    override suspend fun rename(path: String, newName: String): Result<Unit> = runCatching {
        val (server, remotePath) = resolveServerPath(path)
        val ftp = client(server)
        val parent = remotePath.substringBeforeLast('/', "/")
        val to = if (parent.endsWith('/')) "$parent$newName" else "$parent/$newName"
        if (!ftp.rename(remotePath, to)) {
            throw IllegalStateException("Failed to rename: $path")
        }
    }

    override suspend fun open(path: String, mode: OpenMode): Result<FileSource> = runCatching {
        val (server, remotePath) = resolveServerPath(path)
        val ftp = client(server)
        if (mode == OpenMode.READ) {
            val size = mlistFile(ftp, remotePath)?.takeUnless { it.isDirectory }?.size ?: 0L
            val raw = ftp.retrieveFileStream(remotePath)
                ?: throw FileNotFoundException("Not found: $path")
            val wrapped = object : FilterInputStream(raw) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        runCatching { ftp.completePendingCommand() }
                    }
                }
            }
            return@runCatching StreamFileSource(inputStream = wrapped, size = size, absolutePath = null)
        }
        val staged = File.createTempFile("ftp-", ".stage", cacheDir)
        try {
            SeekableCacheFileSource(
                staged,
                mode,
                "ftp://${server.host}$remotePath",
                commit = { input, _ ->
                    val stored = ftp.storeFile(remotePath, input)
                    if (!stored) throw IllegalStateException("Failed to write: $path")
                },
                preload = if (mode == OpenMode.READ_WRITE) { cache ->
                    val sink = object : OutputStream() {
                        private var offset = 0L
                        override fun write(b: Int) {
                            cache.writeAt(offset, byteArrayOf(b.toByte()))
                            offset++
                        }
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            cache.writeAt(offset, b.copyOfRange(off, off + len))
                            offset += len
                        }
                    }
                    if (!ftp.retrieveFile(remotePath, sink)) {
                        throw FileNotFoundException("Not found: $path")
                    }
                } else null,
            )
        } catch (failure: Throwable) {
            staged.delete()
            throw failure
        }
    }

    override fun copy(from: String, to: String, isCopy: Boolean): Flow<CopyProgress> {
        val (srcServer, _) = resolveServerPath(from)
        val (dstServer, _) = resolveServerPath(to)
        if (srcServer.host != dstServer.host) {
            // Different servers cannot share an FTP transfer; stream the bytes.
            return flow {
                val source = open(from, OpenMode.READ).getOrThrow()
                try {
                    copy(source, to, isCopy).collect { emit(it) }
                } finally {
                    source.close()
                }
            }.flowOn(Dispatchers.IO)
        }
        return flow {
            val (_, srcPath) = resolveServerPath(from)
            val (_, dstPath) = resolveServerPath(to)
            val ftp = client(srcServer)
            val total = mlistFile(ftp, srcPath)?.takeUnless { it.isDirectory }?.size ?: 0L
            val input = ftp.retrieveFileStream(srcPath)
                ?: throw FileNotFoundException("Not found: $from")
            val output = ftp.storeFileStream(dstPath)
                ?: throw IllegalStateException("Cannot open destination: $to")
            try {
                input.use { ins ->
                    output.use { outs ->
                        var copied = 0L
                        val buf = ByteArray(COPY_BUFFER_SIZE)
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            outs.write(buf, 0, n)
                            copied += n
                            emit(CopyProgress(total, copied, from, false, isCopy))
                        }
                        emit(CopyProgress(total, copied, from, true, isCopy))
                    }
                }
            } finally {
                runCatching { ftp.completePendingCommand() }
            }
        }.flowOn(Dispatchers.IO)
    }

    override fun copy(src: FileSource, destPath: String, isCopy: Boolean): Flow<CopyProgress> = flow {
        val (server, remotePath) = resolveServerPath(destPath)
        val ftp = client(server)
        val output = ftp.storeFileStream(remotePath)
            ?: throw IllegalStateException("Cannot open destination: $destPath")
        try {
            output.use { outs ->
                var offset = 0L
                var copied = 0L
                while (true) {
                    val data = src.readChunk(offset, COPY_BUFFER_SIZE)
                    if (data.isEmpty()) break
                    outs.write(data)
                    offset += data.size
                    copied += data.size
                    emit(CopyProgress(src.size, copied, destPath, false, isCopy))
                }
                emit(CopyProgress(src.size, copied, destPath, true, isCopy))
            }
        } finally {
            runCatching { ftp.completePendingCommand() }
        }
    }.flowOn(Dispatchers.IO)

    // ── Internal ───────────────────────────────────────────────────

    private fun resolveServerPath(innerPath: String): Pair<FtpServer, String> {
        if (innerPath == "/" || innerPath.isEmpty()) {
            throw IllegalArgumentException("ftp:/// root has no server")
        }
        val trimmed = innerPath.trimStart('/')
        val slashIdx = trimmed.indexOf('/')
        val host = if (slashIdx >= 0) trimmed.substring(0, slashIdx) else trimmed
        val remotePath = if (slashIdx >= 0) trimmed.substring(slashIdx) else "/"
        val server = ftpServer(host)
            ?: throw IllegalStateException("FTP server '$host' not registered")
        return server to remotePath
    }

    private fun client(server: FtpServer): FTPClient = synchronized(connLock) {
        clients[server.host]?.let { (configured, c) ->
            if (configured == server && c.isConnected && c.isAvailable) return@synchronized c
            runCatching { c.disconnect() }
            clients.remove(server.host)
        }
        val c = FTPClient()
        c.connectTimeout = TIMEOUT_MS
        c.connect(server.host, server.port)
        c.login(server.username, server.password)
        c.setFileType(FTP.BINARY_FILE_TYPE)
        c.enterLocalPassiveMode()
        clients[server.host] = server to c
        c
    }

    /** MLST probe with a graceful fallback to a single-entry LIST query. */
    private fun mlistFile(ftp: FTPClient, remotePath: String): FTPFile? {
        runCatching { ftp.mlistFile(remotePath) }.getOrNull()?.let { return it }
        val parent = remotePath.substringBeforeLast('/', "/")
        val name = remotePath.substringAfterLast('/')
        val dir = ftp.listFiles(if (parent.isEmpty()) "/" else parent)
        return dir?.firstOrNull { it.name == name }
    }
}
