package io.furryr.file.addon.api

import io.furryr.file.core.VNode
import io.furryr.file.core.VFolder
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
) {
    val inTransfer: Boolean
        get() = action == ClipboardAction.COPY || action == ClipboardAction.MOVE
    val hasSelection: Boolean
        get() = action == ClipboardAction.NONE && entries.isNotEmpty()
    val sourceParent: String get() = entries.firstOrNull()?.node?.parent?.name.orEmpty()
    val paths: Set<String> get() = entries.mapTo(HashSet(entries.size)) { it.node.path.toString() }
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
