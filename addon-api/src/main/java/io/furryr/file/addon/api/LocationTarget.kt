package io.furryr.file.addon.api

/** A location root the hub can address (`ftp`, `saf`, `container`, ...). */
data class LocationTarget(
    val kind: String,
    val label: String,
    val root: String,
)
