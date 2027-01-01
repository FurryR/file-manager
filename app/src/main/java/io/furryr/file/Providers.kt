package io.furryr.file

import android.content.Context
import android.content.Intent
import android.util.Log
import io.furryr.file.model.summary
import io.furryr.file.ui.util.errorText
import io.furryr.file.core.FileProvider
import io.furryr.file.core.FileWorld
import io.furryr.file.forward.ShareToken
import io.furryr.file.home.HomeStore
import io.furryr.file.addon.runtime.AddonRuntime
import io.furryr.file.addon.runtime.forAddon
import io.furryr.file.addon.runtime.isBuiltinAddonRef
import io.furryr.file.migrations.MigrationRequiredException
import io.furryr.file.addon.api.AddonTheme
import io.furryr.file.addon.api.AppWorld
import io.furryr.file.addon.api.FileWorlds
import io.furryr.file.addon.api.LocationTarget
import io.furryr.file.addon.api.PickerSelection
import io.furryr.file.ui.theme.FileManagerTheme
import io.furryr.file.picker.PickerSelectFactory
import io.furryr.file.provider.ProviderSchemes
import io.furryr.file.render.GenericFactory
import io.furryr.file.store.LocationDatabase
import io.furryr.file.store.LocationsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import android.app.AlarmManager
import android.app.PendingIntent
import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import io.furryr.file.addon.AddonRegistry
import io.furryr.file.addon.runtime.AddonEnablementChange
import io.furryr.file.addon.runtime.AddonGeneration
import io.furryr.file.addon.runtime.AddonReloadParticipant
import io.furryr.file.addon.runtime.AddonWorldException
import io.furryr.file.addon.api.TerminalAccess
import io.furryr.file.clipboard.ClipboardStore
import io.furryr.file.shell.FileTabs
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class AddonHostReloadRefused(message: String) : IllegalStateException(message)

private var processInstalled = false

