package io.furryr.addon.daemon

import android.content.Context
import android.content.pm.PackageManager
import android.system.Os
import android.util.Log
import io.furryr.file.core.SystemAccount
import io.furryr.file.core.SystemAccounts
import io.furryr.addon.daemon.file.FileService
import io.furryr.addon.daemon.ipc.DaemonConnection
import io.furryr.addon.daemon.api.HubActions
import io.furryr.addon.daemon.api.NamedDaemonLauncher
import io.furryr.file.addon.api.execution.CommandSpec
import io.furryr.addon.daemon.process.ExecService
import io.furryr.file.uds.Transport
import io.furryr.file.uds.UdsClient
import io.furryr.file.uds.UdsEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Owns daemon process lifecycle and hands out per-target [FileService] /
 * [ExecService] facades. This is the only type the UI layer needs to reach the
 * transport; sockets, framing and protobuf stay internal to `:core`.
 */
object DaemonManager {
    private const val TAG = "DaemonManager"
    private const val DaemonBinaryName = "libfiledaemon.so"

    /** Packaged library name → command name exposed through [binDir]. */
    private val NativeUtilities = mapOf(
        "run0" to "librun0.so",
        "here" to "libhere.so",
        "agent" to "libagent.so",
        "termux-clipboard-get" to "libtermux-clipboard-get.so",
        "termux-clipboard-set" to "libtermux-clipboard-set.so",
        "termux-open" to "libtermux-open.so",
        "termux-open-url" to "libtermux-open-url.so",
        // Termux convention: xdg-open redirects to termux-open; PATH exposes it.
        "xdg-open" to "libtermux-open.so",
    )

    /** Adb shell can only search `/data/local/tmp`, not app-private storage. */
    private const val ShellUtilityDir = "/data/local/tmp/io.furryr.file-bin"

    /** Target id the primary daemon socket name is derived from (and the
     *  automatic cgroup name). One launch strategy: `su` when root is
     *  available, otherwise the app UID. */
    private const val HostId = "host"

    /**
     * Internal app-UID daemon for app-private files. It is deliberately not a
     * [DaemonTarget] and never appears in the hub target catalog: the provider
     * uses it only when the host daemon's identity (root or Shizuku shell)
     * cannot reach `filesDir`/`cacheDir`.
     */
    private const val AppId = "app"

    /** Environment variable carrying the hub socket name and daemon key. */
    const val HUB_SOCKET_ENV = "HUB_SOCKET"

    /** Environment variable tying a nested hub client to its terminal. */
    const val HUB_TERMINAL_ENV = "HUB_TERMINAL"

    /** Separator between the hub address and its per-daemon key. */
    const val HUB_KEY_SEPARATOR = '@'

    private lateinit var appContext: Context
    private var executableFile: File? = null
    private val executableDeployer by lazy { DaemonExecutableDeployer() }
    internal var utilityBinaryDir: () -> String? by io.furryr.file.addon.api.AddonSlot({ null })
    private val binaryProviders = java.util.concurrent.CopyOnWriteArrayList<() -> String?>()

    fun registerBinaryDir(provider: () -> String?): () -> Unit {
        binaryProviders += provider
        shellBinReady = false
        shellBinLinks = emptySet()
        return {
            if (binaryProviders.remove(provider)) {
                shellBinReady = false
                shellBinLinks = emptySet()
                if (::appContext.isInitialized) createBinDirectory()
            }
        }
    }

    private val lock = Any()
    @Volatile private var primary: DaemonConnection? = null
    /** App-UID daemon for app-private storage; never exposed as a hub target. */
    private var appDaemon: DaemonConnection? = null
    private val named = mutableMapOf<String, DaemonConnection>()
    private val startingNamed = mutableSetOf<String>()
    private val namedChangeListeners = mutableSetOf<() -> Unit>()
    /** Named-work listeners only; never held across a daemon start. */
    private val namedChangeLock = Any()

    /** Lock-free snapshot for the UI/notification thread. */
    @Volatile private var namedCountSnapshot = 0

    @Volatile var hubSocketName: String? = null
        private set

    @Volatile private var launcher: DaemonLauncher? = null

