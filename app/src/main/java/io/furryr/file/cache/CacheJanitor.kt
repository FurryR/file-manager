package io.furryr.file.cache

import android.content.Context
import io.furryr.file.container.ContainerManager
import java.io.File

/**
 * One sweep of container runtime leftovers.
 *
 * Every container keeps its own `/tmp`, `/run` and proot directories under
 * `cacheDir/container/<id>`. A killed process, a deleted or a renamed
 * container leaves them behind, and this sweep reclaims them. Transient
 * staging files unlink themselves on open and need no sweep.
 */
object CacheJanitor {
    fun sweep(context: Context) {
        sweepContainers(context, File(context.cacheDir, "container"))
    }

    private fun sweepContainers(context: Context, root: File) {
        val entries = root.listFiles() ?: return
        // A read failure keeps every runtime dir: deleting a live one would
        // break a running container.
        val live = ContainerManager.listContainers(context).getOrNull()
            ?.mapTo(mutableSetOf()) { ContainerManager.runtimeId(it.name) }
            ?: return
        entries.forEach { entry ->
            // The shared resolver and login profile are files in this directory.
            if (!entry.isDirectory || entry.name in live) return@forEach
            runCatching { entry.deleteRecursively() }
        }
    }
}
