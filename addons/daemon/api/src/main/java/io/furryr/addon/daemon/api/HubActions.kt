package io.furryr.addon.daemon.api

import io.furryr.file.addon.api.AddonSlot
import java.io.Closeable

/** App-owned actions exposed through the hub, without app/provider dependencies. */
object HubActions {
    /**
     * Invoked on the hub's IO thread. [containerId] is `host`, `app`, or
     * `container-<name>`. Throw to return a failure to the client.
     */
    var resolveRoot: ((String) -> HubCallerRoot)? by AddonSlot(null)

    /** Resolve a caller-relative path to a path in the selected target. */
    var resolveCwd: ((HubCallerRoot, String, String) -> String)? by AddonSlot(null)

    /** Reveal [path], expressed in the caller's namespace. */
    var onHere: ((String, HubCallerRoot) -> Unit)? by AddonSlot(null)

    /** Resolve a caller-relative path to the app's canonical VFS address for opening. */
    var resolveOpenPath: ((String, HubCallerRoot) -> String)? by AddonSlot(null)

    /**
     * Every container id known to the app (`container-<name>`), including
     * stopped ones. The hub merges this with live daemons for ListTargets.
     */
    var containerIds: (() -> List<String>)? by AddonSlot(null)

    /**
     * Every user-visible file location (FTP, SFTP, SAF, AList, ...) exposed by
     * the app. File tools address these by their canonical root URI.
     */
    var locationTargets: (() -> List<HubLocation>)? by AddonSlot(null)

    /** A lease for the foreground run0 target; closing it restores its parent. */
    var onTerminalTarget: ((String, String) -> Closeable)? by AddonSlot(null)
}

data class HubCallerRoot(val containerName: String?, val hostPath: String)

data class HubLocation(
    val kind: String,
    val label: String,
    val root: String,
)
