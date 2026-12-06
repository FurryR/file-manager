package io.furryr.file.terminal

import io.furryr.file.addon.api.NativeTerminalTab
import io.furryr.file.addon.api.TerminalImeMode

import com.termux.terminal.TerminalSession

/**
 * A tab whose body is Termux's terminal surface.
 *
 * The addon draws one shared surface for every such tab, so switching tabs
 * only rebinds the session. Composing a surface per tab would move the
 * AndroidView between parents, which Compose cannot do while the view still
 * has a parent.
 */
internal interface TerminalViewTab : NativeTerminalTab {
    /** The PTY shown now; null while the tab is still connecting. */
    val session: TerminalSession?

    /** Per-tab key/modifier state; the shared surface binds to it. */
    val inputState: TerminalInputState

    /** True while a spawn is in flight. */
    val connecting: Boolean

    /** Spawn failure text, or null. */
    val error: String?

    /** True after the backing session ended abnormally; a normal exit closes the tab. */
    val connectionLost: Boolean

    /** True when the session is an SSH shell on a remote host. */
    val remote: Boolean

    /** Retry the spawn after [error]. */
    fun retry()

    /** Open the terminal drawer from the extra-key row. */
    fun requestOpenDrawer()

    override val imeMode: TerminalImeMode get() = TerminalImeMode.Above
}
