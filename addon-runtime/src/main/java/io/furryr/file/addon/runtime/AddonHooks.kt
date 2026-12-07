package io.furryr.file.addon.runtime

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.view.WindowManager
import io.furryr.file.addon.AddonService

/**
 * Activity attributes the client owns. Unlike launch mode and task affinity,
 * these are consumed in this process, so they can be applied to the real addon
 * instance instead of forcing another stub.
 */
data class ComponentAttributes(
    val screenOrientation: Int = -1,
    val softInputMode: Int = 0,
    val uiOptions: Int = 0,
)

/** Resolves a addon's loader, resource-wrapped context and service bodies. */
interface AddonComponentResolver {
    val generation: Long get() = 0L
    fun failed(addonId: String, stage: String, failure: Throwable) {}
    fun loader(addonId: String): ClassLoader?
    fun context(addonId: String): Context?

    /** The addon's resources layered over [base]; null keeps the host context. */
    fun activityContext(addonId: String, base: Context, loader: ClassLoader?): Context? = null

    /** The addon's own service body, or null when the class cannot be created. */
    fun service(addonId: String, className: String): AddonService? = null

    /**
     * The launch mode declared for a addon activity. The stub must carry the
     * same mode, because system_server reads it from the stub's static entry and
     * the client cannot change the task decision afterwards.
     */
    fun launchMode(addonId: String, className: String): String = "standard"

    /**
     * Component attributes the client applies after the instance exists.
     * `null` means the addon did not declare the attribute.
     */
    fun componentAttributes(addonId: String, className: String): ComponentAttributes? = null
}

/**
 * Instrumentation wrapper: a stub launch is turned into the real addon class
 * before the framework attaches it. Everything else delegates to the host.
 */
private class AddonInstrumentation(
    private val base: Instrumentation,
    private val initialResolver: AddonComponentResolver,
) : Instrumentation() {
    private val resolver: AddonComponentResolver
        get() = AddonComponentResolverHolder.resolver ?: initialResolver
    override fun newActivity(cl: ClassLoader?, className: String?, intent: Intent?): Activity {
        val id = intent?.getStringExtra(PLUGIN_EXTRA_ID)
        val real = intent?.getStringExtra(PLUGIN_EXTRA_CLASS)
        if (id != null && real != null) {
            val expected = intent.getLongExtra(PLUGIN_EXTRA_GENERATION, resolver.generation)
            val loader = if (expected == resolver.generation) resolver.loader(id) else null
            if (loader != null) {
                try {
                    return super.newActivity(loader, real, intent)
                } catch (failure: Throwable) {
                    failure.rethrowFatal()
                    resolver.failed(id, "activity construction", failure)
                }
            }
        }
        return super.newActivity(cl, className, intent)
    }

    override fun onException(obj: Any?, failure: Throwable): Boolean {
        failure.rethrowFatal()
        val activity = obj as? Activity ?: return base.onException(obj, failure)
        val id = activity.intent?.getStringExtra(PLUGIN_EXTRA_ID) ?: return base.onException(obj, failure)
        resolver.failed(id, "activity lifecycle", failure)
        activity.startActivity(Intent(activity, AddonRecoveryActivity::class.java).putExtra(PLUGIN_EXTRA_ID, id))
        activity.finish()
        return true
    }

    override fun callActivityOnCreate(activity: Activity, icicle: Bundle?) {
        activity.intent?.getStringExtra(PLUGIN_EXTRA_ID)?.let { AddonActivities.created(activity, it) }
        applyAttributes(activity)
        clearInheritedIcon(activity)
        base.callActivityOnCreate(activity, icicle)
    }

    /**
     * The stub's `ActivityInfo.icon` is the host launcher icon id. A addon
     * activity carries only the addon resource table, where that numeric id can
     * name a string; `PhoneWindow` then tries to load it as a drawable before
     * `onCreate` and the activity dies. The addon screen has no decor icon of
     * its own, so zeroing the inherited field is enough.
     */
    private fun clearInheritedIcon(activity: Activity) {
        runCatching {
            val field = Activity::class.java.getDeclaredField("mActivityInfo").apply {
                isAccessible = true
            }
            val info = field.get(activity) as? android.content.pm.ActivityInfo ?: return
            info.icon = 0
            // ActivityInfo.getIconResource() falls back to the application icon,
            // which is the host launcher id. Give the activity its own copy with
            // both icons cleared instead of mutating the shared host ApplicationInfo.
            info.applicationInfo?.let { app ->
                val copy = android.content.pm.ApplicationInfo(app).apply {
                    icon = 0
                }
                info.applicationInfo = copy
            }
        }
    }

    override fun callActivityOnNewIntent(activity: Activity, intent: Intent?) {
        base.callActivityOnNewIntent(activity, intent)
    }

    override fun callActivityOnResume(activity: Activity) = base.callActivityOnResume(activity)
    override fun callActivityOnPause(activity: Activity) = base.callActivityOnPause(activity)
    override fun callActivityOnStop(activity: Activity) = base.callActivityOnStop(activity)
    override fun callActivityOnDestroy(activity: Activity) {
        try { base.callActivityOnDestroy(activity) } finally { AddonActivities.destroyed(activity) }
    }
    override fun callActivityOnStart(activity: Activity) = base.callActivityOnStart(activity)
    override fun callActivityOnRestart(activity: Activity) = base.callActivityOnRestart(activity)
    override fun callActivityOnUserLeaving(activity: Activity) = base.callActivityOnUserLeaving(activity)

    override fun callActivityOnSaveInstanceState(activity: Activity, outState: Bundle) =
        base.callActivityOnSaveInstanceState(activity, outState)

    override fun callActivityOnRestoreInstanceState(activity: Activity, savedInstanceState: Bundle) =
        base.callActivityOnRestoreInstanceState(activity, savedInstanceState)

    override fun getContext(): Context? = base.context

    /**
     * Applies the addon's declared client-side attributes. This runs before
     * `onCreate`, so soft input mode is in place when the window is created.
     */
    private fun applyAttributes(activity: Activity) {
        val id = activity.intent?.getStringExtra(PLUGIN_EXTRA_ID) ?: return
        val className = activity.intent.getStringExtra(PLUGIN_EXTRA_CLASS) ?: return
        val attributes = resolver.componentAttributes(id, className) ?: return
        if (attributes.screenOrientation != -1) {
            activity.requestedOrientation = attributes.screenOrientation
        }
        if (attributes.softInputMode != 0) {
            activity.window?.setSoftInputMode(attributes.softInputMode)
        }
        if (attributes.uiOptions != 0) {
            activity.window?.decorView?.systemUiVisibility = attributes.uiOptions
        }
    }
}

/** Swap ActivityThread's instrumentation once per process. */
fun installAddonInstrumentation(resolver: AddonComponentResolver) {
    AddonComponentResolverHolder.resolver = resolver
    runCatching {
        val threadClass = Class.forName("android.app.ActivityThread")
        val current = threadClass.getMethod("currentActivityThread").invoke(null) ?: return
        val field = threadClass.getDeclaredField("mInstrumentation").apply { isAccessible = true }
        val base = field.get(current) as? Instrumentation ?: return
        if (base is AddonInstrumentation) return
        field.set(current, AddonInstrumentation(base, resolver))
    }
}
