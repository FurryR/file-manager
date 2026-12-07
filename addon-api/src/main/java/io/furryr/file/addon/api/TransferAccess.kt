package io.furryr.file.addon.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One live remote handle, as the shell's transfer strip shows it. */
data class TransferProgress(
    val id: Long,
    val url: String,
    val name: String,
    val onDemand: Boolean,
    val fetchedBytes: Long,
    val totalBytes: Long,
    val reading: Int,
    val updatedAt: Long,
)

/**
 * Generic transfer surface. The web addon owns the HTTP provider and the
 * foreground service; the shell only observes progress and asks for the
 * process to stay alive while a handle is being read.
 */
object TransferAccess {
    private val state = MutableStateFlow<List<TransferProgress>>(emptyList())

    val progress: StateFlow<List<TransferProgress>> = state

    fun publish(transfers: List<TransferProgress>) {
        state.value = transfers
    }

    /** Null until the provider addon is committed in the published generation. */
    val ensureRunning: (() -> Unit)? get() = AddonBindings.get(TransferStarter::class.java)?.start
}
