package io.furryr.file.addon.api

import io.furryr.file.addon.api.terminal.TerminalRegistry
import io.furryr.file.core.FileWorld
import io.furryr.file.core.Vfs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * One independent file-manager world.
 *
 * The shell builds it, addons register their routes through `App.world`, and
 * every plugin reads the same instance. `files` is the core route table; the
 * rest is the per-world shell surface (open-with, picker selection, pages and
 * hub locations).
 */
class AppWorld(
    val id: String,
    val files: FileWorld,
    val opener: RendererRouter,
    val pickerSelection: PickerSelection? = null,
) {
    val vfs: Vfs get() = files.vfs
    val proxies get() = files.proxies
    val nodeOps get() = files.nodeOps

    /**
     * The terminal tabs of this world. A picker world has none, and a world
     * that goes away takes its tabs with it; the PTY registry inside the
     * terminal addon stays process-wide.
     */
    val terminals = TerminalRegistry()

    /**
     * The live shell's page handles, not a navigation entry. Use [HostPages]
     * to open or reveal even while no shell is live. The shell clears this
     * slot on dispose only when the slot is still its own.
     */
    @Volatile
    var pageHost: PageHost? = null

    /** Host-owned location roots the hub can address. */
    @Volatile
    var locationTargets: () -> List<LocationTarget> = { emptyList() }
}

/**
 * Process-wide index of live worlds, addressable by id.
 *
 * Forwarded `content://` URIs name the world that issued them, so the registry
 * outlives the activity that picked them. The shell installs [factory] for the
 * worlds that are not live yet (a persisted document URI after process death).
 */
object FileWorlds {
    private class Index(val byId: Map<String, AppWorld>) {
        val all: List<AppWorld> = byId.values.toList()
    }
    private var index by mutableStateOf(Index(emptyMap()))

    @Volatile
    var defaultId: String = "app"
        private set

    @Volatile
    var factory: ((String) -> AppWorld?)? = null

    @Synchronized
    fun install(world: AppWorld, default: Boolean = false) {
        if (index.byId[world.id] !== world) index = Index(index.byId + (world.id to world))
        if (default) defaultId = world.id
    }

    fun find(id: String): AppWorld? {
        index.byId[id]?.let { return it }
        val built = factory?.invoke(id) ?: return null
        return synchronized(this) {
            index.byId[id] ?: built.also { index = Index(index.byId + (id to it)) }
        }
    }

    fun app(): AppWorld? = find(defaultId)

    /** One immutable generation of world identities. */
    fun snapshot(): List<AppWorld> = index.all

    /** Publish every world together; readers never see a half-replaced generation. */
    @Synchronized
    fun replace(replacement: List<AppWorld>) {
        val byId = replacement.associateBy { it.id }
        require(byId.size == replacement.size)
        index = Index(byId)
    }
}
