package io.furryr.addon.daemon

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.furryr.addon.daemon.api.NamedDaemonLauncher
import io.furryr.file.core.SystemAccounts
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.addon.daemon.DaemonManager
import io.furryr.addon.daemon.DaemonStatus
import io.furryr.addon.daemon.DaemonTarget
import io.furryr.addon.daemon.file.FileService
import io.furryr.addon.daemon.process.ExecService
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.addon.daemon.api.DaemonExec
import io.furryr.addon.daemon.api.DaemonFiles
import io.furryr.addon.daemon.api.TargetInfo
import io.furryr.file.addon.api.execution.CommandSpec
import io.furryr.file.addon.api.execution.PipeChannel
import io.furryr.file.addon.api.execution.ProcessChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The addon's side of the daemon contract.
 *
 * One instance is exported as [DaemonApi]; consumers ask it for a file or exec
 * surface instead of importing `:daemon` themselves. The daemon socket, target
 * selection and the app-UID private daemon stay in the host layer it wraps.
 */
internal class DaemonAdapter(
    private val appContext: Context,
    private val scope: CoroutineScope,
) : DaemonApi {
    private val hostListeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var watchingStatus = false

    /** Prepare the host layer once: hidden API, binary, container launcher. */
    fun install(binary: java.io.File?) {
        DaemonManager.init(appContext, binary)
        DaemonManager.setLauncher { request -> NamedDaemonLauncher.launcher?.invoke(request) }
    }

    fun close() {
        hostListeners.clear()
        main.removeCallbacksAndMessages(null)
        DaemonManager.reset()
        DaemonManager.setLauncher(null)
        DaemonManager.utilityBinaryDir = { null }
    }

    override fun init() {
        DaemonManager.init(appContext, null)
    }

    override suspend fun ensureHost(): Result<Unit> = DaemonManager.warmUp()

    override fun addHostConnectionListener(listener: () -> Unit) {
        hostListeners += listener
        if (watchingStatus) return
        watchingStatus = true
        scope.launch {
            DaemonManager.connectionGenerations.collect { generation ->
                if (generation > 0) {
                    main.post { hostListeners.forEach { runCatching(it) } }
                }
            }
        }
    }

    override fun removeHostConnectionListener(listener: () -> Unit) {
        hostListeners -= listener
    }

    override suspend fun utilityDir(): String? = DaemonManager.utilityDir()

    override fun registerBinaryDir(provider: () -> String?): () -> Unit =
        DaemonManager.registerBinaryDir(provider)

    override fun configure(
        rootEnabled: Boolean,
        shellEnabled: Boolean,
        suPath: String,
        unlimitMemory: Boolean,
    ) = DaemonManager.configure(rootEnabled, shellEnabled, suPath, unlimitMemory)

    override fun setRootEnabled(enabled: Boolean) = DaemonManager.setRootEnabled(enabled)

    override fun setShellEnabled(enabled: Boolean) = DaemonManager.setShellEnabled(enabled)

    override fun setSuPath(path: String) = DaemonManager.setSuPath(path)

    override fun setUnlimitMemory(enabled: Boolean) = DaemonManager.setUnlimitMemory(enabled)

    override fun hasShizukuPermission(): Boolean = DaemonManager.hasShizukuPermission()

    override val generation: Int get() = DaemonManager.generation

    override fun targetIds(): List<String> = DaemonManager.targetCatalog().map { it.id }

    override fun targetRoot(id: String): String = DaemonManager.targetRoot(id)

    override fun displayName(id: String): String = DaemonManager.hubDisplayName(id)

    override fun isRootAvailable(): Boolean = DaemonManager.isRootAvailable()

    override fun isShizukuAvailable(): Boolean = DaemonManager.isShizukuAvailable()

    override fun isHostPrivileged(): Boolean = DaemonManager.isHostPrivileged()

    override fun isNamedConnected(name: String): Boolean = DaemonManager.isNamedConnected(name)

    override fun connectedNamedCount(): Int = DaemonManager.connectedNamedCount()

    override fun warmNamed(name: String): Result<Unit> = DaemonManager.warmNamed(name)

    override fun closeNamed(name: String) = DaemonManager.closeNamedConnection(name)

    override fun closeNamedConnections() = DaemonManager.closeNamedConnections()

    override fun containerHubId(name: String): String =
        DaemonManager.hubId(io.furryr.addon.daemon.api.DaemonTarget.Named(name))

    override fun execFor(targetId: String): DaemonExec = Exec(
        DaemonManager.execService(DaemonManager.targetForId(targetId)),
    )

    override fun filesFor(target: DaemonTarget): DaemonFiles = Files(DaemonManager.fileService(target))

    override fun execFor(target: DaemonTarget): DaemonExec = Exec(DaemonManager.execService(target))

    override fun targetForId(id: String): DaemonTarget = DaemonManager.targetForId(id)

    override fun hubId(target: DaemonTarget): String = DaemonManager.hubId(target)

    override val hubSocketName: String? get() = DaemonManager.hubSocketName

    override fun hubKey(target: DaemonTarget): String = DaemonManager.hubKey(target)

    override fun isContainerHubId(id: String): Boolean = DaemonManager.isContainerHubId(id)

    override val binDir: String? get() = DaemonManager.binDir

    override fun targets(): List<TargetInfo> = DaemonManager.targetCatalog()

    override fun addNamedChangeListener(listener: () -> Unit) =
        DaemonManager.addNamedChangeListener(listener)

    override fun removeNamedChangeListener(listener: () -> Unit) =
        DaemonManager.removeNamedChangeListener(listener)

    override fun attachHub(socketName: String) = DaemonManager.attachHub(socketName)

    override fun detachHub() = DaemonManager.detachHub()

    override fun reset() = DaemonManager.reset()

    override fun files(appPrivate: Boolean): DaemonFiles = Files(
        if (appPrivate) DaemonManager.appFileService() else DaemonManager.fileService(io.furryr.addon.daemon.api.DaemonTarget.Host),
    )

    override fun exec(appPrivate: Boolean): DaemonExec = Exec(
        if (appPrivate) DaemonManager.appExecService() else DaemonManager.execService(io.furryr.addon.daemon.api.DaemonTarget.Host),
    )

    override suspend fun hubEnvironment(target: DaemonTarget, terminalId: String?): Map<String, String> =
        DaemonManager.hubEnvironment(target, terminalId)

    override fun targetForKey(key: String): DaemonTarget? = DaemonManager.targetForKey(key)

    private class Files(private val service: FileService) : DaemonFiles {
        override suspend fun list(path: String): Result<List<FileEntry>> = service.list(path)
        override suspend fun stat(path: String): Result<ProviderStat> = service.stat(path)
        override suspend fun createFile(path: String): Result<Unit> = service.createFile(path)
        override suspend fun createDirectory(path: String): Result<Unit> = service.createDirectory(path)
        override suspend fun delete(path: String): Result<Unit> = service.delete(path)
        override suspend fun rename(path: String, newName: String): Result<Unit> =
            service.rename(path, newName)

        override suspend fun open(path: String, mode: OpenMode): Result<FileSource> =
            service.open(path, mode)

        override suspend fun setMode(
            path: String,
            mode: Int,
            applyFiles: Boolean,
            applyDirs: Boolean,
        ): Result<Unit> = service.setMode(path, mode, applyFiles, applyDirs)

        override suspend fun setOwner(
            path: String,
            uid: Int,
            gid: Int,
            applyFiles: Boolean,
            applyDirs: Boolean,
        ): Result<Unit> = service.setOwner(path, uid, gid, applyFiles, applyDirs)

        override suspend fun setTimes(
            path: String,
            modifiedAt: Long,
            applyFiles: Boolean,
            applyDirs: Boolean,
        ): Result<Unit> = service.setTimes(path, modifiedAt, applyFiles, applyDirs)

        override suspend fun accounts(): Result<SystemAccounts> = service.accounts()

        override fun copy(from: String, to: String, isCopy: Boolean): Flow<CopyProgress> =
            service.copy(from, to, isCopy)

        override fun copyFromSource(
            src: FileSource,
            destPath: String,
            isCopy: Boolean,
        ): Flow<CopyProgress> = service.copyFromSource(src, destPath, isCopy)
    }

    private class Exec(private val service: ExecService) : DaemonExec {
        override suspend fun spawn(spec: CommandSpec): Result<ProcessChannel> = service.spawn(spec)
        override suspend fun spawnPipes(spec: CommandSpec): Result<PipeChannel> = service.spawnPipes(spec)
        override suspend fun run(spec: CommandSpec) = service.run(spec)
    }
}
