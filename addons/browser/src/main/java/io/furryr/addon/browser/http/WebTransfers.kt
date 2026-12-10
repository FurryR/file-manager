package io.furryr.addon.browser.http

import android.util.Log
import io.furryr.file.addon.api.TransferAccess
import io.furryr.file.addon.api.TransferProgress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    private var lastPublishedAt = 0L
    private var lastServiceAt = 0L
    private var publishScheduled = false
    private val publisher = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "web-transfer-publish").apply { isDaemon = true }
    }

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
        publish(force = true)
        value
    }

    fun close(id: Long) {
        synchronized(lock) {
            entries.remove(id)
            publish(force = true)
        }
    }

    fun readStarted(id: Long) {
        var ensure = false
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.reading++
            entry.updatedAt = System.nanoTime()
            val now = System.nanoTime()
            ensure = now - lastServiceAt >= SERVICE_INTERVAL_NS
            if (ensure) lastServiceAt = now
            publish(force = false)
        }
        if (ensure) ensureService()
    }

    /** Count bytes that arrived; the caller clamps at the handle's total. */
    fun advance(id: Long, bytes: Int) {
        if (bytes <= 0) return
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.fetchedBytes += bytes
            entry.updatedAt = System.nanoTime()
            publish(force = false)
        }
    }

    fun readFinished(id: Long) {
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.reading = (entry.reading - 1).coerceAtLeast(0)
            publish(force = false)
        }
    }

    private fun ensureService() {
        val starter = TransferAccess.ensureRunning ?: return
        runCatching { starter() }
            .onFailure { Log.w("WebTransfers", "foreground transfer service start failed", it) }
    }

    /** Caller holds [lock]. Progress is coalesced so range reads cannot flood the UI. */
    private fun publish(force: Boolean) {
        val now = System.nanoTime()
        if (force || now - lastPublishedAt >= PUBLISH_INTERVAL_NS) {
            flush()
            return
        }
        if (publishScheduled) return
        publishScheduled = true
        val delay = (PUBLISH_INTERVAL_NS - (now - lastPublishedAt)) / 1_000_000
        publisher.schedule({
            synchronized(lock) {
                publishScheduled = false
                flush()
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    /** Caller holds [lock]. */
    private fun flush() {
        lastPublishedAt = System.nanoTime()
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

    private const val PUBLISH_INTERVAL_NS = 100_000_000L
    private const val SERVICE_INTERVAL_NS = 5_000_000_000L
}
