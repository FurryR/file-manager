package io.furryr.addon.browser.http

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Disk block cache for one remote resource.
 *
 * Blocks live under `cacheDir/http-blocks/<sha256(url)>/<index>.blk` next to a
 * `meta.json` naming the size and validator the blocks were fetched with. A
 * resource without an ETag or Last-Modified gets no cache at all: without a
 * validator a changed file would silently splice new bytes into old blocks.
 *
 * The directory is disposable: the system may clear `cacheDir` at any time, and
 * [prepare] wipes it whenever the validator or size no longer matches.
 */
internal class HttpBlockCache(
    root: File,
    url: String,
    private val size: Long,
    private val etag: String?,
    private val lastModified: String?,
) {
    private val dir = File(root, digest(url))
    private val meta = File(dir, "meta.json")
    private val usable = !etag.isNullOrBlank() || !lastModified.isNullOrBlank()

    /** True when this resource may use the disk cache. */
    val enabled: Boolean get() = usable && size > 0L

    /** Wipe the directory when it holds another version of the resource. */
    fun prepare() {
        if (!enabled) return
        val stored = runCatching { JSONObject(meta.readText()) }.getOrNull()
        val same = stored != null &&
            stored.optLong("size") == size &&
            stored.optString("etag") == etag.orEmpty() &&
            stored.optString("lastModified") == lastModified.orEmpty()
        if (same) return
        dir.deleteRecursively()
        if (dir.mkdirs()) {
            meta.writeText(
                JSONObject()
                    .put("size", size)
                    .put("etag", etag.orEmpty())
                    .put("lastModified", lastModified.orEmpty())
                    .toString(),
            )
        }
    }

    fun read(index: Long): ByteArray? {
        if (!enabled) return null
        val file = blockFile(index)
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val expected = expectedSize(index)
        if (bytes.size != expected) {
            file.delete()
            return null
        }
        // Touch so an eviction sweep keeps blocks that are still in use.
        runCatching { file.setLastModified(System.currentTimeMillis()) }
        return bytes
    }

    fun write(index: Long, bytes: ByteArray) {
        if (!enabled) return
        runCatching {
            if (!dir.isDirectory && !dir.mkdirs()) return
            val file = blockFile(index)
            val temporary = File(dir, "${file.name}.tmp")
            temporary.writeBytes(bytes)
            if (!temporary.renameTo(file)) temporary.delete()
        }
    }

    /** Drop every block of this resource, e.g. after the server changed it. */
    fun clear() {
        if (!enabled) return
        runCatching { dir.deleteRecursively() }
    }

    private fun blockFile(index: Long) = File(dir, "$index.blk")

    private fun expectedSize(index: Long): Int {
        val start = index * BLOCK_SIZE
        return minOf(BLOCK_SIZE, size - start).coerceAtLeast(0).toInt()
    }

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val BLOCK_SIZE = 256L * 1024L

        /** Whole-cache budget; least recently used resource directories go first. */
        private const val CACHE_BUDGET = 256L * 1024L * 1024L

        /** Delete whole resource directories until the cache fits its budget. */
        fun trim(root: File) {
            val dirs = root.listFiles()?.filter { it.isDirectory } ?: return
            var total = dirs.sumOf { directorySize(it) }
            if (total <= CACHE_BUDGET) return
            for (directory in dirs.sortedBy { it.lastModified() }) {
                if (total <= CACHE_BUDGET) return
                val bytes = directorySize(directory)
                if (directory.deleteRecursively()) total -= bytes
            }
        }

        private fun directorySize(directory: File): Long =
            directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
