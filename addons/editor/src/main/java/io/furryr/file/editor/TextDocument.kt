package io.furryr.file.editor

import io.furryr.file.core.VFile
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.Reader
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** In-memory text plus a bounded probe that hands oversized files to the paged viewer. */
data class TextDocument(
    val text: String,
    val charset: Charset,
    val bom: ByteArray,
    val lineEnding: String,
    val mixedLineEndings: Boolean,
    val digest: ByteArray,
    val truncated: Boolean,
    val lightweight: Boolean,
    val lossy: Boolean,
    val binary: Boolean,
) {
    val encoding: TextEncoding get() = TextEncoding.of(charset, bom)
    val previewOnly: Boolean get() = truncated || lossy || binary
    val formatLabel: String get() = charset.name() + (if (bom.isNotEmpty()) " BOM" else "") + " · " +
        (if (lineEnding == "\r\n") "CRLF" else if (lineEnding == "\r") "CR" else "LF") +
        (if (mixedLineEndings) " (mixed)" else "")

    fun encode(edited: String, target: TextEncoding = encoding): ByteArray {
        check(!previewOnly) { "A text preview cannot overwrite the file." }
        val normalized = edited.replace("\r\n", "\n").replace('\r', '\n')
        val external = if (lineEnding == "\n") normalized else normalized.replace("\n", lineEnding)
        val encoded = target.charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(external))
        return ByteArray(target.bom.size + encoded.remaining()).also {
            target.bom.copyInto(it)
            encoded.get(it, target.bom.size, it.size - target.bom.size)
        }
    }

    companion object {
        // Sora and page snapshots are in-memory. Bound those too, not just the I/O buffer.
        private const val MAX_CHARS = 4 * 1024 * 1024
        private const val MAX_LINES = 100_000
        private const val ANALYSIS_CHARS = 512 * 1024
        private const val ANALYSIS_LINE_CHARS = 10_000

        internal fun needsLightweight(text: CharSequence): Boolean {
            if (text.length > ANALYSIS_CHARS) return true
            var lineLength = 0
            for (char in text) {
                if (char == '\n' || char == '\r') lineLength = 0
                else if (++lineLength > ANALYSIS_LINE_CHARS) return true
            }
            return false
        }

        fun decode(bytes: ByteArray, encoding: TextEncoding? = null): TextDocument =
            ByteArrayInputStream(bytes).use { read(it, Int.MAX_VALUE, Int.MAX_VALUE, encoding) }

        internal fun read(input: InputStream, maxChars: Int = MAX_CHARS, maxLines: Int = MAX_LINES,
            encoding: TextEncoding? = null, checkCancelled: () -> Unit = {}): TextDocument {
            val hash = MessageDigest.getInstance("SHA-256")
            val stream = PushbackInputStream(DigestInputStream(input, hash), 3)
            val header = ByteArray(3)
            var headerSize = 0
            while (headerSize < header.size) {
                checkCancelled()
                val count = stream.read(header, headerSize, header.size - headerSize)
                if (count < 0) break
                headerSize += count
            }
            val (detectedCharset, detectedPrefix) = when {
                headerSize >= 3 && header[0] == 0xEF.toByte() && header[1] == 0xBB.toByte() &&
                    header[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
                headerSize >= 2 && header[0] == 0xFF.toByte() && header[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
                headerSize >= 2 && header[0] == 0xFE.toByte() && header[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
                else -> Charsets.UTF_8 to 0
            }
            val charset = encoding?.charset ?: detectedCharset
            val prefix = if (encoding == null || charset == detectedCharset) detectedPrefix else 0
            stream.unread(header, prefix, headerSize - prefix)
            val reader = PreviewReader(stream, charset)
            val text = StringBuilder()
            val buffer = CharArray(8192)
            var charsRead = 0
            var crlf = 0
            var lf = 0
            var cr = 0
            var previousCr = false
            var lineLength = 0
            var longLine = false
            var lines = 1
            var truncated = false
            var binary = false
            reading@ while (charsRead < maxChars) {
                checkCancelled()
                val count = reader.read(buffer, 0, minOf(buffer.size, maxChars - charsRead))
                if (count < 0) break
                charsRead += count
                for (index in 0 until count) {
                    val char = buffer[index]
                    if (char < ' ' && char !in "\t\r\n\u000c\b\u001b") binary = true
                    if (char == '\r' || (char == '\n' && !previousCr)) {
                        if (lines == maxLines) {
                            truncated = true
                            break@reading
                        }
                        lines++
                    }
                    when (char) {
                        '\r' -> {
                            cr++
                            text.append('\n')
                            lineLength = 0
                        }
                        '\n' -> {
                            if (previousCr) {
                                cr--
                                crlf++
                            } else {
                                lf++
                                text.append('\n')
                            }
                            lineLength = 0
                        }
                        else -> {
                            text.append(char)
                            lineLength++
                            if (lineLength > ANALYSIS_LINE_CHARS) longLine = true
                        }
                    }
                    previousCr = char == '\r'
                }
            }
            checkCancelled()
            truncated = truncated || (charsRead == maxChars && reader.read() != -1)
            // A preview boundary can split a UTF-16 surrogate pair, but never a saved document.
            if (truncated && text.lastOrNull()?.isHighSurrogate() == true) text.setLength(text.length - 1)
            val ending = if (crlf > 0 && crlf >= lf && crlf >= cr) "\r\n" else if (cr > lf) "\r" else "\n"
            return TextDocument(text.toString(), charset, header.copyOf(prefix), ending,
                listOf(crlf, lf, cr).count { it > 0 } > 1, hash.digest(), truncated,
                truncated || reader.lossy || binary || charsRead > ANALYSIS_CHARS || longLine, reader.lossy, binary)
        }
    }
}

/** Recover malformed byte sequences without mistaking a literal U+FFFD for data loss. */
internal class PreviewReader(private val input: InputStream, charset: Charset) : Reader() {
    private val decoder = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    private val bytes = ByteBuffer.allocate(8192).apply { limit(0) }
    private var eof = false
    private var finished = false
    private val decoded = CharArray(8192)
    private var position = 0
    private var available = 0
    var lossy = false
        private set

    override fun read(chars: CharArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position < available) return copyDecoded(chars, offset, length)
        if (finished) return -1
        val output = CharBuffer.wrap(decoded)
        while (output.hasRemaining() && !finished) {
            val result = decoder.decode(bytes, output, eof)
            when {
                result.isError -> {
                    if (!output.hasRemaining()) break
                    lossy = true
                    bytes.position(bytes.position() + result.length())
                    output.put('\uFFFD')
                }
                result.isOverflow -> break
                eof -> {
                    val flushed = decoder.flush(output)
                    finished = !flushed.isOverflow
                }
                else -> {
                    // Return decoded characters before a possibly blocking network read.
                    if (output.position() > 0) break
                    bytes.compact()
                    try {
                        val count = input.read(bytes.array(), bytes.position(), bytes.remaining())
                        if (count < 0) eof = true else bytes.position(bytes.position() + count)
                    } finally {
                        bytes.flip()
                    }
                }
            }
        }
        position = 0
        available = output.position()
        return if (available == 0 && finished) -1 else copyDecoded(chars, offset, length)
    }

    private fun copyDecoded(chars: CharArray, offset: Int, length: Int): Int {
        val count = minOf(length, available - position)
        decoded.copyInto(chars, offset, position, position + count)
        position += count
        return count
    }

    override fun close() = input.close()
}

/** Adapts positional and sequential handles without seeking, reopening or staging the file. */
internal class SourceInputStream(private val source: FileSource, private val checkCancelled: () -> Unit) : InputStream() {
    private var offset = 0L
    private val buffer = ByteArray(READ_CHUNK)
    private var position = 0
    private var available = 0

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (available == 0 && !fill()) return -1
        val count = minOf(len, available)
        this.buffer.copyInto(buffer, off, position, position + count)
        position += count
        available -= count
        return count
    }

    /** Fetch one large shard so remote backends do not issue a range request per tiny decoder read. */
    private fun fill(): Boolean {
        checkCancelled()
        val chunk = source.readAt(offset, READ_CHUNK)
        if (chunk.isEmpty()) return false
        val count = minOf(chunk.size, READ_CHUNK)
        chunk.copyInto(this.buffer, 0, 0, count)
        position = 0
        available = count
        offset += count
        return true
    }

    private companion object {
        const val READ_CHUNK = 256 * 1024
    }
}

internal object EditorFiles {
    suspend fun read(file: VFile, encoding: TextEncoding? = null): TextDocument = withContext(Dispatchers.IO) {
        val context = coroutineContext
        file.open(OpenMode.READ).getOrThrow().use { source ->
            TextDocument.read(SourceInputStream(source) { context.ensureActive() }, encoding = encoding) { context.ensureActive() }
        }
    }

    suspend fun write(file: VFile, bytes: ByteArray) = withContext(Dispatchers.IO) {
        file.open(OpenMode.WRITE).getOrThrow().use { source ->
            check(source.writable) { "This provider opened the file read-only." }
            if (bytes.isNotEmpty()) source.writeAt(0, bytes)
            if (source.seekable) source.truncate(bytes.size.toLong())
        }
    }

    suspend fun isUnchanged(file: VFile, expected: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val hash = MessageDigest.getInstance("SHA-256")
        file.open(OpenMode.READ).getOrThrow().use { source ->
            var offset = 0L
            while (true) {
                coroutineContext.ensureActive()
                val chunk = source.readAt(offset, 64 * 1024)
                if (chunk.isEmpty()) break
                hash.update(chunk)
                offset += chunk.size
            }
        }
        MessageDigest.isEqual(hash.digest(), expected)
    }
}
