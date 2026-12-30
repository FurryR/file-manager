package io.furryr.addon.terminal

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// Process-wide terminal colour scheme. Independent of PaletteStore: the app
// theme no longer recolours the terminal. The revision state makes every
// composition that calls current() recompose when Settings picks a scheme,
// while SharedPreferences keeps the choice and custom schemes across restarts.
object TerminalSchemeStore {
    private const val PREFS = "settings"
    private const val KEY = "terminal_color_scheme"
    private const val CUSTOM_KEY = "terminal_custom_schemes"
    private var revision by mutableIntStateOf(0)

    fun schemes(context: Context): List<TerminalColorScheme> {
        val version = revision
        return TerminalScheme.entries.map {
            TerminalColorScheme(it.id, it.displayName, it.palette(), custom = false)
        } + customSchemes(context)
    }

    fun current(context: Context): TerminalColorScheme {
        val version = revision
        val id = prefs(context).getString(KEY, null)
        val all = TerminalScheme.entries.map {
            TerminalColorScheme(it.id, it.displayName, it.palette(), custom = false)
        } + customSchemes(context, version)
        return all.firstOrNull { it.id == id } ?: all.first()
    }

    fun select(context: Context, schemeId: String) {
        prefs(context).edit().putString(KEY, schemeId).apply()
        revision++
    }

    fun saveCustom(context: Context, scheme: TerminalColorScheme): String {
        val id = scheme.id.ifBlank { "custom-${UUID.randomUUID()}" }
        val current = customSchemes(context).toMutableList()
        val entry = scheme.copy(id = id, custom = true)
        val index = current.indexOfFirst { it.id == id }
        if (index >= 0) current[index] = entry else current += entry
        persistCustom(context, current)
        revision++
        return id
    }

    fun deleteCustom(context: Context, schemeId: String) {
        val remaining = customSchemes(context).filterNot { it.id == schemeId }
        persistCustom(context, remaining)
        if (prefs(context).getString(KEY, null) == schemeId) {
            prefs(context).edit().putString(KEY, TerminalScheme.Xterm.id).apply()
        }
        revision++
    }

    fun formatColor(color: Int): String =
        String.format("#%06X", color and 0xFFFFFF)

    fun parseColor(raw: String): Int? {
        val text = raw.trim().removePrefix("#")
        if (text.length != 6 || text.any { it !in "0123456789abcdefABCDEF" }) return null
        return (0xFF000000.toInt()) or text.toLong(16).toInt()
    }

    private fun customSchemes(context: Context): List<TerminalColorScheme> {
        val version = revision
        return customSchemes(context, version)
    }

    private fun customSchemes(context: Context, version: Int): List<TerminalColorScheme> {
        val raw = prefs(context).getString(CUSTOM_KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val name = item.optString("name").takeIf { it.isNotBlank() } ?: "Custom"
                    val ansiArray = item.optJSONArray("ansi")
                    val ansi = IntArray(16) { index ->
                        val fallback = TerminalScheme.Xterm.palette().ansi[index]
                        val value = ansiArray?.optString(index)?.let(::parseColor)
                        value ?: fallback
                    }
                    val foreground = parseColor(item.optString("foreground")) ?: 0xFFFFFFFF.toInt()
                    val background = parseColor(item.optString("background")) ?: 0xFF000000.toInt()
                    val cursor = parseColor(item.optString("cursor")) ?: foreground
                    add(
                        TerminalColorScheme(
                            id, name,
                            TerminalPalette(ansi, foreground, background, cursor),
                            custom = true,
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistCustom(context: Context, schemes: List<TerminalColorScheme>) {
        val array = JSONArray()
        for (scheme in schemes) {
            val palette = scheme.palette
            val ansi = JSONArray()
            for (index in 0 until 16) {
                ansi.put(formatColor(palette.ansi.getOrElse(index) { 0 }))
            }
            array.put(JSONObject().apply {
                put("id", scheme.id)
                put("name", scheme.displayName)
                put("ansi", ansi)
                put("foreground", formatColor(palette.foreground))
                put("background", formatColor(palette.background))
                put("cursor", formatColor(palette.cursor))
            })
        }
        prefs(context).edit().putString(CUSTOM_KEY, array.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
