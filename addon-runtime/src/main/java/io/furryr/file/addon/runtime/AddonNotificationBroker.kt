package io.furryr.file.addon.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

/**
 * Owner-aware notification identity.
 *
 * A addon writes ordinary notifications and channels; the runtime rewrites
 * their ids into a `addon:<addonId>:` namespace so two addons using local
 * channel `status` or notification id `7` never collide. SystemUI still sees
 * the host package, so the app identity stays the host's.
 */
class AddonNotificationBroker(private val context: Context) {
    private val manager get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun channelId(addonId: String, localId: String): String = "addon:$addonId:$localId"

    fun tag(addonId: String, localTag: String?): String = "addon:$addonId:${localTag.orEmpty()}"

    fun createChannel(addonId: String, localId: String, name: CharSequence, importance: Int) {
        val channel = NotificationChannel(channelId(addonId, localId), name, importance)
        manager.createNotificationChannel(channel)
    }

    fun deleteChannel(addonId: String, localId: String) = manager.deleteNotificationChannel(channelId(addonId, localId))

    /**
     * Publishes a addon notification. The addon's own text and icons are kept;
     * only the platform-facing tag/id/namespace are rewritten.
     */
    fun notify(addonId: String, localTag: String?, localId: Int, notification: Notification) {
        manager.notify(tag(addonId, localTag), localId, notification)
    }

    fun cancel(addonId: String, localTag: String?, localId: Int) =
        manager.cancel(tag(addonId, localTag), localId)

    /** Only this owner's ordinary notifications; other addons keep theirs. */
    fun cancelAll(addonId: String) {
        val prefix = tag(addonId, null).removeSuffix(":")
        manager.activeNotifications
            .filter { it.tag?.startsWith("addon:$addonId:") == true || it.tag == prefix }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    /** Called when a addon is disabled or removed. */
    fun clearOwner(addonId: String) = cancelAll(addonId)
}
