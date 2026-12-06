package io.furryr.addon.daemon.api

/**
 * Named-daemon launcher published by whoever owns the backend (containers).
 *
 * The daemon addon registers one `DaemonManager` launcher that forwards here,
 * so the container addon can supply proot/chroot argv without the daemon addon
 * depending on the container module.
 */
object NamedDaemonLauncher {
    /** Required before every named connection lookup, including cached connections. */
    @Volatile
    var validate: ((String) -> Unit)? = null

    @Volatile
    var launcher: ((DaemonLaunchRequest) -> DaemonCommand?)? = null
}
