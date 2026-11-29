package io.furryr.file.store.migrations

import android.content.Context
import android.content.SharedPreferences
import android.os.Build

/**
 * Versioned migrations for on-device persisted formats.
 *
 * The version is the Android `versionCode` from `app/build.gradle.kts`; there is
 * no separate migration numbering. Each [steps] entry is the migration a release
 * introduced, keyed by that release's `versionCode`. On start every step with
 * `key > applied && key <= versionCode` runs in key order, so a release without
 * a migration simply leaves no key and never blocks a later one.
 *
 * Add a step only when a persisted format needs migration logic; ordinary
 * releases add nothing and the runner only records the new version.
 *
 * A fresh install records the running `versionCode` and runs no step: there is
 * no earlier data to convert.
 */
object AppDataMigrations {
    private const val PREFS_NAME = "app_data_migrations"
    private const val KEY_APPLIED = "applied_version_code"

    /** Migrations keyed by the `versionCode` that introduced them. */
    private val steps: Map<Int, (Context) -> Unit> = emptyMap()

    private var cachedVersionCode = 0

    /** The running app's `versionCode`, or 0 when the package is unreadable. */
    @Suppress("DEPRECATION")
    fun versionCode(context: Context): Int = synchronized(this) {
        if (cachedVersionCode == 0) {
            val app = context.applicationContext
            cachedVersionCode = runCatching {
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
            }.getOrDefault(0)
        }
        cachedVersionCode
    }

    fun runIfNeeded(context: Context) {
        val appContext = context.applicationContext
        val target = versionCode(appContext)
        if (target <= 0) return
        val prefs = prefs(appContext)
        // A fresh install has no version recorded. There is no older data to
        // convert, so record the current version and skip every step.
        if (!prefs.contains(KEY_APPLIED)) {
            prefs.edit().putInt(KEY_APPLIED, target).apply()
            return
        }
        val applied = prefs.getInt(KEY_APPLIED, 0)
        if (applied >= target) return
        steps.entries.sortedBy { it.key }.forEach { (from, migrate) ->
            if (from <= applied || from > target) return@forEach
            migrate(appContext)
        }
        prefs.edit().putInt(KEY_APPLIED, target).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