    private val _generation = MutableStateFlow(0)

    /** Bumped whenever a fresh primary connection is established. */
    val generation: Int get() = _generation.value
    internal val connectionGenerations: StateFlow<Int> = _generation.asStateFlow()

    private val _status = MutableStateFlow<DaemonStatus>(io.furryr.addon.daemon.api.DaemonStatus.Idle)
    val status: StateFlow<DaemonStatus> = _status.asStateFlow()

    private var rootEnabled = false
    private var shellEnabled = false
    private var suPath = ""
    private var unlimitMemory = true

    /** Set once a root daemon has actually connected. */
    @Volatile private var rootActive = false

    /** Host native library directory; addon payloads are resolved from active providers. */
    val nativeLibraryDir: String get() = appContext.applicationInfo.nativeLibraryDir

    /**
     * Directory of original-name symlinks into active addon payloads (utility
     * and agent). Null when no addon provides binaries, so the directory does
     * not remain on any terminal PATH.
     */
    val binDir: String? get() = createBinDirectory()?.absolutePath

    private fun availableUtilities(): Map<String, File> {
        val directories = buildList {
            utilityBinaryDir()?.let(::add)
            for (provider in binaryProviders) {
                runCatching { provider() }.getOrNull()?.let(::add)
            }
        }.distinct()
        return buildMap {
            for ((name, target) in NativeUtilities) {
                val shared = target.removePrefix("lib").removeSuffix(".so")
                val binary = directories.asSequence()
                    .flatMap { dir -> sequenceOf(File(dir, name), File(dir, shared)) }
                    .firstOrNull { it.isFile }
                    ?: File(nativeLibraryDir, target).takeIf { it.isFile }
                    ?: continue
                put(name, binary)
            }
        }
    }

    private fun createBinDirectory(): File? {
        val dir = File(appContext.filesDir, "bin")
        val binaries = availableUtilities()
        for (name in NativeUtilities.keys) {
            if (name !in binaries) File(dir, name).delete()
        }
        if (binaries.isEmpty()) {
            runCatching {
                if (dir.isDirectory && dir.listFiles()?.isEmpty() == true) dir.delete()
            }
            return null
        }
        dir.mkdirs()
        for ((name, binary) in binaries) {
            val link = File(dir, name)
            if (runCatching { Os.readlink(link.absolutePath) }.getOrNull() == binary.absolutePath) continue
            runCatching {
                link.delete()
                Os.symlink(binary.absolutePath, link.absolutePath)
            }.onFailure { Log.w(TAG, "Failed to link native utility $name", it) }
        }
        return dir
    }

    /** Set while the primary host daemon runs as the adb shell UID (Shizuku). */
    @Volatile private var primaryShellUid = false

    @Volatile private var shellBinReady = false

    @Volatile private var shellBinLinks: Set<String> = emptySet()


    /**
     * Directory a spawned host shell can search for `run0`/`here`/`agent`.
     * The app-private bin directory is unreachable to the adb shell UID, so a
     * Shizuku daemon maintains a second original-name link set in
     * [ShellUtilityDir]; root and app-UID daemons keep using the app directory.
     * Null when no utility addon is providing binaries.
     */
    suspend fun utilityDir(): String? {
        withContext(Dispatchers.IO) { connection(io.furryr.addon.daemon.api.DaemonTarget.Host) }
        val binaries = availableUtilities()
        if (binaries.isEmpty()) {
            shellBinReady = false
            shellBinLinks = emptySet()
            return null
        }
        if (!primaryShellUid) return binDir
        return ensureShellBinDir(binaries)
    }

