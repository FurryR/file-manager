package io.furryr.file.addon

import android.content.Context
import android.content.Intent
import android.os.IBinder

/**
 * Foreground capabilities a addon service can hold. The host manifest declares
 * one stub per capability with the matching `foregroundServiceType`, so the
 * declared type is never wider than what the service actually does.
 */
enum class ServiceCapability { SPECIAL_USE, MICROPHONE }

/**
 * A addon service body.
 *
 * The host owns the component identity and drives this object, so the addon
 * never subclasses `android.app.Service` and the same path works on every API
 * level. A capability is an exclusive resource, so one service holds it at a
 * time; the second holder fails instead of silently sharing the component.
 */
interface AddonService {
    /** Must be declared before the host starts the service. */
    val capability: ServiceCapability get() = ServiceCapability.SPECIAL_USE

    /**
     * Run the stub in the private `:addon_service` process.
     *
     * Services that own native/audio state (PulseAudio today) need a process
     * whose lifetime and class/native directories are theirs; the host declares
     * one private-process stub and routes such services there.
     */
    val privateProcess: Boolean get() = false

    fun onCreate(context: Context) {}
    fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        android.app.Service.START_NOT_STICKY

    /** The hosting stub, so a body can promote it to a foreground service. */
    fun onAttachHost(host: AddonServiceHost) {}

    fun onBind(intent: Intent?): IBinder? = null
    fun onUnbind(intent: Intent?): Boolean = false
    fun onRebind(intent: Intent?) {}
    fun onDestroy() {}
}
