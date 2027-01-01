package io.furryr.addon.daemon.api

import io.furryr.file.core.SystemAccounts
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.addon.api.execution.CommandSpec
import io.furryr.file.addon.api.execution.ExecResult
import io.furryr.file.addon.api.execution.PipeChannel
import io.furryr.file.addon.api.execution.ProcessChannel
import kotlinx.coroutines.flow.Flow

/**
 * Daemon capability exported by the daemon addon. Consumers (local, container,
 * hub, utility) take it through `App.api(DaemonApi::class.java)`.
 *
 * The host daemon keeps its sockets and the file/exec services unchanged; this
 * interface is the only shape a consumer sees, so a provider can live in its
 * own addon APK without importing `:daemon`.
 */
interface DaemonApi {
    companion object {
        /** Target id of the one host daemon. */
        const val HOST_ID = "host"

        /** Prefix of a named container daemon id. */
        const val CONTAINER_PREFIX = "container-"

        /** Environment variable carrying the hub socket name and daemon key. */
        const val HUB_SOCKET_ENV = "HUB_SOCKET"

        /** Separates the open hub address from its per-daemon credential. */
        const val HUB_KEY_SEPARATOR = '@'
    }

    /** Bring the daemon layer up once (hidden API, binary prep, launcher). */
    fun init()

    /** Start (or reuse) the host daemon; failure carries the launcher diagnostic. */
    suspend fun ensureHost(): Result<Unit>

    /** Fires on the main thread after the host daemon reports a new connection. */
    fun addHostConnectionListener(listener: () -> Unit)
    fun removeHostConnectionListener(listener: () -> Unit)

    /** Directory that holds the utility symlinks every shell gets on PATH, or null when no addon provides them. */
    suspend fun utilityDir(): String?

    /**
     * Register an addon-owned directory of shell commands. The directory is
     * linked into the PATH directory while the provider is active; removing
     * the handle deletes those links immediately.
     */
    fun registerBinaryDir(provider: () -> String?): () -> Unit

    /** Configuration the settings screen owns; the addon forwards it to the daemon. */
    fun configure(
        rootEnabled: Boolean,
        shellEnabled: Boolean,
        suPath: String,
        unlimitMemory: Boolean = true,
    )

    fun setRootEnabled(enabled: Boolean)
    fun setShellEnabled(enabled: Boolean)
    fun setSuPath(path: String)

    /** Whether root daemons raise the app/daemon memory priority (oom_score_adj). */
    fun setUnlimitMemory(enabled: Boolean)
    fun hasShizukuPermission(): Boolean

    /** Connection generation; bumps after a reset or a fresh connection. */
    val generation: Int

    /** Current target ids: `host` plus every `container-*` id. */
    fun targetIds(): List<String>

    fun targetRoot(id: String): String

    /** Drawer/hub display name for a target id. */
    fun displayName(id: String): String

    fun isRootAvailable(): Boolean
    fun isShizukuAvailable(): Boolean

    /** Whether the connected host actually runs as root or shell; call after [ensureHost]. */
    fun isHostPrivileged(): Boolean

    fun isNamedConnected(name: String): Boolean
    fun connectedNamedCount(): Int
    fun warmNamed(name: String): Result<Unit>
    fun closeNamed(name: String)
    fun closeNamedConnections()

    /** Hub id for a named container daemon (`container-<name>`). */
    fun containerHubId(name: String): String

    /** Exec/PTY surface for an explicit target id (`host` or `container-*`). */
    fun execFor(targetId: String): DaemonExec

    fun filesFor(target: DaemonTarget): DaemonFiles
    fun execFor(target: DaemonTarget): DaemonExec
    fun targetForId(id: String): DaemonTarget
    fun hubId(target: DaemonTarget): String
    val hubSocketName: String?
    fun hubKey(target: DaemonTarget): String
    fun isContainerHubId(id: String): Boolean
    val binDir: String?
    fun targets(): List<TargetInfo>

    fun addNamedChangeListener(listener: () -> Unit)
    fun removeNamedChangeListener(listener: () -> Unit)

    /** Publish/withdraw the hub socket name a spawned shell inherits. */
    fun attachHub(socketName: String)
    fun detachHub()

    fun reset()

    /**
     * File operations against the host daemon, or the app-UID daemon when
     * [appPrivate] is true. The caller owns the app-private path classification.
     */
    fun files(appPrivate: Boolean): DaemonFiles

    /** Process/PTY operations against the same daemon choice as [files]. */
    fun exec(appPrivate: Boolean): DaemonExec

    /** Hub environment for a shell started by [target]'s daemon. */
    suspend fun hubEnvironment(target: DaemonTarget, terminalId: String? = null): Map<String, String>

    /** Resolve a hub hello key back to its target, or null when unknown. */
    fun targetForKey(key: String): DaemonTarget?
}

/** The daemon's file surface, path-addressed exactly like the addon's FileService. */
interface DaemonFiles {
    suspend fun list(path: String): Result<List<FileEntry>>
    suspend fun stat(path: String): Result<ProviderStat>
    suspend fun createFile(path: String): Result<Unit>
    suspend fun createDirectory(path: String): Result<Unit>
    suspend fun delete(path: String): Result<Unit>
    suspend fun rename(path: String, newName: String): Result<Unit>
    suspend fun open(path: String, mode: OpenMode): Result<FileSource>

    suspend fun setMode(path: String, mode: Int, applyFiles: Boolean, applyDirs: Boolean): Result<Unit>
    suspend fun setOwner(
        path: String,
        uid: Int,
        gid: Int,
        applyFiles: Boolean,
        applyDirs: Boolean,
    ): Result<Unit>

    suspend fun setTimes(
        path: String,
        modifiedAt: Long,
        applyFiles: Boolean,
        applyDirs: Boolean,
    ): Result<Unit>

    suspend fun accounts(): Result<SystemAccounts>

    /** Same-daemon copy/move through the daemon's native stream copy. */
    fun copy(from: String, to: String, isCopy: Boolean): Flow<CopyProgress>

    /** Copy an external [FileSource] into this daemon at [destPath]. */
    fun copyFromSource(src: FileSource, destPath: String, isCopy: Boolean): Flow<CopyProgress>
}

/** The daemon's process surface, as used by a terminal-capable provider. */
interface DaemonExec {
    suspend fun spawn(spec: CommandSpec): Result<ProcessChannel>
    suspend fun spawnPipes(spec: CommandSpec): Result<PipeChannel>

    /** Run [spec] to completion and buffer its output (non-interactive). */
    suspend fun run(spec: CommandSpec): Result<ExecResult>
}
