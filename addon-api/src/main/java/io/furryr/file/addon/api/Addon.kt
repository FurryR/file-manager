package io.furryr.file.addon

import android.content.Context
import android.content.Intent
import android.content.res.AssetManager
import android.content.res.Resources
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.OpenableColumns
import io.furryr.file.addon.api.AddonDatabase
import io.furryr.file.addon.api.AppWorld
import io.furryr.file.addon.api.AddonApis
import io.furryr.file.addon.api.AddonApiScope
import io.furryr.file.addon.api.FactoryBinding
import io.furryr.file.addon.api.FolderFactory
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconOverlayBinding
import io.furryr.file.addon.api.FileIconRegistry
import io.furryr.file.addon.api.FilePreviewBinding
import io.furryr.file.addon.api.RendererBase
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.addon.api.TerminalApi
import io.furryr.file.core.ContentTypes
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** One addon payload. Public no-arg class named by Manifest `io.furryr.file.addon.entry`. */
interface Addon {
    /** Append-only plan; evaluated before registration and before opening stores. */
    val migrations: List<DataMigration> get() = emptyList()

    fun register(app: AddonContext)
}

/** Runtime resources are started only after registration and stopped in reverse order. */
interface AddonLifecycle {
    suspend fun start()
    suspend fun stop()
}

/** The per-addon registration context under its short historical name. */
typealias App = AddonContext

/**
 * One addon's registration context.
 *
 * The runtime creates one instance per addon, so `text`, `nativeDir`, assets,
 * notifications and config ownership always resolve to that addon without an
 * owner tag on every stored value.
 */
