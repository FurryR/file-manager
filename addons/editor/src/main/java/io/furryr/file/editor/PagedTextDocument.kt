package io.furryr.file.editor

import io.furryr.file.core.VFile
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.PushbackInputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Incrementally decoded, read-only text with an in-memory line table. Only the decoded cache lives on disk. */
internal class PagedTextDocument private constructor(
    private val file: VFile,
    private val requestedEncoding: TextEncoding?,
    private val textCache: Cache,
) : Closeable {
    lateinit var encoding: TextEncoding
        private set
    @Volatile var lossy = false
        private set
    @Volatile var binary = false
        private set

    private val mutex = Mutex()
    private val closing = AtomicBoolean()
    private var disposed = false
    private var operationContext: CoroutineContext? = null
    private var source: FileSource? = null
    private var reader: PreviewReader? = null
    private val decoded = CharArray(8192)
    private var decodedPosition = 0
    private var decodedLength = 0
    private var skipLf = false
    private var pendingFirst = -1
    private var pendingSecond = -1
    private val fragment = CharArray(FRAGMENT_CHARS)
    private var fragmentLength = 0
    private val bytes = ByteArray((FRAGMENT_CHARS + 1) * 2)
    private var chars = 0L
    private var column = 0L
    private var currentLineStart = 0L
    private var lineStarts = IntArray(1024)
    private var lineColumns = IntArray(1024)
    private var lineTotal = 0
    @Volatile private var publishedLines = 0
    @Volatile private var publishedChars = 0
    private var eof = false
    private var dirty = false

    val isComplete: Boolean get() = eof

    /** Index at least [targetLines] logical lines; stops early at EOF. */
    suspend fun scanTo(targetLines: Int) = access {
        while (!eof && lineTotal < targetLines) scanRow()
        check(chars <= Int.MAX_VALUE) { "Document is too large for the editor" }
        flush()
    }

    suspend fun complete() = scanTo(Int.MAX_VALUE)

    fun lineCount(): Int = publishedLines

    fun columnCount(line: Int): Int =
        if (line in 0 until publishedLines) lineColumns[line] else 0

    fun lineText(line: Int): String {
        if (line !in 0 until publishedLines) return ""
        val start = lineStarts[line]
        return substring(start, start + lineColumns[line])
    }

    fun charIndex(line: Int, column: Int): Int {
        if (line !in 0 until publishedLines) return 0
        return lineStarts[line] + column.coerceIn(0, lineColumns[line])
    }

    fun charPosition(index: Int): Pair<Int, Int> {
        var low = 0
        var high = publishedLines
        while (low < high) {
            val middle = low + (high - low) / 2
            if (lineStarts[middle] <= index) low = middle + 1 else high = middle
        }
        val line = (low - 1).coerceAtLeast(0)
        return line to (index - lineStarts[line]).coerceAtLeast(0)
    }

    fun totalLength(): Int = publishedChars

    fun charAt(index: Int): Char =
        if (index in 0 until publishedChars) readCachedText(index.toLong(), 1)[0] else '\u0000'

    fun substring(start: Int, end: Int): String {
        val from = start.coerceAtLeast(0)
        val to = end.coerceAtMost(totalLength()).coerceAtLeast(from)
        if (from == to) return ""
        val builder = StringBuilder(to - from)
        var offset = from
        while (offset < to) {
            val count = minOf(FRAGMENT_CHARS, to - offset)
            builder.append(readCachedText(offset.toLong(), count))
            offset += count
        }
        return builder.toString()
    }

    /** Nonblocking: reject new work immediately; dispose under the I/O mutex after any active read. */
    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        CoroutineScope(Dispatchers.IO).launch { mutex.withLock { dispose() } }
    }

    private suspend fun <T> access(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(!closing.get()) { "Paged document is closed" }
            operationContext = coroutineContext
            try {
                checkActive()
                block()
            } catch (error: CancellationException) {
                // The session still owns the input and anonymous cache. Partial line state is retained.
                throw error
            } catch (error: IllegalArgumentException) {
                throw error
            } catch (error: Throwable) {
                closing.set(true)
                dispose()
                throw error
            } finally {
                operationContext = null
                if (closing.get()) dispose()
            }
        }
    }

    private fun checkActive() {
        operationContext?.ensureActive()
        if (closing.get()) throw CancellationException("Paged document is closed")
    }

    private suspend fun connect() {
        if (reader != null) return
        checkActive()
        val opened = file.open(OpenMode.READ).getOrThrow()
        source = opened
        val stream = PushbackInputStream(SourceInputStream(opened) { checkActive() }, 3)
        val header = ByteArray(3)
        var size = 0
        while (size < header.size) {
            checkActive()
            val count = stream.read(header, size, header.size - size)
            if (count < 0) break
            size += count
        }
        val (charset, prefix) = when {
            size >= 3 && header[0] == 0xEF.toByte() && header[1] == 0xBB.toByte() && header[2] == 0xBF.toByte() ->
                Charsets.UTF_8 to 3
            size >= 2 && header[0] == 0xFF.toByte() && header[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
            size >= 2 && header[0] == 0xFE.toByte() && header[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
            else -> Charsets.UTF_8 to 0
        }
        val selected = requestedEncoding?.charset ?: charset
        val consumed = if (requestedEncoding == null || selected == charset) prefix else 0
        stream.unread(header, consumed, size - consumed)
        encoding = TextEncoding.of(selected, header.copyOf(consumed))
        reader = PreviewReader(stream, selected)
    }

    private fun rawChar(): Int {
        if (decodedLength < 0) return -1
        if (decodedPosition == decodedLength) {
            checkActive()
            val input = checkNotNull(reader)
            decodedLength = input.read(decoded, 0, decoded.size)
            lossy = lossy || input.lossy
            decodedPosition = 0
            if (decodedLength < 0) return -1
        }
        val char = decoded[decodedPosition++]
        if (char < ' ' && char !in "\t\r\n\u000c\b\u001b") binary = true
        return char.code
    }

    private fun freshNormalized(): Int {
        while (true) {
            val char = rawChar()
            if (char < 0) return -1
            val wasCr = skipLf
            skipLf = char == '\r'.code
            if (char == '\n'.code && wasCr) continue
            return if (char == '\r'.code) '\n'.code else char
        }
    }

    private fun nextChar(): Int {
        if (pendingFirst >= 0) {
            val char = pendingFirst
            pendingFirst = pendingSecond
            pendingSecond = -1
            return char
        }
        return freshNormalized()
    }

    private suspend fun scanRow() {
        checkActive()
        connect()
        var newline = false
        var finished = false
        while (fragmentLength < FRAGMENT_CHARS) {
            val char = nextChar()
            if (char < 0) { finished = true; break }
            if (char == '\n'.code) { newline = true; break }
            fragment[fragmentLength++] = char.toChar()
        }
        if (!newline && !finished && fragmentLength == FRAGMENT_CHARS) {
            val next = nextChar()
            when (next) {
                -1 -> finished = true
                '\n'.code -> newline = true
                else -> {
                    pendingFirst = next
                    if (fragment[fragmentLength - 1].isHighSurrogate() && next.toChar().isLowSurrogate()) {
                        pendingSecond = pendingFirst
                        pendingFirst = fragment[--fragmentLength].code
                    }
                }
            }
        }
        check(chars <= Long.MAX_VALUE / 2 - fragmentLength - 1) {
            "Document exceeds the cache address limit"
        }
        for (i in 0 until fragmentLength) {
            bytes[i * 2] = (fragment[i].code ushr 8).toByte()
            bytes[i * 2 + 1] = fragment[i].code.toByte()
        }
        if (newline) {
            bytes[fragmentLength * 2] = 0
            bytes[fragmentLength * 2 + 1] = '\n'.code.toByte()
        }
        textCache.output.write(bytes, 0, (fragmentLength + if (newline) 1 else 0) * 2)
        chars += fragmentLength + if (newline) 1 else 0
        if (newline || finished) addLine(currentLineStart, column + fragmentLength)
        if (newline) {
            currentLineStart = chars
            column = 0
        } else {
            column += fragmentLength
        }
        fragmentLength = 0
        dirty = true
        eof = finished
        if (eof) releaseInput()
    }

    private fun addLine(start: Long, columns: Long) {
        check(start <= Int.MAX_VALUE && columns <= Int.MAX_VALUE) {
            "Document is too large for the editor"
        }
        if (lineTotal == lineStarts.size) {
            lineStarts = lineStarts.copyOf(lineTotal * 2)
            lineColumns = lineColumns.copyOf(lineTotal * 2)
        }
        lineStarts[lineTotal] = start.toInt()
        lineColumns[lineTotal] = columns.toInt()
        lineTotal++
    }

    @Synchronized
    private fun readCachedText(start: Long, length: Int): String {
        if (length == 0) return ""
        textCache.input.seek(start * 2)
        textCache.input.readFully(bytes, 0, length * 2)
        val result = CharArray(length) { i ->
            (((bytes[i * 2].toInt() and 255) shl 8) or (bytes[i * 2 + 1].toInt() and 255)).toChar()
        }
        return String(result)
    }

    private fun flush() {
        if (!dirty) return
        textCache.output.flush()
        // Publish only after the bytes are readable, so a concurrent draw cannot
        // ask for a line whose text is still buffered.
        publishedChars = chars.toInt()
        publishedLines = lineTotal
        dirty = false
    }

    private fun releaseInput() {
        val input = source
        source = null
        reader = null
        runCatching { input?.close() }
    }

    private fun dispose() {
        if (disposed) return
        disposed = true
        releaseInput()
        textCache.close()
    }

    private class Cache(val input: RandomAccessFile, val output: BufferedOutputStream) : Closeable {
        override fun close() {
            runCatching { output.close() }
            runCatching { input.close() }
        }
    }

    companion object {
        private const val FRAGMENT_CHARS = 4096

        suspend fun open(file: VFile, cacheDir: File, encoding: TextEncoding? = null): PagedTextDocument {
            var document: PagedTextDocument? = null
            try {
                return withContext(Dispatchers.IO) {
                    check(cacheDir.isDirectory || cacheDir.mkdirs()) { "Cannot create editor cache directory" }
                    val text = createCache(cacheDir)
                    val result = PagedTextDocument(file, encoding, text)
                    document = result
                    result.operationContext = coroutineContext
                    try { result.connect() } finally { result.operationContext = null }
                    result
                }
            } catch (error: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) {
                    document?.let { it.closing.set(true); it.dispose() }
                }
                throw error
            }
        }

        private fun createCache(directory: File): Cache {
            val path = File.createTempFile("paged-", ".cache", directory)
            var input: RandomAccessFile? = null
            var output: BufferedOutputStream? = null
            try {
                input = RandomAccessFile(path, "r")
                output = BufferedOutputStream(FileOutputStream(path), 64 * 1024)
                if (!path.delete()) throw IOException("Cannot unlink editor cache")
                return Cache(input, output)
            } catch (error: Throwable) {
                runCatching { output?.close() }
                runCatching { input?.close() }
                throw error
            } finally {
                if (path.exists()) path.delete()
            }
        }
    }
}
