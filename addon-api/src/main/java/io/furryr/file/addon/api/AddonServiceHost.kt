package io.furryr.file.addon

/**
 * The Android `Service` hosting one [AddonService] body.
 *
 * A addon body never subclasses `Service`, so foreground promotion and its
 * declared type go through the stub that was actually started.
 */
interface AddonServiceHost {
    fun startForeground(id: Int, notification: android.app.Notification, type: Int? = null)
    fun clearForeground(remove: Boolean)
}
