package io.furryr.file.ui.util
import io.furryr.file.ui.theme.*
import io.furryr.file.ui.screens.*
import io.furryr.file.ui.components.*
import io.furryr.file.ui.util.*
import io.furryr.file.model.*
import io.furryr.file.ui.util.formatSize

import android.content.Context
import android.webkit.MimeTypeMap
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import io.furryr.file.R
import io.furryr.file.core.Path

private val modifiedTimeFormat: DateFormat =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
private val sizeUnits = listOf("KiB", "MiB", "GiB", "TiB")
private val trailingZeros = Regex("\\.?0+$")

fun formatModifiedTime(timeMillis: Long): String =
    modifiedTimeFormat.format(Date(timeMillis.coerceAtLeast(0L)))

fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "${bytes}B"
    var value = bytes.toDouble()
    var unit = "B"
    for (u in sizeUnits) {
        value /= 1024.0
        if (value < 1024.0 || u == sizeUnits.last()) {
            unit = u
            break
        }
    }
    val stripped = "%.2f".format(Locale.ROOT, value).replace(trailingZeros, "")
    return "$stripped$unit"
}

fun mimeType(file: File): String {
    val extension = file.extension.lowercase(Locale.ROOT)
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "*/*"
}

fun formatPermissions(mode: Int, isDirectory: Boolean): String {
    val typeChar = if (isDirectory) 'd' else '-'
    val owner = triplet(mode ushr 6)
    val group = triplet(mode ushr 3)
    val other = triplet(mode)
    return "$typeChar$owner$group$other"
}

private fun triplet(bits: Int): String {
    val r = if (bits and 4 != 0) 'r' else '-'
    val w = if (bits and 2 != 0) 'w' else '-'
    val x = if (bits and 1 != 0) 'x' else '-'
    return "$r$w$x"
}

fun isInternalStoragePath(realPath: String): Boolean {
    return io.furryr.file.util.PrimaryStorage.contains(realPath)
}

/** Local volume labels change only presentation, never a node's address. */
internal fun localFolderTitle(context: Context, path: Path): String? {
    if (path.isViewed || (path.scheme != null && path.scheme != "file")) return null
    val segments = path.segmentList
    return when {
        segments.isEmpty() -> context.getString(R.string.nav_root)
        segments.size == 3 && segments[0] == "storage" && segments[1] == "emulated" &&
            segments[2].isNotEmpty() && segments[2].all(Char::isDigit) -> context.getString(R.string.picker_root)
        else -> null
    }
}
