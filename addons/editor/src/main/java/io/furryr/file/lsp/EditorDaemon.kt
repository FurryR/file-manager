package io.furryr.file.lsp

import io.furryr.addon.daemon.api.DaemonApi

/** The daemon addon, captured at editor activation; LSP needs its host exec. */
object EditorDaemon {
    @Volatile
    var api: DaemonApi? = null
}
