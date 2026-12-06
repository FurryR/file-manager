package io.furryr.file.addon.api

/** A plugin-owned workload that keeps the process in the foreground while active. */
interface RuntimeWork {
    /** Number of active instances; zero does not remove this workload's summary. */
    val count: Int
    /** Localized notification summary for the supplied count, including zero. */
    fun summary(count: Int): String
    fun stop()
    fun addChangeListener(listener: () -> Unit)
    fun removeChangeListener(listener: () -> Unit)
}
