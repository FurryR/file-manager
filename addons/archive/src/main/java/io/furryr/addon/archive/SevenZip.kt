package io.furryr.addon.archive

import io.furryr.file.core.ContentTypes
import io.furryr.file.core.VFile
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException

internal enum class ArchiveFormat(
    val id: Int,
    val mime: String,
    val extension: String,
    val methods: List<String>,
    /** True for formats the writer can create/create-or-modify through the update flow. */
    val canCreate: Boolean = true,
    /** Single-file compression streams add a virtual archive around one decoded entry. */
    val singleStream: Boolean = false,
    val extensions: List<String> = listOf(extension),
) {
    ZIP(1, "application/zip", "zip", listOf("Deflate", "BZip2", "LZMA")),
    SEVEN_Z(7, "application/x-7z-compressed", "7z", listOf("LZMA2", "LZMA", "BZip2")),
    TAR(0xee, "application/x-tar", "tar", listOf("Copy")),
    GZIP(0xEF, "application/gzip", "gz", emptyList(), canCreate = false, singleStream = true,
        extensions = listOf("gz", "gzip", "tgz")),
    BZIP2(2, "application/x-bzip2", "bz2", emptyList(), canCreate = false, singleStream = true,
        extensions = listOf("bz2", "bzip2", "tbz", "tbz2")),
    XZ(0xC, "application/x-xz", "xz", emptyList(), canCreate = false, singleStream = true,
        extensions = listOf("xz", "txz")),
    WIM(0xE6, "application/x-ms-wim", "wim", emptyList(), canCreate = false,
        extensions = listOf("wim", "swm", "esd", "ppkg")),
    UDF(0xE0, "application/x-iso9660-image", "udf", emptyList(), canCreate = false,
        extensions = listOf("iso", "udf")),
    ISO(0xE7, "application/x-iso9660-image", "iso", emptyList(), canCreate = false,
        extensions = listOf("iso", "udf")),
    CAB(8, "application/vnd.ms-cab-compressed", "cab", emptyList(), canCreate = false,
        extensions = listOf("cab")),
    CHM(0xE9, "application/vnd.ms-htmlhelp", "chm", emptyList(), canCreate = false,
        extensions = listOf("chm", "chi", "chq", "chw")),
    DMG(0xE4, "application/x-apple-diskimage", "dmg", emptyList(), canCreate = false,
        extensions = listOf("dmg")),
    NSIS(0x9, "application/x-msdownload", "exe", emptyList(), canCreate = false,
        extensions = listOf("exe")),
    PE(0xDD, "application/x-msdownload", "exe", emptyList(), canCreate = false,
        extensions = listOf("exe", "dll", "sys")),
    ;

    companion object {
        /**
         * Candidate handlers in attempt order. PE and NSIS share `.exe`, and
         * ISO images may be UDF or ISO9660, so the opener tries the specific
         * handler first and falls back without reading twice.
         */
        fun candidates(mime: String?, name: String): List<ArchiveFormat> {
            val normalized = ContentTypes.normalizeMime(mime) ?: ContentTypes.fromName(name)
            val lower = name.lowercase(java.util.Locale.ROOT)
            val extension = lower.substringAfterLast('.', "")
            fun has(vararg values: String) = extension in values
            return when {
                normalized == "application/x-msdownload" || has("exe", "dll", "sys") -> when {
                    has("exe") -> listOf(NSIS, PE)
                    else -> listOf(PE)
                }
                normalized == "application/x-iso9660-image" || has("iso", "udf") -> listOf(UDF, ISO)
                else -> entries.filter { format ->
                    format.mime == normalized || format.extensions.any { it == extension }
                }.ifEmpty { listOf(ZIP) }
            }
        }
    }
}

internal class Compression(
    val format: ArchiveFormat,
    val level: Int = 5,
    val method: String = format.methods.firstOrNull().orEmpty(),
    val password: String = "",
)

/** A retained SDK index reuses compressed bytes, including on a rename. */
internal data class UpdateItem(
    val path: String,
    val directory: Boolean,
    val size: Long = 0,
    val modifiedAt: Long = System.currentTimeMillis(),
    val oldIndex: Int = -1,
    val renamed: Boolean = false,
    val encrypted: Boolean = false,
    val file: VFile? = null,
    val read: ((Long, Int) -> ByteArray)? = null,
)

internal class SevenZipFailure(val passwordRequired: Boolean) : IOException("7-Zip operation failed")

/**
 * The native side owns no long-lived handles. Each call borrows its input,
 * which can be a remote range reader or another archive member. Update inputs
 * are opened individually as the encoder requests their bytes.
 */
