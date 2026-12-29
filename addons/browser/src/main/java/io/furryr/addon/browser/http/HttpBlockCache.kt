package io.furryr.addon.browser.http

import java.io.File
import java.security.MessageDigest

/**
 * Disk block cache for one remote resource.
 *
 * Each request context and representation has its own directory. A late write
 * from an older handle must never replace a block of the current version.
 */
internal class HttpBlockCache(
    root: File,
    requestKey: String,
    private val size: Long,
    validator: String,
) {
    private val dir = File(root, digest("$requestKey\u0000$size\u0000$validator"))

    fun read(index: Long): ByteArray? {
        val file = blockFile(index)
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val expected = expectedSize(index)
        if (bytes.size != expected) {
            file.delete()
            return null
        }
        // Touch so an eviction sweep keeps blocks that are still in use.
        runCatching { dir.setLastModified(System.currentTimeMillis()) }
        return bytes
    }

    fun write(index: Long, bytes: ByteArray) {
        runCatching {
            if (!dir.isDirectory && !dir.mkdirs()) return
            val file = blockFile(index)
            val temporary = File.createTempFile("blk-", ".tmp", dir)
            try {
                temporary.writeBytes(bytes)
                temporary.renameTo(file)
            } finally {
                temporary.delete()
            }
        }
    }

    /** Drop every block of this resource, e.g. after the server changed it. */
    fun clear() {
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
