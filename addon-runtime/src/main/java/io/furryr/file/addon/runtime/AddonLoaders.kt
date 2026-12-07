package io.furryr.file.addon.runtime

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import dalvik.system.DexClassLoader
import io.furryr.file.addon.api.AddonApiScope
import java.io.File

/** One loader train for a generation; contract classes are defined once. */
internal class AddonLoaderTrain(
    val generation: Long,
    val contractLoader: ClassLoader,
    internal val addonLoaders: Map<String, AddonClassLoader>,
) {
    fun loader(addonId: String): ClassLoader = addonLoaders[addonId]
        ?: error("Addon loader is not active: $addonId")
}

internal object AddonLoaderFactory {
    fun create(
        context: Context,
        generation: AddonGeneration,
        optimizedDir: File,
        nativeDirs: Map<String, File?>,
    ): AddonLoaderTrain {
        require(optimizedDir.mkdirs() || optimizedDir.isDirectory)
        val contractLoader = context.classLoader
        val loaderOfAddon = HashMap<String, AddonClassLoader>()
        val addonLoaders = LinkedHashMap<String, AddonClassLoader>()
        generation.active.forEach { descriptor ->
            try {
                val loader = AddonClassLoader(
                    descriptor.apkPath.absolutePath,
                    File(optimizedDir, "${descriptor.id}/${descriptor.sha256}").apply { mkdirs() }.absolutePath,
                    nativeDirs[descriptor.id],
                    contractLoader,
                    descriptor.id,
                    generation.apiPackages,
                    loaderOfAddon,
                    generation.apiScope(descriptor.id),
                )
                addonLoaders[descriptor.id] = loader
                loaderOfAddon[descriptor.id] = loader
            } catch (failure: Throwable) {
                failure.rethrowFatal()
                throw AddonPreparationException(descriptor.id, failure)
            }
        }
        prune(optimizedDir, generation.active)
        return AddonLoaderTrain(generation.generation, contractLoader, addonLoaders)
    }

    /**
     * Adds one addon to a live train without redefining classes the running
     * modules already hold. Only the new loader sees itself in the owner map;
     * existing loaders keep the owners they were built with.
     */
    fun extend(
        train: AddonLoaderTrain,
        descriptor: AddonDescriptor,
        optimizedDir: File,
        nativeDir: File?,
        generation: AddonGeneration,
    ): AddonLoaderTrain {
        val addonLoaders = LinkedHashMap(train.addonLoaders)
        val loader = AddonClassLoader(
            descriptor.apkPath.absolutePath,
            File(optimizedDir, "${descriptor.id}/${descriptor.sha256}").apply { mkdirs() }.absolutePath,
            nativeDir,
            train.contractLoader,
            descriptor.id,
            generation.apiPackages,
            addonLoaders,
            generation.apiScope(descriptor.id),
        )
        addonLoaders[descriptor.id] = loader
        return AddonLoaderTrain(generation.generation, train.contractLoader, addonLoaders)
    }

    /**
     * Drops one owner from a live train. Every other loader keeps the Class
     * identity the running modules already hold.
     */
    fun without(train: AddonLoaderTrain, addonId: String): AddonLoaderTrain {
        val addonLoaders = LinkedHashMap(train.addonLoaders).apply { remove(addonId) }
        return AddonLoaderTrain(train.generation, train.contractLoader, addonLoaders)
    }

    /** Keeps one directory per live addon version and removes everything older. */
    private fun prune(root: File, active: Collection<AddonDescriptor>) {
        val versions = active.associate { it.id to it.sha256 }
        root.listFiles()?.forEach { entry ->
            val sha256 = versions[entry.name]
            if (sha256 == null) {
                entry.deleteRecursively()
            } else {
                entry.listFiles()?.forEach { version ->
                    if (version.name != sha256) version.deleteRecursively()
                }
            }
        }
    }
}

/**
 * Addon code calling `System.loadLibrary` resolves through its own classloader,
 * so this override points those calls at the addon's extracted `assets/lib`
 * directory instead of the host's native library path.
 *
 * [apiOwnerOfPackage] maps an exported API package to its owner. A consumer
 * resolves it through that owner only when its immutable dependency scope
 * permits access, preserving one Class identity without exposing sibling APIs.
 */
internal class AddonClassLoader(
    dexPath: String,
    optimizedDirectory: String,
    private val nativeDir: File?,
    parent: ClassLoader,
    private val addonId: String,
    private val apiOwnerOfPackage: Map<String, String>,
    private val loaderOfAddon: Map<String, AddonClassLoader>,
    private val apiScope: AddonApiScope,
) : DexClassLoader(dexPath, optimizedDirectory, null, parent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        val owner = apiOwnerOfPackage[packageOf(name)]
        if (owner != null && owner != addonId) {
            if (!apiScope.allows(owner)) {
                throw ClassNotFoundException("Addon $addonId cannot access API $name outside its dependency scope")
            }
            return loaderOfAddon[owner]?.loadFromOwner(name, resolve)
                ?: throw ClassNotFoundException("API owner $owner is not active for $name")
        }
        return super.loadClass(name, resolve)
    }

    /** Defines a contract class in the loader that ships it, not in a consumer. */
    internal fun loadFromOwner(name: String, resolve: Boolean): Class<*> =
        super.loadClass(name, resolve)

    private fun packageOf(name: String): String {
        val end = name.lastIndexOf('.')
        return if (end < 0) "" else name.substring(0, end)
    }

    override fun findLibrary(name: String): String? {
        val dir = nativeDir ?: return null
        return File(dir, System.mapLibraryName(name)).takeIf { it.isFile }?.absolutePath
    }
}

