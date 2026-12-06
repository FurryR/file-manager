package io.furryr.addon.container.api

/**
 * One container as the shell lists it.
 *
 * The neutral summary keeps the app away from the container module's model:
 * the id is the directory name, [backend] is `proot` or `chroot`.
 */
data class ContainerSummary(
    val name: String,
    val backend: String,
    val state: String,
    val running: Boolean = false,
)

/**
 * Container lifecycle operations, exported by the container addon.
 *
 * Addon consumers resolve this lifecycle seam through their scoped registration
 * context.
 */
interface ContainerApi {
    fun list(): Result<List<ContainerSummary>>
    fun get(name: String): ContainerSummary?
    fun runtimeId(name: String): String
    fun startResolverWatch()

    /** Provider spelling for the container root and one named container. */
    fun rootAddress(): String
    fun address(name: String): String
    fun isContainerAddress(address: String): Boolean

    suspend fun create(
        name: String,
        imageRef: String,
        backend: String,
        progress: ((Long, Long) -> Unit)? = null,
    ): Result<Unit>

    suspend fun rename(oldName: String, newName: String): Result<Unit>
    suspend fun delete(name: String): Result<Unit>

    /** Caller-root resolution for an authenticated hub container id. */
    fun callerRoot(containerId: String): io.furryr.addon.daemon.api.HubCallerRoot

    /** Reveal a caller-relative path in the selected target. */
    fun revealPath(path: String, root: io.furryr.addon.daemon.api.HubCallerRoot): String

    /** Resolve a caller-relative cwd for a shell in [target]. */
    fun terminalPath(path: String, target: String, isDirectory: Boolean): String

    fun workingDirectory(
        root: io.furryr.addon.daemon.api.HubCallerRoot,
        target: String,
        path: String,
    ): String
}