    private suspend fun ensureShellBinDir(binaries: Map<String, File>): String? {
        if (shellBinReady && shellBinLinks == binaries.keys) return ShellUtilityDir
        val dir = File(ShellUtilityDir)
        val script = buildString {
            append("mkdir -p ").append(shellQuote(dir.absolutePath))
            for (name in NativeUtilities.keys) {
                append(" && rm -f ").append(shellQuote(File(dir, name).absolutePath))
            }
            for ((name, binary) in binaries) {
                append(" && ln -sf ")
                    .append(shellQuote(shellUtilityBinary(binary).absolutePath))
                    .append(' ')
                    .append(shellQuote(File(dir, name).absolutePath))
            }
        }
        val channel = execService(io.furryr.addon.daemon.api.DaemonTarget.Host).spawnPipes(
            CommandSpec(command = "/system/bin/sh", args = listOf("-c", script)),
        ).getOrElse {
            Log.w(TAG, "Cannot create shell utility directory", it)
            return binDir
        }
        val exit = runCatching { channel.waitFor().getOrThrow() }.getOrNull()
        runCatching { channel.closeProcess() }
        if (exit != 0) {
            Log.w(TAG, "Shell utility directory setup exited with $exit")
            return binDir
        }
        shellBinReady = true
        shellBinLinks = binaries.keys
        return ShellUtilityDir
    }

    private fun shellUtilityBinary(source: File): File {
        val directory = runBlocking {
            executableDeployer.deploy(
                "utility", requireNotNull(source.parentFile),
                io.furryr.file.addon.api.execution.ExecutionIdentity.SHELL,
            ).getOrThrow()
        }
        return File(directory, source.name)
    }

    // ── Configuration ─────────────────────────────────────────────────

    @Synchronized
    fun init(context: Context, binary: File? = null) {
        appContext = context.applicationContext
        // Lift the hidden-API restriction (needed for android.system.Os.recvmsg)
        // before any daemon I/O starts.
        HiddenApi.ensure()
        // Resolve optional utility exports when the directory is requested:
        // the utility addon may register after this daemon addon.
        val nativeLib = binary ?: File(appContext.applicationInfo.nativeLibraryDir, DaemonBinaryName)
        if (!nativeLib.exists()) {
            Log.w(TAG, "Daemon binary not found at ${nativeLib.absolutePath}")
            return
        }
        try {
            nativeLib.setExecutable(true, true)
            executableFile = nativeLib
            Log.i(TAG, "Daemon binary at ${nativeLib.absolutePath}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to make daemon binary executable", e)
        }
    }

    fun configure(
        rootEnabled: Boolean,
        shellEnabled: Boolean,
        suPath: String,
        unlimitMemory: Boolean = true,
    ) {
        this.rootEnabled = rootEnabled
        this.shellEnabled = shellEnabled
        this.suPath = suPath.ifBlank { detectSuPath() }
        this.unlimitMemory = unlimitMemory
        reset()
    }

    fun setRootEnabled(enabled: Boolean) {
        rootEnabled = enabled
        reset()
    }

    fun setShellEnabled(enabled: Boolean) {
        shellEnabled = enabled
        reset()
    }

    fun setSuPath(path: String) {
        // Auto-detect when unset so root availability is not reported as
        // "missing" merely because no custom su path was saved.
        suPath = path.ifBlank { detectSuPath() }
        reset()
    }

    /**
     * Toggle the root memory-priority policy. This process and every running
     * app daemon are adjusted in place so the change takes effect without
     * restarting terminals; new launches carry the flag as well.
     */
    fun setUnlimitMemory(enabled: Boolean) {
        unlimitMemory = enabled
        if (!::appContext.isInitialized || !rootActive) return
        synchronized(lock) { primary?.takeIf { it.isAlive() } } ?: return
        val self = android.os.Process.myPid()
        val value = if (enabled) -1000 else 0
        val script = buildString {
            append("echo ").append(value).append(" > /proc/").append(self).append("/oom_score_adj")
            val exe = executableFile?.absolutePath
            if (exe != null) {
                val needle = shellQuote("$exe --key")
                append("; for f in /proc/[0-9]*/cmdline; do ")
                append("if tr '\\0' ' ' < \"\$f\" 2>/dev/null | grep -qF -- ").append(needle)
                append("; then p=\${f#/proc/}; p=\${p%/cmdline}; ")
                append("echo ").append(value).append(" > \"/proc/\$p/oom_score_adj\" 2>/dev/null; fi; done")
            }
        }
        runCatching {
            ProcessBuilder(suPath, "-c", script).redirectErrorStream(true).start().waitFor()
        }.onFailure { Log.w(TAG, "Cannot update oom_score_adj", it) }
    }

