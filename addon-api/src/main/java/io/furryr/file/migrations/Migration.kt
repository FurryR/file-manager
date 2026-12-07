package io.furryr.file.migrations

/**
 * An append-only data-format change, independent of APK version numbering.
 * Steps must tolerate absent data and retry after a partial failure. Construction
 * and plan discovery must not read stores that still need migration.
 */
data class Migration<C>(
    val version: Long,
    val migrate: suspend (C) -> Unit,
)

/** A live generation must restart before it can change persisted data. */
class MigrationRequiredException(val owner: String, val version: Long) :
    IllegalStateException("Data migration $version for $owner requires a restart")