class AddonContext(
    val context: Context,
    val scope: CoroutineScope,
    val addonId: String,
    val assets: AssetManager,
    val resources: Resources,
    private val nativeDir: File?,
    val notifications: Notifications,
    private val registry: AddonRegistry,
    private val apiScope: AddonApiScope,
    private val startServiceFn: (Class<out AddonService>) -> Result<Unit>,
    private val stopServiceFn: (Class<out AddonService>) -> Result<Unit>,
    private val serviceIntentFn: (Class<out AddonService>) -> Intent,
    private val startActivityFn: (Context, Class<*>, (Intent) -> Unit) -> Result<Unit>,
) {
    private val databaseLock = Any()
    private var databaseHelper: AddonDatabase? = null

    fun world(create: (AppWorld) -> Unit) = registry.declare { worlds += create }

    fun factory(binding: FactoryBinding) = registry.declare { factoryBindings += binding }

    /** Contribute or override one file/folder icon in the shared registry. */
    fun fileIcon(binding: FileIconBinding) = registry.declare {
        val directory = binding.directory ||
            ContentTypes.normalizeMime(binding.mime) == FileIconRegistry.DIRECTORY_MIME
        if (directory) {
            require(
                binding.mime == null ||
                    ContentTypes.normalizeMime(binding.mime) == FileIconRegistry.DIRECTORY_MIME,
            ) { "Directory icon binding must use the directory MIME type" }
        } else {
            require(ContentTypes.normalizeMime(binding.mime) != null) {
                "File icon binding requires a valid MIME type"
            }
        }
        fileIconBindings += binding
    }

    /** Contribute an async preview provider for one MIME type. */
    fun filePreview(binding: FilePreviewBinding) = registry.declare {
        require(ContentTypes.normalizeMime(binding.mime) != null) {
            "Preview binding requires a valid MIME type"
        }
        filePreviewBindings += binding
    }

    /** Contribute an async corner badge for file and folder row icons. */
    fun fileIconOverlay(binding: FileIconOverlayBinding) = registry.declare {
        fileIconOverlayBindings += binding
    }

    fun folder(factory: FolderFactory) = registry.declare {
        check(localFolderFactory == null) { "Duplicate folder factory" }
        localFolderFactory = factory
    }

    /** Shared SDK contracts need no dependency API export and remain generation-owned. */
    fun <T : Any> binding(type: Class<T>, value: T) = registry.addBinding(type, value)

    fun terminal(api: TerminalApi) = binding(TerminalApi::class.java, api)


    fun lifecycle(start: suspend () -> Unit, stop: suspend () -> Unit) = registry.declare {
        managedLifecycles += object : AddonLifecycle {
            override suspend fun start() = start.invoke()
            override suspend fun stop() = stop.invoke()
        }
    }

    fun onClose(stop: suspend () -> Unit) = lifecycle(start = {}, stop = stop)

    /** Higher priorities appear first; equal priorities retain registration order. */
    fun category(id: String, label: () -> String, icon: android.graphics.Bitmap? = null, priority: Int = 0) {
        registry.declare { categories.putIfAbsent(id, SettingsCategory(id, label, icon, priority)) }
    }

    fun drawerSection(id: String, label: () -> String, order: Int = 0) {
        registry.declare { drawerSections.putIfAbsent(id, DrawerSectionContribution(id, label, order)) }
    }

    fun config(
        categoryId: String,
        field: ConfigField,
        onChange: (suspend (AddonContext, String?) -> Unit)? = null,
    ) {
        registry.addConfig(this, categoryId, field, onChange)
    }

    fun actions(slot: String, action: Action) = registry.declare { actions += slot to action }

    /** File menu actions get the selection as it was when the menu opened. */
    fun fileMenu(action: Action) = actions(ActionSlots.FILE_MENU, action)

    /** An action row inside a settings category (or a host settings section). */
    fun settingsAction(categoryId: String, action: Action, priority: Int = 0) {
        registry.addSettingsAction(categoryId, action, priority)
    }

    fun search(provider: io.furryr.file.addon.api.SearchProvider) = registry.declare {
        searchProviders += provider
    }

    fun runtime(work: io.furryr.file.addon.api.RuntimeWork) = registry.addRuntime(work)

    fun backup(backup: Backup) = registry.declare {
        backups += addonId to RegisteredBackup(this@AddonContext, backup)
    }

    /**
     * Extra files this addon removes together with its database and declared
     * config. The host deletes `databases/addons/<id>.db` itself.
     */
    fun clearData(block: suspend (AddonContext) -> Unit) =
        registry.registerDataOwner(addonId, this to block)

    /**
     * The addon's one database. The first call fixes the schema version; the
     * file belongs to this addon alone and a data reset removes it.
     */
    fun database(
        version: Int,
        onCreate: (SQLiteDatabase) -> Unit,
        onUpgrade: (SQLiteDatabase, Int, Int) -> Unit = { _, _, _ -> },
    ): SQLiteDatabase = synchronized(databaseLock) {
        (databaseHelper ?: AddonDatabase(context, addonId, version, onCreate, onUpgrade)
            .also { databaseHelper = it }).writableDatabase
    }

    fun configValue(key: String): String? = registry.configValue(addonId, key)

    suspend fun setConfigValue(key: String, value: String?): Result<Unit> =
        registry.setConfigValue(addonId, key, value)

    fun text(key: String, vararg args: Any): String {
        // The module's resource table is closed when it leaves the generation.
        // A callback that outlives the module still has to return text instead
        // of throwing "AssetManager has been destroyed" mid-composition.
        val resolved = runCatching {
            val id = resources.getIdentifier(key, "string", addonId)
            if (id != 0) resources.getString(id, *args) else null
        }.getOrNull()
        return resolved ?: registry.text(key, *args)
    }

    fun <T : Any> export(type: Class<T>, impl: T) = registry.declare { apis.put(apiScope, type, impl) }

    fun <T : Any> api(type: Class<T>): T? = registry.apis.get(apiScope, type)

    fun <T : Any> require(type: Class<T>): T =
        api(type) ?: error("Required addon API ${type.name} is not exported")

    fun nativeDir(): File? = nativeDir

    fun startService(serviceClass: Class<out AddonService>): Result<Unit> =
        startServiceFn(serviceClass)

    fun stopService(serviceClass: Class<out AddonService>): Result<Unit> =
        stopServiceFn(serviceClass)

    /** Returns the runtime-selected service stub intent for this addon generation. */
    fun serviceIntent(serviceClass: Class<out AddonService>): Intent = serviceIntentFn(serviceClass)

    fun startActivity(context: Context, activityClass: Class<*>): Result<Unit> =
        startActivityFn(context, activityClass) { }

    fun startActivity(
        context: Context,
        activityClass: Class<*>,
        configure: (Intent) -> Unit,
    ): Result<Unit> = startActivityFn(context, activityClass, configure)
}

