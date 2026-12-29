package io.furryr.addon.remote

import io.furryr.addon.remote.api.*
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon

import io.furryr.file.core.FileProvider
import io.furryr.file.core.MetadataProvider
import io.furryr.file.core.Path
import io.furryr.file.core.ProviderFeature
import io.furryr.file.core.SystemAccounts
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.core.source.SeekableCacheFileSource
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.addon.api.location.LocationSupport
import io.furryr.file.addon.api.location.LocationWizard
import io.furryr.file.addon.api.execution.ExecProvider
import io.furryr.file.addon.api.execution.TerminalProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/** The SSH provider; files stream over live SFTP/exec channels. */
internal class SshProvider(
    private val cacheDir: File,
    private val store: LocationStore,
) : FileProvider, ExecProvider, MetadataProvider, LocationSupport, io.furryr.file.addon.api.location.LocationEditing {
    override val schemes: Set<String> get() = setOf(RemoteSchemes.SSH)
    override val label: String get() = RemoteStrings.text("provider_ssh")
    override val features = setOf(
        ProviderFeature.LIST, ProviderFeature.STAT, ProviderFeature.OPEN,
        ProviderFeature.CREATE_FILE, ProviderFeature.CREATE_DIR,
        ProviderFeature.DELETE, ProviderFeature.RENAME, ProviderFeature.STREAM_COPY,
    )


    // ── LocationEditing ──────────────────────────────────────────────
    override suspend fun editForm(locationId: String): io.furryr.file.addon.api.location.LocationEdit? {
        return RemoteEditor(
            wizard = RemoteLocations.sshWizard(),
            store = store,
            providerId = RemoteSchemes.SSH,
            locationId = locationId,
            decode = { RemoteLocations.decodeSsh(it) },
            encode = { RemoteLocations.encodeSsh(it as SshLocation) },
        ).asEdit()
    }

    override suspend fun saveEdit(locationId: String, values: Map<String, String?>): Result<Unit> {
        val editor = RemoteEditor(
            wizard = RemoteLocations.sshWizard(),
            store = store,
            providerId = RemoteSchemes.SSH,
            locationId = locationId,
            decode = { RemoteLocations.decodeSsh(it) },
            encode = { RemoteLocations.encodeSsh(it as SshLocation) },
        )
        return editor.save(values)
    }

    override fun isAvailable(): Boolean = true
    override suspend fun connect(): Result<Unit> = Result.success(Unit)

    override fun locationWizard(): LocationWizard = RemoteLocations.sshWizard()
    override fun encodeLocation(location: Any): ByteArray? =
        (location as? SshLocation)?.let(RemoteLocations::encodeSsh)
    override fun decodeLocation(payload: ByteArray): Any? = RemoteLocations.decodeSsh(payload)
    override fun locationId(location: Any): String? = (location as? SshLocation)?.id

    override fun presentTitle(location: Any): String? =
        (location as? SshLocation)?.name?.takeIf { it.isNotBlank() }

    override val locationSection: String get() = "network"
    override val locationIcon: PageIcon = PageIcon.Vector(FolderIcons.Cloud)

    override fun entries(context: android.content.Context): List<io.furryr.file.core.LocationEntry> =
        candidates().map { location ->
            io.furryr.file.core.LocationEntry(
                id = location.id,
                title = location.name.ifBlank { location.rootEntryName() },
                subtitle = location.subtitle(),
                root = location.uri,
                provider = this,
                actions = object : io.furryr.file.core.LocationActions {
                    override suspend fun rename(name: String): Result<Unit> = runCatching {
                        val stored = store.record(RemoteSchemes.SSH, location.id) ?: error("No location")
                        store.save(
                            stored.copy(title = name, payload = RemoteLocations.encodeSsh(location.withName(name))),
                        ).getOrThrow()
                    }

                    override suspend fun delete(): Result<Unit> =
                        store.delete(RemoteSchemes.SSH, location.id).onSuccess { RemoteProviders.forget(location.id) }
                },
            )
        }

    override suspend fun disconnect() {
        SshControls.closeAll()
        SshWorkers.closeAll()
        SshConnections.disconnectAll()
    }

    override suspend fun list(path: String): Result<List<FileEntry>> = io {
        if (path == "/") {
            candidates().map {
                FileEntry(it.rootEntryName(), it.entryUri, true, 0, mode = 0x41ED)
            }
        } else {
            val (location, remote) = resolve(path)
            SshExecBackend(location).list(remote).map { entry ->
                validName(entry.name)
                FileEntry(
                    name = entry.name,
                    path = location.entryUri + (remote.trim('/') + "/" + entry.name).trimStart('/').replace("!", "!!"),
                    isDirectory = entry.isDirectory,
                    modifiedAt = entry.modifiedAt,
                    isSymlink = entry.isSymlink,
                    mode = entry.mode,
                    size = entry.size,
                    uid = entry.uid,
                    gid = entry.gid,
                    owner = entry.owner,
                    group = entry.group,
                )
            }
        }
    }

    override suspend fun stat(path: String): Result<ProviderStat> = io {
        if (path == "/") ProviderStat(exists = true, isDirectory = true) else {
            val (location, remote) = resolve(path)
            val client = SshExecBackend(location)
            val info = client.stat(remote)
            val space = if (info?.isDirectory == true) runCatching { client.space(remote) }.getOrNull() else null
            ProviderStat(
                exists = info != null,
                isDirectory = info?.isDirectory == true,
                canCreateChildren = info?.isDirectory == true && client.canWrite(remote),
                totalBytes = space?.first ?: info?.size ?: 0,
                usableBytes = space?.second ?: 0,
                size = info?.size ?: 0,
                modifiedAt = info?.modifiedAt ?: 0,
            )
        }
    }

    override suspend fun createFile(path: String): Result<Unit> = io {
        val (location, remote) = resolve(path)
        SshExecBackend(location).createFile(mutablePath(remote))
    }

    override suspend fun createDirectory(path: String): Result<Unit> = io {
        val (location, remote) = resolve(path)
        SshExecBackend(location).createDirectory(mutablePath(remote))
    }

    override suspend fun delete(path: String): Result<Unit> = io {
        val (location, remote) = resolve(path)
        SshExecBackend(location).delete(mutablePath(remote))
    }

    override suspend fun prepareMoveSource(path: String, directory: Boolean) =
        remoteRemoval(path, directory, ::resolve) { location, remote ->
            SshExecBackend(location).removeMovedEntry(remote, directory)
        }

    override suspend fun rename(path: String, newName: String): Result<Unit> = io {
        val (location, remote) = resolve(path)
        SshExecBackend(location).rename(mutablePath(remote), validName(newName))
    }

    override suspend fun prepareReplacement(original: String, replacement: String): Result<Unit> = io {
        val (location, source) = resolve(original)
        val (other, target) = resolve(replacement)
        require(location.id == other.id) { "Replacement must use the same remote connection" }
        SshExecBackend(location).prepareReplacement(mutablePath(source), mutablePath(target))
    }

    override suspend fun open(path: String, mode: OpenMode): Result<FileSource> = openRemote {
        val (location, remote) = resolve(path)
        val client = SshExecBackend(location)
        val display = location.entryUri + remote.trimStart('/').replace("!", "!!")
        if (mode != OpenMode.READ) {
            mutablePath(remote)
            val file = newCache()
            return@openRemote try {
                SeekableCacheFileSource(
                    file, mode, display,
                    commit = { input, length ->
                        check(resolve(path).first == location) { "Connection changed during transfer" }
                        client.uploadStream(remote, input, length)
                    },
                    preload = if (mode == OpenMode.READ_WRITE) { target ->
                        val info = client.stat(remote) ?: throw FileNotFoundException(remote)
                        require(!info.isDirectory && !info.isSymlink) { "Cannot replace a directory or symbolic link" }
                        client.openRead(remote, info.size).use { it.copyBytes(target) {} }
                    } else null,
                )
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        }
        val info = client.stat(remote) ?: throw FileNotFoundException("Remote file does not exist")
        require(!info.isDirectory) { "Cannot open a directory as a file" }
        client.openRead(remote, info.size)
    }

    override fun transferPath(path: Path): Path {
        if (path.host == null) return path
        val (location, remote) = resolve(innerPath(path))
        return sshTransferPath(location.host, location.port, remote)
    }

    override fun copy(from: String, to: String, isCopy: Boolean) =
        copyRemote(from, to, isCopy, ::resolve) { a, b -> a.host.equals(b.host, true) && a.port == b.port }

    override fun copy(src: FileSource, destPath: String, isCopy: Boolean): Flow<CopyProgress> = flow {
        val (location, remote) = resolve(destPath)
        mutablePath(remote)
        val client = SshExecBackend(location)
        val total = src.size
        if (src.readable && total > 0) {
            val counter = AtomicLong(0)
            val input = CountingInputStream(SourceInputStream(src), counter)
            coroutineScope {
                val upload = async(Dispatchers.IO) {
                    runInterruptible { client.uploadStream(remote, input, total) }
                }
                try {
                    while (!upload.isCompleted) {
                        emit(CopyProgress(total, minOf(counter.get(), total), remote, false, isCopy))
                        delay(200)
                    }
                    upload.await()
                } catch (failure: Throwable) {
                    upload.cancel()
                    throw failure
                }
            }
            emit(CopyProgress(total, total, remote, true, isCopy))
            return@flow
        }
        copyStaged(src, destPath, isCopy).collect { emit(it) }
    }.flowOn(Dispatchers.IO)

    override suspend fun setMode(
        path: String,
        mode: Int,
        applyFiles: Boolean,
        applyDirs: Boolean,
    ): Result<Unit> = io {
        val (location, remote) = resolve(path)
        SshExecBackend(location).setMode(mutablePath(remote), mode, applyFiles, applyDirs)
    }

    override suspend fun setOwner(
        path: String,
        uid: Int,
        gid: Int,
        applyFiles: Boolean,
        applyDirs: Boolean,
    ): Result<Unit> = io {
        val (location, remote) = resolve(path)
        SshExecBackend(location).setOwner(mutablePath(remote), uid, gid, applyFiles, applyDirs)
    }

    override suspend fun setModifiedTime(
        path: String,
        modifiedAt: Long,
        applyFiles: Boolean,
        applyDirs: Boolean,
    ): Result<Unit> = io {
        val (location, remote) = resolve(path)
        SshExecBackend(location).setModifiedTime(mutablePath(remote), modifiedAt, applyFiles, applyDirs)
    }

    override suspend fun accounts(path: String): Result<SystemAccounts> = io {
        val (location, _) = resolve(path)
        SshExecBackend(location).accounts()
    }

    override suspend fun terminal(
        cwd: VFolder,
        rows: Int,
        cols: Int,
        terminalId: String,
    ): Result<TerminalProcess> =
        runInterruptible(Dispatchers.IO) {
            runCatching {
                val (location, remote) = resolve(innerPath(cwd.path))
                SshTerminalProcess(SshTerminals.open(location, remote, rows, cols))
            }
        }

    /**
     * Only this SSH connection's own entries exist in its shell.
     *
     * The comparison is address-only on purpose: the shell asks for this while
     * composing the toolbar, so it must not read the encrypted location store
     * (a SQLite query plus one Keystore AES decryption per connection) or the
     * whole UI stalls on every recomposition.
     */
    override fun terminalPath(cwd: VFolder, node: VNode): String? {
        if (node.provider !== this) return null
        val target = cwd.path
        val remote = node.path
        if (target.host == null || remote.scheme != target.scheme || remote.isViewed) return null
        if (remote.userInfo != target.userInfo) return null
        if (!target.host.equals(remote.host, true) || (remote.port ?: 22) != (target.port ?: 22)) return null
        return "/" + remote.segmentList.joinToString("/")
    }

    private fun candidates(): List<SshLocation> =
        store.records(RemoteSchemes.SSH).mapNotNull { RemoteLocations.decodeSsh(it.payload) }

    private fun resolve(path: String): Pair<SshLocation, String> {
        require(path != "/") { "Select a remote connection first" }
        val inner = path.trimStart('/')
        val authority = inner.substringBefore('/')
        val locations = candidates()
        val address = Path.parse("ssh://$authority/")
        val location = locations.firstOrNull { it.id == authority }
            ?: locations.firstOrNull {
                it.username == address.userInfo && it.port == (address.port ?: 22) &&
                    uriHost(it.host).equals(address.host, ignoreCase = true)
            }
            ?: error("Remote connection $authority no longer exists; edit the location")
        return location to normalizeRemotePath(if ('/' in inner) "/" + inner.substringAfter('/') else "/")
    }

    private fun newCache(): File = File.createTempFile("remote-", ".stage", cacheDir)

    private suspend fun <T> io(block: () -> T): Result<T> =
        runInterruptible(Dispatchers.IO) { runCatching(block) }
}

/** Sequential [InputStream] adapter over a positional [FileSource]. */
private class SourceInputStream(private val source: FileSource) : InputStream() {
    private var offset = 0L
    private var buffer = ByteArray(0)
    private var position = 0
    private var eof = false

    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= buffer.size) {
            if (eof) return -1
            buffer = source.readChunk(this.offset, CHUNK)
            position = 0
            if (buffer.isEmpty()) {
                eof = true
                return -1
            }
        }
        val count = minOf(length, buffer.size - position)
        System.arraycopy(buffer, position, bytes, offset, count)
        position += count
        this.offset += count
        return count
    }

    private companion object {
        const val CHUNK = 256 * 1024
    }
}

/** Reports how many bytes the remote side has pulled while an upload runs. */
private class CountingInputStream(
    private val input: InputStream,
    private val counter: AtomicLong,
) : InputStream() {
    override fun read(): Int = input.read().also { if (it >= 0) counter.incrementAndGet() }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
        input.read(bytes, offset, length).also { if (it > 0) counter.addAndGet(it.toLong()) }
    override fun close() = input.close()
}
