package io.furryr.file

import io.furryr.file.addon.api.RendererBase
import io.furryr.file.addon.api.Factory
import io.furryr.file.addon.api.FolderRendererProvider
import io.furryr.file.addon.AddonRegistry

import io.furryr.file.core.ContentTypes
import io.furryr.file.core.FileWorld
import io.furryr.file.core.MimeType
import io.furryr.file.core.Path
import io.furryr.file.core.Proxy
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.WorldMutations
import io.furryr.file.addon.runtime.AddonWorldException
import io.furryr.file.render.GenericRenderer
import io.furryr.file.render.ErrorRenderer
import io.furryr.file.render.HomeRenderer
import io.furryr.file.isHomePath
import java.util.Collections
import kotlin.coroutines.cancellation.CancellationException


/**
 * The open-with table: MIME → registered [Factory] candidates.
 *
 * Routing is deliberately small. Structural views are owned by [Proxies] in
 * core and are consulted first; this table only chooses a renderer for a file
 * that is not a folder view. A caller's MIME hint wins over [VFile.stat];
 * neither reads the body. A MIME resolves to its highest-priority factory, and
 * a later registration wins a tie, so a addon or a built-in can replace an
 * earlier entry without a separate rule list.
 *
 * A folder is not a format: it always becomes the one directory renderer. A
 * file whose MIME has no entry goes to the fallback factory, and a factory that
 * fails becomes an error page; only an unclaimed format opens [GenericRenderer].
 */
