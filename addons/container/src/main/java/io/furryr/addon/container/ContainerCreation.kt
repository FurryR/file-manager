package io.furryr.addon.container

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import io.furryr.addon.container.api.ContainerBackend
import io.furryr.file.addon.App
import io.furryr.file.container.ContainerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One container being created in the background.
 *
 * The new-container dialog closes as soon as Create is pressed; this tracker
 * owns the pull and publishes progress to the notification and to
 * [ContainerCreateActivity], which the notification opens.
 */
internal object ContainerCreation {
    data class State(
        val name: String,
        val image: String,
        val progress: Float?,
        val error: String?,
        val done: Boolean,
    )

    private const val CHANNEL_ID = "container_creation"
    private const val NOTIFICATION_ID = 2101

    private val mutable = MutableStateFlow<State?>(null)
    val current: StateFlow<State?> = mutable.asStateFlow()

    fun start(app: App, name: String, image: String, backend: ContainerBackend) {
        if (mutable.value?.done == false) return
        mutable.value = State(name, image, null, null, false)
        publish(app)
        app.scope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    ContainerManager.createContainer(
                        context = app.context,
                        name = name,
                        imageRef = image,
                        backend = backend,
                        progress = { currentBytes, totalBytes ->
                            mutable.value = mutable.value?.copy(
                                progress = if (totalBytes > 0) {
                                    (currentBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
                                } else {
                                    null
                                },
                            )
                            publish(app)
                        },
                    )
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Result.failure(failure)
            }
            mutable.value = mutable.value?.copy(
                progress = null,
                error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
                done = true,
            )
            publish(app)
        }
    }

    private fun publish(app: App) {
        val state = mutable.value ?: return
        val manager = app.context.getSystemService(NotificationManager::class.java) ?: return
        if (state.done) {
            // The add finished (success or error): dismiss the download progress
            // notification instead of leaving a completed one behind.
            manager.cancel(NOTIFICATION_ID)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    app.text("creation_channel_name"),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val pending = runCatching {
            val host = app.context.packageName
            val intent = Intent().setClassName(host, "io.furryr.file.addon.runtime.AddonStandardActivityStub")
                .putExtra("io.furryr.file.addon.id", app.addonId)
                .putExtra("io.furryr.file.addon.class", ContainerCreateActivity::class.java.name)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            PendingIntent.getActivity(
                app.context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }.getOrNull()
        val builder = Notification.Builder(app.context, CHANNEL_ID)
            .setContentTitle(app.text("wizard_create"))
            .setContentText(state.name)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, ((state.progress ?: 0f) * 100).toInt(), state.progress == null)
        if (pending != null) builder.setContentIntent(pending)
        manager.notify(NOTIFICATION_ID, builder.build())
    }
}
