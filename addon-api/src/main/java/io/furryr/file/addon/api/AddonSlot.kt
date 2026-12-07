package io.furryr.file.addon.api

import kotlin.reflect.KProperty

/**
 * A process-wide seam that remembers how to undo its own writes.
 *
 * Cross-addon globals (`HubActions`, `AgentEnvironment`, a manager's service
 * intent) are process state, not world state: a module that sets one has to
 * leave it exactly as it found it when the generation drops it. Declaring the
 * seam as a slot makes that automatic — a plain `var ... by AddonSlot(null)`
 * keeps every call site unchanged and journals the previous value while an
 * addon registration or lifecycle start is running. Replaying the journal puts
 * it back unless somebody else has written since.
 *
 * Writes outside a registration scope are not journaled: they are ordinary
 * runtime state, visible until the process ends.
 */
class AddonSlot<T>(initial: T) {
    @Volatile
    private var current: T = initial

    fun get(): T = current

    fun set(next: T) {
        val previous = current
        current = next
        AddonSlots.record { if (current === next) current = previous }
    }

    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = current

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = set(value)
}

/**
 * The ambient journal an addon's registration writes into.
 *
 * Thread-confined on purpose: registration is one synchronous call on one
 * thread, and a callback that a module launches later is runtime state, not a
 * declaration. Slot writes from background work therefore do not leak into
 * another module's registration.
 */
object AddonSlots {
    private val journal = ThreadLocal<MutableList<() -> Unit>?>()
    private val opened = ThreadLocal<MutableList<() -> Unit>?>()

    /** Runs [block] with every slot write appended to [log]. */
    fun <T> scoped(log: MutableList<() -> Unit>, block: () -> T): T {
        begin(log)
        try {
            return block()
        } finally {
            end()
        }
    }

    /** Opens the journal for a non-lambda scope, such as a suspend lifecycle start. */
    fun begin(log: MutableList<() -> Unit>) {
        opened.set(journal.get())
        journal.set(log)
    }

    /** Restores the journal that was open before [begin]. */
    fun end() {
        journal.set(opened.get())
        opened.remove()
    }

    internal fun record(undo: () -> Unit) {
        journal.get()?.add(undo)
    }

    /** Replays [log] backwards, continuing past a failing undo. */
    fun replay(log: List<() -> Unit>) {
        var failure: Throwable? = null
        for (undo in log.asReversed()) {
            try {
                undo()
            } catch (error: Throwable) {
                if (error is VirtualMachineError || error is ThreadDeath) throw error
                if (failure == null) failure = error else failure?.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }
}
