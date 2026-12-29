package io.furryr.addon.remote

import io.furryr.addon.remote.api.*
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon

import io.furryr.file.core.FileProvider
import io.furryr.file.core.Path
import io.furryr.file.core.ProviderFeature
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.core.source.SeekableCacheFileSource
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.addon.api.location.LocationSupport
import io.furryr.file.addon.api.location.LocationWizard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.FileNotFoundException
import java.net.URI

/** The AList provider; file bytes are staged because the API is not seekable. */
internal class AlistProvider(
    private val cacheDir: File,
    private val store: LocationStore,
) : FileProvider, LocationSupport, io.furryr.file.addon.api.location.LocationEditing {
    override val schemes: Set<String> get() = setOf(RemoteSchemes.ALIST)
    override val label: String get() = RemoteStrings.text("provider_alist")
    override val features = setOf(
        ProviderFeature.LIST, ProviderFeature.STAT, ProviderFeature.OPEN,
        ProviderFeature.CREATE_FILE, ProviderFeature.CREATE_DIR,
        ProviderFeature.DELETE, ProviderFeature.RENAME, ProviderFeature.STREAM_COPY,
    )


    // ── LocationEditing ──────────────────────────────────────────────
    override suspend fun editForm(locationId: String): io.furryr.file.addon.api.location.LocationEdit? {
        return RemoteEditor(
            wizard = RemoteLocations.alistWizard(),
            store = store,
            providerId = RemoteSchemes.ALIST,
            locationId = locationId,
            decode = { RemoteLocations.decodeAlist(it) },
            encode = { RemoteLocations.encodeAlist(it as AlistLocation) },
        ).asEdit()
    }

    override suspend fun saveEdit(locationId: String, values: Map<String, String?>): Result<Unit> {
        val editor = RemoteEditor(
            wizard = RemoteLocations.alistWizard(),
            store = store,
            providerId = RemoteSchemes.ALIST,
            locationId = locationId,
            decode = { RemoteLocations.decodeAlist(it) },
            encode = { RemoteLocations.encodeAlist(it as AlistLocation) },
        )
        return editor.save(values)
    }

    override fun isAvailable(): Boolean = true
    override suspend fun connect(): Result<Unit> = Result.success(Unit)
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
                        val stored = store.record(RemoteSchemes.ALIST, location.id) ?: error("No location")
                        store.save(
                            stored.copy(title = name, payload = RemoteLocations.encodeAlist(location.withName(name))),
                        ).getOrThrow()
                    }

                    override suspend fun delete(): Result<Unit> =
                        store.delete(RemoteSchemes.ALIST, location.id).onSuccess { RemoteProviders.forget(location.id) }
                },
            )
        }

    override suspend fun disconnect() = Unit

    override fun locationWizard(): LocationWizard = RemoteLocations.alistWizard()
    override fun encodeLocation(location: Any): ByteArray? =
        (location as? AlistLocation)?.let(RemoteLocations::encodeAlist)
    override fun decodeLocation(payload: ByteArray): Any? = RemoteLocations.decodeAlist(payload)
    override fun locationId(location: Any): String? = (location as? AlistLocation)?.id

    override fun presentTitle(location: Any): String? =
        (location as? AlistLocation)?.name?.takeIf { it.isNotBlank() }

    override suspend fun list(path: String): Result<List<FileEntry>> = io {
        if (path == "/") {
            candidates().map {
                FileEntry(it.rootEntryName(), it.entryUri, true, 0, mode = 0x41ED)
            }
        } else {
            val (location, remote) = resolve(path)
            AlistBackend(location).list(remote).map { entry ->
                validName(entry.name)
                FileEntry(
                    name = entry.name,
                    path = "${RemoteSchemes.ALIST}://${location.pathAuthority}" +
                        "${remote.trimEnd('/')}/${entry.name}".replace("!", "!!"),
                    isDirectory = entry.isDirectory,
                    modifiedAt = entry.modifiedAt,
                    isSymlink = entry.isSymlink,
                    mode = entry.mode,
                    size = entry.size,
                )
            }
        }
    }

    override suspend fun stat(path: String): Result<ProviderStat> = io {
        if (path == "/") ProviderStat(exists = true, isDirectory = true) else {
            val (location, remote) = resolve(path)
            val info = AlistBackend(location).stat(remote)
            ProviderStat(
                exists = info != null,
                isDirectory = info?.isDirectory == true,
                totalBytes = info?.size ?: 0,
                size = info?.size ?: 0,
                modifiedAt = info?.modifiedAt ?: 0,
            )
        }
    }

    override suspend fun createFile(path: String): Result<Unit> = io {
        val (location, remote) = resolve(path)
        AlistBackend(location).createFile(mutablePath(remote))
    }

    override suspend fun createDirectory(path: String): Result<Unit> = io {
        val (location, remote) = resolve(path)
        AlistBackend(location).createDirectory(mutablePath(remote))
    }

    override suspend fun delete(path: String): Result<Unit> = io {
        val (location, remote) = resolve(path)
        AlistBackend(location).delete(mutablePath(remote))
    }

    override suspend fun prepareMoveSource(path: String, directory: Boolean) =
        remoteRemoval(path, directory, ::resolve) { location, remote ->
            val client = AlistBackend(location)
            // AList removal is recursive. Refresh first so newly added children survive a move.
            if (directory) {
                check(client.stat(remote)?.isDirectory == true) { "Source directory changed during transfer" }
                check(client.list(remote).isEmpty()) { "Source directory is no longer empty" }
            }
            client.delete(mutablePath(remote))
        }

    override suspend fun rename(path: String, newName: String): Result<Unit> = io {
        val (location, remote) = resolve(path)
        AlistBackend(location).rename(mutablePath(remote), validName(newName))
    }

    override suspend fun open(path: String, mode: OpenMode): Result<FileSource> = openRemote {
        val (location, remote) = resolve(path)
        val client = AlistBackend(location)
        val display = "${RemoteSchemes.ALIST}://${location.pathAuthority}${remote.replace("!", "!!")}"
        if (mode != OpenMode.READ) mutablePath(remote)
        val info = if (mode == OpenMode.WRITE) null else client.stat(remote) ?: throw FileNotFoundException(remote)
        require(info?.isDirectory != true) { "Cannot open a directory as a file" }
        val file = newCache()
        try {
            SeekableCacheFileSource(
                file,
                mode,
                display,
                commit = if (mode != OpenMode.READ) { input, length ->
                    check(resolve(path).first == location) { "Connection changed during transfer" }
                    client.upload(remote, input, length)
                } else null,
                // The preload runs inside the constructor, so a directory password
                // failure surfaces from open() as the typed error the caller
                // prompts for, before any handle is handed out.
                preload = if (info != null) { cache ->
                    var offset = 0L
                    client.download(remote, info.size) { bytes, length ->
                        cache.writeAt(offset, bytes.copyOf(length))
                        offset += length
                    }
                } else null,
            )
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }

    private fun AlistLocation.serverRoot(): Path {
        val url = URI(endpoint).normalize()
        val port = if (url.port != -1) url.port else if (url.scheme == "https") 443 else 80
        return Path.of(scheme, host = url.host.lowercase(), port = port, segments = url.rawPath.split('/'))
    }

    override fun transferPath(path: Path): Path {
        if (path.host == null) return path
        val (location, remote) = resolve(innerPath(path))
        return remote.split('/').filter(String::isNotEmpty).fold(location.serverRoot(), Path::child)
    }

    override fun copy(from: String, to: String, isCopy: Boolean) =
        copyRemote(from, to, isCopy, ::resolve) { a, b -> a.serverRoot() == b.serverRoot() }

    override fun copy(src: FileSource, destPath: String, isCopy: Boolean) = copyStaged(src, destPath, isCopy)

    private fun candidates(): List<AlistLocation> =
        store.records(RemoteSchemes.ALIST).mapNotNull { RemoteLocations.decodeAlist(it.payload) }

    private fun resolve(path: String): Pair<AlistLocation, String> {
        require(path != "/") { "Select a remote connection first" }
        val inner = path.trimStart('/')
        val authority = inner.substringBefore('/')
        val location = candidates().firstOrNull { it.id == authority }
            ?: error("Remote connection $authority no longer exists; edit the location")
        return location to normalizeRemotePath(if ('/' in inner) "/" + inner.substringAfter('/') else "/")
    }

    private fun newCache(): File = File.createTempFile("remote-", ".stage", cacheDir)

    private suspend fun <T> io(block: () -> T): Result<T> =
        runInterruptible(Dispatchers.IO) { runCatching(block) }
}
