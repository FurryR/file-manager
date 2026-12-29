package io.furryr.file.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Shell behaviour preferences shared between Settings and the file manager.
 * The revision state recomposes the shell when a toggle changes.
 */
object ShellSettings {
    private const val PREFS = "settings"
    private const val AUTO_HIDE_ADDRESS_BAR_KEY = "auto_hide_address_bar"
    private var revision by mutableIntStateOf(0)

    fun autoHideAddressBar(context: Context): Boolean {
        val version = revision
        return prefs(context).getBoolean(AUTO_HIDE_ADDRESS_BAR_KEY, false)
    }

    fun setAutoHideAddressBar(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(AUTO_HIDE_ADDRESS_BAR_KEY, enabled).apply()
        revision++
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
