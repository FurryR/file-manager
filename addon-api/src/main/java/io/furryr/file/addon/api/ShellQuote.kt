package io.furryr.file.addon.api

/** Single-quote [value] for safe interpolation into a shell command. */
fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
