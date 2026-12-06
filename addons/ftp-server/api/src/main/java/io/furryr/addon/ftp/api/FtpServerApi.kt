package io.furryr.addon.ftp.api

import io.furryr.file.core.Vfs

/** Facts a settings screen shows about the one live FTP server. */
data class FtpServerStatus(
    val running: Boolean,
    val path: String = "",
    val port: Int = 0,
    val address: String? = null,
)

/**
 * The anonymous read-write FTP server, exported by the ftp-server addon.
 *
 * The addon owns the sockets, the foreground service and the notification; the
 * host keeps only its settings dialog. One server per process: starting a second
 * stops the first, and [addListener] fires whenever [status] changes.
 */
interface FtpServerApi {
    val defaultPort: Int

    fun status(): FtpServerStatus

    fun addListener(listener: () -> Unit)
    fun removeListener(listener: () -> Unit)

    /** Resolve [path] in [vfs] and serve it; a failure leaves the old server stopped. */
    suspend fun start(vfs: Vfs, path: String, port: Int): Result<FtpServerStatus>

    fun stop()
}
