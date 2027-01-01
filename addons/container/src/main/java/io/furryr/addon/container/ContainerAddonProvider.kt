package io.furryr.addon.container

import io.furryr.file.addon.api.location.*
import io.furryr.addon.container.api.Container
import io.furryr.addon.container.api.ContainerBackend
import io.furryr.addon.container.api.ContainerState
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.core.*

import android.content.Context
import io.furryr.file.container.ContainerDaemonLauncher
import io.furryr.file.container.ContainerManager
import io.furryr.file.container.ContainerPaths
import io.furryr.addon.container.api.ContainerUris
import io.furryr.file.addon.api.location.LocationSupport
import io.furryr.addon.daemon.api.DaemonTarget

import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.addon.api.execution.CommandSpec
import io.furryr.file.addon.api.execution.PipeChannel
import io.furryr.file.addon.api.execution.ChannelTerminalProcess
import io.furryr.file.addon.api.execution.ExecProvider
import io.furryr.file.addon.api.execution.TerminalProcess
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File

/**
 * [FileProvider] for containers. Each container has its own dedicated daemon
 * (chroot or proot) started by [DaemonManager] through the app's launcher.
 *
 * `container://<name>/<path>` maps to `<path>` inside that container's daemon;
 * `container:///` lists the app-local set of containers.
 */
