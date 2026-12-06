package io.furryr.addon.daemon

import java.io.File

/** Best-effort detection of a `su` binary on the device. */
fun detectSuPath(): String {
    val candidates = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/vendor/bin/su",
        "/su/bin/su"
    )
    return candidates.firstOrNull { File(it).exists() } ?: "su"
}


/** Single-quote [value] for safe interpolation into a `su -c` shell command. */
fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
