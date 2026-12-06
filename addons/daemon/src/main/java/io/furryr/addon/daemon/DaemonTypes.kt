package io.furryr.addon.daemon

/**
 * Host-facing names for the daemon model types.
 *
 * The types live in `:addon-api` so the daemon addon and the host share one
 * definition; these aliases keep `:daemon` and its callers source-compatible
 * while the manager body moves.
 */
typealias DaemonTarget = io.furryr.addon.daemon.api.DaemonTarget
typealias DaemonStatus = io.furryr.addon.daemon.api.DaemonStatus
typealias DaemonLaunchRequest = io.furryr.addon.daemon.api.DaemonLaunchRequest
typealias DaemonCommand = io.furryr.addon.daemon.api.DaemonCommand
typealias DaemonLauncher = io.furryr.addon.daemon.api.DaemonLauncher
typealias TargetInfo = io.furryr.addon.daemon.api.TargetInfo
