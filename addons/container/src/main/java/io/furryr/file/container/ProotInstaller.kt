package io.furryr.file.container

import io.furryr.addon.container.api.*
import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Locates the proot binary and ensures it is executable.
 *
 * The container addon's `App.nativeDir()` is authoritative; nativeLibraryDir
 * remains the fallback for a host build without the addon payload. The binary
 * path is obtained via [expectedPath]; call [install] before first use.
 */
object ProotInstaller {
    private const val BINARY_NAME = "libproot.so"
    private const val TAG = "ProotInstaller"

    /** Extracted `assets/lib/<abi>/` directory published by the addon runtime. */
    var binaryDir: File? by io.furryr.file.addon.api.AddonSlot(null)

    private fun dirOf(context: Context): File =
        binaryDir ?: File(context.applicationContext.applicationInfo.nativeLibraryDir)

    fun install(context: Context): Result<File> = runCatching {
        val binary = File(dirOf(context), BINARY_NAME)
        if (!binary.exists()) {
            throw IOException("proot binary not found at ${binary.absolutePath}")
        }
        if (!binary.canExecute()) {
            if (!binary.setExecutable(true, true)) {
                android.util.Log.w(TAG, "setExecutable returned false for ${binary.absolutePath}")
            }
        }
        android.util.Log.d(TAG, "proot ready at ${binary.absolutePath}")
        binary
    }

    fun expectedPath(context: Context): File = File(dirOf(context), BINARY_NAME)
}
