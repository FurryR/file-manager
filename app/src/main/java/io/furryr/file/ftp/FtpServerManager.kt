package io.furryr.file.ftp

import android.content.Context
import io.furryr.file.core.Vfs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one live FTP server of this process.
 *
 * A server outlives the settings screen that started it, so the instance and
 * its facts live here rather than in composition state. Starting a second
 * server stops the first: one shared root is the whole point of the feature.
 */
object FtpServerManager {
    /** State a settings screen observes; [path] is the served root address. */
    data class Status(
        val running: Boolean,
        val path: String = "",
        val port: Int = 0,
        val address: String? = null,
    )

    const val DEFAULT_PORT = 2121

    @Volatile private var server: FtpServer? = null

    @Volatile var status: Status = Status(running = false)
        private set

    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) { listeners += listener }

    fun removeListener(listener: () -> Unit) { listeners -= listener }

    /**
     * Resolve [path] in [vfs] and serve it. Fails when the location is not a
     * folder or the port is taken; a failure leaves any prior server stopped.
     */
    suspend fun start(context: Context, vfs: Vfs, path: String, port: Int = DEFAULT_PORT): Result<Status> =
        withContext(Dispatchers.IO) {
            stop()
            val folder = vfs.folder(path).getOrElse { return@withContext Result.failure(it) }
            val started = runCatching {
                FtpServer(vfs, folder, port).also { it.start() }
            }
            started.fold(
                onSuccess = { instance ->
                    server = instance
                    status = Status(
                        running = true,
                        path = folder.path.toString(),
                        port = instance.port,
                        address = instance.address,
                    )
                    FtpServerService.start(context)
                    notifyChanged()
                    Result.success(status)
                },
                onFailure = { failure ->
                    status = Status(running = false)
                    notifyChanged()
                    Result.failure(failure)
                },
            )
        }

    fun stop() {
        server?.stop()
        server = null
        if (status.running) {
            // Keep the last folder so reopening the screen offers it again; only
            // the running facts are cleared.
            status = Status(running = false, path = status.path)
            notifyChanged()
        }
    }

    private fun notifyChanged() {
        listeners.forEach { runCatching(it) }
    }
}
