package io.furryr.addon.archive

import io.furryr.file.core.ContentTypes
import io.furryr.file.core.DirectoryCapabilities
import io.furryr.file.core.DirectoryStats
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode

/** Paths within a view use slash-separated SDK names. Only the node identity adds a `!` level. */
internal class ArchiveFolder(
    private val proxy: ArchiveProxy,
    private val backing: VFile,
    val writable: Boolean,
    private val key: String = "",
) : VFolder {
    override val path = backing.path.enterView(if (key.isEmpty()) emptyList() else key.split('/'))
    override val name get() = if (key.isEmpty()) backing.name else key.substringAfterLast('/')
    override val parent get() = if (key.isEmpty()) backing.parent else
        ArchiveFolder(proxy, backing, writable, key.substringBeforeLast('/', ""))

    private fun resolve(name: String): String {
        require(validName(name)) { proxy.app.text("archive_bad_name") }
        return if (key.isEmpty()) name else "$key/$name"
    }

    private fun node(item: UpdateItem): VNode = if (item.directory) {
        ArchiveFolder(proxy, backing, writable, item.path)
    } else ArchiveFile(proxy, backing, writable, item.path)

    override suspend fun listWithNodes() = proxy.io {
        proxy.image(backing).use { image -> entries(image) }
    }

    suspend fun listWithNodes(
        onProgress: (Int) -> Unit,
    ) = proxy.io {
        proxy.image(backing, refresh = true, onProgress = onProgress).use { image -> entries(image) }
    }

    private fun entries(image: ArchiveImage): Pair<List<FileEntry>, List<VNode>> {
        val items = image.list(key)
        val nodes = items.map(::node)
        return items.mapIndexed { i, item ->
            FileEntry(nodes[i].name, nodes[i].path.toString(), item.directory, item.modifiedAt, size = item.size)
        } to nodes
    }

    override suspend fun list() = listWithNodes().map { it.first }
    override suspend fun listNodes() = listWithNodes().map { it.second }
    override suspend fun info() = DirectoryStats()
    override suspend fun capabilities() = if (!writable) DirectoryCapabilities() else
        DirectoryCapabilities(::create, ::mkdir, ::renameChild, ::deleteChild)

    override suspend fun child(name: String) = proxy.io {
        proxy.image(backing).use { node(it.entry(resolve(name))) }
    }
    override suspend fun folder(name: String) = child(name).mapCatching { it as VFolder }
    override suspend fun file(name: String) = child(name).mapCatching { it as VFile }

    private fun checkAvailable(image: ArchiveImage, target: String) {
        if (key.isNotEmpty()) check(image.entry(key).directory)
        check(image.find(target) == null) { proxy.app.text("archive_exists") }
    }

    private suspend fun add(name: String, directory: Boolean): Result<VNode> = proxy.io {
        check(writable)
        val item = UpdateItem(resolve(name), directory)
        proxy.edit(backing) { image ->
            checkAvailable(image, item.path)
            image.items + item
        }
        node(item)
    }

    override suspend fun create(name: String) = add(name, false).map { it as VFile }
    override suspend fun mkdir(name: String) = add(name, true).map { it as VFolder }

    /** Pasting creates the entry only after the full copy succeeds. */
    override suspend fun destination(name: String): Result<VFile> = proxy.io {
        check(writable)
        val target = resolve(name)
        proxy.image(backing).use { image ->
            val entry = image.find(target)
            if (entry == null) checkAvailable(image, target) else check(!entry.directory)
            ArchiveFile(proxy, backing, writable, target, create = entry == null)
        }
    }

    suspend fun addArchive(name: String, data: FileSource) {
        check(writable)
        val item = UpdateItem(resolve(name), false, data.size, read = data::readAt)
        proxy.edit(backing) { image ->
            checkAvailable(image, item.path)
            image.items + item
        }
    }

    internal suspend fun renameChild(name: String, newName: String) = proxy.io {
        check(writable)
        val from = resolve(name)
        val to = resolve(newName)
        proxy.edit(backing) { image ->
            image.entry(from)
            checkAvailable(image, to)
            image.items.map { item ->
                if (item.path == from || item.path.startsWith("$from/")) {
                    item.copy(path = to + item.path.removePrefix(from), renamed = true)
                } else item
            }
        }
        child(newName).getOrThrow()
    }

    internal suspend fun deleteChild(name: String) = proxy.io {
        check(writable)
        val target = resolve(name)
        proxy.edit(backing) { image ->
            image.entry(target)
            image.items.filterNot { it.path == target || it.path.startsWith("$target/") }
        }
    }

    override suspend fun rename(newName: String): Result<VNode> =
        if (key.isEmpty()) super.rename(newName) else (parent as ArchiveFolder).renameChild(name, newName)
    override suspend fun delete(): Result<Unit> =
        if (key.isEmpty()) super.delete() else (parent as ArchiveFolder).deleteChild(name)
}

internal class ArchiveFile(
    private val proxy: ArchiveProxy,
    val backing: VFile,
    override val writable: Boolean,
    val key: String,
    private val create: Boolean = false,
) : VFile {
    override val path = backing.path.enterView(key.split('/'))
    override val name = key.substringAfterLast('/')
    override val parent get() = ArchiveFolder(proxy, backing, writable, key.substringBeforeLast('/', ""))
    override suspend fun rename(newName: String) = parent.renameChild(name, newName)
    override suspend fun delete() = parent.deleteChild(name)

    override suspend fun stat() = proxy.io {
        proxy.image(backing).use { image ->
            val entry = image.entry(key)
            ProviderStat(exists = true, size = entry.size, modifiedAt = entry.modifiedAt, mime = ContentTypes.fromName(name))
        }
    }

    override suspend fun open(mode: OpenMode) = proxy.io {
        check(writable || mode == OpenMode.READ)
        proxy.openEntry(backing, key, mode, create)
    }
}
