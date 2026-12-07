package io.furryr.file.addon.runtime

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import io.furryr.file.addon.AddonService
import io.furryr.file.addon.AddonServiceHost
import io.furryr.file.addon.ServiceCapability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

const val PACKAGE = "io.furryr.file.addon.runtime"

/**
 * One host service component per capability.
 *
 * Activities are created per launch, so one stub serves any number of addon
 * activities. Services are keyed by ComponentName in `ActivityThread.mServices`:
 * one component is one live instance. A capability is an exclusive resource
 * anyway (one microphone, one foreground slot), so the component *is* the
 * capability: two addon services can run at once only when they need different
 * capabilities, and the second claimant of the same one fails loudly instead of
 * silently sharing it.
 *
 * The stub forwards the real lifecycle — `startId`, `stopSelf`, binder — to the
 * addon's [AddonService] body, so a addon never subclasses
 * `android.app.Service` and the same path works on every API level.
 */
object AddonServices {
    private class Owner(val addonId: String, val className: String, val body: AddonService)

    private val owners = HashMap<ServiceCapability, Owner>()
    private val bodies = HashMap<String, Owner>()
    private val running = MutableStateFlow<Set<String>>(emptySet())

    /** Stub component for a capability; must match the host manifest. */
    fun stubFor(capability: ServiceCapability): String = when (capability) {
        ServiceCapability.SPECIAL_USE -> "$PACKAGE.AddonSpecialUseServiceStub"
        ServiceCapability.MICROPHONE -> "$PACKAGE.AddonMicrophoneServiceStub"
    }

    /** Stub component for a service, honouring its private-process request. */
    fun stubFor(capability: ServiceCapability, privateProcess: Boolean): String =
        if (privateProcess) "$PACKAGE.AddonPrivateProcessServiceStub" else stubFor(capability)

    fun capabilityOf(stub: String): ServiceCapability = when (stub) {
        "$PACKAGE.AddonMicrophoneServiceStub" -> ServiceCapability.MICROPHONE
        else -> ServiceCapability.SPECIAL_USE
    }

    /** The running body for a addon service, if any. */
    fun find(addonId: String, className: String): AddonService? =
        synchronized(this) { bodies["$addonId/$className"]?.body }

    /**
     * Claims the capability for this addon service. A second claimant of the
     * same capability fails here, before any component starts.
     */
    fun claim(addonId: String, className: String, body: AddonService): Result<Unit> = synchronized(this) {
        val key = "$addonId/$className"
        bodies[key]?.let { return Result.success(Unit) }
        val capability = body.capability
        owners[capability]?.let {
            return Result.failure(IllegalStateException(
                "Service capability $capability is held by ${it.addonId}/${it.className}",
            ))
        }
        val owner = Owner(addonId, className, body)
        owners[capability] = owner
        bodies[key] = owner
        running.value = bodies.keys.toSet()
        Result.success(Unit)
    }

    fun release(addonId: String, className: String): Unit = synchronized(this) {
        val owner = bodies.remove("$addonId/$className") ?: return
        if (owners[owner.body.capability] === owner) owners.remove(owner.body.capability)
        running.value = bodies.keys.toSet()
    }

    /** The body a capability's stub drives, if the capability is claimed. */
    fun bodyFor(capability: ServiceCapability): AddonService? = synchronized(this) {
        owners[capability]?.body
    }

    /** Called by the stub when its component is going away. */
    fun destroy(capability: ServiceCapability): Unit = synchronized(this) {
        val owner = owners.remove(capability) ?: return
        try {
            owner.body.onDestroy()
        } finally {
            bodies.remove("${owner.addonId}/${owner.className}")
            running.value = bodies.keys.toSet()
        }
    }

    suspend fun stopAll(context: Context) {
        val snapshot = synchronized(this) { bodies.values.toList() }
        snapshot.forEach { owner ->
            val stopped = context.stopService(Intent().setClassName(context.packageName,
                stubFor(owner.body.capability, owner.body.privateProcess)))
            if (!stopped || owner.body.privateProcess) release(owner.addonId, owner.className)
        }
        withTimeout(10_000) { running.first { it.isEmpty() } }
    }

    fun accepts(capability: ServiceCapability, intent: Intent?): Boolean = synchronized(this) {
        val owner = owners[capability] ?: return false
        val expected = AddonComponentResolverHolder.resolver?.generation ?: return false
        intent?.getLongExtra(PLUGIN_EXTRA_GENERATION, -1L) == expected &&
            intent.getStringExtra(PLUGIN_EXTRA_ID) == owner.addonId &&
            intent.getStringExtra(PLUGIN_EXTRA_CLASS) == owner.className
    }
}

/**
 * Shared stub body: the framework owns the component identity, this drives the
 * claimed addon body with the real lifecycle arguments.
 */
abstract class AddonServiceStubBase(private val capability: ServiceCapability) :
    Service(), AddonServiceHost {
    private var reported = false

    private val body: AddonService? get() = AddonServices.bodyFor(capability)

    override fun onCreate() {
        super.onCreate()
        body?.onAttachHost(this)
        body?.onCreate(this)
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val target = body?.takeIf { AddonServices.accepts(capability, intent) } ?: return missing(intent, startId)
        return target.onStartCommand(intent, flags, startId)
    }

    override fun onBind(intent: Intent): IBinder? = body?.takeIf { AddonServices.accepts(capability, intent) }?.onBind(intent)

    override fun onUnbind(intent: Intent?): Boolean = body?.onUnbind(intent) ?: false

    override fun onRebind(intent: Intent?) {
        body?.onRebind(intent)
    }

    override fun onDestroy() {
        AddonServices.destroy(capability)
        super.onDestroy()
    }

    private fun missing(intent: Intent?, startId: Int): Int {
        if (!reported) {
            reported = true
            android.util.Log.w(
                "AddonServiceStub",
                "No addon service for $capability: " +
                    (intent?.getStringExtra(PLUGIN_EXTRA_CLASS) ?: "unknown"),
            )
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }
}

class AddonSpecialUseServiceStub : AddonServiceStubBase(ServiceCapability.SPECIAL_USE)
class AddonMicrophoneServiceStub : AddonServiceStubBase(ServiceCapability.MICROPHONE)
