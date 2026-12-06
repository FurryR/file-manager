package io.furryr.addon.daemon.api

/** Which daemon a caller wants to talk to. */
sealed interface DaemonTarget {
    /** The one host daemon (root via `su` when available, otherwise the app UID). */
    data object Host : DaemonTarget

    /** A named daemon (e.g. a container), launched by a registered [DaemonLauncher]. */
    data class Named(val name: String) : DaemonTarget
}

/** Observable daemon lifecycle state for the primary connection. */
sealed interface DaemonStatus {
    data object Idle : DaemonStatus
    data object Connecting : DaemonStatus
    data object Connected : DaemonStatus
    data class Failed(val error: Throwable) : DaemonStatus
}

/** Everything a [DaemonLauncher] needs to build a daemon command line. */
data class DaemonLaunchRequest(
    val name: String,
    val daemonExecutable: String,
    /** Derived abstract socket name (from [publicKey] and [id]). */
    val socketName: String,
    /** Hex-encoded Ed25519 public key the daemon authenticates against. */
    val publicKey: String,
    /** Target id used with this launch's public key to derive its socket name. */
    val id: String,
    val filesDir: String,
    /** The configured `su` path, for launchers that need root escalation. */
    val suPath: String,
)

/** The argv (+ env) that starts a daemon, as produced by a [DaemonLauncher]. */
data class DaemonCommand(
    val command: List<String>,
    val env: Map<String, String> = emptyMap(),
)

/**
 * SPI for launching a *named* daemon. Core owns the host (root, Shizuku or app
 * UID) launch strategies; hosts register a launcher for names they own
 * (e.g. containers via proot or chroot). Returning `null` means "not handled by
 * this launcher".
 */
fun interface DaemonLauncher {
    fun launch(request: DaemonLaunchRequest): DaemonCommand?
}

/** One execution target as every consumer (agent, hub, prompt) sees it. */
data class TargetInfo(
    val id: String,
    val label: String,
    val root: String,
    val container: Boolean,
    val running: Boolean,
    val elevated: Boolean,
)
