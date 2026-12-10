package io.furryr.file.editor

import java.nio.charset.Charset

/** Explicit byte encodings; BOM is a file property, not an implicit encoder default. */
enum class TextEncoding(val charsetName: String, val bom: ByteArray = byteArrayOf()) {
    UTF8("UTF-8"),
    UTF8_BOM("UTF-8", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())),
    UTF16LE("UTF-16LE"),
    UTF16LE_BOM("UTF-16LE", byteArrayOf(0xFF.toByte(), 0xFE.toByte())),
    UTF16BE("UTF-16BE"),
    UTF16BE_BOM("UTF-16BE", byteArrayOf(0xFE.toByte(), 0xFF.toByte())),
    GB18030("GB18030"),
    BIG5("Big5"),
    SHIFT_JIS("Shift_JIS"),
    WINDOWS_1252("windows-1252"),
    LATIN1("ISO-8859-1");

    val charset: Charset get() = Charset.forName(charsetName)
    val label: String get() = charsetName + if (bom.isNotEmpty()) " BOM" else ""

    companion object {
        val supported: List<TextEncoding> by lazy { entries.filter { Charset.isSupported(it.charsetName) } }
        fun of(charset: Charset, bom: ByteArray): TextEncoding =
            entries.first { it.charset == charset && it.bom.contentEquals(bom) }
    }
}