class ContainerAddonProvider(
    private val appContext: Context,
    private val text: (String) -> String,
) : FileProvider, ExecProvider, HostPathProvider, LocationSupport {
    private val invalidations = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val changes: Flow<Unit> get() = invalidations

    init {
        ContainerServices.daemon.addNamedChangeListener { invalidations.tryEmit(Unit) }
    }

    override val schemes: Set<String> get() = setOf(ContainerUris.SCHEME)
    override val label: String get() = text("addon_name")
    override val features: Set<ProviderFeature> get() = setOf(
        ProviderFeature.LIST, ProviderFeature.STAT, ProviderFeature.CREATE_FILE,
        ProviderFeature.CREATE_DIR, ProviderFeature.DELETE, ProviderFeature.RENAME,
        ProviderFeature.STREAM_COPY, ProviderFeature.OPEN,
    )

    /**
     * One row per container, with start/stop/rename/delete.
     *
     * A container is not a persisted location record: it is live state owned by
     * this addon, so the row is built here and a lifecycle change asks the
     * drawer to reload through [LocationEvents].
     */
    override val locationSection: String get() = "container"
    override val locationIcon: PageIcon = PageIcon.Vector(FolderIcons.DesktopWindows)

    override fun entries(context: Context): List<LocationEntry> =
        ContainerManager.listContainers(context).getOrDefault(emptyList()).map { container ->
            val stateLabel = text(when (container.state) {
                ContainerState.RUNNING -> "container_state_running"
                ContainerState.STOPPED -> "container_state_stopped"
                ContainerState.STARTING, ContainerState.STOPPING -> "container_state_creating"
                ContainerState.FAILED -> "container_state_failed"
                ContainerState.DELETED -> "container_state_deleted"
            })
            val backendLabel = text(when (container.backend) {
                ContainerBackend.CHROOT -> "container_backend_chroot"
                ContainerBackend.PROOT -> "container_backend_proot"
            })
            LocationEntry(
                id = container.name,
                title = container.name,
                subtitle = "${container.distroId} ($backendLabel) · $stateLabel",
                root = ContainerUris.forContainer(container.name),
                provider = this,
                actions = object : LocationActions {
                    override suspend fun rename(name: String): Result<Unit> =
                        ContainerManager.renameContainer(context, container.name, name)

                    override suspend fun delete(): Result<Unit> =
                        ContainerManager.deleteContainer(context, container.name)

                    override val canStart: Boolean =
                        container.state == ContainerState.STOPPED || container.state == ContainerState.FAILED

                    override suspend fun start(): Result<Unit> =
                        ContainerManager.startContainer(container.name)

                    override val canStop: Boolean = container.state == ContainerState.RUNNING

                    override suspend fun stop(): Result<Unit> =
                        ContainerManager.stopContainer(container.name)
                },
            )
        }

    /** Drop every cached container daemon (e.g. after changing bind mounts). */
    fun resetConnections() = ContainerServices.daemon.closeNamedConnections()

    /** Run a command inside [containerName] and return its stdout. */
    suspend fun execContainer(containerName: String, command: String): String {
        val result = exec(containerName)
            .run(CommandSpec("/bin/sh", listOf("-c", command)))
            .getOrThrow()
        if (result.exitCode != 0) {
            val message = result.stderrText.trim()
            throw RuntimeException(
                if (message.isNotEmpty()) message else "Command exited with code ${result.exitCode}"
            )
        }
        return result.stdoutText.trim()
    }

    override fun isAvailable(): Boolean = true

    override suspend fun connect(): Result<Unit> = Result.success(Unit)

    override suspend fun disconnect() {
        ContainerServices.daemon.closeNamedConnections()
    }

    override suspend fun list(path: String): Result<List<FileEntry>> = runCatching {
        val segments = containerSegmentsOrEmpty(path)
        if (segments.isEmpty()) {
            listContainerRoot()
        } else {
            val baseUri = ContainerUris.forContainer(segments.first())
            files(segments.first()).list(daemonPath(segments)).getOrThrow().map { entry ->
                entry.copy(path = "$baseUri/${entry.name}")
            }.sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase(java.util.Locale.ROOT) })
        }
    }

    override suspend fun stat(path: String): Result<ProviderStat> = runCatching {
        val segments = containerSegmentsOrEmpty(path)
        if (segments.isEmpty()) {
            // Container root listing is app-local; no per-container daemon exists
            // to stat it (a chroot daemon requires a container name).
            val dir = ContainerManager.containersDir(appContext)
            dir.mkdirs()
            ProviderStat(
                usableBytes = dir.freeSpace, totalBytes = dir.totalSpace,
                exists = true, isDirectory = true,
            )
        } else {
            files(segments.first()).stat(daemonPath(segments)).getOrThrow()
        }
    }

    override suspend fun createFile(path: String): Result<Unit> = runCatching {
        val segments = containerSegments(path)
        files(segments.first()).createFile(daemonPath(segments)).getOrThrow()
    }

    override suspend fun createDirectory(path: String): Result<Unit> = runCatching {
        val segments = containerSegments(path)
        files(segments.first()).createDirectory(daemonPath(segments)).getOrThrow()
    }

    override suspend fun delete(path: String): Result<Unit> = runCatching {
        val segments = containerSegments(path)
        files(segments.first()).delete(daemonPath(segments)).getOrThrow()
    }

    override suspend fun rename(path: String, newName: String): Result<Unit> = runCatching {
        val segments = containerSegments(path)
        files(segments.first()).rename(daemonPath(segments), newName).getOrThrow()
    }

    override suspend fun open(path: String, mode: OpenMode): Result<FileSource> = runCatching {
        val segments = containerSegments(path)
        files(segments.first()).open(daemonPath(segments), mode).getOrThrow()
    }

    override fun copy(from: String, to: String, isCopy: Boolean): Flow<CopyProgress> {
        val fromSegments = containerSegments(from)
        val toSegments = containerSegments(to)
        if (fromSegments.first() == toSegments.first()) {
            return files(fromSegments.first())
                .copy(daemonPath(fromSegments), daemonPath(toSegments), isCopy)
        }
        // Different containers have separate daemons; stream through the app.
        return flow {
            val source = files(fromSegments.first())
                .open(daemonPath(fromSegments), OpenMode.READ).getOrThrow()
            try {
                files(toSegments.first())
                    .copyFromSource(source, daemonPath(toSegments), isCopy)
                    .collect { emit(it) }
            } finally {
                source.close()
            }
        }.flowOn(Dispatchers.IO)
    }

    override fun copy(src: FileSource, destPath: String, isCopy: Boolean): Flow<CopyProgress> {
        val toSegments = containerSegments(destPath)
        return files(toSegments.first()).copyFromSource(src, daemonPath(toSegments), isCopy)
    }

    // ── Internal ───────────────────────────────────────────────────

    override suspend fun terminal(
        cwd: VFolder,
        rows: Int,
        cols: Int,
        terminalId: String,
    ): Result<TerminalProcess> =
        runCatching {
            val segments = containerSegments(innerPath(cwd.path))
            val name = segments.first()
            ContainerServices.daemon.warmNamed(name).getOrThrow()
            // Login profiles replace PATH even with `login -p`; the generated
            // /etc/profile.d/hub.sh appends HUB_PATH after they have run.
            val env = ContainerServices.integrations.environment(appContext) + buildMap {
                put("PATH", ContainerDaemonLauncher.DEFAULT_PATH)
                ContainerServices.daemon.binDir?.let { put("HUB_PATH", it) }
                // The login shell starts in root's home; the shared
                // /etc/profile.d/hub.sh moves it to the folder the terminal
                // was opened from once login has finished.
                put("CONTAINER_START_PATH", daemonPath(segments))
            } + ContainerServices.daemon.hubEnvironment(io.furryr.addon.daemon.api.DaemonTarget.Named(name), terminalId)
            val channel = exec(name).spawn(
                CommandSpec(
                    command = "",
                    args = listOf("-c", "exec /bin/login -p -f root"),
                    env = env,
                    cwd = "~",
                    user = "root",
                    rows = rows,
                    cols = cols,
                ),
            ).getOrThrow()
            ChannelTerminalProcess(channel, containerName = name)
        }

    override suspend fun spawnPipes(cwd: VFolder, spec: CommandSpec): Result<PipeChannel> =
        runCatching {
            val segments = containerSegments(innerPath(cwd.path))
            exec(segments.first()).spawnPipes(spec).getOrThrow()
        }

    /**
     * The shell's own container sees its entries directly. Host entries and
     * entries from another container are projected through the target's bind
     * mounts, so a path under a mounted host location becomes its container
     * path. A host location the target does not mount is rejected.
     */
    override fun terminalPath(cwd: VFolder, node: VNode): String? {
        val target = runCatching { containerSegments(innerPath(cwd.path)).first() }.getOrNull()
            ?: return null
        val source = node.provider ?: return null
        val followFinal = node is VFolder
        if (source === this) {
            val segments = runCatching { containerSegments(source.innerPath(node.path)) }.getOrNull()
                ?: return null
            val guest = daemonPath(segments)
            if (segments.first() == target) return guest
            val host = hostPath(source.innerPath(node.path), followFinal)
            val viaBind = host?.let { ContainerPaths.containerGuestPath(appContext, target, it) }
            if (viaBind != null) return viaBind
            // The source rootfs stays reachable through the target's /data bind
            // even when the target cannot see the source's private mount.
            val rootfs = ContainerPaths.containerRootfsHostPath(appContext, segments.first(), guest)
                ?: return null
            return ContainerPaths.containerGuestPath(appContext, target, rootfs)
        }
        val hostPaths = source as? HostPathProvider ?: return null
        val host = hostPaths.hostPath(source.innerPath(node.path), followFinal) ?: return null
        return ContainerPaths.containerGuestPath(appContext, target, host)
    }

    /** The host pathname of an entry in this container's rootfs or binds. */
    override fun hostPath(innerPath: String, followFinal: Boolean): String? = runCatching {
        val segments = containerSegments(innerPath)
        ContainerPaths.containerHostPath(appContext, segments.first(), daemonPath(segments), followFinal)
    }.getOrNull()

    private fun files(name: String): io.furryr.addon.daemon.api.DaemonFiles =
        ContainerServices.daemon.filesFor(io.furryr.addon.daemon.api.DaemonTarget.Named(name))

    private fun exec(name: String) = ContainerServices.daemon.execFor(io.furryr.addon.daemon.api.DaemonTarget.Named(name))

    /** The container daemon lives inside the container, so paths are container-absolute. */
    private fun daemonPath(segments: List<String>): String {
        val subPath = segments.drop(1).joinToString("/")
        return if (subPath.isEmpty()) "/" else "/$subPath"
    }

    private fun containerSegments(raw: String): List<String> {
        val segments = containerSegmentsOrEmpty(raw)
        if (segments.isEmpty()) throw IllegalStateException("Cannot operate at container root")
        return segments
    }

    /** Provider-facing inner paths are already parsed; split them, never re-parse. */
    private fun containerSegmentsOrEmpty(raw: String): List<String> =
        raw.trim('/').split('/').filter { it.isNotEmpty() }

    private fun listContainerRoot(): List<FileEntry> {
        return ContainerManager.listContainers(appContext).getOrDefault(emptyList()).map { container ->
            val root = ContainerUris.forContainer(container.name)
            FileEntry(
                name = container.name,
                path = root,
                isDirectory = true,
                modifiedAt = container.createdAt,
                realPath = root,
                mode = 0x41ED, // drwxr-xr-x
            )
        }.sortedBy { it.name.lowercase(java.util.Locale.ROOT) }
    }
}