/**
 * A root publishes immutable membership snapshots of committed, frozen addon modules.
 * Forks are private staging areas: only their own declarations and parent exports
 * are visible until commit succeeds. Replacing/removing an owner immediately removes
 * its exports from parent lookup; snapshots already returned to callers stay valid.
 */
class AddonRegistry private constructor(
    private val context: Context,
    private val parent: AddonRegistry?,
    private val owner: String?,
    private val failure: ((owner: String, stage: String, error: Throwable) -> Unit)?,
) {
    constructor(
        context: Context,
        failure: (owner: String, stage: String, error: Throwable) -> Unit = { owner, stage, error ->
            android.util.Log.e("AddonRegistry", "Addon $owner failed during $stage", error)
        },
    ) : this(context, null, null, failure)

    private val lock: Any = parent?.lock ?: Any()
    private val prefs: android.content.SharedPreferences = parent?.prefs ?: context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val configMutex: Mutex = parent?.configMutex ?: Mutex()
    @Volatile private var modules: List<AddonRegistry> = emptyList()
    private var frozen = false
    internal val apis: AddonApis = AddonApis { type ->
        parent?.findExport(type, owner) ?: if (parent == null) findChildExport(type) else null
    }
    internal val worlds = mutableListOf<(AppWorld) -> Unit>()
    internal val categories = LinkedHashMap<String, SettingsCategory>()
    internal val drawerSections = LinkedHashMap<String, DrawerSectionContribution>()
    private val settingsItems = mutableListOf<SettingsItem>()
    internal val actions = mutableListOf<Pair<String, Action>>()
    internal val backups = mutableListOf<Pair<String, RegisteredBackup>>()
    internal val dataOwners = LinkedHashMap<String, Pair<AddonContext, suspend (AddonContext) -> Unit>>()
    internal val searchProviders = mutableListOf<io.furryr.file.addon.api.SearchProvider>()
    internal val runtimeWork = mutableListOf<io.furryr.file.addon.api.RuntimeWork>()
    internal val factoryBindings = mutableListOf<FactoryBinding>()
    internal val fileIconBindings = mutableListOf<FileIconBinding>()
    internal val filePreviewBindings = mutableListOf<FilePreviewBinding>()
    internal val fileIconOverlayBindings = mutableListOf<FileIconOverlayBinding>()
    internal var localFolderFactory: FolderFactory? = null
    internal val managedLifecycles = mutableListOf<AddonLifecycle>()
    private val bindings = LinkedHashMap<Class<*>, Any>()

    internal fun addRuntime(work: io.furryr.file.addon.api.RuntimeWork) = declare {
        runtimeWork += GuardedRuntimeWork(work) { stage, error ->
            reportFailure(requireNotNull(owner), stage, error)
        }
    }

    private fun reportFailure(owner: String, stage: String, error: Throwable) {
        if (parent != null) parent.reportFailure(owner, stage, error)
        else requireNotNull(failure).invoke(owner, stage, error)
    }

    /** One stable wrapper is retained for listener identity and foreground service reads. */
    private class GuardedRuntimeWork(
        private val delegate: io.furryr.file.addon.api.RuntimeWork,
        private val report: (stage: String, error: Throwable) -> Unit,
    ) : io.furryr.file.addon.api.RuntimeWork {
        override val count: Int get() = guarded("runtime.count", 0) { delegate.count }

        override fun summary(count: Int): String = guarded("runtime.summary", "") { delegate.summary(count) }

        override fun stop() = guarded("runtime.stop", Unit) { delegate.stop() }

        override fun addChangeListener(listener: () -> Unit) = guarded("runtime.addChangeListener", Unit) {
            delegate.addChangeListener(listener)
        }

        override fun removeChangeListener(listener: () -> Unit) = guarded("runtime.removeChangeListener", Unit) {
            delegate.removeChangeListener(listener)
        }

        private inline fun <T> guarded(stage: String, fallback: T, action: () -> T): T = try {
            action()
        } catch (error: Throwable) {
            var fatal: Throwable? = error
            while (fatal != null) {
                if (fatal is VirtualMachineError || fatal is ThreadDeath || fatal is CancellationException) throw fatal
                fatal = if (fatal is java.lang.reflect.InvocationTargetException || fatal is ExceptionInInitializerError) {
                    fatal.cause
                } else null
            }
            report(stage, error)
            fallback
        }
    }

    /** Forks do not copy contributions or exports, and cannot themselves be forked. */
    fun fork(owner: String): AddonRegistry {
        check(parent == null) { "Only a root registry can fork" }
        require(owner.isNotBlank()) { "An addon owner is required" }
        return AddonRegistry(context, this, owner, null)
    }

    /** Validate the entire candidate before publishing; failure changes neither registry. */
    fun commit(owner: String, child: AddonRegistry) = synchronized(lock) {
        check(parent == null) { "Only a root registry can commit" }
        require(child.parent === this && child.owner == owner) { "Foreign addon registry $owner" }
        check(!child.frozen) { "Addon registry $owner is already committed" }
        val candidate = modules.toMutableList()
        val index = candidate.indexOfFirst { it.owner == owner }
        if (index < 0) candidate += child else candidate[index] = child
        validate(candidate)
        child.frozen = true
        modules = candidate
    }

    fun remove(owner: String) = synchronized(lock) {
        check(parent == null) { "Only a root registry can remove" }
        modules = modules.filterNot { it.owner == owner }
    }

    /** Lifecycle declarations remain available even after registration or commit fails. */
    fun lifecycles(): List<AddonLifecycle> = synchronized(lock) { managedLifecycles.toList() }

    internal fun declare(block: AddonRegistry.() -> Unit) = synchronized(lock) {
        check(parent != null && !frozen) { "Declarations require an uncommitted addon registry" }
        block()
    }

    internal fun <T : Any> addBinding(type: Class<T>, value: T) = declare {
        require(type.isInstance(value)) { "Invalid binding ${type.name}" }
        check(!bindings.containsKey(type)) { "Duplicate shared binding ${type.name}" }
        bindings[type] = value
    }

    fun <T : Any> binding(type: Class<T>): T? {
        val value = if (parent == null) {
            modules.firstNotNullOfOrNull { it.bindings[type] }
        } else bindings[type]
        return value?.let(type::cast)
    }

    val folderFactory: FolderFactory?
        get() = if (parent == null) modules.firstNotNullOfOrNull { it.localFolderFactory }
        else localFolderFactory

    fun ownedWorlds(): List<Pair<String, (AppWorld) -> Unit>> = contributions()
        .flatMap { module -> module.worlds.map { requireNotNull(module.owner) to it } }

    fun factories(): List<Pair<String, FactoryBinding>> = contributions()
        .flatMap { module -> module.factoryBindings.map { requireNotNull(module.owner) to it } }

    fun fileIcons(): List<Pair<String, FileIconBinding>> = contributions()
        .flatMap { module -> module.fileIconBindings.map { requireNotNull(module.owner) to it } }

    fun filePreviews(): List<Pair<String, FilePreviewBinding>> = contributions()
        .flatMap { module -> module.filePreviewBindings.map { requireNotNull(module.owner) to it } }

    fun fileIconOverlays(): List<Pair<String, FileIconOverlayBinding>> = contributions()
        .flatMap { module -> module.fileIconOverlayBindings.map { requireNotNull(module.owner) to it } }

    private fun contributions(): List<AddonRegistry> = if (parent == null) modules else listOf(this)

    private fun findChildExport(type: Class<*>): AddonApis.Export? =
        modules.firstNotNullOfOrNull { it.apis.local(type) }

    private fun findExport(type: Class<*>, excludingOwner: String?): AddonApis.Export? =
        apis.local(type) ?: modules.firstNotNullOfOrNull {
            if (it.owner == excludingOwner) null else it.apis.local(type)
        }

    private fun validate(candidate: List<AddonRegistry>) {
        val exports = apis.types().mapTo(HashSet()) { it.name }
        val slots = HashSet<String>()
        val configs = HashSet<String>()
        val actionIds = HashSet<Pair<String, String>>()
        val settingsActionIds = HashSet<Pair<String, String>>()
        val backupIds = HashSet<String>()
        var hasFolder = false
        for (module in candidate) {
            for (type in module.apis.types()) {
                check(exports.add(type.name)) { "Duplicate API export ${type.name}" }
            }
            for (type in module.bindings.keys) {
                check(slots.add(type.name)) { "Duplicate shared binding ${type.name}" }
            }
            if (module.localFolderFactory != null) {
                check(!hasFolder) { "Duplicate folder factory" }
                hasFolder = true
            }
            for (item in module.settingsItems) {
                when (item) {
                    is ConfigItem -> {
                        require(item.app.addonId == module.owner) { "Foreign config owner ${item.app.addonId}" }
                        check(configs.add(item.field.key)) { "Duplicate config key ${item.field.key}" }
                    }
                    is ActionItem -> check(settingsActionIds.add(item.categoryId to item.action.id)) {
                        "Duplicate settings action ${item.categoryId}.${item.action.id}"
                    }
                }
            }
            for ((slot, action) in module.actions) {
                check(actionIds.add(slot to action.id)) { "Duplicate action $slot.${action.id}" }
            }
            for ((id, _) in module.backups) {
                require(id == module.owner) { "Foreign backup owner $id" }
                check(backupIds.add(id)) { "Duplicate backup $id" }
            }
        }
    }

    private sealed interface SettingsItem {
        val categoryId: String
        val priority: Int
    }

    private class ConfigItem(
        val app: AddonContext,
        override val categoryId: String,
        val field: ConfigField,
        val onChange: (suspend (AddonContext, String?) -> Unit)?,
    ) : SettingsItem {
        override val priority: Int get() = this.field.priority
    }

    private class ActionItem(
        override val categoryId: String,
        val action: Action,
        override val priority: Int,
    ) : SettingsItem

    internal fun addSettingsAction(categoryId: String, action: Action, priority: Int) = declare {
        settingsItems += ActionItem(categoryId, action, priority)
    }

    private fun configItem(addonId: String, key: String): ConfigItem? = contributions().asSequence()
        .flatMap { it.settingsItems.asSequence() }
        .filterIsInstance<ConfigItem>()
        .firstOrNull { it.app.addonId == addonId && it.field.key == key }

    internal fun addConfig(
        app: AddonContext,
        categoryId: String,
        field: ConfigField,
        onChange: (suspend (AddonContext, String?) -> Unit)?,
    ) = declare {
        require(configItem(app.addonId, field.key) == null) {
            "Duplicate config ${app.addonId}.${field.key}"
        }
        require(settingsItems.none { it is ConfigItem && it.field.key == field.key }) {
            "Config key ${field.key} is already declared by another addon"
        }
        require(field.type != ConfigType.FILE || field.fileStorage != null) {
            "FILE config ${field.key} must declare owned storage"
        }
        settingsItems += ConfigItem(app, categoryId, field, onChange)
    }

    /** Shared category and drawer IDs deliberately coalesce in registration order. */
    fun categories(): List<SettingsCategory> = contributions().asSequence()
        .flatMap { it.categories.values.asSequence() }.distinctBy { it.id }
        .sortedByDescending { it.priority }.toList()

    fun drawerSections(): List<DrawerSectionContribution> = contributions().asSequence()
        .flatMap { it.drawerSections.values.asSequence() }.distinctBy { it.id }
        .sortedBy { it.order }.toList()

    /** Config and action rows share one stable, descending priority order. */
    fun settingsEntries(categoryId: String): List<SettingsEntry> = contributions().asSequence()
        .flatMap { it.settingsItems.asSequence() }
        .filter { it.categoryId == categoryId }
        .sortedByDescending { it.priority }
        .map { item ->
            when (item) {
                is ConfigItem -> ConfigEntry(item.app.addonId, item.categoryId, item.field, valueOf(item))
                is ActionItem -> SettingsActionEntry(item.action)
            }
        }.toList()

    fun actions(slot: String): List<Action> =
        buildList {
            for (module in contributions()) {
                for ((registeredSlot, action) in module.actions) {
                    if (registeredSlot == slot) add(action)
                }
            }
        }.sortedBy { it.id }

    fun fileMenu(context: ActionContext): List<FileMenuItem> =
        actions(ActionSlots.FILE_MENU).mapNotNull { action ->
            val state = action.state(context)
            if (state.visible) FileMenuItem(action, state.enabled) else null
        }

    fun searchProviders(): List<io.furryr.file.addon.api.SearchProvider> =
        contributions().flatMap { it.searchProviders }

    fun runtimeWork(): List<io.furryr.file.addon.api.RuntimeWork> =
        contributions().flatMap { it.runtimeWork }

    fun backups(): List<Pair<String, RegisteredBackup>> = contributions().flatMap { it.backups }

    internal fun registerDataOwner(
        owner: String,
        entry: Pair<AddonContext, suspend (AddonContext) -> Unit>,
    ) = declare {
        require(entry.first.addonId == owner) { "Foreign data owner $owner" }
        dataOwners[owner] = entry
    }

    /** Runs the addon's own file cleanup after the host removed its database. */
    suspend fun clearData(owner: String) {
        val entry = contributions().firstNotNullOfOrNull { it.dataOwners[owner] } ?: return
        entry.second(entry.first)
    }

    /** Removes the config keys and owned files this addon declared. */
    suspend fun clearConfig(addonId: String) = configMutex.withLock {
        val editor = prefs.edit()
        for (module in contributions()) {
            for (item in module.settingsItems) {
                if (item !is ConfigItem || item.app.addonId != addonId) continue
                if (item.field.type == ConfigType.FILE) {
                    valueOf(item)?.let { path -> runCatching { File(path).delete() } }
                }
                editor.remove(item.field.key)
            }
        }
        editor.commit()
    }


    /** Host exports are installed on each new generation root before addon registration. */
    fun <T : Any> export(type: Class<T>, impl: T) = synchronized(lock) {
        check(parent == null) { "Host exports require a root registry" }
        check(modules.none { module -> module.apis.types().any { it.name == type.name } }) {
            "Duplicate API export ${type.name}"
        }
        apis.put(null, type, impl)
    }

    suspend fun confirmConfig(addonId: String, key: String): String? {
        val item = configItem(addonId, key)
            ?: error("Unknown config $addonId.$key")
        return item.field.confirm?.invoke(item.app)
    }

    fun configValue(addonId: String, key: String): String? {
        val item = configItem(addonId, key)
            ?: return null
        return valueOf(item)
    }

    suspend fun setConfigValue(addonId: String, key: String, value: String?): Result<Unit> =
        runCatching {
            configMutex.withLock {
                val item = configItem(addonId, key)
                    ?: error("Unknown config $addonId.$key")
                if (item.field.type == ConfigType.FILE) {
                    withContext(Dispatchers.IO) { setFileConfig(item, value) }
                } else {
                    val resolved = value ?: item.field.default
                    prefs.edit().apply {
                        if (resolved == null) {
                            remove(item.field.key)
                        } else {
                            when (item.field.type) {
                                ConfigType.TOGGLE -> putBoolean(item.field.key, resolved == "true")
                                ConfigType.INTEGER -> putInt(item.field.key, resolved.toIntOrNull() ?: 0)
                                else -> putString(item.field.key, resolved)
                            }
                        }
                    }.apply()
                    item.onChange?.invoke(item.app, resolved)
                }
            }
            Unit
        }.onFailure { if (it is CancellationException) throw it }

    private suspend fun setFileConfig(item: ConfigItem, value: String?) {
        val storage = requireNotNull(item.field.fileStorage)
        val directory = File(context.filesDir, storage.directory).canonicalFile
        require(directory.path.startsWith(context.filesDir.canonicalPath + File.separator)) {
            "FILE storage must be inside filesDir"
        }
        val uri = value?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        require(uri == null || uri.scheme == "content") { "Select a document to import" }
        val name = uri?.let {
            context.contentResolver.query(it, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: it.lastPathSegment?.substringAfterLast('/')
        }
        val previous = valueOf(item)
        val resolved = OwnedConfigFile(directory).update(
            previous = previous,
            displayName = name,
            openInput = uri?.let { source ->
                { context.contentResolver.openInputStream(source) ?: error("Cannot read $source") }
            },
            validate = storage.validate,
            persist = { path ->
                if (!prefs.edit().putString(item.field.key, path).commit()) {
                    check(prefs.edit().apply {
                        if (previous == null) remove(item.field.key) else putString(item.field.key, previous)
                    }.commit()) { "Cannot restore previous setting" }
                    error("Cannot save setting")
                }
            },
        )
        item.onChange?.invoke(item.app, resolved)
    }

    private fun valueOf(item: ConfigItem): String? =
        (prefs.all[item.field.key] ?: item.field.default)?.toString()

    /** Host string fallback for labels the addon does not ship. */
    fun text(key: String, vararg args: Any): String {
        val id = context.resources.getIdentifier(key, "string", context.packageName)
        return if (id != 0) context.resources.getString(id, *args) else key
    }
}

object ActionSlots {
    const val TOOLBAR = "shell.toolbar"
    const val OVERFLOW = "shell.overflow"
    const val FILE_MENU = "file.menu"
    const val DRAWER_TOOLS = "drawer.tools"
    const val TOOL_PANEL = "tool.panel"
}

data class SettingsCategory(
    val id: String,
    val label: () -> String,
    val icon: android.graphics.Bitmap? = null,
    val priority: Int = 0,
)

data class DrawerSectionContribution(
    val id: String,
    val label: () -> String,
    val order: Int = 0,
)

/** Declarative config control; values are canonical strings so the shell can export them. */
enum class ConfigType { TOGGLE, TEXT, SECRET, INTEGER, CHOICE, ACTION, FILE }

data class ConfigOption(val id: String, val label: () -> String)

/** A FILE field's directory relative to filesDir and its pre-save content validator. */
data class ConfigFileStorage(
    val directory: String,
    val validate: (File) -> Unit = {},
)

data class ConfigField(
    val key: String,
    val type: ConfigType,
    val label: () -> String,
    val summary: (() -> String)? = null,
    val default: String? = null,
    val options: List<ConfigOption> = emptyList(),
    val min: Long? = null,
    val max: Long? = null,
    /** Suffix for a numeric value, e.g. `ms`; the shell renders `200 ms`. */
    val unit: String? = null,
    /** `FILE` picker MIME filter, e.g. `font/ttf`. */
    val mimeTypes: List<String> = emptyList(),
    /**
     * Pre-change guard. Returns a message the host asks before saving, or null
     * to save immediately. The value is applied only after the user confirms.
     */
    val confirm: (suspend (AddonContext) -> String?)? = null,
    /** Required for FILE; selections are copied here before any value is persisted. */
    val fileStorage: ConfigFileStorage? = null,
    /** Higher priorities appear first, across both config and action rows. */
    val priority: Int = 0,
)

sealed interface SettingsEntry

data class ConfigEntry(
    val addonId: String,
    val categoryId: String,
    val field: ConfigField,
    val value: String?,
) : SettingsEntry

data class SettingsActionEntry(val action: Action) : SettingsEntry

data class ActionContext(
    val context: Context,
    val scope: CoroutineScope,
    val selection: List<VNode> = emptyList(),
    val folder: VFolder? = null,
    val renderer: RendererContext? = null,
    val refresh: () -> Unit = {},
)

data class FileMenuItem(val action: Action, val enabled: Boolean)

data class ActionState(val visible: Boolean = true, val enabled: Boolean = true, val checked: Boolean? = null)

interface Action {
    val id: String
    val label: String
    val menuIcon: androidx.compose.ui.graphics.vector.ImageVector? get() = null
    fun state(context: ActionContext): ActionState = ActionState()
    suspend fun invoke(context: ActionContext): Result<Unit>
}

interface DescribedAction {
    val label: String
    val icon: io.furryr.file.addon.api.PageIcon? get() = null
    val description: String? get() = null
}

/** Owner-namespaced notifications, bound to one addon by the runtime. */
interface Notifications {
    fun createChannel(localId: String, name: CharSequence, importance: Int)
    fun deleteChannel(localId: String)
    fun notify(localTag: String?, localId: Int, notification: android.app.Notification)
    fun cancel(localTag: String?, localId: Int)
    fun cancelAll()
}

data class BackupBlock(val addonId: String, val schemaVersion: Int, val payload: ByteArray) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = addonId.hashCode()
}

interface Backup {
    suspend fun export(app: AddonContext): BackupBlock
    suspend fun validate(block: BackupBlock): Result<Unit>
    suspend fun restore(app: AddonContext, block: BackupBlock): Result<Unit>
}

/** Host operations bound to their owner, without handing the shell its API scope. */
class RegisteredBackup internal constructor(
    private val app: AddonContext,
    private val backup: Backup,
) {
    suspend fun export(): BackupBlock = backup.export(app)
    suspend fun validate(block: BackupBlock): Result<Unit> = backup.validate(block)
    suspend fun restore(block: BackupBlock): Result<Unit> = backup.restore(app, block)
}
