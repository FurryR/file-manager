package io.furryr.addon.container

import io.furryr.file.addon.api.location.*
import io.furryr.addon.container.api.ContainerBackend
import io.furryr.file.container.ContainerManager
import io.furryr.addon.container.api.ContainerUris
import io.furryr.addon.container.api.ContainerRuntime
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.addon.pulse.api.PulseApi
import io.furryr.addon.wayland.api.WaylandApi
import io.furryr.file.agent.AgentEnvironment
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.ConfigField
import io.furryr.file.addon.ConfigType
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FolderIcons
import io.furryr.addon.container.api.ContainerApi
import io.furryr.addon.container.api.ContainerSummary
import io.furryr.addon.daemon.api.NamedDaemonLauncher
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Container file/terminal provider and lifecycle seam.
 *
 * The addon maps the host-owned container lifecycle onto one `FileProvider`
 * for every container, and exports [ContainerApi] so the shell no longer calls
 * `ContainerManager` directly.
 */
class ContainerAddon : Addon {
    override fun register(app: App) {
        ContainerServices.daemon = app.require(DaemonApi::class.java)
        ContainerServices.integrations = ContainerIntegrations(app)
        app.fileIcon(
            FileIconBinding(
                directory = true,
                scheme = ContainerUris.SCHEME,
                icon = FolderIcons.DesktopWindows,
                tint = FileIconTint.Primary,
            ),
        )
        app.clearData {
            java.io.File(app.context.filesDir, "containers").deleteRecursively()
        }
        app.lifecycle(
            start = {
                NamedDaemonLauncher.validate = { name ->
                    io.furryr.file.container.ContainerDaemonLauncher.validate(app.context, name)
                }
                NamedDaemonLauncher.launcher = { request ->
                    io.furryr.file.container.ContainerDaemonLauncher.command(app.context, request)
                }
                ContainerRuntime.isRunning = { name -> ContainerServices.daemon.isNamedConnected(name) }
                optionalIntegration {
                    AgentEnvironment.namedTargetRoot = { name -> ContainerUris.forContainer(name) }
                }
                installHubActions(app.context)
                ContainerManager.startResolverWatch(app.context)
                app.scope.launch(Dispatchers.IO) { sweepRuntimes(app.context) }
            },
            stop = {
                ContainerManager.stopResolverWatch()
                NamedDaemonLauncher.validate = null
                NamedDaemonLauncher.launcher = null
                ContainerRuntime.isRunning = { false }
                optionalIntegration { AgentEnvironment.namedTargetRoot = null }
                io.furryr.addon.daemon.api.HubActions.resolveRoot = null
                io.furryr.addon.daemon.api.HubActions.resolveCwd = null
                io.furryr.addon.daemon.api.HubActions.containerIds = null
                io.furryr.addon.daemon.api.HubActions.onTerminalTarget = null
                io.furryr.addon.daemon.api.HubActions.onHere = null
                io.furryr.addon.daemon.api.HubActions.resolveOpenPath = null
            },
        )
        io.furryr.file.container.ProotInstaller.binaryDir = app.nativeDir()
        val containerProvider = ContainerAddonProvider(app.context) { key -> app.text(key) }
        app.world { files ->
            files.vfs.register(ContainerUris.SCHEME, containerProvider)
        }
        app.export(ContainerApi::class.java, Api(app.context))
        app.drawerSection("container", { app.text("drawer_group_container") }, order = 30)
        app.actions("drawer.section.container", object : io.furryr.file.addon.Action,
            io.furryr.file.addon.DescribedAction {
            override val id: String = "container.create"
            override val label: String get() = app.text("drawer_new_container")
            override val description: String? get() = app.text("drawer_group_container")
            override fun state(context: io.furryr.file.addon.ActionContext) =
                io.furryr.file.addon.ActionState()
            override suspend fun invoke(context: io.furryr.file.addon.ActionContext): Result<Unit> {
                ContainerCreateDialog.show(app, context.context)
                return Result.success(Unit)
            }
        })
        val prefs = app.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        app.category("container", { app.text("container_settings_category") }, priority = 400)
        app.config(
            "container",
            ConfigField(
                "docker_hub_url",
                ConfigType.TEXT,
                { app.text("container_settings_docker_url") },
                { app.text("container_settings_docker_url_desc") },
                prefs.getString("docker_hub_url", "https://registry-1.docker.io"),
                priority = 300,
            ),
            onChange = { _, value ->
                prefs.edit().putString("docker_hub_url", value.orEmpty()).apply()
            },
        )
        app.config(
            "container",
            ConfigField(
                "docker_hub_key",
                ConfigType.SECRET,
                { app.text("container_settings_docker_key") },
                { app.text("container_settings_docker_key_desc") },
                prefs.getString("docker_hub_key", ""),
                priority = 200,
            ),
            onChange = { _, value ->
                prefs.edit().putString("docker_hub_key", value.orEmpty()).apply()
            },
        )
        app.config(
            "container",
            ConfigField(
                "container_disable_selinux",
                ConfigType.TOGGLE,
                { app.text("container_settings_disable_selinux") },
                { app.text("container_settings_disable_selinux_desc") },
                prefs.getBoolean("container_disable_selinux", false).toString(),
                priority = 100,
            ),
            onChange = { _, value ->
                prefs.edit().putBoolean("container_disable_selinux", value == "true").apply()
            },
        )
    }

