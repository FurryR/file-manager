package io.furryr.addon.wayland

import android.content.Context
import io.furryr.file.addon.AddonService
import io.furryr.file.addon.ServiceCapability
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import android.view.Surface
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Resident compositor host. The Smithay compositor runs its own thread inside
 * this process; this service only owns its lifecycle and the viewer surface, so
 * the Wayland socket and every connected client survive closing or recreating
 * the viewer activity.
 */
class WaylandService : AddonService {
    override val privateProcess: Boolean = true
    override val capability: ServiceCapability = ServiceCapability.SPECIAL_USE

    private lateinit var context: Context
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "wayland-control")
    }
    @Volatile
    private var failure: String? = null
    @Volatile
    private var started = false
    private var attachedSurface: Surface? = null
    private var attachedSize = 0 to 0

    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_ATTACH -> {
                    @Suppress("DEPRECATION")
                    val surface = msg.data.getParcelable<Surface>("surface") ?: return
                    attach(surface, msg.arg1, msg.arg2)
                }
                MSG_DETACH -> detach()
                MSG_SCALE -> msg.data.getFloat("scale", 1f).let(::setScale)
                MSG_READY -> executor.execute {
                    val data = Bundle().apply {
                        putBoolean("started", started)
                        failure?.let { putString("failure", it) }
                    }
                    msg.replyTo?.send(Message.obtain(null, MSG_READY).apply { this.data = data })
                }
                else -> super.handleMessage(msg)
            }
        }
    })

    override fun onCreate(context: Context) {
        this.context = context
        executor.execute {
            try {
                WaylandManager.ensurePrepared(context.applicationContext)
                val metrics = context.resources.displayMetrics
                // Output geometry must exist before any client connects; the
                // viewer's real surface size replaces it on attach.
                val error = NativeCompositor.nativeStart(
                    WaylandManager.socketDir(context.applicationContext).absolutePath,
                    WaylandManager.xkbDir(context.applicationContext).absolutePath,
                    metrics.widthPixels,
                    metrics.heightPixels,
                    WaylandManager.displayScale(context.applicationContext),
                )
                if (error != null) {
                    failure = error
                    Log.e(TAG, "Cannot start Wayland host: $error")
                    return@execute
                }
                val socket = File(WaylandManager.socketDir(context.applicationContext), WaylandManager.SOCKET_NAME)
                if (!socket.exists()) {
                    val message = "compositor did not create $socket"
                    failure = message
                    Log.e(TAG, message)
                    return@execute
                }
                started = true
                Log.i(TAG, "Wayland host ready: $socket")
            } catch (error: Exception) {
                failure = error.message ?: error.toString()
                Log.e(TAG, "Cannot start Wayland host", error)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun attach(surface: Surface, width: Int, height: Int) {
        executor.execute {
            attachedSurface = surface
            attachedSize = width to height
            NativeCompositor.nativeAttachSurface(surface, width, height)
        }
    }

    private fun detach() {
        executor.execute {
            NativeCompositor.nativeDetachSurface()
            attachedSurface = null
        }
    }

    private fun setScale(scale: Float) {
        executor.execute { NativeCompositor.nativeSetScale(scale) }
    }

    override fun onDestroy() {
        executor.execute {
            NativeCompositor.nativeStop()
        }
        executor.shutdown()

    }

    private companion object {
        const val TAG = "WaylandService"
        const val MSG_ATTACH = 1
        const val MSG_DETACH = 2
        const val MSG_SCALE = 3
        const val MSG_READY = 4
    }
}
