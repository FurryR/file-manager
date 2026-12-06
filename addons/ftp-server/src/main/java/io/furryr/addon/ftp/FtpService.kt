package io.furryr.addon.ftp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import io.furryr.file.addon.AddonService
import io.furryr.file.addon.AddonServiceHost
import io.furryr.file.addon.ServiceCapability

/**
 * Keeps the process alive while [FtpServerAddon] serves a folder.
 *
 * A server outlives the settings screen that started it, so the notification is
 * the only way back to it. It clears its foreground slot when the server is no
 * longer running; the addon drives start and stop through its exported API.
 */
class FtpService : AddonService {
    override val capability: ServiceCapability = ServiceCapability.SPECIAL_USE

    private lateinit var context: Context
    private var host: AddonServiceHost? = null

    private val listener: () -> Unit = { refresh() }

    override fun onAttachHost(host: AddonServiceHost) {
        this.host = host
    }

    override fun onCreate(context: Context) {
        this.context = context
        createChannel()
        FtpServerAddon.ServerApi.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            FtpServerAddon.ServerApi.stop()
            host?.clearForeground(true)
            return Service.START_NOT_STICKY
        }
        refresh()
        return Service.START_NOT_STICKY
    }

    override fun onDestroy() {
        FtpServerAddon.ServerApi.removeListener(listener)
        host?.clearForeground(true)
        super.onDestroy()
    }

    private fun refresh() {
        val status = FtpServerAddon.ServerApi.status()
        if (!status.running) {
            host?.clearForeground(true)
            return
        }
        host?.startForeground(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val status = FtpServerAddon.ServerApi.status()
        val res = FtpServerAddon.ServerApi.resources ?: context.resources
        val body = res.getString(
            R.string.ftp_notification_text,
            status.address ?: "0.0.0.0",
            status.port,
            status.path,
        )
        val exitIntent = PendingIntent.getService(
            context,
            1,
            Intent()
                .setClassName(context.packageName, STUB_CLASS)
                .setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(context, CHANNEL_ID)
            .setContentTitle(res.getString(R.string.ftp_notification_title))
            .setContentText(body)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, res.getString(R.string.ftp_notification_stop), exitIntent)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val res = FtpServerAddon.ServerApi.resources ?: context.resources
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    res.getString(R.string.ftp_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    private companion object {
        const val CHANNEL_ID = "ftp_server"
        const val NOTIFICATION_ID = 1004
        const val ACTION_STOP = "io.furryr.addon.ftp.action.FTP_STOP"

        /** The host's special-use stub; the host owns the component identity. */
        const val STUB_CLASS = "io.furryr.file.addon.runtime.AddonSpecialUseServiceStub"
    }
}