/** Owns the process generation and the host's atomic world hand-off. */
object AddonHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context
    private var attempted = false
    private var loaded = false
    private var started = false
    private var safeMode = false
    private var externalResources = false
    private var changing = false
    private var worldBuilds = 0
    private val worldCreation = Any()
    private val shells = linkedMapOf<Any, Pair<() -> Unit, suspend () -> Unit>>()

    lateinit var runtime: AddonRuntime
        private set
    val isInstalled: Boolean get() = ::runtime.isInitialized
    val isLoaded: Boolean get() = isInstalled && loaded
    val isSafeMode: Boolean get() = safeMode
    var startupFailure: Throwable? by mutableStateOf(null)
        private set
    var frozen by mutableStateOf(false)
        private set
    internal var shellRevision by mutableIntStateOf(0)
        private set

    /**
     * Bumped when the registry gains or loses a module without a world rebuild.
     * Compose readers key their cached contributions on it, so a drawer action
     * from a disabled addon disappears instead of surviving as a dead lambda.
     */
    internal var registryRevision by mutableIntStateOf(0)
        private set

    internal data class RegistrySnapshot(
        val revision: Int,
        val drawerSections: List<io.furryr.file.addon.DrawerSectionContribution>,
        val toolActions: List<io.furryr.file.addon.Action>,
    )

    /** One consistent view of the revision and the drawer data it describes. */
    internal fun registrySnapshot(): RegistrySnapshot {
        val revision = registryRevision
        if (!isInstalled) return RegistrySnapshot(revision, emptyList(), emptyList())
        val registry = runtime.registry
        return RegistrySnapshot(
            revision = revision,
            drawerSections = registry.drawerSections(),
            toolActions = registry.actions("drawer.tools"),
        )
    }

    /** Management can initialize the catalog without constructing a plugin world. */
    @Synchronized
    fun install(context: Context) {
        if (!ensureRuntime(context)) return
        if (loaded) return
        try {
            loadAddons()
            loaded = true
        } catch (failure: Exception) {
            startupFailure = failure
            Log.e("AddonHost", "Addon catalog unavailable", failure)
        }
    }

    /**
     * Opens the addon manager without loading any addon code. Used by the
     * launcher shortcut so a broken imported addon can be managed before it
     * ever gets a chance to run.
     */
    @Synchronized
    fun installCatalog(context: Context) {
        if (!ensureRuntime(context)) return
        if (loaded) return
        try {
            runtime.importBuiltins()
        } catch (failure: Exception) {
            startupFailure = failure
            Log.e("AddonHost", "Addon catalog unavailable", failure)
        }
    }

    private fun ensureRuntime(context: Context): Boolean {
        if (attempted) return ::runtime.isInitialized
        attempted = true
        appContext = context.applicationContext
        AddonTheme.host = { darkTheme, content -> FileManagerTheme(darkTheme, content) }
        try {
            LocationDatabase.init(appContext)
            HomeStore.init(appContext)
            runtime = AddonRuntime(AppLocale.wrap(appContext), scope) { app ->
                app.export(io.furryr.file.addon.api.location.LocationStore::class.java, LocationDatabase)
                app.export(io.furryr.file.addon.api.BookmarkAccess::class.java, io.furryr.file.home.Bookmarks)
            }
            return true
        } catch (failure: Exception) {
            startupFailure = failure
            Log.e("AddonHost", "Addon catalog unavailable", failure)
            return false
        }
    }

    /**
     * Arms safe mode for this process. Returns true when imported addons are
     * already live and the caller must restart into safe mode.
     */
    @Synchronized
    fun prepareSafeMode(): Boolean {
        val importedRunning = isLoaded && runtime.generation().active.any { !isBuiltinAddonRef(it.packageRef) }
        if (importedRunning) return true
        safeMode = true
        return false
    }

    internal fun failStartup(failure: Throwable) {
        startupFailure = failure
        Log.e("AddonHost", "Addon shell startup failed", failure)
    }

    internal fun attachShell(check: () -> Unit, stop: suspend () -> Unit): () -> Unit {
        val token = Any()
        shells[token] = check to stop
        return { shells.remove(token); Unit }
    }

    /** External descriptor consumers cannot be drained by the shell's lifecycle. */
    @Synchronized
    fun externalAccess() {
        check(!changing) { "Addon generation is changing" }
        externalResources = true
    }

    private fun checkReload() {
        if (!started) throw AddonHostReloadRefused(appContext.getString(R.string.addon_reload_not_started))
        if (externalResources) throw AddonHostReloadRefused(appContext.getString(R.string.addon_reload_external))
        if (TerminalAccess.api?.hasSessions() == true ||
            runtime.registry.runtimeWork().any { it.count > 0 } ||
            FileWorlds.snapshot().any { it.terminals.tabs.isNotEmpty() }
        ) throw AddonHostReloadRefused(appContext.getString(R.string.addon_reload_busy))
        shells.values.toList().forEach { it.first() }
    }

    suspend fun applyChange(change: AddonEnablementChange): AddonGeneration =
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            if (change.hotAddIds.isNotEmpty()) {
                return@withContext activateInPlace(change)
            }
            if (change.hotRemoveIds.isNotEmpty()) {
                return@withContext deactivateInPlace(change)
            }
            synchronized(this@AddonHost) {
                if (changing || worldBuilds != 0) {
                    throw AddonHostReloadRefused(appContext.getString(R.string.addon_reload_busy))
                }
                checkReload()
                changing = true
            }
            val previous = FileWorlds.snapshot()
            var replacement = emptyList<AppWorld>()
            var stopped = false
            try {
                val participant = object : AddonReloadParticipant {
                    override suspend fun prepare(registry: AddonRegistry) {
                        replacement = previous.map { old ->
                            createAppWorld(appContext, old.id, registry, old.pickerSelection)
                        }
                    }

                    override suspend fun stop() {
                        synchronized(this@AddonHost) {
                            checkReload()
                            frozen = true
                            stopped = true
                        }
                        shells.values.toList().forEach { it.second() }
                        previous.forEach { it.terminals.close() }
                        FileTabs.tabs?.forEach { tab -> tab.pages.forEach { it.close() } }
                        FileTabs.pending?.values?.forEach { tab -> tab.pages.forEach { it.close() } }
                        FileTabs.tabs = null
                        FileTabs.pending = null
                        FileTabs.activeId = null
                        ClipboardStore.clear()
                        RuntimeForegroundService.install(appContext, emptyList())
                    }

                    override fun publish() {
                        FileWorlds.replace(replacement)
                        RuntimeForegroundService.install(appContext, runtime.registry.runtimeWork())
                        shellRevision++
                        frozen = false
                    }

                    override suspend fun rollback() {
                        replacement.forEach { it.terminals.close() }
                        val restored = if (stopped) previous.map { old ->
                            createAppWorld(appContext, old.id, runtime.registry, old.pickerSelection)
                        } else previous
                        FileWorlds.replace(restored)
                        RuntimeForegroundService.install(appContext, runtime.registry.runtimeWork())
                        shellRevision++
                        frozen = false
                    }
                }
                runtime.reload(change, participant)
            } catch (failure: Exception) {
                if (failure is MigrationRequiredException) {
                    throw AddonHostReloadRefused(appContext.getString(R.string.addon_reload_migration))
                }
                if (frozen) {
                    failStartup(failure)
                    shellRevision++
                    frozen = false
                }
                throw failure
            } finally {
                synchronized(this@AddonHost) { changing = false }
            }
        }

    /**
     * Extends the live generation. Loading never needs a restart: a new module
     * starts its own services and native payload. Only removal is limited to
     * addons that declare `hotReload`.
     */
    private suspend fun activateInPlace(change: AddonEnablementChange): AddonGeneration {
        guardInPlace()
        try {
            val installed = runtime.hotAdd(change, FileWorlds.snapshot())
            RuntimeForegroundService.install(appContext, runtime.registry.runtimeWork())
            registryRevision++
            return installed
        } finally {
            synchronized(this) { changing = false }
        }
    }

    /** Leaves the live generation, journaling the removed route out of each world. */
    private suspend fun deactivateInPlace(change: AddonEnablementChange): AddonGeneration {
        guardInPlace()
        try {
            val installed = runtime.hotRemove(change, FileWorlds.snapshot())
            RuntimeForegroundService.install(appContext, runtime.registry.runtimeWork())
            registryRevision++
            return installed
        } finally {
            synchronized(this) { changing = false }
        }
    }

    /** In-place changes still need the process to be building no world right now. */
    private fun guardInPlace() {
        synchronized(this) {
            if (changing || worldBuilds != 0) {
                throw AddonHostReloadRefused(appContext.getString(R.string.addon_reload_busy))
            }
            changing = true
        }
    }

    /** Quiesce plugin processes, schedule a fresh task, then terminate this process. */
    suspend fun restart(context: Context, relaunchAction: String? = null) =
        withContext(NonCancellable + Dispatchers.Main.immediate) {
        synchronized(this@AddonHost) {
            if (changing || worldBuilds != 0) {
                throw AddonHostReloadRefused(appContext.getString(R.string.addon_reload_busy))
            }
            changing = true
            frozen = true
        }
        try {
            shells.values.toList().forEach { it.second() }
            FileWorlds.snapshot().forEach { it.terminals.close() }
            RuntimeForegroundService.install(context, emptyList())
            if (isInstalled) runtime.stopForRestart()
            val launch = Intent.makeRestartActivityTask(
                android.content.ComponentName(context, MainActivity::class.java),
            ).apply {
                if (relaunchAction != null) action = relaunchAction
            }
            val pending = PendingIntent.getActivity(
                context, 0, launch, PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            context.getSystemService(AlarmManager::class.java).set(
                AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 400L, pending,
            )
            Process.killProcess(Process.myPid())
        } catch (failure: Exception) {
            failStartup(failure)
            shellRevision++
            frozen = false
            synchronized(this@AddonHost) { changing = false }
            throw failure
        }
    }

    internal fun startWorld(context: Context, id: String, selection: PickerSelection?): AppWorld {
        synchronized(worldCreation) {
            synchronized(this) {
                check(!changing) { "Addon generation is changing" }
                worldBuilds++
            }
            try {
                while (true) {
                    val registry = if (isInstalled) runtime.registry else null
                    val world = try {
                        createAppWorld(context, id, registry, selection)
                    } catch (failure: AddonWorldException) {
                        runtime.exclude(failure.owner, failure.cause ?: failure)
                        continue
                    }
                    if (registry != null && !started) {
                        started = true
                        val before = runtime.generation().active.map { it.id }
                        val after = runBlocking { runtime.start() }.active.map { it.id }
                        if (before != after) continue
                    }
                    if (isInstalled) RuntimeForegroundService.install(appContext, runtime.registry.runtimeWork())
                    FileWorlds.install(world, default = id == "app")
                    return world
                }
            } finally {
                synchronized(this) { worldBuilds-- }
            }
        }
    }

    fun launchActivity(context: Context, addonId: String, className: String): Result<Unit> =
        runCatching { context.startActivity(requireNotNull(activityIntent(context, addonId, className))) }

    fun activityIntent(
        context: Context,
        addonId: String,
        className: String,
        configure: Intent.() -> Unit = {},
    ): Intent? {
        if (!isInstalled) return null
        val descriptor = runtime.generation()?.byId?.get(addonId) ?: return null
        return Intent().setClassName(addonId, className)
            .forAddon(addonId, context.packageName, descriptor.launchModeOf(className))
            .also(configure)
    }

    private fun loadAddons() {
        try {
            runtime.importBuiltins()
        } catch (failure: Exception) {
            runtime.recordFailure("host", "index", failure)
        }
        runtime.activate(1L, safeMode = safeMode)
    }
}

