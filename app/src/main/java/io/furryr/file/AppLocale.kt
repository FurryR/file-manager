package io.furryr.file

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

object AppLocale {
    const val SYSTEM = "system"
    const val ENGLISH = "en"
    const val CHINESE = "zh"
    const val CHINESE_TRADITIONAL = "zh-TW"
    const val JAPANESE = "ja"
    private const val PREFS = "settings"
    private const val KEY = "language"

    fun current(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, SYSTEM) ?: SYSTEM

    fun set(context: Context, language: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, language).apply()
        wrap(context.applicationContext)
    }

    fun wrap(context: Context): Context {
        val language = current(context)
        val localized = if (language == SYSTEM) context else {
            // Only override the locale so window configuration changes still propagate.
            val configuration = Configuration()
            configuration.setLocale(Locale.forLanguageTag(language))
            context.createConfigurationContext(configuration)
        }
        if (AddonHost.isInstalled) {
            AddonHost.runtime.updateConfiguration(localized.resources.configuration)
        }
        return localized
    }
}
