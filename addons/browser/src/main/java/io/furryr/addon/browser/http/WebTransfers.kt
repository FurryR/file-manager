package io.furryr.addon.browser.http

import android.util.Log
import io.furryr.addon.browser.http.BrowserTransfer
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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
/** One live HTTP handle, as the download list and the shell strip show it. */
internal data class BrowserTransfer(
    val id: Long,
    val url: String,
    val name: String,
    val onDemand: Boolean,
    val fetchedBytes: Long,
    val totalBytes: Long,
    val reading: Int,
    val updatedAt: Long,
    val paused: Boolean = false,
)

/**
 * Process-wide HTTP transfer registry.
 */
internal object WebTransfers {
    private val state = MutableStateFlow<List<BrowserTransfer>>(emptyList())

    /** The live handles; consumed by the download page and the notification service. */
    val progress: StateFlow<List<BrowserTransfer>> = state

    /** Installed by the browser addon; starts the foreground transfer service. */
    var startService: (() -> Unit)? = null

    private class Entry(
        val id: Long,
        val url: String,
        val name: String,
        val onDemand: Boolean,
        val totalBytes: Long,
        var fetchedBytes: Long = 0L,
        var reading: Int = 0,
        var paused: Boolean = false,
        var cancelled: Boolean = false,
        var cancelRead: (() -> Unit)? = null,
        var updatedAt: Long = System.nanoTime(),
    )

    private val lock = Any()
    private val entries = LinkedHashMap<Long, Entry>()
    private var nextId = 1L

    /** Parallel block reads inside one file. */
    private var threads = 4

    /** Files allowed to read at the same time; the rest wait in [readStarted]. */
    private var files = 3
    private val activeFiles = HashSet<Long>()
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
            entries.remove(id)?.cancelled = true
            activeFiles -= id
            (lock as Object).notifyAll()
            publish(force = true)
        }
    }

    /** Parallel block reads inside one file. New handles pick the value up. */
    fun setThreads(value: Int) {
        synchronized(lock) {
            threads = value.coerceIn(1, 16)
            (lock as Object).notifyAll()
        }
    }

    /** Files allowed to download at once; further handles wait for a slot. */
    fun setFiles(value: Int) {
        synchronized(lock) {
            files = value.coerceIn(1, 8)
            (lock as Object).notifyAll()
        }
    }

    /** Snapshot for a new range handle's worker pool. */
    val blockThreads: Int get() = synchronized(lock) { threads }

    fun pause(id: Long) {
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.paused = true
            publish(force = true)
        }
    }

    fun resume(id: Long) {
        synchronized(lock) {
            val entry = entries[id] ?: return
            entry.paused = false
            (lock as Object).notifyAll()
            publish(force = true)
        }
    }

    fun onCancel(id: Long, action: () -> Unit) {
        synchronized(lock) {
            val entry = entries[id]
            if (entry != null && !entry.cancelled) {
                entry.cancelRead = action
                return
            }
        }
        action()
    }

    fun cancel(id: Long) {
        val cancelRead = synchronized(lock) {
            val entry = entries[id] ?: return
            if (entry.cancelled) return
            entry.cancelled = true
            entry.paused = false
            activeFiles -= id
            (lock as Object).notifyAll()
            publish(force = true)
            entry.cancelRead
        }
        // Closing a network stream can block. Never do it on the download screen's thread.
        if (cancelRead != null) Thread({ cancelRead() }, "http-cancel").start()
    }

    fun checkActive(id: Long) {
        synchronized(lock) {
            if (entries[id]?.cancelled != false) throw IOException("download cancelled")
        }
    }

    fun readStarted(id: Long) {
        var ensure = false
        synchronized(lock) {
            val entry = entries[id] ?: throw IOException("download closed")
            while (true) {
                if (entries[id] !== entry || entry.cancelled) {
                    throw IOException("download cancelled")
                }
                if (entry.paused) {
                    awaitLock()
                    continue
                }
                if (entry.reading >= threads) {
                    awaitLock()
                    continue
                }
                // A handle that is not reading yet takes one of the file slots,
                // so the file limit bounds downloads, not blocks in flight.
                if (entry.reading == 0 && activeFiles.size >= files) {
                    awaitLock()
                    continue
                }
                break
            }
            if (entry.reading == 0) activeFiles += id
            entry.reading++
            entry.updatedAt = System.nanoTime()
            val now = System.nanoTime()
            ensure = now - lastServiceAt >= SERVICE_INTERVAL_NS
            if (ensure) lastServiceAt = now
            publish(force = false)
        }
        if (ensure) ensureService()
    }

    /** Caller holds [lock]; releases it while waiting for a permit or a resume. */
    private fun awaitLock() {
        try {
            (lock as Object).wait()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("download interrupted", interrupted)
        }
    }

    /** Count bytes that arrived; the caller clamps at the handle's total. */
    fun advance(id: Long, bytes: Int) {
        if (bytes <= 0) return
        synchronized(lock) {
            val entry = entries[id] ?: throw IOException("download closed")
            if (entry.cancelled) throw IOException("download cancelled")
            entry.fetchedBytes += bytes
            entry.updatedAt = System.nanoTime()
            publish(force = false)
        }
    }

    fun readFinished(id: Long) {
        synchronized(lock) {
            val entry = entries[id]
            if (entry != null) {
                entry.reading = (entry.reading - 1).coerceAtLeast(0)
                if (entry.reading == 0) activeFiles -= id
                publish(force = false)
            }
            (lock as Object).notifyAll()
        }
    }

    private fun ensureService() {
        val starter = startService ?: return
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
        state.value = entries.values.filter { !it.cancelled }.map {
            BrowserTransfer(
                id = it.id,
                url = it.url,
                name = it.name,
                onDemand = it.onDemand,
                fetchedBytes = if (it.totalBytes > 0) minOf(it.fetchedBytes, it.totalBytes) else it.fetchedBytes,
                totalBytes = it.totalBytes,
                reading = it.reading,
                updatedAt = it.updatedAt,
                paused = it.paused,
            )
        }
    }

    private const val PUBLISH_INTERVAL_NS = 100_000_000L
    private const val SERVICE_INTERVAL_NS = 5_000_000_000L
}