    private fun installHubActions(context: Context) {
        io.furryr.addon.daemon.api.HubActions.resolveRoot = { containerId ->
            io.furryr.file.container.ContainerPaths.callerRoot(context, containerId)
        }
        io.furryr.addon.daemon.api.HubActions.resolveCwd = { root, target, path ->
            io.furryr.file.container.ContainerPaths.workingDirectory(context, root, target, path)
        }
        io.furryr.addon.daemon.api.HubActions.containerIds = {
            ContainerManager.listContainers(context).getOrDefault(emptyList())
                .map { ContainerServices.daemon.containerHubId(it.name) }
        }
        io.furryr.addon.daemon.api.HubActions.onTerminalTarget = { sessionId, target ->
            io.furryr.file.addon.api.TerminalAccess.api?.trackTerminalTarget(sessionId, target)
                ?: java.io.Closeable {}
        }
        io.furryr.addon.daemon.api.HubActions.resolveOpenPath = { path, root ->
            io.furryr.file.container.ContainerPaths.revealPath(context, path, root)
        }
        io.furryr.addon.daemon.api.HubActions.onHere = { path, root ->
            val selected = io.furryr.file.container.ContainerPaths.revealPath(context, path, root)
            val parsed = io.furryr.file.core.Path.parse(selected)
            val parent = when {
                selected == "/" -> "/"
                ContainerUris.isContainer(parsed.toString()) && parsed.isRoot ->
                    ContainerUris.root()
                else -> requireNotNull(parsed.parent()).toFullUri()
            }
            val selectedPath = if (parent == selected) null else selected
            val directory = if (
                selected != "/" &&
                ContainerUris.isContainer(parsed.toString()) &&
                parsed.isRoot
            ) {
                ContainerUris.forContainer(requireNotNull(parsed.host))
            } else {
                parent
            }
            io.furryr.file.addon.api.HostPages.reveal(context, directory, selectedPath)
        }
    }

    private fun sweepRuntimes(context: Context) {
        val root = java.io.File(context.cacheDir, "container")
        val entries = root.listFiles() ?: return
        val live = ContainerManager.listContainers(context).getOrNull()
            ?.mapTo(mutableSetOf()) { ContainerManager.runtimeId(it.name) }
            ?: return
        entries.forEach { entry ->
            if (!entry.isDirectory || entry.name in live) return@forEach
            runCatching { entry.deleteRecursively() }
        }
    }

    private class Api(private val context: Context) : ContainerApi {
        override fun rootAddress(): String = ContainerUris.root()
        override fun address(name: String): String = ContainerUris.forContainer(name)
        override fun isContainerAddress(address: String): Boolean =
            address.startsWith(ContainerUris.root())

        override fun list(): Result<List<ContainerSummary>> =
            ContainerManager.listContainers(context).map { containers ->
                containers.map { it.summary() }
            }

        override fun get(name: String): ContainerSummary? =
            ContainerManager.getContainer(context, name)?.summary()

        override fun runtimeId(name: String): String = ContainerManager.runtimeId(name)

        override fun startResolverWatch() = ContainerManager.startResolverWatch(context)

        override suspend fun create(
            name: String,
            imageRef: String,
            backend: String,
            progress: ((Long, Long) -> Unit)?,
        ): Result<Unit> = ContainerManager.createContainer(
            context = context,
            name = name,
            imageRef = imageRef,
            backend = if (backend == "chroot") ContainerBackend.CHROOT else ContainerBackend.PROOT,
            progress = progress,
        ).map { }

        override suspend fun rename(oldName: String, newName: String): Result<Unit> =
            ContainerManager.renameContainer(context, oldName, newName)

        override suspend fun delete(name: String): Result<Unit> =
            ContainerManager.deleteContainer(context, name)

        override fun callerRoot(containerId: String): io.furryr.addon.daemon.api.HubCallerRoot =
            io.furryr.file.container.ContainerPaths.callerRoot(context, containerId)

        override fun revealPath(
            path: String,
            root: io.furryr.addon.daemon.api.HubCallerRoot,
        ): String = io.furryr.file.container.ContainerPaths.revealPath(context, path, root)

        override fun terminalPath(path: String, target: String, isDirectory: Boolean): String =
            io.furryr.file.container.ContainerPaths.terminalPath(context, path, target, isDirectory)

        override fun workingDirectory(
            root: io.furryr.addon.daemon.api.HubCallerRoot,
            target: String,
            path: String,
        ): String = io.furryr.file.container.ContainerPaths.workingDirectory(context, root, target, path)

        private fun io.furryr.addon.container.api.Container.summary() = ContainerSummary(
            name = name,
            backend = backend.name.lowercase(),
            state = state.name.lowercase(),
            running = state == io.furryr.addon.container.api.ContainerState.RUNNING,
        )
    }
}

internal object ContainerServices {
    lateinit var daemon: DaemonApi
    lateinit var integrations: ContainerIntegrations
}

internal class ContainerIntegrations(private val app: App) {
    fun ensureHosts(context: Context) {
        optionalIntegration { app.api(PulseApi::class.java)?.ensureHost(context) }
        optionalIntegration { app.api(WaylandApi::class.java)?.ensureHost(context) }
    }

    fun environment(context: Context): Map<String, String> =
        mapOf("BROWSER" to "termux-open") +
            optionalIntegration { app.api(PulseApi::class.java)?.environment() }.orEmpty() +
            optionalIntegration { app.api(WaylandApi::class.java)?.environment(context) }.orEmpty()

    fun pulseSocketDir(context: Context): java.io.File? = optionalIntegration {
        app.api(PulseApi::class.java)?.takeIf { it.isEnabled() }?.socketDir(context)
    }

    fun waylandMounts(context: Context): List<Pair<String, String>> =
        optionalIntegration { app.api(WaylandApi::class.java)?.bindMounts(context) }.orEmpty()
}

private inline fun <T> optionalIntegration(integration: () -> T): T? = try {
    integration()
} catch (_: ClassNotFoundException) {
    null
} catch (_: NoClassDefFoundError) {
    null
}
