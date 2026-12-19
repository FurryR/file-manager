package io.furryr.addon.browser.http

import io.furryr.file.core.source.FileSource
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** HEAD-only facts: enough to decide page vs file without a body request. */
internal data class HttpHead(
    val mime: String?,
    val size: Long,
    val fileName: String?,
)

/** Response facts needed by a remote node; resolved once per URL. */
internal class HttpMeta(
    val size: Long,
    val mime: String?,
    val seekable: Boolean,
    val head: ByteArray,
    val fileName: String?,
    val etag: String? = null,
    val lastModified: String? = null,
)

/**
 * Probe results, shared process-wide.
 *
 * The renderer asks for the facts, then the forward provider asks again to
 * answer `getType`/`query` for the viewer. A short cache turns those repeats
 * into one request pair without hiding a fresh response for long.
 */
internal object HttpFacts {
    private const val PROBE_BYTES = 8 * 1024
    private const val CACHE_TTL_MS = 30_000L
    private const val CACHE_ENTRIES = 32

    private data class Cached(val at: Long, val meta: HttpMeta)
    private data class HeadCached(val at: Long, val head: HttpHead?)

    private val cache = object : LinkedHashMap<String, Cached>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?): Boolean =
            size > CACHE_ENTRIES
    }

    /** HEAD facts are reused by the full probe and by `getType`/`query`. */
    private val headCache = object : LinkedHashMap<String, HeadCached>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HeadCached>?): Boolean =
            size > CACHE_ENTRIES
    }

    fun head(url: String, headers: Map<String, String>): HttpHead? {
        val now = System.currentTimeMillis()
        synchronized(headCache) {
            headCache[url]?.let {
                if (now - it.at <= CACHE_TTL_MS) return it.head
            }
        }
        val facts = headNetwork(url, headers)
        synchronized(headCache) { headCache[url] = HeadCached(now, facts) }
        return facts
    }

    fun probe(url: String, headers: Map<String, String>): HttpMeta {
        val now = System.currentTimeMillis()
        synchronized(cache) {
            cache[url]?.let {
                if (now - it.at <= CACHE_TTL_MS) return it.meta
            }
        }
        val meta = probeNetwork(url, headers)
        synchronized(cache) { cache[url] = Cached(now, meta) }
        return meta
    }

    /** HEAD is cheap and many servers report everything needed here. */
    private fun headNetwork(url: String, headers: Map<String, String>): HttpHead? {
        var facts: HttpHead? = null
        runCatching {
            val connection = WebRequest.connection(url, "HEAD", headers)
            try {
                val code = connection.responseCode
                if (code in 200..299) {
                    facts = HttpHead(
                        mime = WebRequest.normalizeMime(connection.contentType),
                        size = connection.contentLengthLong,
                        fileName = WebRequest.fileName(
                            connection.getHeaderField("Content-Disposition"),
                        ),
                    )
                }
            } finally {
                connection.disconnect()
            }
        }
        return facts
    }

    private fun probeNetwork(url: String, headers: Map<String, String>): HttpMeta {
        val facts = head(url, headers)
        var size = facts?.size ?: -1L
        var mime = facts?.mime
        var fileName = facts?.fileName
        var rangeStatus = 0
        var total: Long? = null
        var head = ByteArray(0)
        var etag: String? = null
        var lastModified: String? = null

        // A small ranged GET both validates range support and supplies the
        // first bytes for magic-byte sniffing. Its headers win over HEAD:
        // a redirect may land on a different representation.
        runCatching {
            val connection = WebRequest.connection(
                url,
                "GET",
                headers,
                "bytes=0-${PROBE_BYTES - 1}",
            )
            try {
                rangeStatus = connection.responseCode
                mime = WebRequest.normalizeMime(connection.contentType) ?: mime
                if (fileName == null) {
                    fileName = WebRequest.fileName(
                        connection.getHeaderField("Content-Disposition"),
                    )
                }
                if (size < 0) size = connection.contentLengthLong
                etag = connection.getHeaderField("ETag")
                lastModified = connection.getHeaderField("Last-Modified")
                if (rangeStatus == HttpURLConnection.HTTP_PARTIAL) {
                    total = parseContentRangeTotal(
                        connection.getHeaderField("Content-Range"),
                    )
                }
                head = readHead(connection.inputStream, PROBE_BYTES)
            } finally {
                connection.disconnect()
            }
        }

        val exactSize = total ?: size
        val seekable = rangeStatus == HttpURLConnection.HTTP_PARTIAL &&
            exactSize > 0L
        return HttpMeta(
            size = exactSize,
            mime = mime,
            seekable = seekable,
            head = head,
            fileName = fileName,
            etag = etag,
            lastModified = lastModified,
        )
    }

    fun openStream(url: String, headers: Map<String, String>): InputStream =
        WebRequest.connection(url, "GET", headers).inputStream

    private fun parseContentRangeTotal(value: String?): Long? {
        if (value == null) return null
        val slash = value.lastIndexOf('/')
        if (slash < 0 || slash == value.lastIndex) return null
        return value.substring(slash + 1).trim().toLongOrNull()
    }

    private fun readHead(stream: InputStream, limit: Int): ByteArray {
        val buffer = ByteArray(limit)
        var filled = 0
        while (filled < limit) {
            val read = stream.read(buffer, filled, limit - filled)
            if (read <= 0) break
            filled += read
        }
        return if (filled == limit) buffer else buffer.copyOf(filled)
    }
}