    /** Install the launch strategy used for [io.furryr.addon.daemon.api.DaemonTarget.Named] daemons. */
    fun setLauncher(launcher: DaemonLauncher?) { this.launcher = launcher }

    /** Live daemon endpoints with their actual sockets, ready for hub attach. */
    fun liveEndpoints(): List<DaemonEndpoint> = synchronized(lock) {
        val list = ArrayList<DaemonEndpoint>()
        primary?.takeIf { it.isAlive() }?.let {
            list.add(DaemonEndpoint(HOST_ID, it.socketName, rootActive))
        }
        named.forEach { (name, connection) ->
            if (connection.isAlive()) {
                list.add(DaemonEndpoint("${CONTAINER_PREFIX}$name", connection.socketName, false))
            }
        }
        list
    }

    /** Hub id prefix for a named (container) daemon. */
    const val CONTAINER_PREFIX = "container-"

    /** Hub id of the one host daemon. */
    const val HOST_ID = "host"

    /**
     * The one target catalog: host, live daemons and known containers,
     * ordered the same way in the agent prompt, the tools and the hub.
     */
    fun targetCatalog(): List<TargetInfo> {
        val live = liveEndpoints().associateBy { it.name }
        val names = LinkedHashSet<String>()
        names.add(HOST_ID)
        names.addAll(live.keys)
        runCatching { HubActions.containerIds?.invoke().orEmpty() }
            .getOrDefault(emptyList())
            .let(names::addAll)
        val ordered = names.filter { it == HOST_ID } +
            names.filterNot { it == HOST_ID }.sorted()
        return ordered.map { name ->
            val endpoint = live[name]
            TargetInfo(
                id = name,
                label = hubDisplayName(name),
                root = targetRoot(name),
                container = isContainerHubId(name),
                running = endpoint != null,
                elevated = endpoint?.elevated == true,
            )
        }
    }

    /** The VFS root that addresses [id]'s filesystem. */
    fun targetRoot(id: String): String = when {
        id == HOST_ID -> "file:///"
        isContainerHubId(id) -> io.furryr.file.core.Path.of(
            "container",
            host = hubDisplayName(id),
        ).toString()
        else -> ""
    }

    /** Resolve a hub id back to its daemon target. */
    fun targetForId(id: String): DaemonTarget = when (id) {
        HOST_ID -> io.furryr.addon.daemon.api.DaemonTarget.Host
        else -> {
            require(isContainerHubId(id)) { "invalid target id '$id'" }
            io.furryr.addon.daemon.api.DaemonTarget.Named(hubDisplayName(id))
        }
    }

    /** Display name of a hub id: `container-foo` becomes `foo`. */
    fun hubDisplayName(id: String): String = id.removePrefix(CONTAINER_PREFIX)

    fun isContainerHubId(id: String): Boolean = id.startsWith(CONTAINER_PREFIX)

    /** Stable hub id for a target: `host` or `container-<name>`. */
    fun hubId(target: DaemonTarget): String = when (target) {
        io.furryr.addon.daemon.api.DaemonTarget.Host -> HOST_ID
        is io.furryr.addon.daemon.api.DaemonTarget.Named -> "$CONTAINER_PREFIX${target.name}"
    }

    /** Resolve the per-daemon key to a live target, if any. */
    fun targetForKey(key: String): DaemonTarget? = synchronized(lock) {
        primary?.takeIf { it.isAlive() && it.key == key }?.let { return io.furryr.addon.daemon.api.DaemonTarget.Host }
        named.entries.firstOrNull { it.value.isAlive() && it.value.key == key }?.let {
            return io.furryr.addon.daemon.api.DaemonTarget.Named(it.key)
        }
        null
    }

    /** Key of the live daemon for [target], starting it if necessary. */
    fun hubKey(target: DaemonTarget): String = connection(target).key

    /**
     * Environment a spawned shell needs to reach the hub on behalf of
     * [target]. Returns an empty map until the hub is attached; [terminalId]
     * identifies the shell for nested `run0` requests.
     */
    fun hubEnvironment(target: DaemonTarget, terminalId: String? = null): Map<String, String> {
        val name = hubSocketName ?: return emptyMap()
        val key = hubKey(target)
        return buildMap {
            put(HUB_SOCKET_ENV, "$name$HUB_KEY_SEPARATOR$key")
            terminalId?.takeIf { it.isNotEmpty() }?.let { put(HUB_TERMINAL_ENV, it) }
        }
    }

