package io.furryr.file.ui.screens

import android.content.Context
import android.content.pm.PackageInfo
import io.furryr.file.ui.components.ApkDetails
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Which package archive the export writes. */
internal enum class ApkArchiveFormat(val extension: String, val mime: String) {
    APK("apk", "application/vnd.android.package-archive"),
    APKS("apks", "application/zip"),
}

/**
 * Exports an installed application as a package archive.
 *
 * A base APK alone cannot install an app that ships configuration or feature
 * splits, so an app with splits becomes an `.apks` archive carrying every
 * split the package manager reports; an app without splits is copied out as
 * the plain `.apk` file. The APKS members are copied verbatim and stored
 * (already-compressed APKs never benefit from deflating).
 */
internal object ApkExport {
    /** One APK inside the archive; [id] is the split name, or `base`. */
    internal data class Part(val file: File, val id: String)

    /** Every APK of the package, base first. */
    fun parts(info: PackageInfo): List<Part> {
        val application = info.applicationInfo ?: return emptyList()
        val base = File(application.sourceDir)
        val result = mutableListOf(Part(base, "base"))
        application.splitSourceDirs.orEmpty()
            .map(::File)
            .filter { it.isFile }
            .sortedBy { it.name }
            .forEach { split ->
                result += Part(split, split.nameWithoutExtension.removePrefix("split_"))
            }
        return result.filter { it.file.isFile }
    }

    /** A default file name for the archive, without its extension. */
    fun baseName(info: PackageInfo): String =
        "${info.packageName}_${info.versionName.orEmpty()}"
            .replace('/', '_')
            .replace('\\', '_')
            .trimEnd('_', '.')

    /**
     * The archive type the package needs: splits cannot install as one APK, so
     * any split makes it `.apks`; a base-only package is a plain `.apk`.
     */
    fun format(info: PackageInfo): ApkArchiveFormat =
        if (parts(info).any { it.id != "base" }) ApkArchiveFormat.APKS else ApkArchiveFormat.APK

    fun write(
        context: Context,
        details: ApkDetails,
        format: ApkArchiveFormat,
        output: OutputStream,
    ) {
        val parts = parts(details.info)
        check(parts.isNotEmpty()) { context.getString(io.furryr.file.R.string.apk_invalid) }
        if (format == ApkArchiveFormat.APK) {
            val base = parts.first()
            base.file.inputStream().use { it.copyTo(output, 256 * 1024) }
            return
        }
        val zip = ZipOutputStream(output)
        try {
            for (part in parts) zip.putStored(part.file.name, part.file)
        } finally {
            zip.finish()
        }
    }

    private fun ZipOutputStream.putStored(name: String, file: File) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = file.length()
            compressedSize = file.length()
            val crc = java.util.zip.CRC32()
            file.inputStream().use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    crc.update(buffer, 0, count)
                }
            }
            this.crc = crc.value
        }
        putNextEntry(entry)
        file.inputStream().use { it.copyTo(this, 256 * 1024) }
        closeEntry()
    }
}
