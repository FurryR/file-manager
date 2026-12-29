package io.furryr.addon.browser.http

import io.furryr.file.core.source.FileSource
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal data class HttpHead(val mime: String?, val size: Long, val fileName: String?)

private val contentRange = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)

/** Only a complete, identity-encoded response for the exact requested interval is usable. */
private fun HttpURLConnection.rangeSize(start: Long, end: Long): Long? {
    val value = getHeaderField("Content-Range") ?: return null
    val fields = contentRange.matchEntire(value.trim())?.groupValues ?: return null
    val total = fields[3].toLongOrNull() ?: return null
    if (fields[1].toLongOrNull() != start || fields[2].toLongOrNull() != end || total <= end) return null
    if (contentLengthLong >= 0 && contentLengthLong != end - start + 1) return null
    if (contentEncoding != null && !contentEncoding.equals("identity", true)) return null
    return total
}

private fun HttpURLConnection.cacheable(url: String) = this.url.toString() == url &&
    getHeaderField("Cache-Control")?.contains("no-store", ignoreCase = true) != true

/** Each open establishes its own representation and range validator. */
internal object HttpFacts {
    private data class Cached(val at: Long, val head: HttpHead)
    private val heads = object : LinkedHashMap<String, Cached>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 32
    }

    fun head(url: String, headers: Map<String, String>): HttpHead? {
        val key = WebRequest.cacheKey(url, headers)
        synchronized(heads) {
            heads[key]?.let { if (System.nanoTime() - it.at < 30_000_000_000L) return it.head }
        }
        // HEAD is optional for live pages. A server that rejects it can still serve GET.
        val facts = try {
            val connection = WebRequest.connection(url, "HEAD", headers)
            try {
                if (connection.responseCode !in 200..299) return null
                if (!connection.cacheable(url)) return connection.facts()
                connection.facts()
            } finally { connection.disconnect() }
        } catch (_: IOException) {
            return null
        }
        synchronized(heads) { heads[key] = Cached(System.nanoTime(), facts) }
        return facts
    }

    private fun HttpURLConnection.facts(length: Long = contentLengthLong) = HttpHead(
        WebRequest.normalizeMime(contentType), length, WebRequest.fileName(getHeaderField("Content-Disposition")),
    )

    fun open(url: String, headers: Map<String, String>, cacheDir: File): FileSource {
        val key = WebRequest.cacheKey(url, headers)
        // A server that ignores Range has already sent the real body. Give it directly to the pump.
        for (range in listOf("bytes=0-0", null)) {
            val connection = WebRequest.connection(url, "GET", headers, range)
            var handedOff = false
            try {
                val status = connection.responseCode
                val length = when {
                    status == HttpURLConnection.HTTP_OK -> connection.contentLengthLong
                    range != null && status == HttpURLConnection.HTTP_PARTIAL -> {
                        val total = connection.rangeSize(0, 0) ?: continue
                        connection.inputStream.use { stream ->
                            if (stream.read() < 0 || stream.read() != -1) throw IOException("Invalid HTTP probe body")
                        }
                        total
                    }
                    range != null && status in setOf(400, 403, 405, 416, 501) -> continue
                    else -> throw IOException("HTTP download failed ($status)")
                }
                val facts = connection.facts(length)
                val cacheable = connection.cacheable(url)
                synchronized(heads) {
                    if (cacheable) heads[key] = Cached(System.nanoTime(), facts) else heads.remove(key)
                }
                val name = facts.fileName ?: WebRequest.displayName(url)
                if (status == HttpURLConnection.HTTP_OK) {
                    if (connection.contentEncoding != null && !connection.contentEncoding.equals("identity", true)) {
                        throw IOException("Unexpected HTTP content encoding: ${connection.contentEncoding}")
                    }
                    val source = HttpStreamSource(connection, length, url, name)
                    handedOff = true
                    return source
                }
                // RFC 9110 forbids a weak ETag in If-Range.
                val validator = connection.getHeaderField("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }
                    ?: connection.getHeaderField("Last-Modified")?.takeIf { it.isNotBlank() }
                val cache = validator?.takeIf { cacheable }?.let {
                    HttpBlockCache.trim(cacheDir)
                    HttpBlockCache(cacheDir, key, length, it)
                }
                return HttpRangeSource(url, length, headers, name, cache, validator)
            } finally {
                if (!handedOff) connection.disconnect()
            }
        }
        throw IOException("No usable HTTP response")
    }
}

private const val BLOCK_SIZE = HttpBlockCache.BLOCK_SIZE

