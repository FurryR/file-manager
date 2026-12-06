package io.furryr.file.apkformat

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Collections

/** A malformed binary XML/resource structure, with an offset in the supplied entry. */
class ApkFormatException(val offset: Int, detail: String) :
    IllegalArgumentException("$detail at byte 0x${offset.toString(16)}")

internal fun malformed(offset: Int, detail: String): Nothing = throw ApkFormatException(offset, detail)

internal fun bounds(offset: Int, length: Long, end: Int, detail: String) {
    if (offset < 0 || offset > end || length < 0 || length > end.toLong() - offset) {
        malformed(offset, "$detail (need $length bytes, enclosing end 0x${end.toString(16)})")
    }
}

internal fun u16(bytes: ByteArray, offset: Int): Int {
    bounds(offset, 2, bytes.size, "Truncated unsigned 16-bit value")
    return (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
}

internal fun u32(bytes: ByteArray, offset: Int): Long {
    bounds(offset, 4, bytes.size, "Truncated unsigned 32-bit value")
    return (bytes[offset].toLong() and 0xff) or
        ((bytes[offset + 1].toLong() and 0xff) shl 8) or
        ((bytes[offset + 2].toLong() and 0xff) shl 16) or
        ((bytes[offset + 3].toLong() and 0xff) shl 24)
}

internal fun index32(bytes: ByteArray, offset: Int, description: String): Int {
    val value = u32(bytes, offset)
    if (value > Int.MAX_VALUE) malformed(offset, "$description exceeds the supported entry size: $value")
    return value.toInt()
}

internal data class Chunk(val type: Int, val start: Int, val headerSize: Int, val end: Int) {
    val body: Int get() = start + headerSize
    val size: Int get() = end - start

    fun requireHeader(minimum: Int) {
        if (headerSize < minimum) malformed(start, "Chunk 0x${type.toString(16)} header is $headerSize bytes; expected at least $minimum")
    }
}

internal fun chunk(bytes: ByteArray, offset: Int, end: Int): Chunk {
    bounds(offset, 8, end, "Truncated chunk header")
    val type = u16(bytes, offset)
    val headerSize = u16(bytes, offset + 2)
    val size = u32(bytes, offset + 4)
    if (headerSize < 8 || size < headerSize) {
        malformed(offset, "Invalid chunk 0x${type.toString(16)} size $size/header size $headerSize")
    }
    bounds(offset, size, end, "Chunk 0x${type.toString(16)} escapes its enclosing chunk")
    return Chunk(type, offset, headerSize, offset + size.toInt())
}

internal fun rootChunk(bytes: ByteArray, type: Int, description: String): Chunk {
    val root = chunk(bytes, 0, bytes.size)
    if (root.type != type) malformed(0, "Not $description (chunk type 0x${root.type.toString(16)})")
    if (root.end != bytes.size) malformed(root.end, "Trailing bytes after $description")
    return root
}

// Internal callers transfer ownership and never mutate a published list.
internal fun <T> immutableList(items: List<T>): List<T> = Collections.unmodifiableList(items)

/** A string pool is decoded once; no caller retains or can mutate its input bytes. */
internal class StringPool(bytes: ByteArray, pool: Chunk) {
    private val strings: Array<String>
    val size: Int get() = strings.size

    init {
        pool.requireHeader(28)
        val count = index32(bytes, pool.start + 8, "String count")
        val styleCount = index32(bytes, pool.start + 12, "Style count")
        val utf8 = u32(bytes, pool.start + 16) and 0x100L != 0L
        val stringsStart = index32(bytes, pool.start + 20, "String data offset")
        val stylesStart = index32(bytes, pool.start + 24, "Style data offset")
        bounds(pool.body, (count.toLong() + styleCount) * 4, pool.end, "Truncated string/style offset arrays")
        val arraysEnd = pool.headerSize.toLong() + (count.toLong() + styleCount) * 4
        if (((stringsStart != 0 || count != 0) && stringsStart < arraysEnd) || stringsStart > pool.size) {
            malformed(pool.start + 20, "String data overlaps offset arrays or escapes its pool")
        }
        if (styleCount > count || (styleCount > 0 && stylesStart == 0)) {
            malformed(pool.start + 12, "Invalid string-pool style count or missing style data")
        }
        if (stylesStart != 0 && (stylesStart < stringsStart || stylesStart > pool.size)) {
            malformed(pool.start + 24, "Style data escapes its pool or precedes string data")
        }
        val stringsEnd = if (stylesStart == 0) pool.end else pool.start + stylesStart
        strings = Array(count) { index ->
            val slot = pool.body + index * 4
            val relative = u32(bytes, slot)
            val base = pool.start + stringsStart
            bounds(base, relative, stringsEnd, "String $index offset escapes string data")
            val start = base + relative.toInt()
            if (utf8) decodeUtf8(bytes, start, stringsEnd) else decodeUtf16(bytes, start, stringsEnd)
        }
        // Styles are not rendered here, but validate their indices, spans and terminators too.
        for (index in 0 until styleCount) {
            val slot = pool.body + (count + index) * 4
            val relative = u32(bytes, slot)
            if (relative == 0xffffffffL) continue
            val base = pool.start + stylesStart
            bounds(base, relative, pool.end, "Style $index offset escapes style data")
            var position = base + relative.toInt()
            while (true) {
                bounds(position, 4, pool.end, "Unterminated style $index")
                val name = u32(bytes, position)
                if (name == 0xffffffffL) break
                get(name, position)
                bounds(position, 12, pool.end, "Truncated style span")
                val first = u32(bytes, position + 4)
                val last = u32(bytes, position + 8)
                if (first > last || last >= strings[index].length.toLong()) {
                    malformed(position, "Style span is outside string $index")
                }
                position += 12
            }
        }
    }

    fun get(index: Long, at: Int): String {
        if (index < 0 || index >= strings.size.toLong()) malformed(at, "String index $index is outside pool of ${strings.size} strings")
        return strings[index.toInt()]
    }

    fun optional(index: Long, at: Int): String? = if (index == 0xffffffffL) null else get(index, at)

    private fun decodeUtf8(bytes: ByteArray, start: Int, end: Int): String {
        var position = start
        fun length(): Int {
            bounds(position, 1, end, "Truncated UTF-8 string length")
            val first = bytes[position++].toInt() and 0xff
            if (first and 0x80 == 0) return first
            bounds(position, 1, end, "Truncated UTF-8 string length continuation")
            return ((first and 0x7f) shl 8) or (bytes[position++].toInt() and 0xff)
        }
        val charCount = length()
        val byteCount = length()
        bounds(position, byteCount.toLong() + 1, end, "UTF-8 string escapes string data")
        if (bytes[position + byteCount].toInt() != 0) malformed(position + byteCount, "Missing UTF-8 string terminator")
        val value = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, position, byteCount)).toString()
        } catch (_: CharacterCodingException) {
            malformed(position, "Malformed UTF-8 string")
        }
        if (value.length != charCount) malformed(start, "UTF-8 string declares $charCount UTF-16 units but contains ${value.length}")
        return value
    }

    private fun decodeUtf16(bytes: ByteArray, start: Int, end: Int): String {
        bounds(start, 2, end, "Truncated UTF-16 string length")
        val first = u16(bytes, start)
        var position = start + 2
        val length = if (first and 0x8000 == 0) first else {
            bounds(position, 2, end, "Truncated UTF-16 string length continuation")
            val low = u16(bytes, position)
            position += 2
            ((first and 0x7fff) shl 16) or low
        }
        bounds(position, length.toLong() * 2 + 2, end, "UTF-16 string escapes string data")
        if (u16(bytes, position + length * 2) != 0) malformed(position + length * 2, "Missing UTF-16 string terminator")
        return String(CharArray(length) { u16(bytes, position + it * 2).toChar() })
    }
}

/** Raw Android Res_value: [data] is always the unsigned low 32 bits. */
data class BinaryValue(val type: Int, val data: Long, val string: String? = null) {
    val referenceId: Int? get() = if (type == 0x01 || type == 0x07) data.toInt() else null
    val integer: Int? get() = if (type in 0x10..0x1f) data.toInt() else null
}

internal fun readValue(bytes: ByteArray, offset: Int, end: Int, strings: StringPool): BinaryValue {
    bounds(offset, 8, end, "Truncated typed value")
    val size = u16(bytes, offset)
    if (size < 8) malformed(offset, "Typed value size $size is less than 8")
    bounds(offset, size.toLong(), end, "Typed value escapes its enclosing structure")
    if (bytes[offset + 2].toInt() != 0) malformed(offset + 2, "Typed value reserved byte is not zero")
    val type = bytes[offset + 3].toInt() and 0xff
    val data = u32(bytes, offset + 4)
    return BinaryValue(type, data, if (type == 0x03) strings.get(data, offset + 4) else null)
}