    /** Publish the hub socket name; the :hub module owns the server. */
    fun attachHub(socketName: String) {
        hubSocketName = socketName
        Log.i(TAG, "Hub listening at $socketName")
    }

    /** Clear the published hub socket name. */
    fun detachHub() {
        hubSocketName = null
    }

    // ── Privilege queries ─────────────────────────────────────────────

    /** Root was verified by connecting a root daemon and is still allowed. */
    fun isRootAvailable(): Boolean = rootEnabled && rootActive

    fun isShizukuAvailable(): Boolean =
        try { rikka.shizuku.Shizuku.pingBinder() } catch (_: Exception) { false }

    fun hasShizukuPermission(): Boolean = try {
        rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }

    fun isHostPrivileged(): Boolean = synchronized(lock) {
        primary?.isAlive() == true && (rootActive || primaryShellUid)
    }

    // ── Lifecycle ─────────────────────────────────────────────────────

    /** Start (or reuse) the primary daemon and retain its connection. */
    fun warmUp(): Result<Unit> = runCatching { connection(io.furryr.addon.daemon.api.DaemonTarget.Host) }

    /** Start (or reuse) a named daemon (e.g. a container) without using it. */
    fun warmNamed(name: String): Result<Unit> = runCatching { connection(io.furryr.addon.daemon.api.DaemonTarget.Named(name)) }

    /** Kill every daemon (process tree included) and forget them. */
    fun reset() {
        val hadNamed = synchronized(lock) {
            val had = named.isNotEmpty()
            (listOfNotNull(primary, appDaemon) + named.values).distinct().forEach { it.shutdown() }
            primary = null
            appDaemon = null
            named.clear()
            updateNamedSnapshot()
            rootActive = false
            primaryShellUid = false
            shellBinReady = false
            shellBinLinks = emptySet()
            _status.value = io.furryr.addon.daemon.api.DaemonStatus.Idle
            had
        }
        if (hadNamed) notifyNamedChanged()
    }

    /** Kill a single named daemon; the next access starts a fresh one. */
    fun closeNamedConnection(name: String) {
        val removed = synchronized(lock) {
            named.remove(name)?.also { it.shutdown() }.also { updateNamedSnapshot() }
        }
        if (removed != null) notifyNamedChanged()
    }

    /** Kill every named daemon. */
    fun closeNamedConnections() {
        val hadNamed = synchronized(lock) {
            val had = named.isNotEmpty()
            named.values.forEach { it.shutdown() }
            named.clear()
            updateNamedSnapshot()
            had
        }
        if (hadNamed) notifyNamedChanged()
    }

    fun isNamedConnected(name: String): Boolean = synchronized(lock) {
        named[name]?.isAlive() == true
    }

    /** Number of live named daemons (running or starting containers). */
    fun connectedNamedCount(): Int = namedCountSnapshot

    private fun updateNamedSnapshot() {
        namedCountSnapshot =
            (named.filterValues { it.isAlive() }.keys + startingNamed).size
    }

    /** Listeners notified whenever the live named daemon set changes. */
    fun addNamedChangeListener(listener: () -> Unit) {
        synchronized(namedChangeLock) { namedChangeListeners.add(listener) }
    }

    fun removeNamedChangeListener(listener: () -> Unit) {
        synchronized(namedChangeLock) { namedChangeListeners.remove(listener) }
    }

    private fun notifyNamedChanged() {
        val listeners = synchronized(namedChangeLock) { namedChangeListeners.toList() }
        listeners.forEach { runCatching { it() } }
    }

    /**
     * Ask an already-connected daemon to shut down gracefully. Does not start
     * one. Any client may send this; the daemon exits on the first one.
     */
    fun exit(target: DaemonTarget = io.furryr.addon.daemon.api.DaemonTarget.Host) = synchronized(lock) {
        when (target) {
            io.furryr.addon.daemon.api.DaemonTarget.Host -> primary?.exit()
            is io.furryr.addon.daemon.api.DaemonTarget.Named -> named[target.name]?.exit()
        }
    }

