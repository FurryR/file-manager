package io.furryr.file.addon

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID

/** File-only part of FILE config storage; callers serialize updates and run it on IO. */
internal class OwnedConfigFile(directory: File) {
    private val root = directory.canonicalFile

    fun update(
        previous: String?,
        displayName: String?,
        openInput: (() -> InputStream)?,
        validate: (File) -> Unit,
        persist: (String) -> Unit,
    ): String {
        val old = ownedFile(previous)
        var staging: File? = null
        var stagedFile: File? = null
        var installed = false
        try {
            val next = if (openInput == null) {
                ""
            } else {
                if (!root.isDirectory && !root.mkdirs()) throw IOException("Cannot create $root")
                val folder = File(root, UUID.randomUUID().toString())
                if (!folder.mkdir()) throw IOException("Cannot create $folder")
                staging = folder
                val name = displayName?.substringAfterLast('/')?.substringAfterLast('\\')
                    ?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "imported_file"
                val file = File(folder, name)
                stagedFile = file
                openInput().use { input -> file.outputStream().use { output -> input.copyTo(output) } }
                validate(file)
                file.absolutePath
            }
            persist(next)
            try {
                if (old != null && old.exists() && !old.delete()) {
                    throw IOException("Cannot delete $old")
                }
            } catch (failure: Exception) {
                try {
                    persist(previous.orEmpty())
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                }
                throw failure
            }
            installed = true
            if (old != null && old.parentFile != root) old.parentFile?.delete()
            return next
        } finally {
            if (!installed) {
                stagedFile?.delete()
                staging?.delete()
            }
        }
    }

    private fun ownedFile(path: String?): File? {
        if (path.isNullOrBlank()) return null
        val candidate = File(path)
        if (!candidate.isAbsolute || Files.isSymbolicLink(candidate.toPath())) return null
        val file = candidate.canonicalFile
        val parent = file.parentFile ?: return null
        if (parent == root) return file.takeIf { !it.isDirectory }
        // Each import gets its own directory, keeping the original display name and
        // avoiding overwrite/truncation when another font has the same filename.
        if (parent.parentFile != root || !parent.name.matches(OWNED_DIRECTORY)) return null
        return file.takeIf { !it.isDirectory }
    }

    private companion object {
        val OWNED_DIRECTORY = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
