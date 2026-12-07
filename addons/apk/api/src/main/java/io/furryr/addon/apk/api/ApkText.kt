package io.furryr.addon.apk.api

import android.content.res.Resources
import io.furryr.file.addon.api.AddonSlot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * APK strings for a dialog that composes in either the host Activity or the
 * addon's own Activity.
 *
 * Neither table alone is enough: the host does not ship APK labels, and the
 * merged addon Activity table is ambiguous when both packages define a key.
 * The addon therefore installs its own table here at registration, and the
 * host package is only a fallback for keys this addon deliberately shares.
 */
object ApkText {
    private var addonResources: Resources? by AddonSlot(null)
    private var addonPackage: String? by AddonSlot(null)
    private var hostResources: Resources? by AddonSlot(null)
    private var hostPackage: String? by AddonSlot(null)

    internal val locale: Locale
        get() = checkNotNull(addonResources).configuration.locales[0]

    fun install(resources: Resources, addonPackage: String, hostResources: Resources, hostPackage: String) {
        this.addonResources = resources
        this.addonPackage = addonPackage
        this.hostResources = hostResources
        this.hostPackage = hostPackage
    }

    fun get(key: String, vararg args: Any): String {
        addonResources?.let { resources ->
            val id = resources.getIdentifier(key, "string", addonPackage)
            if (id != 0) return runCatching { resources.getString(id, *args) }.getOrDefault(key)
        }
        val resources = hostResources ?: return key
        val id = resources.getIdentifier(key, "string", hostPackage)
        if (id == 0) return key
        return runCatching { resources.getString(id, *args) }.getOrDefault(key)
    }
}

@Composable
fun apkText(name: String, vararg args: Any): String {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val key = args.toList()
    return remember(name, key, context, configuration) { ApkText.get(name, *key.toTypedArray()) }
}

private var modifiedTimeFormat: Pair<Locale, DateFormat>? = null
private val sizeUnits = listOf("KiB", "MiB", "GiB", "TiB")
private val trailingZeros = Regex("\\.?0+$")

@Synchronized
internal fun formatModifiedTime(timeMillis: Long): String {
    val locale = ApkText.locale
    val formatter = modifiedTimeFormat?.takeIf { it.first == locale }?.second
        ?: DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).also {
            modifiedTimeFormat = locale to it
        }
    return formatter.format(Date(timeMillis.coerceAtLeast(0L)))
}

fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "${bytes}B"
    var value = bytes.toDouble()
    var unit = "B"
    for (u in sizeUnits) {
        value /= 1024.0
        if (value < 1024.0 || u == sizeUnits.last()) {
            unit = u
            break
        }
    }
    val stripped = "%.2f".format(Locale.ROOT, value).replace(trailingZeros, "")
    return "$stripped$unit"
}
