package io.furryr.file.addon.runtime

import android.app.Activity
import android.app.AppComponentFactory
import android.content.Intent

/** Set by [installAddonInstrumentation]; the factory may run before activation finishes. */
internal object AddonComponentResolverHolder {
    @Volatile
    var resolver: AddonComponentResolver? = null
}

/**
 * Activity instantiation from API 28 on. Activities carry a caller-supplied
 * Intent, so the factory can pick the addon loader here; services have no such
 * argument on this path and are routed through [AddonServiceSlots] instead.
 */
class AddonComponentFactory : AppComponentFactory() {
    override fun instantiateActivity(cl: ClassLoader, className: String, intent: Intent?): Activity {
        val id = intent?.getStringExtra(PLUGIN_EXTRA_ID)
        val real = intent?.getStringExtra(PLUGIN_EXTRA_CLASS)
        if (id != null && real != null) {
            val resolver = AddonComponentResolverHolder.resolver
            val expected = intent.getLongExtra(PLUGIN_EXTRA_GENERATION, resolver?.generation ?: 0L)
            val loader = if (resolver != null && expected == resolver.generation) resolver.loader(id) else null
            if (loader != null) {
                try {
                    return super.instantiateActivity(loader, real, intent)
                } catch (failure: Throwable) {
                    failure.rethrowFatal()
                    resolver?.failed(id, "activity construction", failure)
                }
            }
        }
        return super.instantiateActivity(cl, className, intent)
    }
}
