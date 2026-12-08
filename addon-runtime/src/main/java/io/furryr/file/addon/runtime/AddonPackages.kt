package io.furryr.file.addon.runtime

import android.content.Context
import android.system.Os
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Method
import java.util.zip.ZipFile

/** A ref with this prefix names a package shipped inside the host APK. */
internal const val BUILTIN_REF_PREFIX = "builtin:"

fun builtinAddonRef(id: String): String = BUILTIN_REF_PREFIX + id

fun isBuiltinAddonRef(ref: String): Boolean = ref.startsWith(BUILTIN_REF_PREFIX)

private val DEX_ENTRY = Regex("classes(\\d*)\\.dex")

/**
 * One addon package resolved for the current process.
 *
 * [apk] is a readable path because `AssetManager` is path based. A builtin
 * package is an anonymous memfd, so its path is `/proc/self/fd/<n>` and only
 * lives while [keepAlive] holds the descriptor open: no `base.apk` is ever
 * written. [dexPath] is what `DexClassLoader` gets: the class files extracted
 * from that package into `cacheDir/addons/<id>/` (builtin) or the imported
 * APK itself. The extraction gives the class loader a real path without putting
 * anything in `filesDir`.
 */
internal class AddonPackage(
    val ref: String,
    val apk: File,
    val dexPath: String,
    private val keepAlive: Any?,
)

/**
 * Resolves a package ref to a process-local package.
 *
 * A builtin ref is read from `assets/addons/<id>.apk` into a descriptor once per
 * process; its `classes*.dex` entries are extracted into
 * `cacheDir/addons/<id>/` only when the host APK changed. An installed ref
 * is the single APK under `filesDir/addons`.
 */
internal object AddonPackages {
    private val packages = java.util.concurrent.ConcurrentHashMap<String, AddonPackage>()
    // One lock per package ref: different packages materialize concurrently.
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun resolve(context: Context, ref: String): AddonPackage {
        packages[ref]?.let { return it }
        val lock = locks.computeIfAbsent(ref) { Any() }
        synchronized(lock) {
            packages[ref]?.let { return it }
            val created = if (isBuiltinAddonRef(ref)) {
                builtin(context, ref, ref.removePrefix(BUILTIN_REF_PREFIX))
            } else {
                val apk = File(ref)
                require(apk.isFile) { "Addon package is missing: $ref" }
                AddonPackage(ref, apk, apk.absolutePath, null)
            }
            packages[ref] = created
            return created
        }
    }

    fun forget(ref: String) {
        // A pruned cache home invalidates the extracted dex path. The retired
        // descriptor's memfd is left to the GC: a live module may still hold it.
        synchronized(locks.computeIfAbsent(ref) { Any() }) { packages.remove(ref) }
    }

    private fun builtin(context: Context, ref: String, id: String): AddonPackage {
        val asset = "addons/$id.apk"
        val name = "addon-$id"
        val fd = runCatching {
            memfdCreate?.invoke(null, name, 0) as? FileDescriptor
        }.getOrNull()
        if (fd != null) {
            val sink = FileOutputStream(fd)
            try {
                context.assets.open(asset).use { input -> input.copyTo(sink) }
                sink.flush()
                val path = descriptorPath("$name (deleted)")
                    ?: error("Cannot locate the builtin package descriptor for $id")
                return AddonPackage(ref, path, extractDex(context, id, path), sink)
            } catch (failure: Throwable) {
                runCatching { sink.close() }
                throw failure
            }
        }
        // No memfd_create on this platform: an immediately unlinked file is the
        // same reader-facing object through `/proc/self/fd`, and the open
        // descriptor survives the unlink.
        val temporary = File.createTempFile("addon-", ".apk", context.cacheDir)
        try {
            context.assets.open(asset).use { input ->
                FileOutputStream(temporary).use { sink -> input.copyTo(sink) }
            }
            val reader = FileInputStream(temporary)
            temporary.delete()
            val path = descriptorPath("${temporary.name} (deleted)") ?: run {
                reader.close()
                error("Cannot locate the builtin package descriptor for $id")
            }
            return AddonPackage(ref, path, extractDex(context, id, path), reader)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    /**
     * Copies the package's `classes*.dex` entries into the addon's cache home
     * (`cacheDir/addons/<id>/`) and returns them as a class loader path when
     * the host changed.
     *
     * The APK itself stays in the host assets (or is the imported file); only
     * these class files are materialized, so the dex location is a real path
     * while `filesDir` keeps nothing but imported packages.
     */
    private fun extractDex(context: Context, id: String, apk: File): String {
        val stamp = AddonArtifacts.hostStamp(context)
        val directory = AddonArtifacts.root(context, id)
        val names = ZipFile(apk).use { zip ->
            zip.entries().asSequence()
                .filter { !it.isDirectory && DEX_ENTRY.matches(it.name) }
                .map { it.name }
                .toList()
        }
        if (names.isEmpty()) return apk.absolutePath
        val meta = AddonArtifacts.readMeta(context, id)
        if (meta.optString("dex") == stamp && names.all { File(directory, it).isFile }) {
            return classPath(directory, names)
        }
        // The class files sit directly in the addon's cache home, next to `lib/`.
        // Older builds nested them under `dex/`.
        File(directory, "dex").deleteRecursively()
        require(directory.mkdirs() || directory.isDirectory) { "Cannot create addon cache for $id" }
        directory.listFiles()?.forEach { if (DEX_ENTRY.matches(it.name)) it.delete() }
        ZipFile(apk).use { zip ->
            names.forEach { entryName ->
                val entry = zip.getEntry(entryName) ?: return@forEach
                val target = File(directory, entryName)
                val temporary = File(directory, ".$entryName.tmp")
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(temporary).use { sink -> input.copyTo(sink) }
                }
                require(temporary.renameTo(target)) { "Cannot publish addon dex ${target.name}" }
            }
        }
        meta.put("dex", stamp)
        AddonArtifacts.writeMeta(context, id, meta)
        return classPath(directory, names)
    }

    private fun classPath(directory: File, names: Collection<String>): String = names
        .sortedBy { if (it == "classes.dex") 0 else DEX_ENTRY.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
        .joinToString(File.pathSeparator) { File(directory, it).absolutePath }

    /** Finds the open descriptor whose `/proc/self/fd` link ends with [suffix]. */
    private fun descriptorPath(suffix: String): File? =
        File("/proc/self/fd").listFiles()?.firstNotNullOfOrNull { entry ->
            val target = runCatching { Os.readlink(entry.path) }.getOrNull() ?: return@firstNotNullOfOrNull null
            if (target.endsWith(suffix)) entry else null
        }?.takeIf { it.isFile }

    private val memfdCreate: Method? = runCatching {
        Class.forName("android.system.Os").getMethod("memfd_create", String::class.java, Integer.TYPE)
    }.getOrNull()
}
