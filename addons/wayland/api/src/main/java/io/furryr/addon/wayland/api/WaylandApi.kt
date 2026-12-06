package io.furryr.addon.wayland.api

import android.content.Context

/**
 * The nested Wayland host, exported by the wayland addon.
 *
 * Containers ask for the bind mounts and environment; the viewer activity now
 * lives in the addon and is launched through the addon activity stubs.
 */
interface WaylandApi {
    companion object {
        const val CONTAINER_RUNTIME_DIR = "/dev/wayland"
    }

    fun ensureHost(context: Context)
    fun environment(context: Context): Map<String, String>
    fun bindMounts(context: Context): List<Pair<String, String>>
}