    // ── Service facades ───────────────────────────────────────────────

    fun fileService(target: DaemonTarget = io.furryr.addon.daemon.api.DaemonTarget.Host): FileService =
        FileService({ connection(target) }, appAccounts = target == io.furryr.addon.daemon.api.DaemonTarget.Host)

    /**
     * File service for app-private storage. A root or Shizuku host daemon may
     * not be able to read `filesDir`; this connection always runs as the app
     * UID and is intentionally absent from [targetCatalog] and the hub.
     */
    fun appFileService(): FileService = FileService({ appConnection() }, appAccounts = true)

    /**
     * Android's passwd files do not list application accounts, so the daemon
     * answers with root/system only. Installed packages are the source of the
     * app uids, and their labels/package names let the picker show the app.
     */
    internal fun mergeInstalledAccounts(accounts: SystemAccounts): SystemAccounts {
        if (!::appContext.isInitialized) return accounts
        val manager = appContext.packageManager
        val users = mutableListOf<SystemAccount>()
        val groups = mutableListOf<SystemAccount>()
        val seen = mutableSetOf<Int>()
        for (info in manager.getInstalledPackages(0)) {
            val app = info.applicationInfo ?: continue
            val uid = app.uid
            if (!seen.add(uid)) continue
            val label = runCatching {
                manager.getApplicationLabel(app).toString()
            }.getOrDefault("")
            users += SystemAccount(uid, info.packageName, label, info.packageName)
            groups += SystemAccount(uid, info.packageName, label, info.packageName)
        }
        fun merge(base: List<SystemAccount>, extra: List<SystemAccount>): List<SystemAccount> {
            val ids = base.mapTo(mutableSetOf()) { it.id }
            return base + extra.filter { ids.add(it.id) }
        }
        return SystemAccounts(
            users = merge(accounts.users, users),
            groups = merge(accounts.groups, groups),
        )
    }

    /** Exec facade for app-private storage; same internal app-UID daemon. */
    fun appExecService(): ExecService = ExecService(resolve = { appConnection() })

    /**
     * Exec facade for [target]. Children inherit the daemon's credentials, so
     * a host shell started by a root daemon is a root shell and can enter any
     * directory the daemon itself can reach.
     */
    fun execService(target: DaemonTarget = io.furryr.addon.daemon.api.DaemonTarget.Host): ExecService =
        ExecService(resolve = { connection(target) })

    // ── Internal ──────────────────────────────────────────────────────

    /**
     * Start or reuse the app-UID daemon. It has its own identity and socket, so
     * it coexists with a root or Shizuku host daemon without sharing a target
     * id or a process tree.
     */
    private fun appConnection(): DaemonConnection = synchronized(lock) {
        appDaemon?.takeIf { it.isAlive() } ?: run {
            appDaemon?.close()
            appDaemon = null
            startAppDaemon().also { appDaemon = it }
        }
    }

    fun connection(target: DaemonTarget): DaemonConnection {
        var namedAdded = false
        val result = synchronized(lock) {
            when (target) {
                io.furryr.addon.daemon.api.DaemonTarget.Host -> primary?.takeIf { it.isAlive() } ?: startPrimaryLocked()
                is io.furryr.addon.daemon.api.DaemonTarget.Named -> {
                    val validate = NamedDaemonLauncher.validate
                        ?: throw IllegalStateException("No named daemon validator registered for '${target.name}'")
                    validate(target.name)
                    named[target.name]?.takeIf { it.isAlive() } ?: run {
                        startingNamed.add(target.name)
                        updateNamedSnapshot()
                        try {
                            named.remove(target.name)?.close()
                            startNamedDaemon(target.name).also {
                                named[target.name] = it
                                namedAdded = true
                            }
                        } finally {
                            startingNamed.remove(target.name)
                            updateNamedSnapshot()
                        }
                    }
                }
            }
        }
        if (namedAdded) notifyNamedChanged()
        return result
    }

