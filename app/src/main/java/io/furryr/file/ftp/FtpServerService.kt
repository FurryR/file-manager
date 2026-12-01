package io.furryr.file.ftp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.furryr.file.R

/**
 * Keeps the process alive while [FtpServerManager] serves a folder.
 *
 * A server outlives the settings screen that started it, so the notification is
 * the only way back to it. It stops itself when the server is no longer running.
 */
class FtpServerService : Service() {

    companion object {
        private const val CHANNEL_ID = "ftp_server"
        private const val NOTIFICATION_ID = 1004
        const val ACTION_STOP = "io.furryr.file.action.FTP_STOP"

        fun start(context: Context) {
            val intent = Intent(context, FtpServerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val listener: () -> Unit = { refresh() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        FtpServerManager.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            FtpServerManager.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        refresh()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        FtpServerManager.removeListener(listener)
        super.onDestroy()
    }

    private fun refresh() {
        val status = FtpServerManager.status
        if (!status.running) {
            stopSelf()
            return
        }
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val status = FtpServerManager.status
        val body = getString(
            R.string.ftp_server_notification_text,
            status.address ?: "0.0.0.0",
            status.port,
            status.path,
        )
        val exitIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FtpServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.ftp_server_notification_title))
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.ftp_server_stop), exitIntent)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.ftp_server_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
