package io.furryr.file.addon.runtime

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import io.furryr.file.addon.AddonService
import io.furryr.file.addon.AddonServiceHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The addon runtime inside the private `:addon_service` process.
 *
 * That process starts with no shell state: it loads the selected generation's
 * code and native payloads without running addon registration, which requires
 * host exports. Service classes resolve through the same loader train as in
 * the app process.
 */
internal object PrivateAddonProcess {
    @Volatile
    private var runtime: AddonRuntime? = null

    @Synchronized
    fun runtime(context: Context): AddonRuntime {
        runtime?.let { return it }
        val created = AddonRuntime(
            context.applicationContext,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
        created.loadForServices(1L)
        runtime = created
        return created
    }
}

/**
 * One stub for every private-process addon service.
 *
 * The component cannot be per capability here (a private process is a resource
 * of its own), so the addon id and class arrive in the intent and the body is
 * instantiated on the first start or bind. Lifecycle forwarding matches the
 * shared stub, including foreground promotion.
 */
class AddonPrivateProcessServiceStub : Service(), AddonServiceHost {
    private var body: AddonService? = null

    override fun onCreate() {
        super.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = ensureBody(intent)
        if (current == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return current.onStartCommand(intent, flags, startId)
    }

    override fun onBind(intent: Intent?): IBinder? = ensureBody(intent)?.onBind(intent)

    override fun onUnbind(intent: Intent?): Boolean = body?.onUnbind(intent) ?: false

    override fun onRebind(intent: Intent?) {
        body?.onRebind(intent)
    }

    override fun onDestroy() {
        body?.onDestroy()
        body = null
        super.onDestroy()
    }

    override fun startForeground(id: Int, notification: android.app.Notification, type: Int?) {
        if (type != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(id, notification, type)
        } else {
            startForeground(id, notification)
        }
    }

    override fun clearForeground(remove: Boolean) {
        stopForeground(if (remove) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH)
    }

    private fun ensureBody(intent: Intent?): AddonService? {
        body?.let { return it }
        val id = intent?.getStringExtra(PLUGIN_EXTRA_ID)
        val className = intent?.getStringExtra(PLUGIN_EXTRA_CLASS)
        if (id == null || className == null) {
            Log.w("AddonService", "Private-process stub started without a addon id/class")
            return null
        }
        val created = runCatching {
            val runtime = PrivateAddonProcess.runtime(this)
            runtime.loader(id).loadClass(className)
                .getDeclaredConstructor().newInstance() as AddonService
        }.onFailure {
            Log.w("AddonService", "Cannot create $id/$className in the private process", it)
        }.getOrNull() ?: return null
        created.onAttachHost(this)
        created.onCreate(this)
        body = created
        return created
    }
}
