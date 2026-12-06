package io.furryr.file.addon.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources

/** A process-lived locale snapshot, independent of the application's system resources. */
internal class AddonRuntimeContext(base: Context) : ContextWrapper(base) {
    private val localizedResources = Resources(
        base.assets,
        base.resources.displayMetrics,
        Configuration(base.resources.configuration),
    )

    override fun getResources(): Resources = localizedResources
    override fun getApplicationContext(): Context = this

    @Suppress("DEPRECATION")
    fun updateConfiguration(configuration: Configuration) {
        localizedResources.updateConfiguration(configuration, baseContext.resources.displayMetrics)
    }
}