/**
 * Process-owned services. These are resources, not registrations: one daemon
 * per process, one set of preference/database stores, one foreground-transfer
 * notifier. Every world shares them.
 */
@Synchronized
fun ensureProcessServices(context: Context) {
    if (processInstalled) return
    val appContext = context.applicationContext

    AddonHost.install(appContext)
    io.furryr.file.addon.api.ForwardUri.buildPath = { address, facts, worldId ->
        io.furryr.file.forward.ForwardFileProvider.buildUri(
            path = address,
            facts = io.furryr.file.forward.ForwardFacts(facts.name, facts.size, facts.mime),
            worldId = worldId,
        )
    }
    io.furryr.file.addon.api.ForwardUri.build = { file, facts, worldId ->
        io.furryr.file.forward.ForwardFileProvider.buildUri(
            file = file,
            facts = io.furryr.file.forward.ForwardFacts(facts.name, facts.size, facts.mime),
            worldId = worldId,
        )
    }
    // Shared content:// URIs outlive the activity and the process, like picker
    // document ids; keep their signing key in app-private storage.
    ShareToken.install(java.io.File(appContext.filesDir, "share-token.bin"))
    processInstalled = true
    // A persisted document URI names a world that may not be live yet. Rebuild
    // it from the persisted locations instead of failing the read.
    FileWorlds.factory = { id -> buildAppWorld(appContext, id, manager = id == "app") }
}