class Opener(
    private val files: FileWorld,
    private val registry: AddonRegistry? = null,
    private val addonFactories: Boolean = false,
) : io.furryr.file.addon.api.RendererRouter {
    private data class Entry(
        val factory: Factory,
        val priority: Int,
        val order: Int,
    )

    private companion object {
        /** Priority first, then registration order; the latest wins a tie. */
        val ENTRY_ORDER: Comparator<Entry> =
            compareBy<Entry> { it.priority }.thenBy { it.order }
    }

    private val byMime = LinkedHashMap<MimeType, MutableList<Entry>>()
    private val chooserOnly = mutableListOf<Factory>()
    private var nextOrder = 0
    private var fallback: Factory? = null

    init {
        if (addonFactories) {
            for ((owner, binding) in registry?.factories().orEmpty()) {
                files.contribute(owner) { bindAddonFactory(owner, binding) }
            }
        }
    }

    private fun bindAddonFactory(owner: String, binding: io.furryr.file.addon.api.FactoryBinding) {
        val factory = try {
            binding.bind(files)
        } catch (failure: Throwable) {
            if (failure is CancellationException) throw failure
            throw AddonWorldException(owner, failure)
        }
        register(binding.mime, factory, binding.priority, binding.chooserOnly)
    }

    /** Read-only view of the table: each MIME's winning factory. */
    val factories: Map<MimeType, Factory>
        get() = synchronized(this) {
            Collections.unmodifiableMap(
                byMime.mapValuesTo(LinkedHashMap()) { (_, entries) ->
                    entries.maxWithOrNull(ENTRY_ORDER)!!.factory
                },
            )
        }

    /**
     * Every distinct open method for the generic chooser.
     *
     * This list is intentionally not MIME-filtered: [routeFile] decides the
     * automatic renderer, while a generic chooser shows every method the world
     * can offer. Chooser-only methods (the archive view) are therefore visible
     * for an APK without making APK auto-open as an archive.
     */
    override val options: List<Factory>
        get() = synchronized(this) {
            val registered = byMime.values
                .flatten()
                .sortedWith(ENTRY_ORDER.reversed())
                .map { it.factory }
            (chooserOnly + registered).distinctBy { it.option.id }
        }

    /** Register a method that is listed by the chooser but never auto-routed. */
    @Synchronized
    fun registerChooserOnly(factory: Factory) {
        chooserOnly += factory
        WorldMutations.record {
            synchronized(this) { chooserOnly.removeAll { it === factory } }
        }
    }

    @Synchronized
    override fun register(mime: MimeType?, factory: Factory, priority: Int, chooserOnly: Boolean) {
        if (chooserOnly || mime == null) {
            registerChooserOnly(factory)
            return
        }
        val key = requireNotNull(ContentTypes.normalizeMime(mime)) { "invalid MIME: $mime" }
        val entry = Entry(factory, priority, nextOrder++)
        byMime.getOrPut(key) { mutableListOf() } += entry
        WorldMutations.record {
            synchronized(this) {
                byMime[key]?.removeAll { it === entry }
                if (byMime[key]?.isEmpty() == true) byMime.remove(key)
            }
        }
    }

    @Synchronized
    fun unregister(mime: MimeType) {
        ContentTypes.normalizeMime(mime)?.let(byMime::remove)
    }

    /** The factory for files no MIME entry claims. */
    @Synchronized
    fun registerFallback(factory: Factory) {
        fallback = factory
    }

    /**
     * Route one node to its renderer. [mimeHint] is an already-known MIME (a
     * response header or a caller's facts); it wins over the file's own
     * metadata and the extension.
     */
    /**
     * The renderer for a resolved node. Home is not a node and is built by
     * the shell directly.
     */
    override suspend fun route(node: VNode, mimeHint: MimeType?): RendererBase<*> = when (node) {
        is VFile -> routeFile(node, mimeHint)
        is VFolder -> createFolderRenderer(
            files,
            registry,
            node,
            folderProxyFor(files, node),
        )
        else -> error("unsupported node: ${node.path}")
    }

    /**
     * Route a file, asking for the AList directory password when the server
     * protects its directory. [capture] shows the prompt and returns the typed
     * password; the answer is remembered for this process only, so the retry
     * reaches the file without it ever being written to the connection record.
     */
    private suspend fun routeFile(file: VFile, mimeHint: MimeType?): RendererBase<*> {
        // Resolve MIME once. The caller's facts win; otherwise the file answers
        // from metadata and its name. Neither path reads the body.
        val mime = try {
            ContentTypes.normalizeMime(mimeHint)
                ?.takeUnless(ContentTypes::isGenericMime)
                ?: file.stat().getOrThrow().mime
                ?: "text/html".takeIf { file.liveAddress != null }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return ErrorRenderer(file.path.toString(), error)
        }

        // A structural view is not a renderer: the core proxy owns the file →
        // folder step, so an archive is registered once, not in this table.
        files.proxies.forMime(mime)?.let { proxy ->
            return try {
                val folder = proxy.open(file).getOrThrow()
                createFolderRenderer(files, registry, folder, proxy)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                ErrorRenderer(file.path.toString(), error)
            }
        }

        val factory = mime?.let { synchronized(this) { byMime[it] } }
            ?.maxWithOrNull(ENTRY_ORDER)
            ?.factory
            ?: synchronized(this) { fallback }
        if (factory == null) return generic(file, "No opener for ${file.name}")
        return try {
            factory.create(file).fold(
                onSuccess = { it },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    ErrorRenderer(file.path.toString(), error)
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            ErrorRenderer(file.path.toString(), error)
        }
    }

    private fun generic(file: VFile, error: String?): RendererBase<*> = GenericRenderer(
        file = file,
        options = options,
        error = error,
    )

    /** The registered archive view, used without routing the file as a folder. */
    override suspend fun archive(file: VFile): Result<VFolder> =
        files.proxies.forMime("application/zip")?.open(file)
            ?: Result.failure(IllegalStateException("No archive view registered"))

    /** The open-with chooser for [file], even when a MIME factory claims it. */
    override fun chooser(file: VFile): RendererBase<*> = generic(file, null)
}

/** Build the folder renderer, letting a proxy pass its own slow-listing loader. */
internal fun createFolderRenderer(
    files: FileWorld,
    registry: AddonRegistry?,
    folder: VFolder,
    proxy: Proxy?,
): RendererBase<*> {
    val factory = requireNotNull(registry?.folderFactory) {
        "folder renderer is not installed"
    }
    val provider = proxy as? FolderRendererProvider
    return provider?.createFolderRenderer(files.vfs, folder, factory)
        ?: factory.create(files.vfs, folder, null)
}

/** Resolve the proxy behind a viewed folder so its loader reaches the renderer. */
private suspend fun folderProxyFor(files: FileWorld, folder: VFolder): Proxy? {
    if (!folder.path.isViewed) return null
    val backing = runCatching {
        files.vfs.node(folder.path.providerPath()).getOrThrow() as? VFile
    }.getOrNull() ?: return null
    val mime = runCatching { backing.stat().getOrThrow().mime }.getOrNull() ?: return null
    return files.proxies.forMime(mime)
}
