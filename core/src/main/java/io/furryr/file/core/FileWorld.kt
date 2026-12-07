package io.furryr.file.core

/**
 * One independent file world: a [Vfs] route table, its structural [Proxies],
 * and node operations that resolve through it.
 *
 * The file manager and a picker each own a world. They share process services
 * (the daemon, location stores, SSH connection caches) but never registrations:
 * a provider, proxy or default provider added to one world is invisible to the
 * other.
 *
 * Each addon's registration is journaled per owner. The world objects record
 * the inverse of their own mutations into [WorldMutations], so an addon adds
 * and removes routes without describing itself; an owner leaving the
 * generation replays its journal backwards.
 */
class FileWorld(
    val vfs: Vfs = Vfs(),
) {
    val proxies: Proxies get() = vfs.proxies
    val nodeOps: NodeOps = NodeOps(vfs)

    private val journals = mutableMapOf<String, MutableList<() -> Unit>>()

    /** Runs one owner's world registration and journals every mutation. */
    fun contribute(owner: String, block: () -> Unit) {
        val journal = synchronized(this) { journals.getOrPut(owner) { mutableListOf() } }
        WorldMutations.recording(journal, block)
    }

    /** Replays [owner]'s journal backwards; unrelated owners are untouched. */
    fun removeContribution(owner: String) {
        val journal = synchronized(this) { journals.remove(owner) } ?: return
        var failure: Throwable? = null
        journal.asReversed().forEach { undo ->
            try {
                undo()
            } catch (error: Throwable) {
                if (failure == null) failure = error else failure?.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }
}
