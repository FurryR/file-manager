package io.furryr.file.addon.runtime

import android.content.Context
import io.furryr.file.addon.runtime.lzma2.LZMA2InputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.Semaphore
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
 * package is decompressed into `cacheDir/addons/<id>/package.apk` once and
 * reused while the compressed asset hash matches; later cold starts open it
 * directly. [dexPath] is what `DexClassLoader` gets: the class files extracted
 * from that package into `cacheDir/addons/<id>/` (builtin) or the imported APK
 * itself. The extraction gives the class loader a real path without putting
 * anything in `filesDir`.
 */
internal class AddonPackage(
    val ref: String,
    val apk: File,
    val dexPath: String,
)

/**
 * Resolves a package ref to a process-local package.
 *
 * A builtin ref is read from `assets/addons/<id>.apk.lzma2` into
 * `cacheDir/addons/<id>/package.apk` once; its `classes*.dex` entries are
 * extracted into the same directory only when the host APK changed. An
 * installed ref is the single APK under `filesDir/addons`.
 */
internal object AddonPackages {
    private val packages = java.util.concurrent.ConcurrentHashMap<String, AddonPackage>()
    // One lock per package ref: different packages materialize concurrently.
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private const val LZMA2_DICT_SIZE = 8 shl 20
    private const val LZMA2_TASK_BUDGET = 24L shl 20
    private const val HEX = "0123456789abcdef"

    /**
     * Raw LZMA2 decoding needs an 8 MiB dictionary per active package. The
     * startup path parses every addon concurrently, so cap the number of
     * decoders by the free heap instead of letting all of them allocate.
     */
    private val decodeGate = Semaphore(decodePermits(), true)

    fun resolve(context: Context, ref: String): AddonPackage {
        packages[ref]?.takeIf { it.apk.isFile }?.let { return it }
        val lock = locks.computeIfAbsent(ref) { Any() }
        synchronized(lock) {
            packages[ref]?.takeIf { it.apk.isFile }?.let { return it }
            packages.remove(ref)
            val created = if (isBuiltinAddonRef(ref)) {
                builtin(context, ref, ref.removePrefix(BUILTIN_REF_PREFIX))
            } else {
                val apk = File(ref)
                require(apk.isFile) { "Addon package is missing: $ref" }
                AddonPackage(ref, apk, apk.absolutePath)
            }
            packages[ref] = created
            return created
        }
    }

    fun forget(ref: String) {
        // A pruned cache home invalidates the extracted dex path and package.
        synchronized(locks.computeIfAbsent(ref) { Any() }) { packages.remove(ref) }
    }

    private fun builtin(context: Context, ref: String, id: String): AddonPackage {
        val directory = AddonArtifacts.root(context, id)
        require(directory.mkdirs() || directory.isDirectory) { "Cannot create addon cache for $id" }
        val lockFile = File(directory, "package.lock")
        FileChannel.open(
            lockFile.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        ).use { channel ->
            val lock = channel.lock()
            try {
                val asset = "addons/$id.apk.lzma2"
                val hash = hashAsset(context, asset)
                val apk = File(directory, "package.apk")
                val hashFile = File(directory, "package.sha256")
                val cached = runCatching { hashFile.readText().trim() }.getOrNull()
                if (apk.isFile && cached == hash) {
                    return AddonPackage(ref, apk, extractDex(context, id, apk))
                }
                val temporary = File.createTempFile("package-", ".tmp", directory)
                try {
                    FileOutputStream(temporary).use { sink -> decodeLzma2(context, asset, sink) }
                    publish(temporary, apk)
                    val hashTemp = File.createTempFile(".hash-", ".tmp", directory)
                    try {
                        hashTemp.writeText(hash)
                        publish(hashTemp, hashFile)
                    } finally {
                        hashTemp.delete()
                    }
                } finally {
                    temporary.delete()
                }
                return AddonPackage(ref, apk, extractDex(context, id, apk))
            } finally {
                lock.release()
            }
        }
    }

    private fun decodeLzma2(context: Context, asset: String, sink: OutputStream) {
        decodeGate.acquire()
        try {
            context.assets.open(asset).use { input ->
                LZMA2InputStream(input, LZMA2_DICT_SIZE).use {
                    it.copyTo(sink, 64 * 1024)
                }
            }
        } finally {
            decodeGate.release()
        }
    }

    private fun publish(source: File, target: File) {
        runCatching {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.getOrElse {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun hashAsset(context: Context, asset: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        context.assets.open(asset).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val bytes = digest.digest()
        val text = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            text.append(HEX[value ushr 4])
            text.append(HEX[value and 0x0F])
        }
        return text.toString()
    }

    private fun decodePermits(): Int {
        val runtime = Runtime.getRuntime()
        val free = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        return (free / LZMA2_TASK_BUDGET).toInt().coerceIn(1, 4)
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
}
