package io.furryr.file.addon.api

import io.furryr.file.core.DirectoryCapabilities
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.model.CopyProgress
/**
 * What the pending selection is for.
 *
 * [NONE] means a plain per-tab selection (share, inspect, wait for an
 * operation). [COPY]/[MOVE] mean the sources are frozen and the next step is
 * choosing a destination; these survive a tab switch.
 */
enum class ClipboardAction { NONE, COPY, MOVE }

/**
 * One source: the node itself plus the name it had when it was selected. The
 * renderer that produced it may be gone by the time a paste happens, so no
 * session or FileEntry is kept.
 */
data class ClipboardEntry(
    val node: VNode,
    val name: String = node.name,
)

/**
 * The one selection/transfer state.
 *
 * - [ClipboardAction.NONE] + entries = selection mode; the selection belongs
 *   to one tab and is cleared when that tab is left.
 * - [ClipboardAction.COPY]/[MOVE] + entries = copy/move mode; the sources are
 *   frozen, may be pasted from another tab, and selection changes are refused.
 */
data class ClipboardState(
    val action: ClipboardAction = ClipboardAction.NONE,
    val entries: List<ClipboardEntry> = emptyList(),
    /** Addon-supplied paste work; null keeps the shell's copy/move loop. */
    val operation: ClipboardOperation? = null,
) {
    val inTransfer: Boolean
        get() = action == ClipboardAction.COPY || action == ClipboardAction.MOVE
    val hasSelection: Boolean
        get() = action == ClipboardAction.NONE && entries.isNotEmpty()
    val sourceParent: String get() = entries.firstOrNull()?.node?.parent?.name.orEmpty()
    val paths: Set<String> get() = entries.mapTo(HashSet(entries.size)) { it.node.path.toString() }
}

/**
 * Optional addon-supplied work carried by a frozen clipboard payload. The shell
 * still owns copy/move mode, destination choice, progress, cancellation and
 * notifications; confirming a paste runs [run] instead of the built-in
 * copy/move list.
 */
interface ClipboardOperation {
    /** Localized title for the progress dialog and notification. */
    val title: String

    /** Localized success toast, or null to keep the shell's copy/move text. */
    val successMessage: String? get() = null

    /** Whether [folder] with [capabilities] can receive this payload. */
    fun accepts(folder: VFolder, capabilities: DirectoryCapabilities): Boolean =
        capabilities.createFile != null || capabilities.createDirectory != null

    suspend fun run(folder: VFolder, onProgress: (CopyProgress) -> Unit)
}
/**
 * A renderer that can receive a frozen copy/move payload. It answers acceptance
 * and hands the shell the folder each entry lands in; the shell owns the
 * transfer.
 */
interface ClipboardSink {
    fun accepts(state: ClipboardState): Boolean
    fun destinationFolder(): VFolder?
}
