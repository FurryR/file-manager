package io.furryr.file.editor

import android.content.Context
import android.content.res.Resources
import android.view.ContextThemeWrapper
import io.furryr.file.addon.App

/**
 * Editor strings: the addon's own `resources.arsc` first, then the host's
 * strings by name for the generic rows it shares (`cancel`, `delete`, ...).
 *
 * The resources are captured at activation. `App.text` resolves through the
 * addon runtime's current owner, which is another addon once activation ends,
 * so the editor must not read through it later.
 */
object EditorText {
    @Volatile
    private var addonResources: Resources? = null
    @Volatile
    private var addonPackage: String? = null
    @Volatile
    private var hostResources: Resources? = null
    @Volatile
    private var hostPackage: String? = null

    fun install(app: App) {
        addonResources = app.resources
        addonPackage = app.addonId
        hostResources = app.context.resources
        hostPackage = app.context.packageName
    }

    /** Keep Activity services while Sora and its inflater resolve addon ids. */
    internal fun viewContext(base: Context): Context {
        val installed = checkNotNull(addonResources) { "Editor resources are not installed" }
        val resources = Resources(
            installed.assets,
            base.resources.displayMetrics,
            base.resources.configuration,
        )
        val theme = resources.newTheme().apply { setTo(base.theme) }
        // ContextThemeWrapper clones LayoutInflater in this context; delegating
        // the host inflater would give Sora's child views host-only resources.
        return object : ContextThemeWrapper(base, theme) {
            override fun getResources(): Resources = resources
            override fun getAssets() = resources.assets
            override fun getClassLoader(): ClassLoader = EditorText::class.java.classLoader!!
        }
    }

    fun get(key: String, vararg args: Any): String {
        addonResources?.let { resources ->
            val id = resources.getIdentifier(key, "string", addonPackage)
                .takeIf { it != 0 }
                ?: resources.getIdentifier(key, "string", null)
            if (id != 0) return runCatching { resources.getString(id, *args) }.getOrDefault(key)
        }
        val resources = hostResources ?: return key
        val packageName = hostPackage ?: return key
        val id = resources.getIdentifier(key, "string", packageName)
        if (id == 0) return key
        return runCatching { resources.getString(id, *args) }.getOrDefault(key)
    }
}
