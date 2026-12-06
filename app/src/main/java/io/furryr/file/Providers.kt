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
import java.io.File

private var processInstalled = false

/** Process-owned addon runtime: addons are imported once and activated once. */
object AddonHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var runtime: AddonRuntime
        private set

    /** True once a runtime exists; callers may read [runtime] without a lateinit crash. */
    val isInstalled: Boolean get() = ::runtime.isInitialized

    /**
     * Worlds built before activation finished; contributions run once the
     * generation exists. A world is never rebuilt, it just gets its routes late.
     */
    private val pending = java.util.concurrent.CopyOnWriteArrayList<AppWorld>()
    fun install(
        context: Context,
        exports: (io.furryr.file.addon.AddonRegistry) -> Unit = {},
    ) {
        AddonTheme.host = { darkTheme, content -> FileManagerTheme(darkTheme, content) }
        runtime = AddonRuntime(AppLocale.wrap(context.applicationContext), scope)
        // Host-side exports (location stores, credential sources) must exist
        // before a addon can `require` them.
        exports(runtime.registry)
        // Addons must be active before the first world exists: the local
        // provider and the daemon capability are addon contributions now, and
        // the app fetches its default route from the world it builds.
        runCatching { loadAddons(context.applicationContext) }
            .onFailure { Log.e("AddonHost", "Addon activation failed", it) }
        applyNow()
    }

    /** Applies every `App.world {}` callback to [world], now or when activation ends. */
    fun contribute(world: AppWorld) {
        if (!isInstalled || runtime.generation() == null) {
            pending += world
            return
        }
        runtime.registerWorlds(world)
    }

    private fun applyNow() {
        pending.forEach { runtime.registerWorlds(it) }
        pending.clear()
    }

    /** Launch one of a addon's declared activities through its launch-mode stub. */
    fun launchActivity(context: Context, addonId: String, className: String): Result<Unit> =
        runCatching {
            context.startActivity(requireNotNull(activityIntent(context, addonId, className)))
        }

    /** The stub intent, for an activity-result launcher. */
    fun activityIntent(
        context: Context,
        addonId: String,
        className: String,
        configure: Intent.() -> Unit = {},
    ): Intent? {
        val descriptor = runtime.generation()?.byId?.get(addonId) ?: return null
        return Intent().setClassName(addonId, className)
            .forAddon(addonId, context.packageName, descriptor.launchModeOf(className))
            .also(configure)
    }

    private fun loadAddons(context: Context) {
        val names = context.assets.open("addons/index.json").use { input ->
            val array = org.json.JSONArray(String(input.readBytes(), Charsets.UTF_8))
            (0 until array.length()).map { array.getString(it) }
        }
        val staging = File(context.cacheDir, "addon-staging").apply { mkdirs() }
        val imported = names.map { name ->
            val apk = File(staging, name)
            context.assets.open("addons/$name").use { input ->
                apk.outputStream().use(input::copyTo)
            }
            runtime.importBuiltinApk(apk)
        }
        imported.forEach { runtime.select(it.id, it.sha256) }
        runtime.activate(1L)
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

    LocationDatabase.init(appContext)
    HomeStore.init(appContext)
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
    AddonHost.install(appContext) { app ->
        // Records an addon cannot read itself: the host owns the database and
        // hands the source through the addon API, so no addon opens SQLite.
        // Exported here, before any addon activates.
        app.export(io.furryr.file.addon.api.location.LocationStore::class.java, io.furryr.file.store.LocationDatabase)
        app.export(io.furryr.file.addon.api.BookmarkAccess::class.java, io.furryr.file.home.Bookmarks)
    }
    RuntimeForegroundService.install(appContext, AddonHost.runtime.registry.runtimeWork())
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
    ensureProcessServices(context)
    val appContext = context.applicationContext

    val files = FileWorld()
    val picker = !manager
    val selection = if (picker) PickerSelection() else null
    val opener = Opener(files, addonFactories = manager)
    val world = AppWorld(id, files, opener, selection)

    // Addons register into this same world; there is no second route table.
    // The host names no addon and requires no route here: an address whose
    // scheme has no provider fails at the node resolve, not at startup.
    AddonHost.contribute(world)

    if (picker) {
        // A picker has no renderer views. Every regular file goes to the one
        // select action, so a click means "choose this file".
        opener.registerFallback(PickerSelectFactory(requireNotNull(selection)))
    } else {
        // Structural views are world-local: the registered `application/zip`
        // proxy resolves `a.zip!/x` inside this world.
        opener.registerChooserOnly(
            ArchiveOpener(files, appContext.getString(R.string.open_with_archive)),
        )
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
        ensureProcessServices(context)
        FileWorlds.app()?.let { return it }
        val world = buildAppWorld(context, id = "app", manager = true)
        FileWorlds.install(world, default = true)
        return world
    }

    /** The picker's own world; it never becomes the process default. */
    @Synchronized
    fun pickerWorld(context: Context): AppWorld {
        ensureProcessServices(context)
        // Every picker activity gets its own world: two pickers in the same
        // process must not overwrite each other's PickerSelection callback.
        val id = "picker-${++pickerSequence}"
        val world = buildAppWorld(context, id, manager = false)
        FileWorlds.install(world)
        return world
    }

    private var pickerSequence = 0
}
