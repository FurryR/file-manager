package io.furryr.file.addon.api

import android.content.Context
import androidx.compose.runtime.Composable
import io.furryr.file.core.VFolder
import io.furryr.file.core.Vfs
import io.furryr.file.addon.api.execution.ExecProvider
import io.furryr.file.addon.api.execution.TerminalProcess

/** Everything the terminal addon needs to spawn one PTY-backed tab. */
class TerminalSpawnSpec(
    val context: Context,
    val label: String,
    val provider: ExecProvider,
    val cwd: VFolder,
    val vfs: Vfs,
    val create: suspend (rows: Int, cols: Int, terminalId: String) -> Result<TerminalProcess>,
)

/**
 * The terminal addon's narrow surface.
 *
 * The shell keeps `TerminalFactory` as a renderer capability but never names a
 * tab class: it builds a [TerminalSpawnSpec] and lets the addon mint the tab.
 * Session lifetime stays process-wide inside the addon.
 */
interface TerminalApi {
    fun newTab(spec: TerminalSpawnSpec): TerminalTab

    fun hasSessions(): Boolean
    fun sessionCount(): Int
    fun destroyAllSessions()
    fun destroyContainerSessions(containerName: String)
    fun addSessionChangeListener(listener: () -> Unit)
    fun removeSessionChangeListener(listener: () -> Unit)

    /** Marks which hub target a session was opened against; closing forgets it. */
    fun trackTerminalTarget(sessionId: String, target: String): java.io.Closeable
}

/** Read-only terminal binding from the published addon generation. */
object TerminalAccess {
    val api: TerminalApi? get() = AddonBindings.get(TerminalApi::class.java)
}

/** The terminal sheet the shell draws; no addon contributes this any more. */
typealias TerminalSheetContent = @Composable (
    visible: Boolean,
    dragPx: Float,
    landscape: Boolean,
    topInsetPx: Float,
    newTerminal: ((Context) -> TerminalTab?)?,
    onDismiss: () -> Unit,
    onShow: () -> Unit,
    onDropAccepted: () -> Unit,
) -> Unit
