package io.furryr.file.addon

import android.content.Context
import android.content.Intent
import android.content.res.AssetManager
import android.content.res.Resources
import android.net.Uri
import android.provider.OpenableColumns
import io.furryr.file.addon.api.AppWorld
import io.furryr.file.addon.api.AddonApis
import io.furryr.file.addon.api.AddonApiScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** One addon payload. Public no-arg class named by Manifest `io.furryr.file.addon.entry`. */
interface Addon {
    fun register(app: AddonContext)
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
    private val startActivityFn: (Context, Class<*>, (Intent) -> Unit) -> Result<Unit>,
) {
    fun world(create: (AppWorld) -> Unit) {
        registry.worlds += create
    }

    /** Higher priorities appear first; equal priorities retain registration order. */
    fun category(id: String, label: () -> String, icon: android.graphics.Bitmap? = null, priority: Int = 0) {
        registry.categories.putIfAbsent(id, SettingsCategory(id, label, icon, priority))
    }

    fun drawerSection(id: String, label: () -> String, order: Int = 0) {
        registry.drawerSections.putIfAbsent(id, DrawerSectionContribution(id, label, order))
    }

    fun config(
        categoryId: String,
        field: ConfigField,
        onChange: (suspend (AddonContext, String?) -> Unit)? = null,
    ) {
        registry.addConfig(this, categoryId, field, onChange)
    }

    fun actions(slot: String, action: Action) {
        registry.actions += slot to action
    }

    /** An action row inside a settings category (or a host settings section). */
    fun settingsAction(categoryId: String, action: Action, priority: Int = 0) {
        registry.addSettingsAction(categoryId, action, priority)
    }

    fun search(provider: io.furryr.file.addon.api.SearchProvider) {
        registry.searchProviders += provider
    }

    fun runtime(work: io.furryr.file.addon.api.RuntimeWork) {
        registry.runtimeWork += work
    }

    fun backup(backup: Backup) {
        registry.backups += addonId to RegisteredBackup(this, backup)
    }

    fun configValue(key: String): String? = registry.configValue(addonId, key)

    suspend fun setConfigValue(key: String, value: String?): Result<Unit> =
        registry.setConfigValue(addonId, key, value)

    fun text(key: String, vararg args: Any): String {
        val id = resources.getIdentifier(key, "string", addonId)
        if (id != 0) return resources.getString(id, *args)
        return registry.text(key, *args)
    }

    fun <T : Any> export(type: Class<T>, impl: T) = registry.apis.put(apiScope, type, impl)

    fun <T : Any> api(type: Class<T>): T? = registry.apis.get(apiScope, type)

    fun <T : Any> require(type: Class<T>): T =
        api(type) ?: error("Required addon API ${type.name} is not exported")

    fun nativeDir(): File? = nativeDir

    fun startService(serviceClass: Class<out AddonService>): Result<Unit> =
        startServiceFn(serviceClass)

    fun stopService(serviceClass: Class<out AddonService>): Result<Unit> =
        stopServiceFn(serviceClass)

    fun startActivity(context: Context, activityClass: Class<*>): Result<Unit> =
        startActivityFn(context, activityClass) { }

    fun startActivity(
        context: Context,
        activityClass: Class<*>,
        configure: (Intent) -> Unit,
    ): Result<Unit> = startActivityFn(context, activityClass, configure)
}

/**
 * The process-wide registration store. Plain lists and maps, no per-entry
 * owner wrappers and no rollback: an addon that throws during activation stops
 * the activation instead of leaving a half-registered host.
 */
class AddonRegistry(private val context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val configMutex = Mutex()
    internal val apis = AddonApis()
    internal val worlds = mutableListOf<(AppWorld) -> Unit>()
    internal val categories = LinkedHashMap<String, SettingsCategory>()
    internal val drawerSections = LinkedHashMap<String, DrawerSectionContribution>()
    private val settingsItems = mutableListOf<SettingsItem>()
    internal val actions = mutableListOf<Pair<String, Action>>()
    internal val backups = mutableListOf<Pair<String, RegisteredBackup>>()
    internal val searchProviders = mutableListOf<io.furryr.file.addon.api.SearchProvider>()
    internal val runtimeWork = mutableListOf<io.furryr.file.addon.api.RuntimeWork>()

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

    internal fun addSettingsAction(categoryId: String, action: Action, priority: Int) {
        settingsItems += ActionItem(categoryId, action, priority)
    }

    private fun configItem(addonId: String, key: String): ConfigItem? =
        settingsItems.firstOrNull {
            it is ConfigItem && it.app.addonId == addonId && it.field.key == key
        } as ConfigItem?

    internal fun addConfig(
        app: AddonContext,
        categoryId: String,
        field: ConfigField,
        onChange: (suspend (AddonContext, String?) -> Unit)?,
    ) {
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

    fun categories(): List<SettingsCategory> = categories.values.sortedByDescending { it.priority }

    fun drawerSections(): List<DrawerSectionContribution> =
        drawerSections.values.sortedBy { it.order }

    /** Config and action rows share one stable, descending priority order. */
    fun settingsEntries(categoryId: String): List<SettingsEntry> = settingsItems.asSequence()
        .filter { it.categoryId == categoryId }
        .sortedByDescending { it.priority }
        .map { item ->
            when (item) {
                is ConfigItem -> ConfigEntry(item.app.addonId, item.categoryId, item.field, valueOf(item))
                is ActionItem -> SettingsActionEntry(item.action)
            }
        }.toList()

    fun actions(slot: String): List<Action> =
        actions.filter { it.first == slot }.map { it.second }

    fun searchProviders(): List<io.furryr.file.addon.api.SearchProvider> = searchProviders.toList()

    fun runtimeWork(): List<io.furryr.file.addon.api.RuntimeWork> = runtimeWork.toList()

    fun backups(): List<Pair<String, RegisteredBackup>> = backups.toList()

    fun worlds(): List<(AppWorld) -> Unit> = worlds.toList()

    /** Host exports are visible to addons; the host has no API lookup surface. */
    fun <T : Any> export(type: Class<T>, impl: T) = apis.put(null, type, impl)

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
    val node: io.furryr.file.core.VNode? = null,
    val folder: io.furryr.file.core.VFolder? = null,
)

data class ActionState(val visible: Boolean = true, val enabled: Boolean = true, val checked: Boolean? = null)

interface Action {
    val id: String
    val label: String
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
