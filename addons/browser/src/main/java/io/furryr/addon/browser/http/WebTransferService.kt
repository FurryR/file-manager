package io.furryr.addon.browser.http

import io.furryr.addon.browser.DownloadsActivity
import io.furryr.addon.browser.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import io.furryr.file.addon.AddonService
import io.furryr.file.addon.AddonServiceHost
import io.furryr.file.addon.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Foreground anchor for remote HTTP(S) block reads, owned by the browser addon.
 *
 * The addon provider may be read long after the activity is gone; this service
 * keeps the process alive and mirrors [WebTransfers.progress] as one ongoing
 * notification per active handle.
 */
class WebTransferService : AddonService {
    companion object {
        private const val CHANNEL_ID = "web_transfer"
        private const val NOTIFICATION_BASE = 3000
        private const val IDLE_STOP_MS = 900L
        private const val NOTIFY_INTERVAL_MS = 500L

        var app: App? by io.furryr.file.addon.api.AddonSlot(null)

        var resources: Resources? by io.furryr.file.addon.api.AddonSlot(null)
    }

    private var context: Context? = null
    private var host: AddonServiceHost? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val shown = mutableSetOf<Int>()
    private val lastNotifyAt = mutableMapOf<Int, Long>()
    private var foreground = false
    private var primaryId = 0
    private var idleJob: Job? = null

    override fun onAttachHost(host: AddonServiceHost) {
        this.host = host
    }

    override fun onCreate(context: Context) {
        this.context = context.applicationContext
        createChannel()
        if (!foreground) {
            val fallback = WebTransfers.progress.value.firstOrNull()
            if (fallback != null) render(listOf(fallback)) else placeholder()
        }
        scope.launch {
            WebTransfers.progress.collect { transfers ->
                val active = transfers.filter { it.reading > 0 }
                if (active.isEmpty()) scheduleIdleStop() else render(active)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        android.app.Service.START_NOT_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        val manager = context?.getSystemService(NotificationManager::class.java)
        for (id in shown) manager?.cancel(id)
        shown.clear()
        lastNotifyAt.clear()
        if (foreground) host?.clearForeground(remove = true)
        foreground = false
        primaryId = 0
        app = null
        resources = null
        context = null
    }

    private fun placeholder() {
        primaryId = NOTIFICATION_BASE
        host?.startForeground(NOTIFICATION_BASE, buildPlaceholderNotification())
        shown += NOTIFICATION_BASE
        foreground = true
    }

    private fun scheduleIdleStop() {
        if (idleJob != null) return
        idleJob = scope.launch {
            delay(IDLE_STOP_MS)
            if (WebTransfers.progress.value.none { it.reading > 0 }) {
                app?.stopService(WebTransferService::class.java)
            }
        }
    }

    private fun render(transfers: List<BrowserTransfer>) {
        if (transfers.isEmpty()) return
        idleJob?.cancel()
        idleJob = null

        val manager = context?.getSystemService(NotificationManager::class.java) ?: return
        val current = LinkedHashMap<Int, BrowserTransfer>()
        for (transfer in transfers) current[idFor(transfer.id)] = transfer

        val primary = current.entries.first()
        val primaryChanged = !foreground || primaryId != primary.key
        if (primaryChanged) {
            primaryId = primary.key
            host?.startForeground(primary.key, buildNotification(primary.value))
            foreground = true
        }
        val now = SystemClock.elapsedRealtime()
        for ((id, transfer) in current) {
            val last = lastNotifyAt[id]
            if (primaryChanged || id !in shown || last == null || now - last >= NOTIFY_INTERVAL_MS) {
                manager.notify(id, buildNotification(transfer))
                shown += id
                lastNotifyAt[id] = now
            }
        }
        for (id in shown.filter { it !in current }) {
            manager.cancel(id)
            shown.remove(id)
            lastNotifyAt.remove(id)
        }
    }

    private fun idFor(transferId: Long): Int =
        NOTIFICATION_BASE + 1 + (transferId % 100_000L).toInt()

    private fun buildPlaceholderNotification(): Notification {
        val res = resources
        return NotificationCompat.Builder(requireContext(), CHANNEL_ID)
            .setContentTitle(res?.getString(R.string.web_download_title) ?: "Downloading file")
            .setContentText(res?.getString(R.string.addon_name) ?: "Web")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun buildNotification(transfer: BrowserTransfer): Notification {
        val res = resources
        val title = res?.getString(
            if (transfer.onDemand) R.string.web_download_on_demand_title
            else R.string.web_download_title,
        ) ?: transfer.name
        val builder = NotificationCompat.Builder(requireContext(), CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(transfer.name)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (!transfer.onDemand && transfer.totalBytes > 0L) {
            val progress = (transfer.fetchedBytes * 100 / transfer.totalBytes)
                .toInt()
                .coerceIn(0, 100)
            builder.setProgress(100, progress, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun contentIntent(): PendingIntent {
        val context = requireContext()
        val intent = app?.let { owner ->
            runCatching {
                val host = context.packageName
                Intent().setClassName(host, "$host.AddonStandardActivityStub")
                    .putExtra("io.furryr.file.addon.id", owner.addonId)
                    .putExtra("io.furryr.file.addon.class", DownloadsActivity::class.java.name)
            }.getOrNull()
        }
        if (intent != null) {
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent ?: Intent().setClassName(context.applicationInfo.packageName, "io.furryr.file.MainActivity").apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val context = requireContext()
            val channel = NotificationChannel(
                CHANNEL_ID,
                resources?.getString(R.string.web_transfer_channel_name) ?: "Downloads",
                NotificationManager.IMPORTANCE_LOW,
            )
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun requireContext(): Context =
        context ?: error("WebTransferService is not attached")
}
