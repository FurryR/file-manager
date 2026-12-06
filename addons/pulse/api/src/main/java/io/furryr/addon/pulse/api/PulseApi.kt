package io.furryr.addon.pulse.api

import android.content.Context
import java.io.File

/** The resident PulseAudio host, exported by the pulse addon. */
interface PulseApi {
    companion object {
        const val DEFAULT_BUFFER_MS = 200
        const val MIN_BUFFER_MS = 10
        const val MAX_BUFFER_MS = 1000
        const val CONTAINER_SOCKET = "/dev/pulse"
        const val CONTAINER_SOCKET_DIR = "/dev/audio"
        const val CONTAINER_SOCKET_TARGET = "$CONTAINER_SOCKET_DIR/pulse"
    }

    fun configure(enabled: Boolean, micEnabled: Boolean, bufferMs: Int)
    fun isEnabled(): Boolean
    fun isMicEnabled(): Boolean
    fun bufferMs(): Int
    fun setEnabled(context: Context, value: Boolean)
    fun setMicEnabled(value: Boolean)
    fun setBufferMs(value: Int)
    fun ensureResident(context: Context)
    fun ensureHost(context: Context)
    fun socketDir(context: Context): File
    fun socketPath(context: Context): File
    fun environment(): Map<String, String>
}

