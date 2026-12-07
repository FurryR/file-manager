package io.furryr.addon.ftp

import io.furryr.file.core.Vfs
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.addon.ftp.api.FtpServerApi
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
import io.furryr.addon.ftp.api.FtpServerStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The one live FTP server of this process.
 *
 * A server outlives the settings screen that started it, so the instance, its
 * facts and the foreground service live in the addon rather than in composition
 * state. Starting a second server stops the first: one shared root is the whole
 * point.
 */
internal object FtpWorld {
    @Volatile
    var vfs: Vfs? = null
}

class FtpServerAddon : Addon {
    override fun register(app: App) {
        ServerApi.bind(app)
        app.onClose {
            ServerApi.stop()
            FtpWorld.vfs = null
        }
        app.export(FtpServerApi::class.java, ServerApi)
        app.world { files -> FtpWorld.vfs = files.vfs }
        app.actions("drawer.tools", object : io.furryr.file.addon.Action,
            io.furryr.file.addon.DescribedAction {
            override val id: String = "ftp.server"
            override val label: String get() = app.text("drawer_tool_ftp_server")
            override val description: String? get() = app.text("drawer_tool_ftp_server_desc")
            override val icon: PageIcon = PageIcon.Vector(FolderIcons.Cloud)
            override fun state(context: io.furryr.file.addon.ActionContext) =
                io.furryr.file.addon.ActionState()
            override suspend fun invoke(context: io.furryr.file.addon.ActionContext): Result<Unit> {
                FtpServerDialog.show(app, context.context)
                return Result.success(Unit)
            }
        })
    }

    internal object ServerApi : FtpServerApi {
        override val defaultPort: Int = 2121

        private var server: FtpServer? = null
        private var app: App? = null

        /** The addon's merged resources; the notification uses these strings. */
        var resources: android.content.res.Resources? = null
            private set

        @Volatile
        private var current = FtpServerStatus(running = false)

        private val listeners = CopyOnWriteArraySet<() -> Unit>()

        fun bind(app: App) {
            this.app = app
            resources = app.resources
        }

        override fun status(): FtpServerStatus = current

        override fun addListener(listener: () -> Unit) {
            listeners += listener
        }

        override fun removeListener(listener: () -> Unit) {
            listeners -= listener
        }

        override suspend fun start(vfs: Vfs, path: String, port: Int): Result<FtpServerStatus> =
            withContext(Dispatchers.IO) {
                stop()
                val folder = vfs.folder(path).getOrElse { return@withContext Result.failure(it) }
                runCatching {
                    FtpServer(vfs, folder, port).also { it.start() }
                }.fold(
                    onSuccess = { instance ->
                        server = instance
                        current = FtpServerStatus(
                            running = true,
                            path = folder.path.toString(),
                            port = instance.port,
                            address = instance.address,
                        )
                        app?.startService(FtpService::class.java)
                        notifyChanged()
                        Result.success(current)
                    },
                    onFailure = { failure ->
                        current = FtpServerStatus(running = false)
                        notifyChanged()
                        Result.failure(failure)
                    },
                )
            }

        override fun stop() {
            server?.stop()
            server = null
            app?.stopService(FtpService::class.java)
            if (current.running) {
                // Keep the last folder so reopening the screen offers it again;
                // only the running facts are cleared.
                current = FtpServerStatus(running = false, path = current.path)
                notifyChanged()
            }
        }

        private fun notifyChanged() {
            listeners.forEach { runCatching(it) }
        }
    }
}
