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
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.util.Enumeration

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
        nativeDirs: Map<String, File?>,
    ): AddonLoaderTrain {
        val contractLoader = context.classLoader
        val loaderOfAddon = HashMap<String, AddonClassLoader>()
        val addonLoaders = LinkedHashMap<String, AddonClassLoader>()
        generation.active.forEach { descriptor ->
            try {
                val loader = AddonClassLoader(
                    descriptor.dexPath,
                    null,
                    nativeDirs[descriptor.id],
                    contractLoader,
                    descriptor.id,
                    generation.apiPackages,
                    loaderOfAddon,
                    generation.apiScope(descriptor.id),
                    descriptor.apkPath,
                )
                addonLoaders[descriptor.id] = loader
                loaderOfAddon[descriptor.id] = loader
            } catch (failure: Throwable) {
                failure.rethrowFatal()
                throw AddonPreparationException(descriptor.id, failure)
            }
        }
        AddonArtifacts.prune(context, generation.active)
        return AddonLoaderTrain(generation.generation, contractLoader, addonLoaders)
    }

    /**
     * Adds one addon to a live train without redefining classes the running
     * modules already hold. Only the new loader sees itself in the owner map;
     * existing loaders keep the owners they were built with.
     */
    fun extend(
        context: Context,
        train: AddonLoaderTrain,
        descriptor: AddonDescriptor,
        nativeDir: File?,
        generation: AddonGeneration,
    ): AddonLoaderTrain {
        val addonLoaders = LinkedHashMap(train.addonLoaders)
        val loader = AddonClassLoader(
            descriptor.dexPath,
            null,
            nativeDir,
            train.contractLoader,
            descriptor.id,
            generation.apiPackages,
            addonLoaders,
            generation.apiScope(descriptor.id),
            descriptor.apkPath,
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
}

/**
 * The addon's one cache home, `cacheDir/addons/<id>/`:
 *
 * - `classes*.dex` — extracted from a builtin package, the class loader
 *   location ART sees;
 * - `lib/<abi>/` — native payload extracted from the package;
 * - `.meta.json` — the `dex`/`native` stamps those artifacts came from.
 *
 * An addon that needs none of these owns no cache at all: its APK stays in the
 * host assets (memfd) and the class loader creates no directory. `filesDir`
 * holds only imported packages.
 */
internal object AddonArtifacts {
    fun root(context: Context, addonId: String): File = File(context.cacheDir, "addons/$addonId")

    fun meta(context: Context, addonId: String): File = File(root(context, addonId), ".meta.json")

    fun nativeRoot(context: Context, addonId: String): File = File(root(context, addonId), "lib")

    /** Missing or unreadable stamps are treated as "nothing extracted yet". */
    fun readMeta(context: Context, addonId: String): JSONObject =
        runCatching { JSONObject(meta(context, addonId).readText()) }
            .getOrDefault(JSONObject())

    fun writeMeta(context: Context, addonId: String, value: JSONObject) {
        val file = meta(context, addonId)
        file.parentFile?.mkdirs()
        val temporary = File.createTempFile(".meta-", ".tmp", file.parentFile)
        try {
            temporary.writeText(value.toString())
            require(temporary.renameTo(file)) { "Cannot publish ${file.name}" }
        } finally {
            temporary.delete()
        }
    }

    /** Package identity of the one imported APK in `filesDir/addons`. */
    fun fileStamp(apk: File): String = "file=${apk.length()}:${apk.lastModified()}"

    /** Identity of the package a payload was extracted from. */
    fun stampOf(context: Context, descriptor: AddonDescriptor): String =
        if (isBuiltinAddonRef(descriptor.packageRef)) "host=${hostStamp(context)}"
        else fileStamp(descriptor.apkPath)

    /** The host APK identity: a builtin package changes only with the host. */
    @Volatile
    private var host: String? = null

    fun hostStamp(context: Context): String = host ?: run {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val source = File(context.applicationInfo.sourceDir)
        "${info.versionCode}:${source.path}:${source.length()}:${source.lastModified()}"
            .also { host = it }
    }

    fun prune(context: Context, active: Collection<AddonDescriptor>) {
        val addons = File(context.cacheDir, "addons")
        // Older layouts kept one directory per artifact kind; they cannot come
        // back once cleared, so the sweep runs once per cache generation.
        val legacy = File(addons, ".legacy")
        if (!legacy.isFile) {
            listOf("dex", "native", "verified", "builtin", "staging").forEach {
                File(addons, it).deleteRecursively()
            }
            // Older builds kept digests in the path and under filesDir/codeCacheDir.
            File(context.filesDir, "addons/native").deleteRecursively()
            File(context.codeCacheDir, "addons").deleteRecursively()
            File(context.filesDir, "addons/packages").deleteRecursively()
            runCatching { legacy.parentFile?.mkdirs(); legacy.writeText("") }
        }
        pruneOwners(addons, active.mapTo(mutableSetOf()) { it.id })
    }

    /** Keeps one directory per live addon and drops every owner that is gone. */
    private fun pruneOwners(root: File, ids: Set<String>) {
        // The live set changes only when an addon is installed or removed, so a
        // manifest lets a normal launch skip walking the directory.
        val expected = ids.sorted().joinToString("\n")
        val manifest = File(root, ".versions")
        if (runCatching { manifest.readText() }.getOrNull() == expected) return
        root.listFiles()?.forEach { entry ->
            if (entry.name.startsWith(".")) return@forEach
            if (entry.name !in ids) entry.deleteRecursively()
        }
        runCatching { manifest.writeText(expected) }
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
 *
 * Builtins load classes from extracted dex files, which contain no Java
 * resources. Resolve those from the original APK so libraries can still use
 * Class.getResourceAsStream (for example Joni's Unicode tables).
 */
internal class AddonClassLoader(
    dexPath: String,
    optimizedDirectory: String?,
    private val nativeDir: File?,
    parent: ClassLoader,
    private val addonId: String,
    private val apiOwnerOfPackage: Map<String, String>,
    private val loaderOfAddon: Map<String, AddonClassLoader>,
    private val apiScope: AddonApiScope,
    apk: File,
) : DexClassLoader(dexPath, optimizedDirectory, null, parent) {
    private val resources = URLClassLoader(arrayOf(apk.toURI().toURL()), null)

    override fun findResource(name: String): URL? = resources.findResource(name)

    override fun findResources(name: String): Enumeration<URL> = resources.findResources(name)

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