    private fun startPrimaryLocked(): DaemonConnection {
        primary?.let { if (it.isAlive()) return it; it.close(); primary = null }
        rootActive = false
        shellBinReady = false
        _status.value = io.furryr.addon.daemon.api.DaemonStatus.Connecting
        return try {
            startPrimary().also {
                primary = it
                _generation.value++
                _status.value = io.furryr.addon.daemon.api.DaemonStatus.Connected
            }
        } catch (e: Exception) {
            _status.value = io.furryr.addon.daemon.api.DaemonStatus.Failed(e)
            throw e
        }
    }

    private fun startPrimary(): DaemonConnection {
        // Request root through the actual launch: a two-second probe kills su
        // while the first authorization prompt is still waiting for the user.
        if (rootEnabled && suPath.isNotBlank()) {
            runCatching { return startRootDaemon() }
                .onFailure { Log.w(TAG, "Root daemon start failed; falling back", it) }
        }
        if (shellEnabled && isShizukuAvailable() && hasShizukuPermission()) {
            runCatching { return startShizukuDaemon() }
                .onFailure { Log.w(TAG, "Shizuku daemon start failed; falling back", it) }
        }
        return startDirectDaemon()
    }

    /**
     * The host daemon under the app UID (no `su`). Terminals already run as the
     * app; file operations keep the app's own credentials.
     */
    private fun startDirectDaemon(): DaemonConnection {
        primary?.let { if (it.isAlive()) return it; it.close(); primary = null }
        return startDirectDaemon(HostId)
    }

    private fun startAppDaemon(): DaemonConnection = startDirectDaemon(AppId)

    private fun startDirectDaemon(id: String): DaemonConnection {
        val identity = DaemonIdentity(id)
        val executable = getExecutable()
        if (id == HostId) primaryShellUid = false
        Log.i(TAG, "Starting daemon: ${executable.absolutePath} --id ${identity.id}")
        val process = ProcessBuilder(
            executable.absolutePath, "--key", identity.publicKeyHex(), "--id", identity.id,
        ).directory(appContext.filesDir).redirectErrorStream(true)
            .apply { environment()["PATH"] = daemonPath() }.start()
        return connectStarted(identity, process)
    }

    private fun startRootDaemon(): DaemonConnection {
        val identity = DaemonIdentity(HostId)
        val executable = getExecutable()
        primaryShellUid = false
        val memory = if (unlimitMemory) " --unlimit-memory --app-pid ${android.os.Process.myPid()}" else ""
        val cmd = "export PATH=${shellQuote(daemonPath())}; exec ${shellQuote(executable.absolutePath)} --key ${shellQuote(identity.publicKeyHex())} --id ${shellQuote(identity.id)}$memory"
        Log.i(TAG, "Starting root daemon: $suPath -c $cmd")
        val process = ProcessBuilder(suPath, "-c", cmd)
            .directory(appContext.filesDir).redirectErrorStream(true).start()
        val connection = connectStarted(identity, process)
        rootActive = true
        return connection
    }

    private fun startShizukuDaemon(): DaemonConnection {
        val identity = DaemonIdentity(HostId)
        val source = getExecutable()
        val directory = runBlocking {
            executableDeployer.deploy(
                "daemon", requireNotNull(source.parentFile),
                io.furryr.file.addon.api.execution.ExecutionIdentity.SHELL,
            ).getOrThrow()
        }
        val executable = File(directory, source.name)
        primaryShellUid = true
        Log.i(TAG, "Starting daemon via Shizuku: ${executable.absolutePath} --id ${identity.id}")
        val command = "exec ${shellQuote(executable.absolutePath)} --key ${shellQuote(identity.publicKeyHex())} --id ${shellQuote(identity.id)} 2>&1"
        val process = shizukuNewProcess(
            arrayOf("/system/bin/sh", "-c", command),
            arrayOf("PATH=${shellPath()}"),
            "/data/local/tmp")
        return connectStarted(identity, process)
    }

