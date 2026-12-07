package io.furryr.file.terminal

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

/** The terminal addon's own resource table, for keys only the addon ships. */
internal object TerminalStrings {
    var resources: android.content.res.Resources? by io.furryr.file.addon.api.AddonSlot(null)

    var packageName: String by io.furryr.file.addon.api.AddonSlot("")

    var hostResources: android.content.res.Resources? by io.furryr.file.addon.api.AddonSlot(null)
    var hostPackageName: String by io.furryr.file.addon.api.AddonSlot("")
}

/**
 * Resolve a terminal string: the addon's own table first, then the host APK.
 *
 * The sheet is composed inside the host Activity, so `LocalContext` carries the
 * host Resources and the addon's own ids would not resolve there; the addon
 * therefore installs its table at registration.
 */
internal fun Context.hostText(name: String, vararg args: Any): String {
    val own = TerminalStrings.resources
    val ownPackage = TerminalStrings.packageName
    if (own != null && ownPackage.isNotEmpty()) {
        val ownId = own.getIdentifier(name, "string", ownPackage)
        if (ownId != 0) return own.getString(ownId, *args)
    }
    // TerminalView uses addon-only Resources for Termux's selection handles.
    // Its Context cannot resolve host-only menu labels, even though it still
    // reports the host package name. Keep the actual host table separately.
    val host = TerminalStrings.hostResources ?: return name
    val id = host.getIdentifier(name, "string", TerminalStrings.hostPackageName)
    return if (id != 0) host.getString(id, *args) else name
}

@Composable
internal fun hostText(name: String, vararg args: Any): String {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val key = args.toList()
    return remember(name, key, context, configuration) { context.hostText(name, *key.toTypedArray()) }
}
