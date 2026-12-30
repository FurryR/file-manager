package io.furryr.addon.browser.http

import io.furryr.file.addon.api.RemoteTransfer
import io.furryr.file.addon.api.RemoteTransfers
import kotlinx.coroutines.flow.StateFlow

internal typealias BrowserTransfer = RemoteTransfer

/** Browser-side view of the shared remote transfer registry. */
internal object WebTransfers {
    val progress: StateFlow<List<BrowserTransfer>> get() = RemoteTransfers.progress
    var startService: (() -> Unit)?
        get() = RemoteTransfers.startService
        set(value) { RemoteTransfers.startService = value }

    fun open(url: String, totalBytes: Long, name: String, onDemand: Boolean): Long =
        RemoteTransfers.open(url, totalBytes, name, onDemand)

    fun close(id: Long) = RemoteTransfers.close(id)
    fun setThreads(value: Int) = RemoteTransfers.setThreads(value)
    fun setFiles(value: Int) = RemoteTransfers.setFiles(value)
    val blockThreads: Int get() = RemoteTransfers.blockThreads
    fun pause(id: Long) = RemoteTransfers.pause(id)
    fun resume(id: Long) = RemoteTransfers.resume(id)
    fun onCancel(id: Long, action: () -> Unit) = RemoteTransfers.onCancel(id, action)
    fun cancel(id: Long) = RemoteTransfers.cancel(id)
    fun checkActive(id: Long) = RemoteTransfers.checkActive(id)
    fun readStarted(id: Long) = RemoteTransfers.readStarted(id)
    fun advance(id: Long, bytes: Int) = RemoteTransfers.advance(id, bytes)
    fun readFinished(id: Long) = RemoteTransfers.readFinished(id)
}
