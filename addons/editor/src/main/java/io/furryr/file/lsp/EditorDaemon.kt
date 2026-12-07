package io.furryr.file.lsp

import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.file.addon.api.AddonSlot

/** The daemon addon, captured at editor activation; LSP needs its host exec. */
object EditorDaemon {
    var api: DaemonApi? by AddonSlot(null)
}
