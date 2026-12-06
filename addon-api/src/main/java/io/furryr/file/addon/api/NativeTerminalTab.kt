package io.furryr.file.addon.api

/** How a terminal body wants the window's soft-input mode while it shows. */
enum class TerminalImeMode {
    /** Keep the IME above the body: the window shrinks so the sheet rides up. */
    Above,

    /** The tab manages its own IME; the shell does not touch the window mode. */
    None,
}

/**
 * A terminal tab that draws a native surface of its own.
 *
 * The shell never names the implementation: it asks the tab how to treat the
 * window and lets it commit the body. A tab that is not a native surface (a
 * DevTools page) keeps the default [TerminalImeMode.None].
 */
interface NativeTerminalTab : TerminalTab {
    val imeMode: TerminalImeMode get() = TerminalImeMode.None
}
