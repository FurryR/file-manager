package io.furryr.addon.image

import android.content.res.Resources
import io.furryr.file.addon.App
import io.furryr.file.addon.api.AddonSlot

/** Resolves this addon's strings, falling back to host strings for shared keys. */
internal object ImageText {
    private var addonResources: Resources? by AddonSlot(null)
    private var addonPackage: String? by AddonSlot(null)
    private var hostResources: Resources? by AddonSlot(null)
    private var hostPackage: String? by AddonSlot(null)

    fun install(app: App) {
        addonResources = app.resources
        addonPackage = app.addonId
        hostResources = app.context.resources
        hostPackage = app.context.packageName
    }

    fun get(key: String, vararg args: Any): String {
        addonResources?.let { resources ->
            val packageName = addonPackage
            if (packageName != null) {
                val id = resources.getIdentifier(key, "string", packageName)
                if (id != 0) return runCatching { resources.getString(id, *args) }.getOrDefault(key)
            }
        }
        val resources = hostResources ?: return key
        val packageName = hostPackage ?: return key
        val id = resources.getIdentifier(key, "string", packageName)
        if (id == 0) return key
        return runCatching { resources.getString(id, *args) }.getOrDefault(key)
    }
}
