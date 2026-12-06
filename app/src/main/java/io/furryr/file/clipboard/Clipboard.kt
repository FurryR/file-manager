package io.furryr.file.clipboard

import io.furryr.file.addon.api.ClipboardAction
import io.furryr.file.addon.api.ClipboardEntry
import io.furryr.file.addon.api.ClipboardState

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.furryr.file.core.NodeOps
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.exception.NodeNotFoundException
import io.furryr.file.core.runCatchingCancellable
import io.furryr.file.core.model.CopyProgress
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive


/**
 * Process-wide selection/clipboard state, next to TabSession.
 *
 * A plain selection is cleared on tab change by the shell; a copy/move payload
 * is not. Process death clears the whole state.
 */
object ClipboardStore {
    var state by mutableStateOf(ClipboardState())
        private set

    /** Update the plain selection; ignored once copy/move has frozen it. */
    fun select(entries: List<ClipboardEntry>) {
        if (state.inTransfer) return
        state = ClipboardState(ClipboardAction.NONE, entries.distinctBy { it.node.path.toString() })
    }

    /** A context menu borrows its target only when there is no existing selection. */
    fun withMenuTargets(entries: List<ClipboardEntry>, open: (onDismiss: () -> Unit) -> Unit) {
        if (state.inTransfer) return
        val temporary = state.entries.isEmpty()
        if (temporary) {
            if (entries.isEmpty()) return
            select(entries)
        }
        open {
            if (temporary && !state.inTransfer) clear()
        }
    }

    /** Freeze the current selection into a cross-tab copy/move payload. */
    fun begin(entries: List<ClipboardEntry>, action: ClipboardAction) {
        require(action == ClipboardAction.COPY || action == ClipboardAction.MOVE)
        if (entries.isEmpty()) return
        state = ClipboardState(action, entries.distinctBy { it.node.path.toString() })
    }

    fun clear() {
        state = ClipboardState()
    }
}


/**
 * Runs the standard copy/move list. Provider-level [NodeOps] does the byte
 * movement; progress, cancellation and completion stay with the caller.
 */
object ClipboardTransfer {
    suspend fun run(
        state: ClipboardState,
        folder: VFolder,
        nodeOps: NodeOps,
        onProgress: (CopyProgress) -> Unit,
    ): Result<Unit> = runCatchingCancellable {
        require(state.inTransfer) { "Nothing to paste" }
        for (entry in state.entries) {
            currentCoroutineContext().ensureActive()
            val target = when (entry.node) {
                is VFolder -> destinationFolder(folder, entry.name)
                else -> folder.destination(entry.name).getOrThrow()
            }
            require(target.path != entry.node.path) {
                "${entry.name} is already in the destination"
            }
            if (entry.node is VFolder) {
                val sourcePath = entry.node.path.toString().trimEnd('/')
                val targetPath = folder.path.toString()
                require(targetPath != sourcePath && !targetPath.startsWith("$sourcePath/")) {
                    "A folder cannot be moved or copied into itself"
                }
            }
            val flow = when (state.action) {
                ClipboardAction.COPY -> nodeOps.copyTo(entry.node, target)
                ClipboardAction.MOVE -> nodeOps.moveTo(entry.node, target)
                ClipboardAction.NONE -> error("Nothing to paste")
            }
            flow.collect { progress ->
                currentCoroutineContext().ensureActive()
                onProgress(progress)
            }
        }
    }

    /** The child folder [name] of [folder], created when missing. */
    private suspend fun destinationFolder(folder: VFolder, name: String): VFolder {
        val node = folder.child(name).getOrElse { error ->
            if (error !is NodeNotFoundException) throw error
            return folder.mkdir(name).getOrThrow()
        }
        return when (node) {
            is VFolder -> node
            is VFile -> error("$name is a file")
            else -> error("unsupported child: $name")
        }
    }
}