/**
 * Build one independent world. [manager] wires the features that only the full
 * file manager owns: location targets for external clients and `here`
 * navigation. A picker world builds the same file stack without them.
 *
 * Providers and proxies come from addon registrations: the host owns no route
 * table of its own, so a feature that is not registered simply has no scheme.
 */
fun buildAppWorld(context: Context, id: String, manager: Boolean): AppWorld {
    check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
        "Build file worlds off the main thread"
    }
    ensureProcessServices(context)
    return AddonHost.startWorld(context.applicationContext, id, if (manager) null else PickerSelection())
}

private fun createAppWorld(
    context: Context,
    id: String,
    registry: AddonRegistry?,
    selection: PickerSelection?,
): AppWorld {
    val appContext = context.applicationContext
    val manager = selection == null
    val picker = !manager
    val files = FileWorld()
    val opener = Opener(files, registry, addonFactories = true)
    val world = AppWorld(id, files, opener, selection)
    if (registry != null) AddonHost.runtime.registerWorlds(world, registry)

    // Structural views are world-local: the registered `application/zip`
    // proxy resolves `a.zip!/x` inside this world.
    opener.registerChooserOnly(
        ArchiveOpener(files, registry) {
            AppLocale.wrap(appContext).getString(R.string.open_with_archive)
        },
    )
    if (picker) {
        // A picker's regular file tap still selects; addon methods stay on the
        // chooser so long-press → Open with can browse a page or an archive.
        opener.registerFallback(PickerSelectFactory(requireNotNull(selection)))
    } else {
        opener.registerFallback(GenericFactory { opener.options })
    }

    if (manager) {
        // External clients name a location scope through this seam, so a client
        // never spells a provider address itself.
        world.locationTargets = {
            LocationsRepository.locations(appContext, files.vfs)
                .filter { !it.local }
                .map { LocationTarget(it.id, it.title, it.root) }
        }
    }

    return world
}

/**
 * Process services plus the file manager's default world.
 *
 * Idempotent, so a content provider that starts before the activity can build
 * the same world the UI will use.
 */
object AppRuntime {
    @Synchronized
    fun appWorld(context: Context): AppWorld {
        FileWorlds.snapshot().firstOrNull { it.id == "app" }?.let { return it }
        return buildAppWorld(context, id = "app", manager = true)
    }

    /** The picker's own world; it never becomes the process default. */
    @Synchronized
    fun pickerWorld(context: Context): AppWorld {
        // Every picker activity gets its own world: two pickers in the same
        // process must not overwrite each other's PickerSelection callback.
        val id = "picker-${java.util.UUID.randomUUID()}"
        return buildAppWorld(context, id, manager = false)
    }
}