internal class SevenZip(
    private val options: Compression,
    private val archive: FileSource? = null,
    private val job: Job? = null,
    private val onProgress: ((Long) -> Unit)? = null,
    private val fallbackName: String = "",
) {
    private val records = ArrayList<UpdateItem>()
    private var updates: Array<UpdateItem>? = null
    private var active = -1
    private var input: FileSource? = null
    private var output: FileSource? = null
    private lateinit var cacheDir: File
    private var emit: ((Long, ByteArray) -> Unit)? = null
    private var readBytes = LongArray(0)
    private var totalRead = 0L

    fun list(unlock: Boolean = false): List<UpdateItem> {
        val headerUnlocked = run(-1)
        if (unlock && !headerUnlocked) {
            // ZIP and some 7z archives have public headers. Prefer a small
            // member in ZIP, and the first stream in a potentially solid 7z.
            val encrypted = records.asSequence().filter { it.encrypted && !it.directory }
            val sample = if (options.format == ArchiveFormat.ZIP) encrypted.minByOrNull { it.size }
                else encrypted.firstOrNull()
            if (sample != null) {
                if (options.password.isEmpty()) throw SevenZipFailure(true)
                probePassword(sample)
            }
        }
        return records
    }

    fun extract(item: UpdateItem, write: (Long, ByteArray) -> Unit) {
        emit = write
        run(item.oldIndex)
    }

    private class ProbeComplete : Exception()

    private fun probePassword(item: UpdateItem) {
        try {
            extract(item) { offset, bytes ->
                if (offset + bytes.size < item.size) throw ProbeComplete()
            }
        } catch (_: ProbeComplete) {
            // The first decoded block passed the SDK's password check. Full
            // integrity verification runs when the member is read to EOF.
            return
        }
    }

    fun update(items: List<UpdateItem>, sink: FileSource, dir: File) {
        cacheDir = dir
        updates = items.toTypedArray()
        readBytes = LongArray(items.size)
        totalRead = 0L
        output = sink
        try {
            run(-1)
        } finally {
            input?.close()
        }
    }

    /** Returns true only when opening the directory required a password. */
    private fun run(index: Int): Boolean {
        val method = when {
            options.level == 0 -> "Copy"
            // High LZMA presets can otherwise allocate over a GiB on Android.
            options.level >= 5 && options.method.startsWith("LZMA") -> "${options.method}:d=16m"
            else -> options.method
        }
        val code = process(options.format.id, archive?.size ?: -1, index, options.password,
            fallbackName, updates, options.level, method)
        return when (code) {
            0 -> false
            3 -> true
            else -> throw SevenZipFailure(code == 2)
        }
    }

    private external fun process(
        format: Int, length: Long, index: Int, password: String, fallbackName: String,
        items: Array<UpdateItem>?, level: Int, method: String,
    ): Int

    // JNI callbacks, all on the thread that called process().
    private fun record(path: String, directory: Boolean, size: Long, modifiedAt: Long, encrypted: Boolean) {
        job?.ensureActive()
        if (size < 0) throw IOException("Invalid archive entry size")
        records += UpdateItem(path, directory, size, modifiedAt, records.size, encrypted = encrypted)
    }

    private fun read(index: Int, offset: Long, length: Int): ByteArray {
        job?.ensureActive()
        if (index < 0) {
            val source = checkNotNull(archive)
            return synchronized(source) { source.readAt(offset, length) }
        }
        val item = checkNotNull(updates)[index]
        val bytes = item.read?.invoke(offset, length) ?: run {
            if (active != index) {
                input?.close()
                input = runBlocking { checkNotNull(item.file).open(OpenMode.READ).getOrThrow() }
                    .seekableInput(cacheDir, job)
                if (input?.size != item.size) throw SevenZipFailure(false)
                active = index
            }
            checkNotNull(input).readAt(offset, length)
        }
        trackRead(index, offset, bytes.size)
        return bytes
    }

    private fun trackRead(index: Int, offset: Long, length: Int) {
        val callback = onProgress ?: return
        if (length <= 0 || index !in readBytes.indices) return
        val end = offset + length
        if (end > readBytes[index]) {
            totalRead += end - readBytes[index]
            readBytes[index] = end
            callback(totalRead)
        }
    }

    private fun write(offset: Long, bytes: ByteArray) {
        job?.ensureActive()
        val consumer = emit
        if (consumer != null) consumer(offset, bytes) else checkNotNull(output).writeAt(offset, bytes)
    }

    private fun resize(size: Long) = checkNotNull(output).truncate(size)
}