    private fun startNamedDaemon(name: String): DaemonConnection {
        // Prefix the id so container names can never collide with the reserved
        // host id.
        val identity = DaemonIdentity("$CONTAINER_PREFIX$name")
        val activeLauncher = launcher
            ?: throw IllegalStateException("No DaemonLauncher registered for '$name'")
        val request = DaemonLaunchRequest(
            name = name,
            daemonExecutable = getExecutable().absolutePath,
            socketName = identity.socketName,
            publicKey = identity.publicKeyHex(),
            id = identity.id,
            filesDir = appContext.filesDir.absolutePath,
            suPath = suPath,
        )
        val command = activeLauncher.launch(request)
            ?: throw IllegalStateException("No launcher handled daemon '$name'")
        Log.i(TAG, "Starting '$name' daemon: ${command.command.joinToString(" ")}")
        val process = ProcessBuilder(command.command)
            .directory(appContext.filesDir).redirectErrorStream(true)
            .apply { environment().putAll(command.env) }
            .start()
        return connectStarted(identity, process) {
            synchronized(lock) { updateNamedSnapshot() }
            notifyNamedChanged()
        }
    }

    private fun daemonPath(): String =
        listOfNotNull("/system/bin:/system/xbin:/vendor/bin", binDir).joinToString(":")

    /** Shizuku children run as the adb shell UID, which cannot read the app bin dir. */
    private fun shellPath(): String =
        listOfNotNull(
            "/system/bin:/system/xbin:/vendor/bin",
            ShellUtilityDir.takeIf { availableUtilities().isNotEmpty() },
        ).joinToString(":")

    private fun getExecutable(): File = executableFile
        ?: throw IllegalStateException("Daemon binary not installed. Call init() first.")

    private fun connectStarted(
        identity: DaemonIdentity,
        process: Process,
        onClosed: (() -> Unit)? = null,
    ): DaemonConnection {
        return try {
            DaemonConnection(identity, connectWithRetry(identity, process), process, onClosed)
        } catch (e: Exception) {
            runCatching { process.destroy() }
                .onFailure { Log.w(TAG, "Failed to stop daemon after startup failure", it) }
            throw e
        }
    }

    private fun connectWithRetry(identity: DaemonIdentity, process: Process): Transport {
        val socketName = identity.socketName
        var lastError: Exception? = null
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            if (!process.isAlive) {
                val detail = process.inputStream.bufferedReader().use { reader ->
                    val buffer = CharArray(2048)
                    val count = reader.read(buffer)
                    if (count > 0) String(buffer, 0, count).trim() else ""
                }
                throw IllegalStateException("Daemon exited (${process.exitValue()}): $detail", lastError)
            }
            val transport = try {
                UdsClient.connect(UdsEndpoint.Abstract(socketName))
            } catch (e: Exception) {
                lastError = e
                Thread.sleep(100)
                continue
            }
            // Any connection must pass the identity handshake before use.
            try {
                runBlocking { DaemonAuth.authenticate(transport, identity) }
            } catch (e: Exception) {
                transport.close()
                throw e
            }
            Log.i(TAG, "Connected via abstract socket: $socketName")
            return transport
        }
        throw IllegalStateException("Failed to connect to daemon", lastError)
    }

    private fun shizukuNewProcess(cmd: Array<String>, env: Array<String>?, dir: String?): Process =
        io.furryr.addon.daemon.shizukuNewProcess(cmd, env, dir)
}

/** Adapt Shizuku's remote lifecycle methods before exposing a standard Process. */
fun shizukuNewProcess(cmd: Array<String>, env: Array<String>?, dir: String?): Process {
    val clazz = Class.forName("rikka.shizuku.Shizuku")
    val m = clazz.getDeclaredMethod(
        "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
    m.isAccessible = true
    val remote = m.invoke(null, cmd, env, dir) as rikka.shizuku.ShizukuRemoteProcess
    return object : Process() {
        override fun getOutputStream() = remote.outputStream
        override fun getInputStream() = remote.inputStream
        override fun getErrorStream() = remote.errorStream
        override fun waitFor() = remote.waitFor()
        override fun exitValue() = remote.exitValue()
        override fun destroy() = remote.destroy()

        // Process defaults probe exitValue(); use Shizuku's lifecycle RPCs instead.
        override fun isAlive() = remote.alive()

        override fun waitFor(timeout: Long, unit: java.util.concurrent.TimeUnit) =
            remote.waitForTimeout(timeout, unit)
    }
}
