package io.furryr.addon.local

import io.furryr.file.addon.api.location.*
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
import android.content.Context
import io.furryr.file.core.*
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.addon.daemon.api.DaemonExec
import io.furryr.addon.daemon.api.DaemonFiles
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.file.addon.api.execution.ChannelTerminalProcess
import io.furryr.file.addon.api.execution.CommandSpec
import io.furryr.file.addon.api.execution.ExecProvider
import io.furryr.file.addon.api.execution.PipeChannel
import io.furryr.file.addon.api.execution.TerminalProcess
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File

/** Host shell search path; the packaged utilities directory is appended at spawn time. */
private const val HOST_SHELL_PATH =
    "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:" +
        "/system/bin:/system/xbin:/vendor/bin"

/**
 * Local filesystem provider, shipped by the local addon.
 *
 * Ordinary paths use the host daemon (root, Shizuku or direct); app-private
 * paths use the internal app-UID daemon so a shell-UID host daemon never needs
 * access to `filesDir`. All work is delegated to [DaemonFiles]; the provider
 * only maps it onto the [FileProvider] contract.
 */
class LocalAddonProvider(
    private val appContext: Context,
    private val daemon: DaemonApi,
    private val store: LocationStore,
    private val text: (String) -> String,
) : FileProvider, ExecProvider, HostPathProvider, MetadataProvider, LocationSupport,
    io.furryr.file.addon.api.location.LocationEditing {
    private val invalidations = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val changes: Flow<Unit> get() = invalidations

    private val connectionListener: () -> Unit = { invalidations.tryEmit(Unit) }

    fun start() = daemon.addHostConnectionListener(connectionListener)

    fun close() = daemon.removeHostConnectionListener(connectionListener)

    private val appPrivateRoots by lazy {
        // Compare resolved paths on both sides: aliases and traversal must not
        // turn an ordinary host path into an app-private exemption.
        buildList {
            fun addRoot(file: File?) {
                val root = file?.canonicalPath?.trimEnd('/') ?: return
                add(root)
            }
            addRoot(appContext.dataDir)
            addRoot(appContext.createDeviceProtectedStorageContext().dataDir)
            addRoot(appContext.filesDir)
            addRoot(appContext.cacheDir)
            addRoot(appContext.noBackupFilesDir)
            addRoot(appContext.codeCacheDir)
            appContext.getExternalFilesDirs(null).forEach { addRoot(it?.parentFile) }
            appContext.externalCacheDirs.forEach { addRoot(it?.parentFile) }
            appContext.externalMediaDirs.forEach(::addRoot)
        }
    }

    private fun isAppPrivate(path: String): Boolean {
        val canonical = File(path).canonicalPath
        return appPrivateRoots.any { canonical.isAtOrBelow(it) }
    }

    private fun localLocations(): List<io.furryr.file.provider.model.LocalLocation> =
        store.records("file").mapNotNull { record ->
            runCatching {
                val value = org.json.JSONObject(String(record.payload, Charsets.UTF_8))
                io.furryr.file.provider.model.LocalLocation(
                    id = value.getString("id"),
                    name = value.optString("name"),
                    path = value.getString("path"),
                    sortOrder = value.optInt("sortOrder"),
                )
            }.getOrNull()
        }

    override fun locationWizard(): LocationWizard = object : LocationWizard {
        override val kind = "local"
        override val provider = "file"
        override val title: String get() = text("local_wizard_title")
        override val description: String get() = text("local_wizard_desc")
        override val addressPrefix = "file://"

        override fun fromAddress(address: String): Map<String, String?>? {
            val value = address.trim()
            val path = when {
                value.startsWith('/') -> value
                value.startsWith("file://", ignoreCase = true) -> Path.parse(value).toLocalPath()
                else -> return null
            }
            return mapOf("name" to "", "path" to path)
        }

        override fun toAddress(values: Map<String, String?>): String? =
            values["path"]?.takeIf { it.isNotBlank() }

        @Composable
        override fun Form(values: MutableMap<String, String?>) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = values["name"].orEmpty(),
                onValueChange = { values["name"] = it },
                label = { Text(text("local_wizard_name")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = values["path"].orEmpty(),
                onValueChange = { values["path"] = it },
                label = { Text(text("local_wizard_path")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        override fun commit(values: Map<String, String?>): Result<Any> = runCatching {
            val path = values["path"].orEmpty().trim()
            require(path.startsWith('/')) { text("local_wizard_path_required") }
            io.furryr.file.provider.model.LocalLocation(
                id = java.util.UUID.randomUUID().toString(),
                name = values["name"].orEmpty().ifBlank { path },
                path = path,
                sortOrder = 0,
            )
        }
    }
    override fun encodeLocation(location: Any): ByteArray? =
        (location as? io.furryr.file.provider.model.LocalLocation)?.let {
            org.json.JSONObject().apply {
                put("id", it.id); put("name", it.name); put("path", it.path); put("sortOrder", it.sortOrder)
            }.toString().toByteArray()
        }
    override fun decodeLocation(payload: ByteArray): Any? = runCatching {
        val value = org.json.JSONObject(String(payload, Charsets.UTF_8))
        io.furryr.file.provider.model.LocalLocation(
            id = value.getString("id"), name = value.optString("name"),
            path = value.getString("path"), sortOrder = value.optInt("sortOrder"),
        )
    }.getOrNull()
    override fun locationId(location: Any): String? =
        (location as? io.furryr.file.provider.model.LocalLocation)?.id

    override fun presentTitle(location: Any): String? =
        (location as? io.furryr.file.provider.model.LocalLocation)?.name

    override val locationSection: String get() = "local"
    override val locationIcon: PageIcon = PageIcon.Vector(FolderIcons.Folder)

    /**
     * Root, Home and every configured local path are ordinary rows here.
     *
     * The device's own storage is not a shell special case: it is the first
     * thing the local provider contributes, so the drawer needs no built-in
     * row and the labels come from this addon's resources.
     */
    override fun entries(context: Context): List<LocationEntry> = buildList {
        add(storageRow(context, "root", text("nav_root"), "/"))
        add(storageRow(context, "home", text("nav_home"), android.os.Environment.getExternalStorageDirectory().absolutePath))
        localLocations().forEach { location ->
            add(
                LocationEntry(
                    id = location.id,
                    title = location.name.ifBlank { location.path },
                    subtitle = location.path,
                    root = location.path,
                    provider = this@LocalAddonProvider,
                    local = true,
                    actions = object : LocationActions {
                        override suspend fun rename(name: String) = runCatching {
                            val stored = store.record("file", location.id) ?: error("No location")
                            store.save(
                                stored.copy(title = name),
                            ).getOrThrow()
                        }
                        override suspend fun delete() = store.delete("file", location.id)
                    },
                ),
            )
        }
    }

    private fun storageRow(
        context: Context,
        id: String,
        label: String,
        path: String,
    ): LocationEntry {
        val stat = runCatching { android.os.StatFs(path) }.getOrNull()
        val storage = stat?.let {
            StorageInfo(usableBytes = it.availableBytes, totalBytes = it.totalBytes)
        }
        return LocationEntry(
            id = id,
            title = label,
            root = path,
            provider = this,
            local = true,
            storage = storage,
        )
    }


    // ── LocationEditing ──────────────────────────────────────────────
    override suspend fun editForm(locationId: String): io.furryr.file.addon.api.location.LocationEdit? {
        val stored = store.record("file", locationId) ?: return null
        return io.furryr.file.addon.api.location.LocationEdit(
            form = object : io.furryr.file.addon.api.location.LocationForm {
                override val title: String get() = text("local_wizard_title")
                override val description: String get() = text("local_wizard_desc")

                @Composable
                override fun Form(values: MutableMap<String, String?>) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = values["name"].orEmpty(),
                        onValueChange = { values["name"] = it },
                        label = { Text(text("local_wizard_name")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = values["path"].orEmpty(),
                        onValueChange = { values["path"] = it },
                        label = { Text(text("local_wizard_path")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            values = mapOf(
                "name" to stored.title,
                "path" to localPathOf(stored.payload).orEmpty(),
            ),
        )
    }

    override suspend fun saveEdit(locationId: String, values: Map<String, String?>): Result<Unit> =
        runCatching {
            val stored = store.record("file", locationId) ?: error("No location")
            val path = values["path"].orEmpty().trim()
            require(path.startsWith('/')) { text("local_wizard_path_required") }
            val updated = io.furryr.file.provider.model.LocalLocation(
                id = locationId,
                name = values["name"].orEmpty().ifBlank { path },
                path = path,
                sortOrder = 0,
            )
            store.save(stored.copy(title = updated.name, payload = encodeLocation(updated)!!)).getOrThrow()
        }

    private fun localPathOf(payload: ByteArray): String? = runCatching {
        org.json.JSONObject(String(payload, Charsets.UTF_8)).getString("path")
    }.getOrNull()

    private suspend fun files(path: String): DaemonFiles = files(isAppPrivate(path))

    private suspend fun files(appPrivate: Boolean): DaemonFiles {
        if (!appPrivate) {
            daemon.ensureHost().getOrThrow()
            if (!daemon.isHostPrivileged() && !hasStorageReadAccess(appContext)) {
                throw StorageAccessException(text)
            }
        }
        return daemon.files(appPrivate)
    }

    private fun exec(path: String): DaemonExec = daemon.exec(isAppPrivate(path))

    override val schemes: Set<String> get() = setOf("file")
    override val label: String get() = text("local_provider_label")
    override val features: Set<ProviderFeature> get() = setOf(
        ProviderFeature.LIST, ProviderFeature.STAT, ProviderFeature.CREATE_FILE,
        ProviderFeature.CREATE_DIR, ProviderFeature.DELETE, ProviderFeature.RENAME,
        ProviderFeature.STREAM_COPY, ProviderFeature.OPEN,
    )

    override fun innerPath(path: Path): String = path.toLocalPath()

    override fun isAvailable(): Boolean = true

    override suspend fun connect(): Result<Unit> = daemon.ensureHost()

    override suspend fun disconnect() {}

    override suspend fun list(path: String): Result<List<FileEntry>> =
        runCatching { files(path).list(path).getOrThrow() }

    override suspend fun stat(path: String): Result<ProviderStat> =
        runCatching { files(path).stat(path).getOrThrow() }


    override suspend fun createFile(path: String): Result<Unit> =
        runCatching { files(path).createFile(path).getOrThrow() }

    override suspend fun createDirectory(path: String): Result<Unit> =
        runCatching { files(path).createDirectory(path).getOrThrow() }

    override suspend fun delete(path: String): Result<Unit> =
        runCatching { files(path).delete(path).getOrThrow() }

    override suspend fun rename(path: String, newName: String): Result<Unit> =
        runCatching { files(path).rename(path, newName).getOrThrow() }

    override suspend fun open(path: String, mode: OpenMode): Result<FileSource> =
        runCatching { files(path).open(path, mode).getOrThrow() }

    override suspend fun setMode(
        path: String,
        mode: Int,
        applyFiles: Boolean,
        applyDirs: Boolean,
    ): Result<Unit> = runCatching { files(path).setMode(path, mode, applyFiles, applyDirs).getOrThrow() }

    override suspend fun setOwner(
        path: String,
        uid: Int,
        gid: Int,
        applyFiles: Boolean,
        applyDirs: Boolean,
    ): Result<Unit> = runCatching { files(path).setOwner(path, uid, gid, applyFiles, applyDirs).getOrThrow() }

    override suspend fun setModifiedTime(
        path: String,
        modifiedAt: Long,
        applyFiles: Boolean,
        applyDirs: Boolean,
    ): Result<Unit> = runCatching { files(path).setTimes(path, modifiedAt, applyFiles, applyDirs).getOrThrow() }

    override suspend fun accounts(path: String): Result<SystemAccounts> =
        runCatching { files(path).accounts().getOrThrow() }

    override fun copy(from: String, to: String, isCopy: Boolean): Flow<CopyProgress> = flow {
        val fromPrivate = isAppPrivate(from)
        val toPrivate = isAppPrivate(to)
        val sourceFiles = files(fromPrivate)
        if (fromPrivate == toPrivate) {
            sourceFiles.copy(from, to, isCopy).collect { emit(it) }
        } else {
            val destinationFiles = files(toPrivate)
            sourceFiles.open(from, OpenMode.READ).getOrThrow().use { source ->
                destinationFiles.copyFromSource(source, to, isCopy).collect { emit(it) }
            }
        }
    }.flowOn(Dispatchers.IO)

    override fun copy(src: FileSource, destPath: String, isCopy: Boolean): Flow<CopyProgress> = flow {
        files(destPath).copyFromSource(src, destPath, isCopy).collect { emit(it) }
    }.flowOn(Dispatchers.IO)

    override suspend fun terminal(
        cwd: VFolder,
        rows: Int,
        cols: Int,
        terminalId: String,
    ): Result<TerminalProcess> =
        runCatching {
            val path = innerPath(cwd.path)
            val private = isAppPrivate(path)
            val utilityDir = daemon.utilityDir()
            val env = (if (private) emptyMap() else daemon.hubEnvironment(DaemonTarget.Host, terminalId)) +
                mapOf("PATH" to if (utilityDir == null) HOST_SHELL_PATH else "$HOST_SHELL_PATH:$utilityDir")
            val channel = exec(path).spawn(
                CommandSpec(
                    command = "/system/bin/sh",
                    env = env,
                    cwd = path,
                    rows = rows,
                    cols = cols,
                ),
            ).getOrThrow()
            ChannelTerminalProcess(channel)
        }

    override suspend fun spawnPipes(cwd: VFolder, spec: CommandSpec): Result<PipeChannel> =
        runCatching { exec(spec.cwd ?: innerPath(cwd.path)).spawnPipes(spec).getOrThrow() }

    /**
     * The host shell accepts local entries and container entries whose host
     * pathname exists. Any other provider owns bytes that are not a kernel
     * pathname, so it is rejected.
     */
    override fun terminalPath(cwd: VFolder, node: VNode): String? {
        val owner = node.provider ?: return null
        val inner = owner.innerPath(node.path)
        if (owner === this) return hostPath(inner, node is VFolder)
        val hostPaths = owner as? HostPathProvider ?: return null
        return hostPaths.hostPath(inner, node is VFolder)
    }

    override fun hostPath(innerPath: String, followFinal: Boolean): String? = runCatching {
        val file = File(innerPath)
        // Retain file symlinks, but resolve directory aliases such as /sdcard.
        if (followFinal) file.canonicalPath
        else if (file.parentFile == null) "/"
        else File(file.parentFile!!.canonicalFile, file.name).path
    }.getOrNull()
}
