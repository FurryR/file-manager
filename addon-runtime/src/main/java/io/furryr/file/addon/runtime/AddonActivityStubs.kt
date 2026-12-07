package io.furryr.file.addon.runtime

import android.app.Activity
import android.content.Intent

const val PLUGIN_EXTRA_ID = "io.furryr.file.addon.id"
const val PLUGIN_EXTRA_CLASS = "io.furryr.file.addon.class"
const val PLUGIN_EXTRA_LAUNCH_MODE = "io.furryr.file.addon.launchMode"
const val PLUGIN_EXTRA_GENERATION = "io.furryr.file.addon.generation"

/** Host manifest activity stubs, one per launch mode. */
object AddonActivityStubs {
    /** Keep in sync with the `<activity>` entries in the host manifest. */
    private val byMode = listOf(
        "standard" to "AddonStandardActivityStub",
        "singleTop" to "AddonSingleTopActivityStub",
        "singleTask" to "AddonSingleTaskActivityStub",
        "singleInstance" to "AddonSingleInstanceActivityStub",
    ).associate { (mode, name) -> mode to "$PACKAGE.$name" }

    /**
     * Stub for a launch mode.
     *
     * The mode decides how system_server places the component in a task, and that
     * decision is taken from the stub's static manifest entry, before the client
     * process is involved. So the stub has to *be* that mode: the addon's
     * declared mode selects the component, and the real class is only swapped in
     * afterwards. The client cannot change the decision after AMS made it.
     */
    fun forMode(mode: String): String = byMode[mode] ?: byMode.getValue("standard")
}

/**
 * Rewrite a addon activity to the stub that matches its declared launch mode.
 * `taskAffinity` is rejected at import: the task a component joins is chosen by
 * system_server from the static manifest, and a stub cannot stand in for it.
 */
fun Intent.forAddon(addonPackage: String, hostPackage: String, launchMode: String): Intent {
    val target = component ?: return this
    // Intent(context, Class) uses the host package even for addon classes.
    // Only declared addon activities may be redirected from that package.
    if (target.packageName != addonPackage &&
        (target.packageName != hostPackage ||
            AddonComponentResolverHolder.resolver?.componentAttributes(addonPackage, target.className) == null)
    ) return this
    return Intent(this).setClassName(hostPackage, AddonActivityStubs.forMode(launchMode))
        .putExtra(PLUGIN_EXTRA_ID, addonPackage)
        .putExtra(PLUGIN_EXTRA_CLASS, target.className)
        .putExtra(PLUGIN_EXTRA_LAUNCH_MODE, launchMode)
        .putExtra(PLUGIN_EXTRA_GENERATION, AddonComponentResolverHolder.resolver?.generation ?: 0L)
}

/**
 * Rewrite a addon service to the stub of the body's capability. The body must
 * already be claimed through `App.startService`, which is where a capability
 * conflict is reported; here the component is just the capability's identity.
 */
fun Intent.forAddonService(addonPackage: String, hostPackage: String): Intent {
    val target = component ?: return this
    if (target.packageName != addonPackage && target.packageName != hostPackage) return this
    val body = AddonServices.find(addonPackage, target.className) ?: run {
        if (target.packageName == hostPackage) return this
        error("Addon service ${target.className} is not started")
    }
    return Intent(this).setClassName(hostPackage, AddonServices.stubFor(body.capability, body.privateProcess))
        .putExtra(PLUGIN_EXTRA_ID, addonPackage)
        .putExtra(PLUGIN_EXTRA_CLASS, target.className)
        .putExtra(PLUGIN_EXTRA_GENERATION, AddonComponentResolverHolder.resolver?.generation ?: 0L)
}

/**
 * A stub only runs when the swap did not happen. Each mode's stub reports the
 * failure and hands the caller to the recovery page.
 */
abstract class AddonActivityStubBase : Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, AddonRecoveryActivity::class.java).apply {
            putExtra(PLUGIN_EXTRA_ID, intent?.getStringExtra(PLUGIN_EXTRA_ID))
            putExtra(PLUGIN_EXTRA_CLASS, intent?.getStringExtra(PLUGIN_EXTRA_CLASS))
        })
        finish()
    }
}

class AddonStandardActivityStub : AddonActivityStubBase()
class AddonSingleTopActivityStub : AddonActivityStubBase()
class AddonSingleTaskActivityStub : AddonActivityStubBase()
class AddonSingleInstanceActivityStub : AddonActivityStubBase()
