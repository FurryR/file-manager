package io.furryr.file.addon

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import java.util.Locale

/**
 * Base activity for addon APKs.
 *
 * The host launches a stub component, so the framework would attach the host
 * context and the addon's own `R` ids would not exist in it. This base asks the
 * host to wrap the context with the addon resource table *before* the activity
 * uses resources. `attachBaseContext` is the only place early enough; swapping
 * resources from `Instrumentation.callActivityOnCreate` is too late because
 * `ContextThemeWrapper` has already cached them.
 */
open class AddonActivity : ComponentActivity() {
    private var appliedLanguage = "system"

    override fun attachBaseContext(newBase: Context) {
        appliedLanguage = language(newBase)
        val localized = localized(newBase, appliedLanguage)
        val wrapped = AddonActivityContext.wrap?.invoke(localized, javaClass)
        super.attachBaseContext(wrapped ?: localized)
    }

    override fun onResume() {
        super.onResume()
        if (language(this) != appliedLanguage) recreate()
    }

    /** Same language preference the host activities use. */
    private fun language(context: Context): String =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getString("language", "system") ?: "system"

    private fun localized(base: Context, language: String): Context {
        if (language == "system") return base
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(language))
        return base.createConfigurationContext(configuration)
    }
}

/**
 * Host-installed bridge. The host resolves the addon from the activity class
 * loader, then layers that addon's resource table over [base].
 */
object AddonActivityContext {
    @Volatile
    var wrap: ((base: Context, activityClass: Class<*>) -> Context?)? = null
}
