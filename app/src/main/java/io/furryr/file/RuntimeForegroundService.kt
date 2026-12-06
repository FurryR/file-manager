package io.furryr.file

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import io.furryr.file.addon.api.RuntimeWork

/** Keeps plugin-contributed workloads in the foreground without knowing their implementations. */
class RuntimeForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "runtime"
        private const val NOTIFICATION_ID = 1002
        private const val WAKE_LOCK_TAG = "io.furryr.file:runtime"

        const val ACTION_START = "io.furryr.file.action.RUNTIME_START"
        const val ACTION_EXIT = "io.furryr.file.action.RUNTIME_EXIT"
        const val ACTION_TOGGLE_WAKE_LOCK = "io.furryr.file.action.RUNTIME_TOGGLE_WAKE_LOCK"

        private var work: List<RuntimeWork> = emptyList()
        private var instance: RuntimeForegroundService? = null
        private lateinit var appContext: Context
        private val main = Handler(Looper.getMainLooper())
        private val workChanged: () -> Unit = {
            main.post {
                val running = instance
                if (running != null) running.requestRefresh()
                else if (work.any { it.count > 0 }) start(appContext)
            }
            Unit
        }

        fun install(context: Context, contributions: List<RuntimeWork>) {
            work.forEach { it.removeChangeListener(workChanged) }
            appContext = context.applicationContext
            work = contributions
            work.forEach { it.addChangeListener(workChanged) }
            workChanged()
        }

        /** Show (or refresh) the runtime foreground notification. */
        fun start(context: Context) {
            val intent = Intent(context, RuntimeForegroundService::class.java)
                .setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** Hide the notification and stop the service. */
        fun stop(context: Context) {
            context.stopService(Intent(context, RuntimeForegroundService::class.java))
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockHeld = false
    private var foregroundStarted = false


    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        instance = this
        // Each new service starts without a wake lock. Notification refreshes
        // and additional sessions preserve the user's choice for this lifetime.
        setWakeLockHeld(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_EXIT -> {
                work.forEach { it.stop() }
                stopSelf()
            }
            ACTION_TOGGLE_WAKE_LOCK -> {
                if (!hasRunningWork()) {
                    stopSelf()
                } else {
                    setWakeLockHeld(!wakeLockHeld)
                    startForegroundCompat()
                }
            }
            else -> {
                // Always enter the foreground state first: the system requires
                // startForeground() within a few seconds of the service being
                // started, even if the last session has already disappeared.
                startForegroundCompat()
                if (!hasRunningWork()) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        setWakeLockHeld(false)
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun hasRunningWork(): Boolean =
        work.any { it.count > 0 }

    /** Republish the notification (or stop the service) after any runtime change. */
    private fun requestRefresh() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            refreshNotification()
        } else {
            mainHandler.post { refreshNotification() }
        }
    }

    private fun refreshNotification() {
        if (!hasRunningWork()) {
            // The system requires startForeground() shortly after the service is
            // started, so satisfy it before tearing ourselves down.
            if (!foregroundStarted) startForegroundCompat()
            stopSelf()
            return
        }
        if (foregroundStarted) {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification())
        } else {
            startForegroundCompat()
        }
    }

    private fun startForegroundCompat() {
        foregroundStarted = true
        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
        )
    }

    private fun stopForegroundCompat() {
        foregroundStarted = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            1002,
            Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_TERMINAL
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RuntimeForegroundService::class.java).setAction(ACTION_TOGGLE_WAKE_LOCK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val exitIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RuntimeForegroundService::class.java).setAction(ACTION_EXIT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val wakeLockLabel = getString(
            if (wakeLockHeld) R.string.runtime_wakelock_release
            else R.string.runtime_wakelock_hold
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.runtime_notification_title))
            .setContentText(work.joinToString(" · ") { it.summary(it.count) })
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, wakeLockLabel, toggleIntent)
            .addAction(0, getString(R.string.runtime_notification_exit), exitIntent)
            .build()
    }

    private fun setWakeLockHeld(held: Boolean) {
        if (held == wakeLockHeld) return
        wakeLockHeld = held
        if (held) acquireWakeLock() else releaseWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wakeLockHeld = false
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.runtime_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }
}