/**
 * Positional reader over HTTP range requests. Blocks are cached so opening a
 * zip reads its central directory once instead of per entry, and a large
 * preview only transfers the requested window.
 */
internal class HttpRangeSource(
    private val url: String,
    override val size: Long,
    private val headers: Map<String, String> = emptyMap(),
    name: String = "",
    threads: Int = WebTransfers.blockThreads,
    private val cache: HttpBlockCache? = null,
    private val validator: String? = null,
) : FileSource() {
    override val readable: Boolean get() = true
    override val writable: Boolean get() = false
    override val seekable: Boolean get() = true
    override val absolutePath: String? get() = url

    private val lock = Any()
    private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > CACHE_BLOCKS
    }

    /** Blocks already being fetched, so two readers never request one twice. */
    private val pending = HashMap<Long, Future<ByteArray>>()
    private val workers = Executors.newFixedThreadPool(threads.coerceAtLeast(1)) { runnable ->
        Thread(runnable, "http-range-block").apply { isDaemon = true }
    }

    /** Blocks fetched beyond the current one; a sequential copy keeps them busy. */
    private val readAhead = minOf(threads, CACHE_BLOCKS - 1).coerceAtLeast(0)
    private val transfer = WebTransfers.open(url, size, name, onDemand = true)
    /** `If-Range` value: a cached block is only reused while the file matches it. */
    private val rangeGuard: Map<String, String> =
        validator?.takeIf { it.isNotBlank() }?.let { headers + ("If-Range" to it) } ?: headers

    override fun readAt(offset: Long, len: Int): ByteArray {
        if (len <= 0 || offset >= size) return ByteArray(0)
        val want = minOf(len.toLong(), size - offset).toInt()
        val first = offset / BLOCK_SIZE
        val last = (offset + want - 1) / BLOCK_SIZE
        // Submit every missing block of this read at once, then wait for them
        // together: a full-block read is a copy chunk, and its latency overlaps
        // instead of being paid twice.
        val waits = ArrayList<Future<ByteArray>>(4)
        for (index in first..last) {
            if (cached(index) != null) continue
            waits += requestBlock(index)
        }
        if (want >= BLOCK_SIZE && readAhead > 0) {
            val ahead = minOf(last + readAhead, (size - 1) / BLOCK_SIZE)
            var index = last + 1
            while (index <= ahead) {
                if (cached(index) == null) requestBlock(index)
                index++
            }
        }
        for (task in waits) await(task)
        val out = ByteArray(want)
        var filled = 0
        while (filled < want) {
            val absolute = offset + filled
            val index = absolute / BLOCK_SIZE
            val block = cached(index) ?: throw IOException("range block $index was not fetched")
            val startInBlock = (absolute % BLOCK_SIZE).toInt()
            val take = minOf(block.size - startInBlock, want - filled)
            // Every cached block is complete. A short one would shift the
            // following bytes into the gap, so treat it as an I/O failure.
            if (take <= 0) throw IOException("short range block $index")
            System.arraycopy(block, startInBlock, out, filled, take)
            filled += take
        }
        return out
    }

    override fun writeAt(offset: Long, data: ByteArray) =
        throw UnsupportedOperationException("web resources are read-only")

    override fun seek(position: Long) {
        require(position >= 0) { "negative seek" }
    }

    override fun truncate(newSize: Long) =
        throw UnsupportedOperationException("web resources are read-only")

    override fun close() {
        synchronized(lock) {
            blocks.clear()
            pending.clear()
        }
        workers.shutdownNow()
        WebTransfers.close(transfer)
    }

    private fun cached(index: Long): ByteArray? {
        synchronized(lock) { blocks[index] }?.let { return it }
        val stored = cache?.read(index) ?: return null
        synchronized(lock) { blocks[index] = stored }
        return stored
    }

    /** Fetch [index] on the worker pool, sharing an in-flight request. */
    private fun requestBlock(index: Long): Future<ByteArray> = synchronized(lock) {
        pending[index] ?: workers.submit<ByteArray> {
            try {
                val bytes = fetchBlock(index)
                synchronized(lock) { blocks[index] = bytes }
                cache?.write(index, bytes)
                bytes
            } finally {
                synchronized(lock) { pending.remove(index) }
            }
        }.also { pending[index] = it }
    }

    private fun await(task: Future<ByteArray>) {
        try {
            task.get()
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("download interrupted", interrupted)
        } catch (cancelled: CancellationException) {
            throw IOException("download cancelled", cancelled)
        }
    }

    private fun fetchBlock(index: Long): ByteArray {
        val start = index * BLOCK_SIZE
        val end = minOf(start + BLOCK_SIZE, size) - 1
        if (end < start) return ByteArray(0)
        WebTransfers.readStarted(transfer)
        var connection: HttpURLConnection? = null
        var complete = false
        try {
            connection = WebRequest.connection(url, "GET", rangeGuard, "bytes=$start-$end")
            val code = connection.responseCode
            // A 200 means the server ignored the range: the validator no longer
            // matches, so every stored block may belong to another version.
            if (code == HttpURLConnection.HTTP_OK) {
                synchronized(lock) { blocks.clear() }
                cache?.clear()
                throw IOException("remote file changed while downloading")
            }
            // `readAt` clamps every request to the advertised size, so a 416
            // here means the server no longer agrees with it.
            if (code != HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("server stopped honouring byte ranges ($code)")
            }
            val expected = (end - start + 1).toInt()
            val bytes = ByteArray(expected)
            var filled = 0
            connection.inputStream.use { stream ->
                while (filled < expected) {
                    val read = stream.read(bytes, filled, expected - filled)
                    if (read <= 0) break
                    filled += read
                    WebTransfers.advance(transfer, read)
                }
            }
            // A short body is a server/proxy failure, not EOF, and must never
            // be cached: later reads would splice the next block into the gap.
            if (filled != expected) {
                throw IOException("short range response: expected $expected, got $filled")
            }
            complete = true
            return bytes
        } finally {
            WebTransfers.readFinished(transfer)
            // A fully drained body returns the socket to the pool, so the next
            // block reuses the same TLS connection. Disconnecting here instead
            // cost one TCP+TLS handshake per block, and a sequential copy then
            // ran at block size divided by the request latency.
            if (!complete) connection?.disconnect()
        }
    }

    private companion object {
        const val BLOCK_SIZE = 256L * 1024L
        const val CACHE_BLOCKS = 24
    }
}

