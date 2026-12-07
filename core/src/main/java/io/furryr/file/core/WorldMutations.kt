package io.furryr.file.core

/**
 * Ambient undo log for one addon's registration against one world.
 *
 * A world object records the inverse of every mutation it accepts while a log
 * is active. Registration never has to describe itself: `Vfs.register` and
 * `Proxies.register` journal their own undo, and the runtime replays the log
 * backwards when the owner leaves the generation.
 *
 * The log is thread-confined: registration and world construction run
 * synchronously on the thread that opened the scope.
 */
object WorldMutations {
    private val current = ThreadLocal<MutableList<() -> Unit>?>()

    /** Runs [block] with [log] receiving every mutation inverse. */
    fun <T> recording(log: MutableList<() -> Unit>, block: () -> T): T {
        val previous = current.get()
        current.set(log)
        try {
            return block()
        } finally {
            current.set(previous)
        }
    }

    /** Records one inverse; a no-op outside a registration scope. */
    fun record(undo: () -> Unit) {
        current.get()?.add(undo)
    }
}
