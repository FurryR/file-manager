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
    fun runtime(context: Context, intent: Intent): AddonRuntime {
        val generation = intent.getLongExtra(PLUGIN_EXTRA_GENERATION, -1L)
        require(generation > 0) { "Missing service generation" }
        runtime?.let {
            require(it.generation().generation == generation) { "Private addon process belongs to another generation" }
            return it
        }
        val created = AddonRuntime(
            context.applicationContext,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
        created.loadForServices(
            generation,
            requireNotNull(intent.getStringArrayListExtra(PRIVATE_PACKAGE_IDS)) { "Missing service packages" },
            requireNotNull(intent.getStringArrayListExtra(PRIVATE_PACKAGE_DIGESTS)) { "Missing service digests" },
        )
        runtime = created
        return created
    }
}

private const val PRIVATE_PACKAGE_IDS = "io.furryr.file.addon.packages"
private const val PRIVATE_PACKAGE_DIGESTS = "io.furryr.file.addon.digests"

internal fun Intent.withAddonSnapshot(generation: AddonGeneration, privateProcess: Boolean): Intent {
    if (privateProcess) {
        val ids = ArrayList<String>(generation.active.size)
        val digests = ArrayList<String>(generation.active.size)
        for (descriptor in generation.active) {
            ids.add(descriptor.id)
            digests.add(descriptor.sha256)
        }
        putStringArrayListExtra(PRIVATE_PACKAGE_IDS, ids)
        putStringArrayListExtra(PRIVATE_PACKAGE_DIGESTS, digests)
    }
    return this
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
    private var owner: String? = null
    private var generation = 0L

    override fun onCreate() {
        super.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PRIVATE_SHUTDOWN) {
            @Suppress("DEPRECATION")
            val receiver = intent.getParcelableExtra<android.os.ResultReceiver>(PRIVATE_SHUTDOWN_RECEIVER)
            try {
                body?.onDestroy()
                body = null
            } finally {
                receiver?.send(0, android.os.Bundle().apply { putBinder(PRIVATE_PROCESS_BINDER, android.os.Binder()) })
                stopSelf()
                android.os.Handler(mainLooper).post { android.os.Process.killProcess(android.os.Process.myPid()) }
            }
            return START_NOT_STICKY
        }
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
        val expected = intent?.getLongExtra(PLUGIN_EXTRA_GENERATION, -1L) ?: -1L
        body?.let {
            if (expected != generation || intent?.getStringExtra(PLUGIN_EXTRA_ID) != owner) {
                Log.w("AddonService", "Refusing service from a different owner/generation")
                return null
            }
            return it
        }
        val id = intent?.getStringExtra(PLUGIN_EXTRA_ID)
        val className = intent?.getStringExtra(PLUGIN_EXTRA_CLASS)
        if (id == null || className == null) {
            Log.w("AddonService", "Private-process stub started without a addon id/class")
            return null
        }
        val created = runCatching {
            val runtime = PrivateAddonProcess.runtime(this, requireNotNull(intent))
            require(className in runtime.generation().byId.getValue(id).metadata.services) {
                "Undeclared addon service $className"
            }
            runtime.loader(id).loadClass(className)
                .getDeclaredConstructor().newInstance() as AddonService
        }.onFailure {
            Log.w("AddonService", "Cannot create $id/$className in the private process", it)
        }.getOrNull() ?: return null
        created.onAttachHost(this)
        created.onCreate(this)
        body = created
        owner = id
        generation = expected
        return created
    }
}
