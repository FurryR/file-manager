package io.furryr.addon.daemon.api

import io.furryr.file.addon.api.AddonSlot

/**
 * Named-daemon launcher published by whoever owns the backend (containers).
 *
 * The daemon addon registers one `DaemonManager` launcher that forwards here,
 * so the container addon can supply proot/chroot argv without the daemon addon
 * depending on the container module.
 */
object NamedDaemonLauncher {
    /** Required before every named connection lookup, including cached connections. */
    var validate: ((String) -> Unit)? by AddonSlot(null)

    var launcher: ((DaemonLaunchRequest) -> DaemonCommand?)? by AddonSlot(null)
}