/** Addon resources and loader with the host's UID-backed system identity. */
class AddonContext(
    base: Context,
    internal val addonPackageName: String,
    private val addonApk: File,
    private val addonResources: Resources,
    private val addonAssets: AssetManager,
    private val addonLoader: ClassLoader,
    private val themeResourceId: Int? = null,
) : ContextWrapper(base) {
    private var addonTheme: Resources.Theme? = null

    override fun getResources(): Resources = addonResources
    override fun getAssets(): AssetManager = addonAssets
    override fun getClassLoader(): ClassLoader = addonLoader
    override fun getApplicationContext(): Context = this
    override fun createConfigurationContext(overrideConfiguration: Configuration): Context =
        AddonResourceFactory.create(this, overrideConfiguration)
    override fun createDisplayContext(display: android.view.Display): Context =
        AddonResourceFactory.create(this, hostContext().createDisplayContext(display).resources.configuration)

    override fun getTheme(): Resources.Theme {
        return addonTheme ?: addonResources.newTheme().also { created ->
            // A locale wrapper created with `createConfigurationContext` does not
            // carry the activity's window theme. Copying it would bring back the
            // platform default action bar (and its app-label title); the host
            // application theme is the one the stub actually runs with.
            created.setTo(baseContext.applicationContext.theme)
            themeResourceId?.let { created.applyStyle(it, true) }
            addonTheme = created
        }
    }

    override fun startActivity(intent: Intent) {
        super.startActivity(intent.forAddon(addonPackageName, baseContext.packageName, launchModeOf(intent)))
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        super.startActivity(
            intent.forAddon(addonPackageName, baseContext.packageName, launchModeOf(intent)),
            options,
        )
    }

    /** The declared mode of the target component; unknown targets use `standard`. */
    private fun launchModeOf(intent: Intent): String {
        val target = intent.component ?: return "standard"
        return AddonComponentResolverHolder.resolver?.launchMode(addonPackageName, target.className)
            ?: "standard"
    }

    override fun startService(intent: Intent): ComponentName? =
        super.startService(intent.forAddonService(addonPackageName, baseContext.packageName))

    override fun startForegroundService(intent: Intent): ComponentName? =
        super.startForegroundService(intent.forAddonService(addonPackageName, baseContext.packageName))

    override fun bindService(intent: Intent, conn: android.content.ServiceConnection, flags: Int): Boolean =
        super.bindService(intent.forAddonService(addonPackageName, baseContext.packageName), conn, flags)

    override fun stopService(intent: Intent): Boolean =
        super.stopService(intent.forAddonService(addonPackageName, baseContext.packageName))

    override fun setTheme(resid: Int) {
        addonTheme = addonResources.newTheme().also { created ->
            created.setTo(baseContext.applicationContext.theme)
            created.applyStyle(resid, true)
        }
    }
    internal fun apkFile(): File = addonApk
    internal fun hostContext(): Context = baseContext
}

object AddonResourceFactory {
    /**
     * Addon-only asset path for [HostApp] string lookup: a combined table with
     * the host makes addon package lookup ambiguous, so the addon's own labels
     * can resolve to their raw keys. Host-owned keys fall back in [HostApp.text].
     */
    fun assets(context: Context, descriptor: AddonDescriptor): AssetManager {
        val assets = assetManagerConstructor.newInstance()
        addAssetPath.invoke(assets, descriptor.apkPath.absolutePath)
        return assets
    }

    /** Resources over [assets]; the addon's `resources.arsc` is already in it. */
    fun resources(context: Context, assets: AssetManager): Resources =
        Resources(assets, context.resources.displayMetrics, context.resources.configuration)

    fun create(context: Context, descriptor: AddonDescriptor, loader: ClassLoader): AddonContext =
        create(context, context.resources.configuration, descriptor.packageName, descriptor.apkPath, loader)

    /**
     * A addon activity's context: host resources plus the addon APK.
     *
     * The Activity resolves its window theme through `getResources()`, so the
     * host table must be present or the stub theme falls back to the platform
     * default (and grows an action bar titled with the app label). The addon
     * path is added after the host, which keeps the screen's `R` ids usable.
     * [AddonActivity] clears the inherited host icon ids because they can name
     * an addon string in the merged table.
     */
    fun activityContext(context: Context, descriptor: AddonDescriptor, loader: ClassLoader): AddonContext =
        create(context, descriptor, loader)

    internal fun create(context: AddonContext, configuration: Configuration): AddonContext =
        create(context.hostContext(), configuration, context.addonPackageName, context.apkFile(), context.classLoader)

    private fun create(
        context: Context,
        configuration: Configuration,
        addonPackageName: String,
        addonApk: File,
        loader: ClassLoader,
    ): AddonContext {
        val assets = assetManagerConstructor.newInstance()
        addAssetPath.invoke(assets, context.applicationInfo.sourceDir)
        addAssetPath.invoke(assets, addonApk.absolutePath)
        val resources = Resources(assets, context.resources.displayMetrics, configuration)
        return AddonContext(context, addonPackageName, addonApk, resources, assets, loader)
    }
}

private val assetManagerConstructor = AssetManager::class.java.getDeclaredConstructor().apply { isAccessible = true }
private val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
