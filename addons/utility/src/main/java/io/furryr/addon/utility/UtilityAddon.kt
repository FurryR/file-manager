package io.furryr.addon.utility

import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.addon.utility.api.UtilityApi
import java.io.File

/**
 * The `run0`/`here`/`agent` clients, shipped as this addon's payload.
 *
 * The runtime extracts `assets/lib/<abi>/` once per version; this addon marks
 * the three files executable and publishes the directory, and the daemon links
 * the names into the PATH directory every shell inherits.
 */
class UtilityAddon : Addon {
    override fun register(app: App) {
        // Capture this addon's native directory while `register` owns the
        // identity: `App.nativeDir()` resolves against the current owner, which
        // is the last addon by the time the exported API is called.
        val nativeDir = app.nativeDir()
        val api = object : UtilityApi {
            override fun binaryDir(): String? {
                val dir = nativeDir ?: return null
                for (name in NAMES) {
                    val file = File(dir, name)
                    if (file.exists()) file.setExecutable(true, true)
                }
                return dir.absolutePath
            }
        }
        app.export(UtilityApi::class.java, api)
    }

    private companion object {
        val NAMES = listOf("run0", "here", "agent")
    }
}
