package io.furryr.file.addon.api

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Resolve a folder string from the host APK (the picker and the manager). */
fun Context.folderText(name: String, vararg args: Any): String {
    val id = resources.getIdentifier(name, "string", packageName)
    return if (id != 0) resources.getString(id, *args) else name
}

@Composable
fun folderText(name: String, vararg args: Any): String {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val key = args.toList()
    return remember(name, key, context, configuration) { context.folderText(name, *key.toTypedArray()) }
}

private val modifiedTimeFormats = ThreadLocal<Pair<Locale, DateFormat>>()
private val sizeUnits = listOf("KiB", "MiB", "GiB", "TiB")
private val trailingZeros = Regex("\\.?0+$")

fun formatModifiedTime(timeMillis: Long, locale: Locale): String {
    val cached = modifiedTimeFormats.get()
    val formatter = if (cached?.first == locale) cached.second else {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).also {
            modifiedTimeFormats.set(locale to it)
        }
    }
    return formatter.format(Date(timeMillis.coerceAtLeast(0L)))
}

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

fun formatPermissions(mode: Int, isDirectory: Boolean): String {
    val typeChar = if (isDirectory) 'd' else '-'
    return "$typeChar${triplet(mode ushr 6)}${triplet(mode ushr 3)}${triplet(mode)}"
}

private fun triplet(bits: Int): String {
    val r = if (bits and 4 != 0) 'r' else '-'
    val w = if (bits and 2 != 0) 'w' else '-'
    val x = if (bits and 1 != 0) 'x' else '-'
    return "$r$w$x"
}

/** Local volume labels change only presentation, never a node's address. */
fun localFolderTitle(context: android.content.Context, path: io.furryr.file.core.Path): String? {
    if (path.isViewed || (path.scheme != null && path.scheme != "file")) return null
    val segments = path.segmentList
    return when {
        segments.isEmpty() -> context.folderText("nav_root")
        segments.size == 3 && segments[0] == "storage" && segments[1] == "emulated" &&
            segments[2].isNotEmpty() && segments[2].all(Char::isDigit) ->
            context.folderText("picker_root")
        else -> null
    }
}
