package io.furryr.file.addon.api

/**
 * Host callbacks behind the terminal utility commands (`termux-clipboard-*`,
 * `termux-open`, `termux-open-url`). The utility addon installs them while active;
 * the hub invokes them on its IO threads and returns failures to the client.
 */
object TerminalUtilityHost {
    var clipboardGet: (() -> String?)? by AddonSlot(null)
    var clipboardSet: ((String) -> Unit)? by AddonSlot(null)
    var openUrl: ((String, Boolean) -> Result<Unit>)? by AddonSlot(null)
    var openPath: ((String, Boolean) -> Result<Unit>)? by AddonSlot(null)
}
