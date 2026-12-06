package io.furryr.addon.browser.http

import android.util.Log
import io.furryr.file.addon.api.TransferAccess
import io.furryr.file.addon.api.TransferProgress

/**
 * Live block-read progress for remote HTTP(S) handles.
 *
 * A range-backed [HttpRangeSource] registers itself here, reports every network
 * block request and the bytes it delivered, and unregisters on close. The tab
 * bar observes the shared transfer surface and shows the same slim strip it
 * uses for page loads, so a remote archive or viewer read has visible feedback
 * instead of an apparently idle bar.
 *
 * The registry is process-wide: a handle may be opened by the forward provider
 * on behalf of another app while the file-manager UI is still the visible
 * activity. Active reads also keep the browser-owned foreground notification
 * alive through the starter installed when the browser addon registers.
 */
internal object WebTransfers {

    private class Entry(
        val id: Long,
        val url: String,
        val name: String,
        val onDemand: Boolean,
        val totalBytes: Long,
        var fetchedBytes: Long = 0L,
        var reading: Int = 0,
        var updatedAt: Long = System.nanoTime(),
    )

    private val lock = Any()
    private val entries = LinkedHashMap<Long, Entry>()
    private var nextId = 1L

    fun open(
        url: String,
        totalBytes: Long,
        name: String,
        onDemand: Boolean,
    ): Long = synchronized(lock) {
        val value = nextId++
        entries[value] = Entry(
            id = value,
            url = url,
            name = name.ifBlank { WebRequest.displayName(url) },
            onDemand = onDemand,
            totalBytes = totalBytes.coerceAtLeast(0L),
        )
        publish()
        value
    }

    fun close(id: Long) {
        synchronized(lock) {
            entries.remove(id)
            publish()
        }
    }

    fun readStarted(id: Long) {
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.reading++
            entry.updatedAt = System.nanoTime()
            publish()
        }
        ensureService()
    }

    /** Count bytes that arrived; the caller clamps at the handle's total. */
    fun advance(id: Long, bytes: Int) {
        if (bytes <= 0) return
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.fetchedBytes += bytes
            entry.updatedAt = System.nanoTime()
            publish()
        }
        ensureService()
    }

    fun readFinished(id: Long) {
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.reading = (entry.reading - 1).coerceAtLeast(0)
            publish()
        }
    }

    private fun ensureService() {
        val starter = TransferAccess.ensureRunning ?: return
        runCatching { starter() }
            .onFailure { Log.w("WebTransfers", "foreground transfer service start failed", it) }
    }

    /** Caller holds [lock]. */
    private fun publish() {
        TransferAccess.publish(entries.values.map {
            TransferProgress(
                id = it.id,
                url = it.url,
                name = it.name,
                onDemand = it.onDemand,
                fetchedBytes = it.fetchedBytes.coerceAtMost(it.totalBytes.coerceAtLeast(0L)),
                totalBytes = it.totalBytes,
                reading = it.reading,
                updatedAt = it.updatedAt,
            )
        })
    }
}
