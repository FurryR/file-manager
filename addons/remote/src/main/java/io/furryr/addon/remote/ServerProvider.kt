package io.furryr.addon.remote

import android.content.Context
import io.furryr.addon.remote.api.mutablePath
import io.furryr.addon.remote.api.normalizeRemotePath
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.addon.api.location.LocationEditing
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.addon.api.location.LocationSupport
import io.furryr.file.core.FileProvider
import io.furryr.file.core.LocationActions
import io.furryr.file.core.LocationEntry
import io.furryr.file.core.Path
import io.furryr.file.core.ProviderFeature
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.core.source.SeekableCacheFileSource
import io.furryr.file.provider.model.FtpServer
import io.furryr.file.provider.model.SftpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.InputStream
import java.util.UUID

/** The row id survives address edits. Only the authority belongs in file paths. */
internal data class FileServer(
    val id: String, val host: String, val port: Int, val username: String, val password: String, val name: String,
    val hostKey: String = "",
) {
    fun root(scheme: String) = Path.of(
        scheme, username.ifBlank { null }, uriHost(host), port.takeUnless { it == defaultPort(scheme) },
    )

    fun sameAddress(other: FileServer) =
        host.equals(other.host, true) && port == other.port && username == other.username
}

private fun defaultPort(scheme: String) = if (scheme == "ftp") 21 else 22

/** FTP and SFTP share the same location model and staged writable handles. */
internal abstract class ServerProvider(
    private val store: LocationStore,
    private val cacheDir: File,
    private val scheme: String,
) : FileProvider, LocationSupport, LocationEditing {
    override val schemes = setOf(scheme)
    override val features = setOf(
        ProviderFeature.LIST, ProviderFeature.STAT, ProviderFeature.CREATE_FILE, ProviderFeature.CREATE_DIR,
        ProviderFeature.DELETE, ProviderFeature.RENAME, ProviderFeature.OPEN, ProviderFeature.STREAM_COPY,
    )
    override val locationSection get() = "network"
    override val locationIcon get() = PageIcon.Vector(FolderIcons.Cloud)
    override suspend fun prepareMoveSource(path: String, directory: Boolean) =
        remoteRemoval(path, directory, ::resolve) { server, remote ->
            remove(server, mutablePath(remote), directory)
        }

    protected abstract fun remove(server: FileServer, path: String, directory: Boolean)
    override fun isAvailable() = true
    override suspend fun connect() = Result.success(Unit)

    abstract override fun locationWizard(): SimpleWizard

    private fun server(location: Any?, id: String) = when (location) {
        is FtpServer -> FileServer(id, location.host, location.port, location.username, location.password, location.name)
        is SftpServer -> FileServer(id, location.host, location.port, location.username, location.password, location.name)
        else -> null
    }

    private fun servers() = store.records(scheme).mapNotNull { server(decodeLocation(it.payload), it.id) }

    override fun locationId(location: Any): String? {
        val address = server(location, "") ?: return null
        return servers().firstOrNull(address::sameAddress)?.id ?: UUID.randomUUID().toString()
    }

    override fun presentTitle(location: Any) = server(location, "")?.name

    override fun entries(context: Context) = servers().map { server ->
        LocationEntry(
            id = server.id,
            title = server.name.ifBlank { server.host },
            subtitle = "${scheme.uppercase()} · ${server.username.ifBlank { "anonymous" }}@${uriHost(server.host)}:${server.port}",
            root = server.root(scheme).toString(),
            provider = this,
            actions = object : LocationActions {
                override suspend fun rename(name: String) = saveEdit(server.id, mapOf("name" to name))
                override suspend fun delete() = store.delete(scheme, server.id).onSuccess { RemoteProviders.forget(server.id) }
            },
        )
    }

    private fun editor(id: String) = RemoteEditor(
        locationWizard(), store, scheme, id, ::decodeLocation, { requireNotNull(encodeLocation(it)) },
    )

    override suspend fun editForm(locationId: String) = editor(locationId).asEdit()
    override suspend fun saveEdit(locationId: String, values: Map<String, String?>) = editor(locationId).save(values)

    protected fun resolve(path: String): Pair<FileServer, String> {
        val inner = path.trimStart('/')
        val authority = inner.substringBefore('/')
        require(authority.isNotEmpty()) { "Select a remote connection first" }
        val address = Path.parse("$scheme://$authority/")
        val matches = servers().filter { server ->
            server.host.removeSurrounding("[", "]").equals(address.host?.removeSurrounding("[", "]"), true) &&
                (address.userInfo == null || address.userInfo == server.username) &&
                (address.port == null || address.port == server.port)
        }
        val server = matches.singleOrNull() ?: matches.singleOrNull {
            it.port == (address.port ?: defaultPort(scheme)) && it.username == address.userInfo.orEmpty()
        }
            ?: error("No unique $scheme connection for this address")
        val remote = normalizeRemotePath("/" + inner.substringAfter('/', ""))
        return connection(server) to remote
    }

    protected open fun connection(server: FileServer) = server

    override fun transferPath(path: Path): Path {
        if (path.host == null) return path
        val (server, remote) = resolve(innerPath(path))
        // SFTP and SSH may expose the same filesystem through different providers.
        if (scheme == "sftp") return sshTransferPath(server.host, server.port, remote)
        return Path.of(scheme, server.username.ifBlank { "anonymous" }, uriHost(server.host).lowercase(),
            server.port, remote.split('/'))
    }

    protected suspend fun <T> io(block: () -> T): Result<T> =
        runInterruptible(Dispatchers.IO) { runCatching(block) }

    override suspend fun list(path: String) = io {
        if (path == "/") servers().map {
            FileEntry(it.name.ifBlank { it.host }, it.root(scheme).toString(), true, 0, mode = 0x41ED)
        } else {
            val (server, remote) = resolve(path)
            list(server, remote)
        }
    }

    override suspend fun stat(path: String) = io {
        if (path == "/") ProviderStat(exists = true, isDirectory = true) else {
            val (server, remote) = resolve(path)
            stat(server, remote)
        }
    }

    protected abstract fun list(server: FileServer, path: String): List<FileEntry>
    protected abstract fun stat(server: FileServer, path: String): ProviderStat
    protected abstract fun read(server: FileServer, path: String): FileSource
    protected abstract fun upload(server: FileServer, path: String, input: InputStream, length: Long)

    override suspend fun open(path: String, mode: OpenMode): Result<FileSource> = openRemote {
        val (server, remote) = resolve(path)
        if (mode == OpenMode.READ) return@openRemote read(server, remote)
        mutablePath(remote)
        val file = File.createTempFile("$scheme-", ".stage", cacheDir)
        try {
            SeekableCacheFileSource(
                file, mode, server.uri(remote),
                commit = { input, length ->
                    check(resolve(path) == (server to remote)) { "Connection changed during transfer" }
                    upload(server, remote, input, length)
                },
                preload = if (mode == OpenMode.READ_WRITE) { target ->
                    read(server, remote).use { it.copyBytes(target) {} }
                } else null,
            )
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }

    protected fun FileServer.uri(path: String) = root(scheme).toString().trimEnd('/') + path.replace("!", "!!")

    override fun copy(from: String, to: String, isCopy: Boolean) =
        copyRemote(from, to, isCopy, ::resolve, FileServer::sameAddress)
    override fun copy(src: FileSource, destPath: String, isCopy: Boolean) = copyStaged(src, destPath, isCopy)
}
