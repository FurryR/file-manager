package io.furryr.file.render

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

/** The browser addon's own resource table, for keys only the addon ships. */
internal object BrowserStrings {
    var resources: android.content.res.Resources? by io.furryr.file.addon.api.AddonSlot(null)

    var packageName: String by io.furryr.file.addon.api.AddonSlot("")

    var assets: android.content.res.AssetManager? by io.furryr.file.addon.api.AddonSlot(null)
}

/**
 * Resolve a browser string: the addon's own table first, then the host APK.
 *
 * The WebView body composes inside the host Activity, so `LocalContext` carries
 * the host Resources; addon resource ids would not resolve there.
 */
internal fun Context.hostText(name: String, vararg args: Any): String {
    val own = BrowserStrings.resources
    val ownPackage = BrowserStrings.packageName
    if (own != null && ownPackage.isNotEmpty()) {
        val ownId = own.getIdentifier(name, "string", ownPackage)
        if (ownId != 0) return own.getString(ownId, *args)
    }
    // Addon settings activities carry only the addon resource table, and the
    // WebView body runs on the host context; resolve host strings from the
    // host package either way instead of trusting the current context.
    val hostPackage = applicationInfo.packageName
    val hostResources = runCatching {
        createPackageContext(hostPackage, 0).resources
    }.getOrElse { resources }
    val id = hostResources.getIdentifier(name, "string", hostPackage)
    return if (id != 0) hostResources.getString(id, *args) else name
}

@Composable
internal fun hostText(name: String, vararg args: Any): String {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val key = args.toList()
    return remember(name, key, context, configuration) { context.hostText(name, *key.toTypedArray()) }
}

internal fun isWebUrl(text: String): Boolean {
    val lower = text.lowercase()
    return lower.startsWith("http://") || lower.startsWith("https://")
}
