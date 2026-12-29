package io.furryr.file.addon.api

data class OperationProgress(
    val totalBytes: Long,
    val copiedBytes: Long,
    val currentName: String,
    val isCopy: Boolean,
    val speedBytesPerSec: Long = 0L,
    /** Frozen at transfer start so the dialog/notification never follows the selected tab. */
    val sourceParent: String = "",
    val targetPath: String = "",
    /** Localized custom operation title; null keeps the copy/move title. */
    val title: String? = null,
)
