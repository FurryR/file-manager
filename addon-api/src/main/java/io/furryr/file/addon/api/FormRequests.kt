package io.furryr.file.addon.api

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/** An addon asks the shell to show one of its [Form]s. */
object FormRequests {
    private val pending = Channel<String>(Channel.CONFLATED)
    val requests = pending.receiveAsFlow()

    fun open(formId: String) {
        pending.trySend(formId)
    }
}
