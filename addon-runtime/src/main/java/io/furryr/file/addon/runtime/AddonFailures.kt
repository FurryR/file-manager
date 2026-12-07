package io.furryr.file.addon.runtime

/** Catastrophic VM faults are not recoverable addon failures. */
internal fun Throwable.rethrowFatal(cancellation: Boolean = true) {
    var failure: Throwable? = this
    while (failure != null) {
        if (failure is VirtualMachineError || failure is ThreadDeath || cancellation && failure is kotlinx.coroutines.CancellationException) throw failure
        failure = if (failure is java.lang.reflect.InvocationTargetException || failure is ExceptionInInitializerError) failure.cause else null
    }
}

class AddonWorldException(val owner: String, cause: Throwable) :
    RuntimeException("Addon $owner failed while building a world: ${cause.message}", cause)

internal class AddonPreparationException(val owner: String, cause: Throwable) :
    RuntimeException("Cannot prepare addon $owner: ${cause.message}", cause)

/** Host UI/worlds participate in one frozen generation transition. */
interface AddonReloadParticipant {
    suspend fun prepare(registry: io.furryr.file.addon.AddonRegistry)
    suspend fun stop()
    fun publish()
    suspend fun rollback()
}
