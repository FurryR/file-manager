package io.furryr.file.addon.runtime

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import io.furryr.file.addon.Addon
import io.furryr.file.addon.AddonActivityContext
import io.furryr.file.addon.AddonContext
import io.furryr.file.addon.AddonRegistry
import io.furryr.file.addon.AddonService
import io.furryr.file.addon.Notifications
import io.furryr.file.addon.api.AddonSlots
import io.furryr.file.addon.api.AppWorld
import kotlinx.coroutines.CoroutineScope
import io.furryr.file.addon.api.AddonBindings
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

class AddonRuntime(
    context: Context,
    private val scope: CoroutineScope,
    private val exports: (AddonRegistry) -> Unit = {},
) {
    private val context = AddonRuntimeContext(context)
    private val packageStore = AddonPackageStore(this.context)
    private val catalogDb = AddonCatalogDatabase(this.context)
    private val broker = AddonNotificationBroker(this.context)
    private val builtinAddonIds = mutableSetOf<String>()
    private val descriptors = java.util.concurrent.ConcurrentHashMap<File, AddonDescriptor>()
    private val failures = CopyOnWriteArrayList<AddonUnavailable>()
    private val runtimeFaults = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val mutation = Mutex()
    private var sequence = System.currentTimeMillis()
    val startupFailures: List<AddonUnavailable>
        get() = (failures + current.generation.unavailable).distinctBy { it.addonId }

    private class ManagedScope(private val parent: CoroutineContext, handler: CoroutineExceptionHandler) : CoroutineScope {
        private val base = parent + handler
        private var job = SupervisorJob(parent[Job])
        override val coroutineContext: CoroutineContext get() = base + job
        suspend fun stop() = job.cancelAndJoin()
        fun restart() { if (!job.isActive) job = SupervisorJob(parent[Job]) }
    }

    private class Module(
        val descriptor: AddonDescriptor,
        val registry: AddonRegistry,
        val scope: ManagedScope,
        val resources: Resources,
    ) {
        /**
         * Process-wide seam writes this module made while registering and
         * starting. Replaying it backwards restores the previous installation
         * without the addon having to describe its own teardown.
         */
        val slotJournal = mutableListOf<() -> Unit>()
        var started = false
        var stopped = false
    }

    private class RuntimeGeneration(
        var generation: AddonGeneration,
        val registry: AddonRegistry,
        var train: AddonLoaderTrain?,
        val modules: LinkedHashMap<String, Module>,
    )

    @Volatile
    private var current = RuntimeGeneration(
        AddonGeneration(0, emptyList(), emptyList(), emptyMap(), emptyMap()),
        newRegistry(), null, linkedMapOf(),
    )
    val registry: AddonRegistry get() = current.registry

    private fun newRegistry(): AddonRegistry = AddonRegistry(context) { owner, stage, failure ->
        runtimeFaults += owner
        recordFailure(owner, stage, failure)
    }.also(exports)

    fun importApk(source: File): AddonDescriptor = packageStore.importApk(source).also {
        descriptors[it.apkPath] = it
        catalogDb.record(it, enabled = false)
        if (catalogDb.selected().none { row -> row.id == it.id }) catalogDb.setSelected(it.id, it.sha256)
    }

    /** The host index identifies immutable payloads; unchanged installs do no writes. */
    fun importBuiltins() {
        val selected = catalogDb.selected().associateBy { it.id }
        val index = context.assets.open("addons/index.json").use {
            org.json.JSONArray(it.bufferedReader().readText())
        }
        for (position in 0 until index.length()) {
            val entry = index.getJSONObject(position)
            val id = entry.getString("id")
            val digest = entry.getString("sha256")
            builtinAddonIds += id
            try {
                val installed = packageStore.importBuiltin(id, digest) { context.assets.open("addons/$id.apk") }
                installed?.let { descriptors[it.apkPath] = it }
                val path = packageStore.packageFile(id, digest)
                val previous = selected[id]
                if (previous == null || previous.sha256 != digest || previous.apkPath != path) {
                    val descriptor = installed ?: descriptor(path, digest)
                    catalogDb.record(descriptor, enabled = true)
                    catalogDb.setSelected(id, digest)
                }
            } catch (failure: Throwable) {
                recordFailure(id, "import", failure)
            }
        }
    }

    private fun descriptor(path: File, digest: String): AddonDescriptor =
        descriptors.getOrPut(path) { AddonDescriptorParser.parse(path, digest) }

    fun builtinIds(): Set<String> = builtinAddonIds.toSet()
    fun catalog(): List<AddonRow> = catalogDb.selected()
    fun generation(): AddonGeneration = current.generation

    fun planEnabledChange(id: String, enabled: Boolean): AddonEnablementChange = planChange(id, enabled)
    fun planImportChange(descriptor: AddonDescriptor): AddonEnablementChange = planChange(descriptor.id, true, descriptor)
    fun planUninstall(id: String): AddonEnablementChange {
        require(id !in builtinAddonIds) { "Built-in addons can only be enabled or disabled" }
        return planChange(id, false, removed = true)
    }

    private fun planChange(
        id: String,
        enabled: Boolean,
        imported: AddonDescriptor? = null,
        removed: Boolean = false,
    ): AddonEnablementChange {
        val base = current
        val catalog = catalogDb.selected()
        val replacement = imported?.takeIf { descriptor ->
            catalog.none { it.id == descriptor.id && it.sha256 == descriptor.sha256 }
        }?.let { AddonRow(it.id, it.sha256, it.versionCode, it.apkPath, false) }
        val selected = if (replacement == null) catalog else catalog.filter { it.id != id } + replacement
        require(selected.any { it.id == id }) { "Unknown addon $id" }
        val descriptors = selected.mapNotNull { row ->
            try {
                descriptor(row.apkPath, row.sha256)
            } catch (failure: Throwable) {
                failure.rethrowFatal()
                if (enabled && row.id == id) throw failure
                base.generation.byId[row.id]?.takeIf { it.sha256 == row.sha256 }
            }
        }
        val changes = AddonGenerationResolver().enabledChanges(
            descriptors, selected.filter { it.enabled }.mapTo(mutableSetOf()) { it.id }, id, enabled,
        )
        val target = selected.map { row -> if (row.id in changes) row.copy(enabled = enabled) else row }
            .filter { !removed || it.id != id }
        val activeDescriptors = descriptors.filter { descriptor -> target.any { it.id == descriptor.id && it.enabled } }
        // A pure addition or removal of addons that own no runtime resources
        // can change the live generation in place: nothing that is already
        // running has to be stopped, and each world journals its own routes.
        fun inPlace(id: String): Boolean {
            val module = base.modules[id]
            val descriptor = descriptors.firstOrNull { it.id == id } ?: base.generation.byId[id] ?: return false
            // The folder renderer and open-with fallbacks have no removal API,
            // so an owner that owns one still needs a rebuilt world.
            if (module != null && module.registry.folderFactory != null) return false
            return descriptor.metadata.hotReload &&
                descriptor.metadata.services.isEmpty() &&
                !hasNativePayload(descriptor)
        }
        val added = changes.filterTo(linkedSetOf()) { change -> base.generation.byId[change] == null }
        val hotAdd = if (enabled && imported == null && !removed && added.isNotEmpty() &&
            added == changes && added.all(::inPlace)
        ) added else emptySet()
        val dropped = changes.filterTo(linkedSetOf()) { change -> base.generation.byId[change] != null }
        val hotRemove = if (!enabled && !removed && dropped.isNotEmpty() &&
            dropped == changes && dropped.all(::inPlace)
        ) dropped else emptySet()
        val restart = if (hotAdd.isNotEmpty() || hotRemove.isNotEmpty()) sortedSetOf<String>() else
            (base.generation.active + activeDescriptors).filter {
                !it.metadata.hotReload || it.metadata.services.isNotEmpty() || hasNativePayload(it)
            }.mapTo(sortedSetOf()) { it.id }
        restart += AddonActivities.owners()
        restart += runtimeFaults
        return AddonEnablementChange(enabled, changes, restart,
            base.train != null, if (removed) id else null, hotAdd, hotRemove, catalog, replacement, target,
            base.generation.generation)
    }

    private fun hasNativePayload(descriptor: AddonDescriptor): Boolean = ZipFile(descriptor.apkPath).use { zip ->
        zip.entries().asSequence().any { !it.isDirectory && (it.name.startsWith("assets/lib/") || it.name.startsWith("lib/")) }
    }

    /** Configuration-only commit. The caller must obtain restart confirmation first. */
    fun applyEnabledChange(change: AddonEnablementChange) {
        check(current.generation.generation == change.baseGeneration) { "Addon generation changed; review the operation again" }
        catalogDb.setEnabled(change)
        // APK files are immutable and may still be mapped by the current process.
        // Uninstalled payloads are collected by a later process, never before shutdown.
    }

    fun recordFailure(owner: String, stage: String, failure: Throwable) {
        failure.rethrowFatal()
        val reason = "$stage: ${failure.message ?: failure.javaClass.simpleName}"
        failures.removeAll { it.addonId == owner }
        failures += AddonUnavailable(owner, reason)
        Log.e("AddonRuntime", "$owner $reason", failure)
    }

    private fun readDescriptors(rows: List<AddonRow>, strict: Boolean): Pair<List<AddonDescriptor>, List<AddonUnavailable>> {
        val rejected = mutableListOf<AddonUnavailable>()
        val descriptors = rows.filter { it.enabled }.mapNotNull { row ->
            try {
                descriptor(row.apkPath, row.sha256)
            } catch (failure: Throwable) {
                failure.rethrowFatal()
                if (strict) throw failure
                recordFailure(row.id, "verify", failure)
                rejected += AddonUnavailable(row.id, failure.message.orEmpty())
                null
            }
        }
        return descriptors to rejected
    }

    private suspend fun buildGeneration(rows: List<AddonRow>, number: Long, strict: Boolean): RuntimeGeneration {
        val root = newRegistry()
        val (descriptors, rejected) = readDescriptors(rows, strict)
        var generation = AddonGenerationResolver().resolve(descriptors, number)
        if (strict) check(generation.unavailable.isEmpty()) { generation.unavailable.joinToString { "${it.addonId}: ${it.reason}" } }
        val preparationFailures = mutableListOf<AddonUnavailable>()
        val nativeDirs = mutableMapOf<String, File?>()
        for (descriptor in generation.active) {
            try {
                nativeDirs[descriptor.id] = NativeArtifactResolver(context).prepareApp(descriptor)
            } catch (failure: Throwable) {
                failure.rethrowFatal()
                if (strict) throw failure
                recordFailure(descriptor.id, "native", failure)
                preparationFailures += AddonUnavailable(descriptor.id, failure.message.orEmpty())
            }
        }
        val failedIds = preparationFailures.mapTo(mutableSetOf()) { it.addonId }
        if (failedIds.isNotEmpty()) generation = AddonGenerationResolver().resolve(descriptors.filter { it.id !in failedIds }, number)
        var train: AddonLoaderTrain
        while (true) {
            try {
                train = AddonLoaderFactory.create(context, generation, File(context.codeCacheDir, "addons"), nativeDirs)
                break
            } catch (failure: AddonPreparationException) {
                failure.cause?.rethrowFatal()
                if (strict) throw failure
                recordFailure(failure.owner, "loader", failure)
                failedIds += failure.owner
                preparationFailures += AddonUnavailable(failure.owner, failure.message.orEmpty())
                generation = AddonGenerationResolver().resolve(descriptors.filter { it.id !in failedIds }, number)
            }
        }
        generation = generation.copy(unavailable = rejected + preparationFailures + generation.unavailable)
        val result = RuntimeGeneration(generation, root, train, linkedMapOf())
        try {
            var eligible = generation.byId.keys
            for (descriptor in generation.active) {
                if (descriptor.id !in eligible) continue
                val child = root.fork(descriptor.id)
                var module: Module? = null
                var stage = "register"
                try {
                    val assets = AddonResourceFactory.assets(context, descriptor)
                    val resources = AddonResourceFactory.resources(context, assets)
                    val moduleScope = ManagedScope(scope.coroutineContext, CoroutineExceptionHandler { _, failure ->
                        runtimeFaults += descriptor.id
                        recordFailure(descriptor.id, "background", failure)
                    })
                    module = Module(descriptor, child, moduleScope, resources)
                    val app = AddonContext(
                        context, moduleScope, descriptor.id, assets, resources, nativeDirs[descriptor.id],
                        notificationsFor(descriptor.id), child, generation.apiScope(descriptor.id),
                        { startService(result, descriptor.id, it) },
                        { stopService(descriptor.id, it) },
                        { serviceIntent(result, descriptor.id, it) },
                        { target, type, configure -> startActivity(result, descriptor.id, target, type, configure) },
                    )
                    descriptor.metadata.entryClass?.let { entryClass ->
                        val entry = train.loader(descriptor.id).loadClass(entryClass).getDeclaredConstructor().newInstance() as Addon
                        if (entry.migrations.isNotEmpty()) {
                            stage = "migration"
                            DataMigrations.run(context, descriptor.id, entry.migrations, allowChanges = !strict)
                            stage = "register"
                        }
                        AddonSlots.scoped(module.slotJournal) { entry.register(app) }
                    }
                    root.commit(descriptor.id, child)
                    result.modules[descriptor.id] = module
                } catch (failure: Throwable) {
                    failure.rethrowFatal(cancellation = false)
                    module?.let {
                        try { disposeModule(it) } catch (cleanup: Throwable) {
                            cleanup.rethrowFatal(cancellation = false)
                            failure.addSuppressed(cleanup)
                        }
                    }
                    if (strict) throw failure
                    failedIds += descriptor.id
                    eligible = AddonGenerationResolver().resolve(generation.active.filter { it.id !in failedIds }, number).byId.keys
                    recordFailure(descriptor.id, stage, failure)
                    preparationFailures += AddonUnavailable(descriptor.id, failure.message.orEmpty())
                }
            }
            val resolved = AddonGenerationResolver().resolve(generation.active.filter { it.id !in failedIds }, number)
            val successful = resolved.active.filter { it.id in result.modules }
            result.generation = resolved.copy(active = successful,
                unavailable = generation.unavailable + preparationFailures + resolved.unavailable)
            return result
        } catch (failure: Throwable) {
            failure.rethrowFatal(cancellation = false)
            try { dispose(result) } catch (cleanup: Throwable) {
                cleanup.rethrowFatal(cancellation = false)
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    /** Registration is staged per addon; even an empty successful generation is published. */
    fun activate(generationNumber: Long): AddonGeneration {
        try {
            catalogDb.collectRemoved().forEach(packageStore::remove)
            val built = runBlocking { buildGeneration(catalogDb.selected(), maxOf(++sequence, generationNumber), strict = false) }
            publish(built)
            return built.generation
        } catch (failure: Throwable) {
            failure.rethrowFatal()
            recordFailure("host", "activation", failure)
            val failed = current
            current = RuntimeGeneration(AddonGeneration(++sequence, emptyList(), failed.generation.unavailable,
                emptyMap(), emptyMap()), AddonRegistry(context).also(exports), null, linkedMapOf())
            try { runBlocking { dispose(failed) } } catch (cleanup: Throwable) {
                cleanup.rethrowFatal()
                failure.addSuppressed(cleanup)
            }
            AddonComponentResolverHolder.resolver = null
            AddonActivityContext.wrap = { _, _ -> null }
            publish(current)
            return current.generation
        }
    }

    suspend fun start(): AddonGeneration {
        val active = current
        for (module in active.modules.values.toList()) {
            if (module.descriptor.id !in active.generation.byId || module.started) continue
            try {
                startModule(module)
                failures.removeAll { it.addonId == module.descriptor.id }
            } catch (failure: Throwable) {
                failure.rethrowFatal()
                recordFailure(module.descriptor.id, "start", failure)
                excludeFrom(active, module.descriptor.id, failure)
            }
        }
        return active.generation
    }

    private suspend fun startModule(module: Module) = withContext(Dispatchers.IO) {
        if (module.started) return@withContext
        module.stopped = false
        module.scope.restart()
        module.started = true
        AddonSlots.begin(module.slotJournal)
        try {
            module.registry.lifecycles().forEach { it.start() }
        } finally {
            AddonSlots.end()
        }
    }

    private suspend fun stopModule(module: Module) = withContext(Dispatchers.Main.immediate + NonCancellable) {
        if (module.stopped) return@withContext
        module.stopped = true
        module.scope.stop()
        var failure: Throwable? = null
        module.registry.lifecycles().asReversed().forEach { lifecycle ->
            try { lifecycle.stop() } catch (caught: Throwable) {
                caught.rethrowFatal(cancellation = false)
                if (failure == null) failure = caught else failure!!.addSuppressed(caught)
            }
        }
        module.started = false
        failure?.let { throw it }
    }

    private suspend fun disposeModule(module: Module) {
        try {
            stopModule(module)
            AddonSlots.replay(module.slotJournal)
        } finally {
            module.slotJournal.clear()
            module.resources.assets.close()
        }
    }

    private suspend fun dispose(generation: RuntimeGeneration) {
        var failure: Throwable? = null
        generation.modules.values.toList().asReversed().forEach { module ->
            try { disposeModule(module) } catch (caught: Throwable) {
                caught.rethrowFatal()
                if (failure == null) failure = caught else failure!!.addSuppressed(caught)
            }
        }
        generation.modules.clear()
        failure?.let { throw it }
    }

    fun exclude(owner: String, failure: Throwable) = runBlocking { excludeFrom(current, owner, failure) }

    private suspend fun excludeFrom(active: RuntimeGeneration, owner: String, failure: Throwable) {
        recordFailure(owner, "world", failure)
        val resolved = AddonGenerationResolver().resolve(active.generation.active.filter { it.id != owner }, active.generation.generation)
        val removed = active.modules.keys.filter { it !in resolved.byId }.asReversed()
        for (id in removed) {
            active.registry.remove(id)
            active.modules.remove(id)?.let { module ->
                try { disposeModule(module) } catch (cleanup: Throwable) {
                    cleanup.rethrowFatal()
                    recordFailure(id, "cleanup", cleanup)
                }
            }
        }
        active.generation = resolved.copy(unavailable = active.generation.unavailable +
            AddonUnavailable(owner, failure.message.orEmpty()) + resolved.unavailable)
    }

    fun registerWorlds(world: AppWorld, registry: AddonRegistry = this.registry) {
        registry.ownedWorlds().forEach { (owner, create) -> applyWorld(world, owner, create) }
    }

    /** One owner's registration runs inside that world's journal, so it can be undone. */
    private fun applyWorld(world: AppWorld, owner: String, create: (AppWorld) -> Unit) {
        try {
            world.files.contribute(owner) { create(world) }
        } catch (failure: Throwable) {
            failure.rethrowFatal()
            throw AddonWorldException(owner, failure)
        }
    }

    suspend fun reload(change: AddonEnablementChange, participant: AddonReloadParticipant): AddonGeneration =
        mutation.withLock {
            check(AddonActivities.owners().isEmpty()) { "Close addon activities before reloading" }
            require(change.restartRequired.isEmpty()) { "These addons require a process restart: ${change.restartRequired.joinToString()}" }
            val old = current
            check(old.generation.generation == change.baseGeneration && catalogDb.selected() == change.catalog) {
                "Addon catalog or generation changed; review the operation again"
            }
            var candidate: RuntimeGeneration? = null
            var stopped = false
            var prepared = false
            var committed = false
            try {
                candidate = withContext(Dispatchers.IO) { buildGeneration(change.target, ++sequence, strict = true) }
                prepared = true
                participant.prepare(candidate.registry)
                stopped = true
                participant.stop()
                for (module in old.modules.values.toList().asReversed()) stopModule(module)
                AddonBindings.publish(candidate.registry)
                for (module in candidate.modules.values) startModule(module)
                // Only user intent is persisted; the live generation stays in memory.
                withContext(Dispatchers.IO) { catalogDb.setEnabled(change) }
                committed = true
                publish(candidate)
                participant.publish()
                for (module in old.modules.values) {
                    try { module.resources.assets.close() } catch (cleanup: Exception) {
                        Log.w("AddonRuntime", "Cannot close retired resources for ${module.descriptor.id}", cleanup)
                    }
                }
                old.modules.clear()
                candidate.generation
            } catch (failure: Throwable) {
                failure.rethrowFatal(cancellation = false)
                candidate?.let { built ->
                    try { dispose(built) } catch (cleanup: Throwable) {
                        cleanup.rethrowFatal(cancellation = false)
                        failure.addSuppressed(cleanup)
                    }
                }
                publish(old)
                try {
                    if (stopped) for (module in old.modules.values) if (!module.started) startModule(module)
                    if (committed) withContext(Dispatchers.IO) { catalogDb.restore(change.catalog) }
                    if (prepared) participant.rollback()
                } catch (rollback: Throwable) {
                    rollback.rethrowFatal(cancellation = false)
                    failure.addSuppressed(rollback)
                    recordFailure("host", "rollback; restart required", rollback)
                }
                throw failure
            }
        }

    private fun publish(generation: RuntimeGeneration) {
        current = generation
        AddonBindings.publish(generation.registry)
        generation.train?.let { installComponentResolver(it, generation.generation) }
    }

    /**
     * Activates addons in place, keeping every running module untouched.
     *
     * Only a pure addition of hot-reloadable addons reaches this path: their
     * registrations are declarative, they own no service or native payload, and
     * their world contributions are mounted on the worlds that already exist.
     * The generation number stays the same, so service intents and activity
     * intents minted by running addons remain valid.
     */
    suspend fun hotAdd(change: AddonEnablementChange, worlds: List<AppWorld>): AddonGeneration = mutation.withLock {
        val live = current
        check(live.generation.generation == change.baseGeneration) { "Addon generation changed; review the operation again" }
        val rows = withContext(Dispatchers.IO) { catalogDb.selected() }
        check(rows == change.catalog) { "Addon catalog changed; review the operation again" }
        val added = change.hotAddIds.toList()
        require(added.isNotEmpty()) { "No addon can be activated in place" }
        val descriptors = live.generation.active.toMutableList()
        for (id in added) {
            val row = change.target.firstOrNull { it.id == id } ?: error("Unknown addon $id")
            descriptors += descriptor(row.apkPath, row.sha256)
        }
        val previous = live.generation
        val resolved = AddonGenerationResolver().resolve(descriptors, previous.generation)
        require(resolved.unavailable.isEmpty()) {
            resolved.unavailable.joinToString { "${it.addonId}: ${it.reason}" }
        }
        require(previous.byId.keys.all { it in resolved.byId }) { "Addon dependencies would become unavailable" }
        val previousTrain = live.train ?: error("Addon runtime is not started")
        var train = previousTrain
        val created = mutableListOf<Module>()
        try {
            for (id in added) {
                val descriptor = resolved.byId.getValue(id)
                require(descriptor.metadata.services.isEmpty()) { "Addons with services require a restart" }
                train = withContext(Dispatchers.IO) {
                    AddonLoaderFactory.extend(
                        train, descriptor, File(context.codeCacheDir, "addons"),
                        NativeArtifactResolver(context).prepareApp(descriptor), resolved,
                    )
                }
                created += withContext(Dispatchers.IO) { registerModule(live, resolved, descriptor, train, null) }
            }
            live.generation = resolved.copy(
                active = resolved.active.filter { it.id in live.modules },
                unavailable = previous.unavailable + resolved.unavailable,
            )
            live.train = train
            installComponentResolver(train, live.generation)
            for (module in created) {
                try { applyWorlds(module, worlds) } catch (failure: Throwable) {
                    failure.rethrowFatal(cancellation = false)
                    throw AddonWorldException(module.descriptor.id, failure)
                }
            }
            for (module in created) startModule(module)
            AddonBindings.publish(live.registry)
            withContext(Dispatchers.IO) { catalogDb.setEnabled(change) }
            live.generation
        } catch (failure: Throwable) {
            failure.rethrowFatal(cancellation = false)
            for (module in created) {
                live.modules.remove(module.descriptor.id)
                live.registry.remove(module.descriptor.id)
                try { disposeModule(module) } catch (cleanup: Throwable) {
                    cleanup.rethrowFatal(cancellation = false)
                    failure.addSuppressed(cleanup)
                }
            }
            live.generation = previous
            live.train = previousTrain
            installComponentResolver(previousTrain, previous)
            AddonBindings.publish(live.registry)
            throw failure
        }
    }

    /**
     * Drops addons from the live generation in place.
     *
     * Each removed owner's world journal is replayed backwards first, so the
     * routes it registered disappear from the worlds that are already live;
     * then its scope is cancelled and its lifecycles run in reverse. Every
     * other module keeps its loader, its scope and its registrations. The
     * generation number stays the same for the same reason [hotAdd] keeps it.
     */
    suspend fun hotRemove(change: AddonEnablementChange, worlds: List<AppWorld>): AddonGeneration = mutation.withLock {
        val live = current
        check(live.generation.generation == change.baseGeneration) { "Addon generation changed; review the operation again" }
        val rows = withContext(Dispatchers.IO) { catalogDb.selected() }
        check(rows == change.catalog) { "Addon catalog changed; review the operation again" }
        val dropped = change.hotRemoveIds.toList()
        require(dropped.isNotEmpty()) { "No addon can be removed in place" }
        val previous = live.generation
        val remaining = previous.active.filter { it.id !in dropped }
        val resolved = AddonGenerationResolver().resolve(remaining, previous.generation)
        require(resolved.unavailable.isEmpty()) {
            resolved.unavailable.joinToString { "${it.addonId}: ${it.reason}" }
        }
        val removing = dropped.map { id -> live.modules[id] ?: error("Addon $id is not running") }
        require(removing.none { it.registry.folderFactory != null }) {
            "The folder renderer cannot be replaced in place"
        }
        val previousTrain = live.train ?: error("Addon runtime is not started")
        var train = previousTrain
        for (module in removing.asReversed()) {
            removeWorlds(module.descriptor.id, worlds)
            live.registry.remove(module.descriptor.id)
            live.modules.remove(module.descriptor.id)
            try { disposeModule(module) } catch (cleanup: Throwable) {
                cleanup.rethrowFatal(cancellation = false)
                recordFailure(module.descriptor.id, "cleanup", cleanup)
            }
            train = AddonLoaderFactory.without(train, module.descriptor.id)
        }
        live.generation = resolved.copy(
            active = resolved.active.filter { it.id in live.modules },
            unavailable = previous.unavailable,
        )
        live.train = train
        installComponentResolver(train, live.generation)
        AddonBindings.publish(live.registry)
        withContext(Dispatchers.IO) { catalogDb.setEnabled(change) }
        live.generation
    }

    /** Materializes one addon into a live generation, leaving its siblings alone. */
    private suspend fun registerModule(
        result: RuntimeGeneration,
        generation: AddonGeneration,
        descriptor: AddonDescriptor,
        train: AddonLoaderTrain,
        nativeDir: File?,
    ): Module {
        val child = result.registry.fork(descriptor.id)
        var module: Module? = null
        try {
            val assets = AddonResourceFactory.assets(context, descriptor)
            val resources = AddonResourceFactory.resources(context, assets)
            val moduleScope = ManagedScope(scope.coroutineContext, CoroutineExceptionHandler { _, failure ->
                runtimeFaults += descriptor.id
                recordFailure(descriptor.id, "background", failure)
            })
            module = Module(descriptor, child, moduleScope, resources)
            val app = AddonContext(
                context, moduleScope, descriptor.id, assets, resources, nativeDir,
                notificationsFor(descriptor.id), child, generation.apiScope(descriptor.id),
                { startService(result, descriptor.id, it) },
                { stopService(descriptor.id, it) },
                { serviceIntent(result, descriptor.id, it) },
                { target, type, configure -> startActivity(result, descriptor.id, target, type, configure) },
            )
            descriptor.metadata.entryClass?.let { entryClass ->
                val entry = train.loader(descriptor.id).loadClass(entryClass).getDeclaredConstructor().newInstance() as Addon
                if (entry.migrations.isNotEmpty()) {
                    DataMigrations.run(context, descriptor.id, entry.migrations, allowChanges = false)
                }
                AddonSlots.scoped(module.slotJournal) { entry.register(app) }
            }
            result.registry.commit(descriptor.id, child)
            result.modules[descriptor.id] = module
            return module
        } catch (failure: Throwable) {
            failure.rethrowFatal(cancellation = false)
            module?.let {
                try { disposeModule(it) } catch (cleanup: Throwable) {
                    cleanup.rethrowFatal(cancellation = false)
                    failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }

    /** Mounts this module's worlds and open-with methods on worlds that are already live. */
    private fun applyWorlds(module: Module, worlds: List<AppWorld>) {
        module.registry.ownedWorlds().forEach { (owner, create) -> worlds.forEach { applyWorld(it, owner, create) } }
        module.registry.factories().forEach { (owner, binding) ->
            worlds.filter { it.pickerSelection == null }.forEach { world ->
                world.files.contribute(owner) {
                    world.opener.register(binding.mime, binding.bind(world.files), binding.priority, binding.chooserOnly)
                }
            }
        }
    }

    /** Replays one owner's world journals backwards on every live world. */
    private fun removeWorlds(owner: String, worlds: List<AppWorld>) {
        worlds.forEach { world ->
            try {
                world.files.removeContribution(owner)
            } catch (failure: Throwable) {
                failure.rethrowFatal(cancellation = false)
                recordFailure(owner, "world cleanup", failure)
            }
        }
    }

    /** Private services receive the exact live snapshot in their non-exported intent. */
    internal fun loadForServices(number: Long, ids: List<String>, digests: List<String>) {
        require(ids.size == digests.size) { "Invalid service package snapshot" }
        val descriptors = ids.mapIndexed { index, id ->
            descriptor(packageStore.packageFile(id, digests[index]), digests[index]).also {
                require(it.id == id) { "Service package owner does not match $id" }
            }
        }
        val generation = AddonGenerationResolver().resolve(descriptors, number)
        require(generation.unavailable.isEmpty()) { "Service generation is unavailable" }
        val nativeDirs = generation.active.associate { it.id to NativeArtifactResolver(context).prepareApp(it) }
        val train = AddonLoaderFactory.create(context, generation, File(context.codeCacheDir, "addons"), nativeDirs)
        current = RuntimeGeneration(generation, AddonRegistry(context), train, linkedMapOf())
    }

    internal fun loader(addonId: String): ClassLoader {
        check(addonId in current.generation.byId) { "Addon $addonId is unavailable" }
        return requireNotNull(current.train).loader(addonId)
    }

    @Suppress("DEPRECATION")
    fun updateConfiguration(configuration: Configuration) {
        context.updateConfiguration(configuration)
        for (module in current.modules.values) {
            module.resources.updateConfiguration(configuration, context.resources.displayMetrics)
        }
    }

    suspend fun stopForRestart() = withContext(NonCancellable) {
        mutation.withLock {
            for (module in current.modules.values.toList().asReversed()) {
                try { stopModule(module) } catch (failure: Throwable) {
                    failure.rethrowFatal(cancellation = false)
                    recordFailure(module.descriptor.id, "restart cleanup", failure)
                }
            }
            try { AddonServices.stopAll(context) } catch (failure: Throwable) {
                failure.rethrowFatal(cancellation = false)
                recordFailure("host", "service shutdown", failure)
            }
            // Native-host shutdown must be acknowledged before replacing the main process.
            stopPrivateAddonProcess(context)
        }
    }

    private fun notificationsFor(addonId: String): Notifications = object : Notifications {
        override fun createChannel(localId: String, name: CharSequence, importance: Int) = broker.createChannel(addonId, localId, name, importance)
        override fun deleteChannel(localId: String) = broker.deleteChannel(addonId, localId)
        override fun notify(localTag: String?, localId: Int, notification: android.app.Notification) = broker.notify(addonId, localTag, localId, notification)
        override fun cancel(localTag: String?, localId: Int) = broker.cancel(addonId, localTag, localId)
        override fun cancelAll() = broker.cancelAll(addonId)
    }

    private fun serviceIntent(generation: RuntimeGeneration, addonId: String, type: Class<out AddonService>): Intent {
        check(current === generation && addonId in generation.generation.byId) { "Addon generation is not active" }
        require(type.name in generation.generation.byId.getValue(addonId).metadata.services) { "Undeclared addon service ${type.name}" }
        val body = type.getDeclaredConstructor().newInstance()
        return Intent().setClassName(context.packageName, AddonServices.stubFor(body.capability, body.privateProcess))
            .putExtra(PLUGIN_EXTRA_ID, addonId).putExtra(PLUGIN_EXTRA_CLASS, type.name)
            .putExtra(PLUGIN_EXTRA_GENERATION, generation.generation.generation)
            .withAddonSnapshot(generation.generation, body.privateProcess)
    }

    private fun startService(generation: RuntimeGeneration, addonId: String, serviceClass: Class<out AddonService>): Result<Unit> = runCatching {
        check(current === generation && addonId in generation.generation.byId) { "Addon generation is not active" }
        require(serviceClass.name in generation.generation.byId.getValue(addonId).metadata.services) { "Undeclared addon service ${serviceClass.name}" }
        val body = AddonServices.find(addonId, serviceClass.name) ?: serviceClass.getDeclaredConstructor().newInstance().also {
            AddonServices.claim(addonId, serviceClass.name, it).getOrThrow()
        }
        val component = AddonServices.stubFor(body.capability, body.privateProcess)
        context.startService(Intent().setClassName(context.packageName, component)
            .putExtra(PLUGIN_EXTRA_ID, addonId).putExtra(PLUGIN_EXTRA_CLASS, serviceClass.name)
            .putExtra(PLUGIN_EXTRA_GENERATION, generation.generation.generation)
            .withAddonSnapshot(generation.generation, body.privateProcess)) ?: error("Service did not start")
        Unit
    }

    private fun stopService(addonId: String, serviceClass: Class<out AddonService>): Result<Unit> = runCatching {
        val body = AddonServices.find(addonId, serviceClass.name) ?: return@runCatching
        context.stopService(Intent().setClassName(context.packageName, AddonServices.stubFor(body.capability, body.privateProcess)))
        if (body.privateProcess) AddonServices.release(addonId, serviceClass.name)
        Unit
    }

    private fun startActivity(generation: RuntimeGeneration, addonId: String, target: Context,
        activityClass: Class<*>, configure: (Intent) -> Unit): Result<Unit> = runCatching {
        check(current === generation && addonId in generation.generation.byId) { "Addon generation is not active" }
        val mode = generation.generation.byId.getValue(addonId).launchModeOf(activityClass.name)
        val intent = Intent().setClassName(addonId, activityClass.name).forAddon(addonId, context.packageName, mode)
            .putExtra(PLUGIN_EXTRA_GENERATION, generation.generation.generation)
        configure(intent)
        target.startActivity(intent)
    }

    private fun installComponentResolver(train: AddonLoaderTrain, generation: AddonGeneration) {
        AddonActivityContext.wrap = { base, activityClass ->
            generation.active.firstOrNull { train.loader(it.id) === activityClass.classLoader }?.let {
                AddonResourceFactory.activityContext(base, it, train.loader(it.id))
            }
        }
        installAddonInstrumentation(object : AddonComponentResolver {
            override val generation: Long get() = current.generation.generation
            override fun failed(addonId: String, stage: String, failure: Throwable) = recordFailure(addonId, stage, failure)
            override fun loader(addonId: String): ClassLoader? = if (addonId in current.generation.byId) train.loader(addonId) else null
            override fun context(addonId: String): Context? = context
            override fun activityContext(addonId: String, base: Context, loader: ClassLoader?): Context? {
                val descriptor = current.generation.byId[addonId] ?: return null
                return AddonResourceFactory.activityContext(base, descriptor, loader ?: train.loader(addonId))
            }
            override fun service(addonId: String, className: String): AddonService? = runCatching {
                loader(addonId)?.loadClass(className)?.getDeclaredConstructor()?.newInstance() as? AddonService
            }.onFailure { recordFailure(addonId, "service", it) }.getOrNull()
            override fun launchMode(addonId: String, className: String): String = current.generation.byId[addonId]?.launchModeOf(className) ?: "standard"
            override fun componentAttributes(addonId: String, className: String): ComponentAttributes? = current.generation.byId[addonId]?.attributesOf(className)
        })
    }
}

/**
 * Extracts a addon's `assets/lib/<abi>/` payload once per version. The addon
 * gets the directory and reaches every library under it directly.
 */
class NativeArtifactResolver(private val context: Context) {
    fun processAbi(): String {
        val candidates = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        return candidates.firstOrNull() ?: error("No ABI matches the current process")
    }

    fun prepareApp(descriptor: AddonDescriptor): File? {
        val abi = processAbi()
        val prefix = "assets/lib/$abi/"
        val root = File(context.filesDir, "addons/native/${descriptor.id}/${descriptor.sha256}/$abi")
        ZipFile(descriptor.apkPath).use { zip ->
            val entries = zip.entries().asSequence()
                .filter { it.name.startsWith(prefix) && !it.isDirectory }
                .toList()
            if (entries.isEmpty()) return null
            for (entry in entries) {
                val relative = entry.name.removePrefix(prefix)
                val target = File(root, relative)
                if (!target.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
                    error("Addon native entry escapes its directory: ${entry.name}")
                }
                if (target.exists()) continue
                require(target.parentFile?.mkdirs() == true || target.parentFile!!.isDirectory)
                val temporary = File.createTempFile("native-", ".tmp", target.parentFile)
                try {
                    zip.getInputStream(entry).use { input -> FileOutputStream(temporary).use(input::copyTo) }
                    require(temporary.renameTo(target)) { "Cannot publish native artifact ${target.name}" }
                } finally { temporary.delete() }
                require(target.setReadable(true, true))
                val executable = !relative.substringAfterLast('.').equals("so", ignoreCase = true)
                if (executable) require(target.setExecutable(true, true))
            }
        }
        return root
    }
}