/** Positional reads share in-flight requests, but retain their own results across LRU eviction. */
internal class HttpRangeSource(
    private val url: String,
    override val size: Long,
    headers: Map<String, String>,
    name: String,
    private val cache: HttpBlockCache?,
    private val validator: String?,
) : FileSource() {
    override val readable get() = true
    override val writable get() = false
    override val seekable get() = true
    override val absolutePath get() = url

    private val lock = Any()
    private var closed = false
    private var changed = false
    private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 24
    }
    private val pending = HashMap<Long, Future<ByteArray>>()
    private val connections = HashSet<HttpURLConnection>()
    private val threads = WebTransfers.blockThreads
    private val workers = Executors.newFixedThreadPool(threads) { runnable ->
        Thread(runnable, "http-range-block").apply { isDaemon = true }
    }
    private val transfer = WebTransfers.open(url, size, name, onDemand = true)
    private val rangeHeaders = if (validator != null) headers + ("If-Range" to validator) else headers

    init { WebTransfers.onCancel(transfer, ::close) }

    private fun checkOpen() {
        WebTransfers.checkActive(transfer)
        synchronized(lock) {
            if (closed) throw IOException("download closed")
            if (changed) throw IOException("remote file changed while downloading")
        }
    }

    override fun readAt(offset: Long, len: Int): ByteArray {
        require(offset >= 0 && len >= 0)
        checkOpen()
        if (len == 0 || offset >= size) return ByteArray(0)
        val want = minOf(len.toLong(), size - offset).toInt()
        val first = offset / BLOCK_SIZE
        val last = (offset + want - 1) / BLOCK_SIZE
        val out = ByteArray(want)
        var filled = 0
        // Keep only one window of futures, even for a read much larger than the memory cache.
        val window = ArrayDeque<Future<ByteArray>>()
        var next = first
        for (index in first..last) {
            while (next <= last && window.size < threads) window.addLast(requestBlock(next++))
            if (index == last && want >= BLOCK_SIZE) {
                for (ahead in last + 1..minOf(last + threads, (size - 1) / BLOCK_SIZE)) requestBlock(ahead)
            }
            val block = await(window.removeFirst())
            val start = ((offset + filled) % BLOCK_SIZE).toInt()
            val count = minOf(block.size - start, want - filled)
            if (count <= 0) throw IOException("short range block $index")
            System.arraycopy(block, start, out, filled, count)
            filled += count
        }
        checkOpen()
        return out
    }

    private fun requestBlock(index: Long): Future<ByteArray> = synchronized(lock) {
        checkOpen()
        blocks[index]?.let { return CompletableFuture.completedFuture(it) }
        pending[index] ?: workers.submit<ByteArray> {
            try {
                val bytes = cache?.read(index) ?: fetchBlock(index)
                synchronized(lock) {
                    checkOpen()
                    blocks[index] = bytes
                }
                bytes
            } finally {
                synchronized(lock) { pending.remove(index) }
            }
        }.also { pending[index] = it }
    }

    private fun await(task: Future<ByteArray>): ByteArray = try {
        task.get()
    } catch (failure: ExecutionException) {
        throw failure.cause ?: failure
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("download interrupted", interrupted)
    } catch (cancelled: CancellationException) {
        throw IOException("download cancelled", cancelled)
    }

    private fun fetchBlock(index: Long): ByteArray {
        val start = index * BLOCK_SIZE
        val expected = minOf(BLOCK_SIZE, size - start).toInt()
        val end = start + expected - 1
        WebTransfers.readStarted(transfer)
        var active: HttpURLConnection? = null
        var complete = false
        try {
            val connection = WebRequest.connection(url, "GET", rangeHeaders, "bytes=$start-$end") { next ->
                synchronized(lock) {
                    checkOpen()
                    active?.let(connections::remove)
                    connections.add(next)
                    active = next
                }
            }
            val status = connection.responseCode
            val received = connection.getHeaderField(if (validator?.startsWith('"') == true) "ETag" else "Last-Modified")
            if (status == 200 || status == 416 || (status == 206 &&
                    (connection.rangeSize(start, end) != size || (validator != null && received != null && received != validator)))) {
                synchronized(lock) { changed = true; blocks.clear() }
                cache?.clear()
                throw IOException("remote file changed or invalid Content-Range")
            }
            if (status != 206) throw IOException("HTTP range failed ($status)")
            val bytes = ByteArray(expected)
            connection.inputStream.use { stream ->
                var filled = 0
                while (filled < expected) {
                    val read = stream.read(bytes, filled, expected - filled)
                    if (read <= 0) throw IOException("short range response: expected $expected, got $filled")
                    filled += read
                    WebTransfers.advance(transfer, read)
                }
                if (stream.read() != -1) throw IOException("oversized range response")
            }
            complete = true
            // A block may redirect or opt out of storage even if the initial probe did not.
            checkOpen()
            if (cache != null && connection.cacheable(url)) cache.write(index, bytes)
            return bytes
        } finally {
            synchronized(lock) { active?.let(connections::remove) }
            WebTransfers.readFinished(transfer)
            // A fully drained response can reuse the underlying TLS socket.
            if (!complete) active?.disconnect()
        }
    }

    override fun writeAt(offset: Long, data: ByteArray) = throw UnsupportedOperationException("read-only")
    override fun truncate(newSize: Long) = throw UnsupportedOperationException("read-only")
    override fun seek(position: Long) { require(position >= 0); checkOpen() }

    override fun close() {
        val active = synchronized(lock) {
            if (closed) return
            closed = true
            // shutdownNow alone leaves queued Future.get callers waiting indefinitely.
            pending.values.forEach { it.cancel(true) }
            pending.clear()
            blocks.clear()
            connections.toList()
        }
        WebTransfers.close(transfer)
        workers.shutdownNow()
        active.forEach { runCatching { it.disconnect() } }
    }
}

