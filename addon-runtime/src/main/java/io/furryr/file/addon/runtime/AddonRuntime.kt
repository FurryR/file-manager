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
import io.furryr.file.addon.api.AppWorld
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

class AddonRuntime(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val context = AddonRuntimeContext(context)
    private val resourceTables = mutableListOf<Resources>()
    private val packageStore = AddonPackageStore(this.context)
    private val catalogDb = AddonCatalogDatabase(this.context)
    private val broker = AddonNotificationBroker(this.context)
    private val builtinAddonIds = mutableSetOf<String>()

    /** The one registration store; addons write, the shell reads. */
    val registry = AddonRegistry(this.context)

    @Volatile
    private var activeGeneration: AddonGeneration? = null
    @Volatile
    private var loaderTrain: AddonLoaderTrain? = null

    fun importApk(source: File): AddonDescriptor = packageStore.importApk(source).also(catalogDb::record)

    /** Records the package identity, not the asset filename, of an embedded addon. */
    fun importBuiltinApk(source: File): AddonDescriptor = importApk(source).also {
        builtinAddonIds += it.id
    }

    fun builtinIds(): Set<String> = builtinAddonIds

    fun select(id: String, sha256: String) = catalogDb.setSelected(id, sha256)
    fun setEnabled(id: String, enabled: Boolean) = catalogDb.setEnabled(id, enabled)
    fun catalog(): List<AddonRow> = catalogDb.selected()

    /** Removes the package. Registrations stay until the process restarts. */
    fun uninstall(id: String) {
        require(id !in builtinAddonIds) { "Built-in addons can only be enabled or disabled" }
        catalogDb.remove(id)
        packageStore.remove(id)
    }

    fun generation(): AddonGeneration? = activeGeneration

    internal fun loader(addonId: String): ClassLoader = loaderTrain?.loader(addonId)
        ?: error("Addon runtime has not been activated")

    private data class LoadedGeneration(
        val generation: AddonGeneration,
        val train: AddonLoaderTrain,
        val nativeDirs: Map<String, File?>,
    )

    private fun loadGeneration(generationNumber: Long): LoadedGeneration {
        val rejected = mutableListOf<AddonUnavailable>()
        val descriptors = catalogDb.selected().filter { it.enabled }.mapNotNull { row ->
            try {
                AddonDescriptorParser.parse(row.apkPath, row.sha256)
            } catch (e: AddonDescriptorException) {
                val reason = e.message ?: "Addon APK verification failed"
                rejected += AddonUnavailable(row.id, reason)
                catalogDb.markState(row.id, "rejected", reason, generationNumber)
                Log.w("AddonRuntime", "Rejected addon ${row.id}: $reason", e)
                null
            }
        }
        val resolved = AddonGenerationResolver().resolve(descriptors, generationNumber)
        val generation = resolved.copy(unavailable = rejected + resolved.unavailable)
        val optimizedDir = File(context.codeCacheDir, "addons/$generationNumber")
        val nativeDirs = generation.active.associate { descriptor ->
            descriptor.id to NativeArtifactResolver(context).prepareApp(descriptor)
        }
        val train = AddonLoaderFactory.create(context, generation, optimizedDir, nativeDirs)
        return LoadedGeneration(generation, train, nativeDirs)
    }

    /** Services need code and native payloads, not shell registrations or host exports. */
    internal fun loadForServices(generationNumber: Long) {
        val loaded = loadGeneration(generationNumber)
        loaderTrain = loaded.train
        activeGeneration = loaded.generation
    }

    fun activate(generationNumber: Long): AddonGeneration {
        val (generation, train, nativeDirs) = loadGeneration(generationNumber)
        for (descriptor in generation.active) {
            val entryClass = descriptor.metadata.entryClass ?: continue
            val entry = train.loader(descriptor.id).loadClass(entryClass)
                .getDeclaredConstructor().newInstance() as Addon
            val assets = AddonResourceFactory.assets(context, descriptor)
            val app = AddonContext(
                context = context,
                scope = scope,
                addonId = descriptor.id,
                assets = assets,
                resources = AddonResourceFactory.resources(this.context, assets).also(resourceTables::add),
                nativeDir = nativeDirs[descriptor.id],
                notifications = notificationsFor(descriptor.id),
                registry = registry,
                apiScope = generation.apiScope(descriptor.id),
                startServiceFn = { startService(descriptor.id, it) },
                stopServiceFn = { stopService(descriptor.id, it) },
                startActivityFn = { ctx, cls, configure ->
                    startActivity(descriptor.id, ctx, cls, configure)
                },
            )
            entry.register(app)
            catalogDb.markState(descriptor.id, "active", null, generation.generation)
        }

        loaderTrain = train
        activeGeneration = generation
        installComponentResolver(train, generation)
        return generation
    }

    /** Keep resources retained by addon services and string helpers in sync without re-registering addons. */
    @Suppress("DEPRECATION")
    fun updateConfiguration(configuration: Configuration) {
        if (context.resources.configuration == configuration) return
        context.updateConfiguration(configuration)
        for (resources in resourceTables) {
            resources.updateConfiguration(configuration, context.resources.displayMetrics)
        }
    }

    /** Injects the world the shell built into every active addon. */
    fun registerWorlds(world: AppWorld) {
        registry.worlds().forEach { it(world) }
    }

    private fun notificationsFor(addonId: String): Notifications = object : Notifications {
        override fun createChannel(localId: String, name: CharSequence, importance: Int) =
            broker.createChannel(addonId, localId, name, importance)

        override fun deleteChannel(localId: String) = broker.deleteChannel(addonId, localId)

        override fun notify(localTag: String?, localId: Int, notification: android.app.Notification) =
            broker.notify(addonId, localTag, localId, notification)

        override fun cancel(localTag: String?, localId: Int) =
            broker.cancel(addonId, localTag, localId)

        override fun cancelAll() = broker.cancelAll(addonId)
    }

    private fun startService(addonId: String, serviceClass: Class<out AddonService>): Result<Unit> =
        runCatching {
            val body = AddonServices.find(addonId, serviceClass.name)
                ?: createService(serviceClass).also { created ->
                    AddonServices.claim(addonId, serviceClass.name, created).getOrThrow()
                }
            val component = AddonServices.stubFor(body.capability, body.privateProcess)
            context.startService(
                Intent().setClassName(context.packageName, component)
                    .putExtra(PLUGIN_EXTRA_ID, addonId)
                    .putExtra(PLUGIN_EXTRA_CLASS, serviceClass.name),
            ) ?: error("Service did not start")
        }

    private fun stopService(addonId: String, serviceClass: Class<out AddonService>): Result<Unit> =
        runCatching {
            val body = AddonServices.find(addonId, serviceClass.name) ?: return@runCatching
            context.stopService(
                Intent().setClassName(
                    context.packageName,
                    AddonServices.stubFor(body.capability, body.privateProcess),
                ),
            )
            Unit
        }

    private fun startActivity(
        addonId: String,
        target: Context,
        activityClass: Class<*>,
        configure: (Intent) -> Unit,
    ): Result<Unit> = runCatching {
        val mode = AddonComponentResolverHolder.resolver
            ?.launchMode(addonId, activityClass.name) ?: "standard"
        val intent = Intent().setClassName(addonId, activityClass.name)
            .forAddon(addonId, context.packageName, mode)
        configure(intent)
        target.startActivity(intent)
    }

    private fun createService(serviceClass: Class<out AddonService>): AddonService =
        serviceClass.getDeclaredConstructor().newInstance()

    private fun installComponentResolver(train: AddonLoaderTrain, generation: AddonGeneration) {
        AddonActivityContext.wrap = { base, activityClass ->
            val descriptor = generation.active.firstOrNull { descriptor ->
                runCatching { train.loader(descriptor.id) }.getOrNull() === activityClass.classLoader
            }
            if (descriptor == null) {
                null
            } else {
                val loader = runCatching { train.loader(descriptor.id) }.getOrNull()
                loader?.let { AddonResourceFactory.activityContext(base, descriptor, it) }
            }
        }
        installAddonInstrumentation(object : AddonComponentResolver {
            override fun loader(addonId: String): ClassLoader? =
                runCatching { train.loader(addonId) }.getOrNull()

            override fun context(addonId: String): Context? = context

            override fun activityContext(
                addonId: String,
                base: Context,
                loader: ClassLoader?,
            ): Context? {
                val descriptor = generation.byId[addonId] ?: return null
                val classLoader = loader ?: runCatching { train.loader(addonId) }.getOrNull()
                    ?: return null
                return AddonResourceFactory.activityContext(base, descriptor, classLoader)
            }

            override fun service(addonId: String, className: String): AddonService? =
                runCatching {
                    val loader = train.loader(addonId)
                    Class.forName(className, true, loader)
                        .getDeclaredConstructor().newInstance() as AddonService
                }.onFailure {
                    Log.w("AddonRuntime", "Cannot create $addonId/$className", it)
                }.getOrNull()

            override fun launchMode(addonId: String, className: String): String =
                generation.byId[addonId]?.launchModeOf(className) ?: "standard"

            override fun componentAttributes(addonId: String, className: String): ComponentAttributes? =
                generation.byId[addonId]?.attributesOf(className)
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