/**
 * Stream-only HTTP body (server ignored `Range`) reported to [WebTransfers] as
 * a full download.
 *
 * One pump thread drains the body into a bounded buffer, so the socket keeps
 * running at wire speed while [readAt] hands back only what arrived: a fast
 * link fills the whole request, a slow one returns each slice as it lands
 * instead of stalling on a fixed fill. [WebTransfers] gating happens on the
 * pump read, so pause, cancel and the download limits still apply.
 */
internal class HttpStreamSource(
    private val stream: InputStream,
    override val size: Long,
    private val url: String,
    name: String,
) : FileSource() {
    private val transfer = WebTransfers.open(url, size, name, onDemand = false)
    private val lock = Object()
    private val buffered = ArrayDeque<ByteArray>()
    private var bufferedBytes = 0
    private var position = 0L
    private var endOfStream = false
    private var failure: Throwable? = null
    private var closed = false

    private val pump = Thread({
        val chunk = ByteArray(PUMP_CHUNK)
        try {
            while (true) {
                WebTransfers.readStarted(transfer)
                val read = try {
                    stream.read(chunk, 0, chunk.size)
                } finally {
                    WebTransfers.readFinished(transfer)
                }
                if (read <= 0) break
                WebTransfers.advance(transfer, read)
                val stopped = synchronized(lock) {
                    while (bufferedBytes >= BUFFER_LIMIT && !closed) awaitLock()
                    if (closed) {
                        true
                    } else {
                        buffered.addLast(chunk.copyOf(read))
                        bufferedBytes += read
                        wakeLocked()
                        false
                    }
                }
                if (stopped) break
            }
        } catch (failure: Throwable) {
            synchronized(lock) { this.failure = failure }
        } finally {
            synchronized(lock) {
                endOfStream = true
                wakeLocked()
            }
        }
    }, "http-stream-pump").apply { isDaemon = true }

    init {
        pump.start()
    }

    override val readable: Boolean get() = true
    override val writable: Boolean get() = false
    override val seekable: Boolean get() = false
    override val absolutePath: String? get() = url

    override fun readAt(offset: Long, len: Int): ByteArray {
        require(offset == position) { "stream source only supports sequential reads" }
        if (len <= 0) return ByteArray(0)
        synchronized(lock) {
            while (bufferedBytes == 0 && failure == null && !endOfStream && !closed) awaitLock()
            if (closed) throw IOException("stream closed")
            if (bufferedBytes == 0) {
                failure?.let { throw it }
                return ByteArray(0)
            }
            val out = ByteArray(minOf(len, maxOf(bufferedBytes, PUMP_CHUNK)))
            var filled = drainLocked(out)
            // Wait out the rest of the period, then hand back whatever landed.
            val deadline = System.nanoTime() + READ_WINDOW_NS
            while (filled < out.size && failure == null && !endOfStream) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                awaitLock(remaining / 1_000_000L, (remaining % 1_000_000L).toInt())
                if (bufferedBytes == 0) continue
                filled += drainLocked(out, filled)
            }
            if (filled == 0) failure?.let { throw it }
            position += filled
            return out.copyOf(filled)
        }
    }

    /** Move buffered bytes into [out] from [at]; the caller holds [lock]. */
    private fun drainLocked(out: ByteArray, at: Int = 0): Int {
        var filled = at
        while (filled < out.size && buffered.isNotEmpty()) {
            val head = buffered.first()
            val take = minOf(head.size, out.size - filled)
            System.arraycopy(head, 0, out, filled, take)
            filled += take
            bufferedBytes -= take
            buffered.removeFirst()
            if (take < head.size) buffered.addFirst(head.copyOfRange(take, head.size))
        }
        wakeLocked()
        return filled
    }

    private fun awaitLock() {
        try {
            (lock as Object).wait()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("stream read interrupted", interrupted)
        }
    }

    private fun awaitLock(millis: Long, nanos: Int) {
        try {
            (lock as Object).wait(millis, nanos)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("stream read interrupted", interrupted)
        }
    }

    private fun wakeLocked() {
        (lock as Object).notifyAll()
    }

    override fun writeAt(offset: Long, data: ByteArray) =
        throw UnsupportedOperationException("web resources are read-only")

    override fun seek(position: Long) =
        throw UnsupportedOperationException("stream is not seekable")

    override fun truncate(newSize: Long) =
        throw UnsupportedOperationException("web resources are read-only")

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            wakeLocked()
        }
        runCatching { stream.close() }
        WebTransfers.close(transfer)
    }

    private companion object {
        const val PUMP_CHUNK = 64 * 1024
        const val BUFFER_LIMIT = 1024 * 1024
        /** How long one read may wait for more of the requested length. */
        const val READ_WINDOW_NS = 100_000_000L
    }
}