/** Sequential GET with a bounded producer and a short coalescing window for slow links. */
internal class HttpStreamSource(
    private val connection: HttpURLConnection,
    override val size: Long,
    private val url: String,
    name: String,
) : FileSource() {
    override val readable get() = true
    override val writable get() = false
    override val seekable get() = false
    override val absolutePath get() = url

    private val stream = connection.inputStream
    private val transfer = WebTransfers.open(url, size, name, onDemand = false)
    private val lock = Object()
    private val buffered = ArrayDeque<ByteArray>()
    private var bufferedBytes = 0
    private var headOffset = 0
    private var position = 0L
    private var eof = false
    private var failure: Throwable? = null
    private var closed = false
    private val pump = Thread(::pumpBody, "http-stream-pump").apply { isDaemon = true }

    init {
        pump.start()
        WebTransfers.onCancel(transfer, ::close)
    }

    private fun pumpBody() {
        var total = 0L
        val chunk = ByteArray(PUMP_CHUNK)
        try {
            while (true) {
                synchronized(lock) {
                    while (bufferedBytes > BUFFER_LIMIT - PUMP_CHUNK && !closed) lock.wait()
                    if (closed) return
                }
                WebTransfers.readStarted(transfer)
                val read = try { stream.read(chunk) } finally { WebTransfers.readFinished(transfer) }
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (size >= 0 && total > size) throw IOException("oversized HTTP response")
                WebTransfers.advance(transfer, read)
                synchronized(lock) {
                    if (closed) return
                    buffered.addLast(chunk.copyOf(read))
                    bufferedBytes += read
                    lock.notifyAll()
                }
            }
            if (size >= 0 && total != size) throw IOException("short HTTP response: expected $size, got $total")
        } catch (error: Throwable) {
            synchronized(lock) { failure = error }
        } finally {
            synchronized(lock) { eof = true; lock.notifyAll() }
        }
    }

    override fun readAt(offset: Long, len: Int): ByteArray = synchronized(lock) {
        require(offset == position && len >= 0) { "stream source only supports sequential reads" }
        WebTransfers.checkActive(transfer)
        if (len == 0) return ByteArray(0)
        // Never consume a partial chunk before a wait that might be interrupted.
        try {
            while (bufferedBytes == 0 && !eof && !closed) lock.wait()
            val deadline = System.nanoTime() + READ_WINDOW_NS
            while (bufferedBytes < minOf(len, PUMP_CHUNK) && !eof && !closed) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                lock.wait(remaining / 1_000_000, (remaining % 1_000_000).toInt())
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("stream read interrupted", interrupted)
        }
        WebTransfers.checkActive(transfer)
        if (closed) throw IOException("stream closed")
        if (bufferedBytes == 0) failure?.let { throw it }
        val out = ByteArray(minOf(len, bufferedBytes))
        var filled = 0
        while (filled < out.size) {
            val head = buffered.first()
            val count = minOf(head.size - headOffset, out.size - filled)
            System.arraycopy(head, headOffset, out, filled, count)
            filled += count
            headOffset += count
            if (headOffset == head.size) {
                buffered.removeFirst()
                headOffset = 0
            }
        }
        bufferedBytes -= filled
        position += filled
        lock.notifyAll()
        out
    }

    override fun writeAt(offset: Long, data: ByteArray) = throw UnsupportedOperationException("read-only")
    override fun truncate(newSize: Long) = throw UnsupportedOperationException("read-only")
    override fun seek(position: Long) = throw UnsupportedOperationException("stream is not seekable")

    override fun close() {
        val disconnect = synchronized(lock) {
            if (closed) return
            closed = true
            buffered.clear()
            bufferedBytes = 0
            lock.notifyAll()
            !eof || failure != null
        }
        WebTransfers.close(transfer)
        pump.interrupt()
        if (disconnect) runCatching { connection.disconnect() }
        runCatching { stream.close() }
    }

    private companion object {
        const val PUMP_CHUNK = 64 * 1024
        const val BUFFER_LIMIT = 1024 * 1024
        const val READ_WINDOW_NS = 100_000_000L
    }
}
