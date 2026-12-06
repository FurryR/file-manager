package io.furryr.file.addon.api.execution

import java.io.File

/** The credential a deployed executable must run under. */
enum class ExecutionIdentity { APP, ROOT, SHELL }

/**
 * Publishes one addon's extracted native directory where [identity] can reach
 * it. App-private storage is unreadable to the adb shell UID, so a `SHELL`
 * payload has to be staged outside it; `ROOT` and `APP` read it in place.
 */
interface ExecutableDeployer {
    suspend fun deploy(
        ownerId: String,
        nativeDir: File,
        identity: ExecutionIdentity,
    ): Result<File>
}
