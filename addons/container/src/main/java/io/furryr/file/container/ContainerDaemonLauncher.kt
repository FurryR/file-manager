package io.furryr.file.container

import io.furryr.addon.container.api.*
import android.content.Context
import io.furryr.addon.daemon.api.DaemonCommand
import io.furryr.addon.daemon.api.DaemonLaunchRequest
import io.furryr.addon.container.ContainerServices
import io.furryr.file.addon.api.shellQuote
import io.furryr.file.core.exception.PermissionDeniedException

/**
 * App-owned daemon launcher: builds the daemon argv for a container,
 * honouring its fixed backend. This is where proot/chroot knowledge lives —
 * `:core` never sees it.
 *
 * - chroot: launched as root via `su -c '<daemon> --key <pub> --id <id> --chroot <rootfs> --bind …'`.
 *   The daemon automatically owns a cgroup named from its `--id`: it outlives
 *   the app on purpose (its parent is the su daemon, not the app) so that it can
 *   end the container when its last client goes away, and `cgroup::sweep` ends
 *   groups whose owner died. proot uses PRoot's `--cgroup` emulation instead (below).
 *   The daemon isolates the mount tree and chroots itself.
 * - proot: launched as the app UID through proot, so the daemon process itself
 *   lives inside the container.  proot's `--cgroup` emulation gives the daemon
 *   a private cgroup v2 hierarchy, so the automatic cgroup still owns the
 *   container lifetime even though the app cannot create real cgroups.
 */
object ContainerDaemonLauncher {
    const val DEFAULT_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    fun validate(context: Context, name: String) {
        val container = ContainerManager.getContainer(context, name)
            ?: throw IllegalStateException("Container '$name' not found")
        if (container.backend == ContainerBackend.CHROOT && !ContainerServices.daemon.isRootAvailable()) {
            throw PermissionDeniedException(ContainerUris.forContainer(name))
        }
    }

    fun command(context: Context, request: DaemonLaunchRequest): DaemonCommand? {
        val container = ContainerManager.getContainer(context, request.name) ?: return null
        ContainerServices.integrations.ensureHosts(context)
        return when (container.backend) {
            ContainerBackend.CHROOT -> chrootCommand(context, request, container)
            ContainerBackend.PROOT -> prootCommand(context, request, container)
        }
    }

    private fun chrootCommand(
        context: Context,
        request: DaemonLaunchRequest,
        container: Container,
    ): DaemonCommand {
        val tokens = mutableListOf(
            shellQuote(request.daemonExecutable),
            "--key", shellQuote(request.publicKey),
            "--id", shellQuote(request.id),
            "--chroot", shellQuote(container.rootfsPath),
        )
        if (!context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("container_disable_selinux", false)
        ) {
            tokens.add("--isolated")
        }
        for ((source, target) in ProotRunner.chrootBinds(context, container)) {
            tokens.add("--bind")
            tokens.add(shellQuote("$source:$target"))
        }
        val su = request.suPath.ifBlank { "su" }
        val hostEnv = ContainerServices.integrations.environment(context).entries
            .joinToString(" ") { "${it.key}=${shellQuote(it.value)}" }
        val command = "export PATH=${shellQuote(daemonPath(context))}${if (hostEnv.isEmpty()) "" else " $hostEnv"}; " +
            "exec ${tokens.joinToString(" ")}"
        return DaemonCommand(listOf(su, "-c", command))
    }

    private fun prootCommand(
        context: Context,
        request: DaemonLaunchRequest,
        container: Container,
    ): DaemonCommand {
        val proot = ProotInstaller.install(context).getOrThrow()
        val argv = ProotRunner.buildProotDaemonCommand(
            context = context,
            container = container,
            prootPath = proot.absolutePath,
            daemonPath = request.daemonExecutable,
            publicKey = request.publicKey,
            id = request.id,
        )
        // proot needs a writable host temp dir; Android has no /tmp.
        val env = mapOf(
            "PROOT_TMP_DIR" to ProotRunner.prootTmpDir(context, container).absolutePath,
            "PATH" to daemonPath(context),
        ) + ContainerServices.integrations.environment(context)
        return DaemonCommand(argv, env)
    }

    private fun daemonPath(context: Context): String =
        listOfNotNull(DEFAULT_PATH, ContainerServices.daemon.binDir).joinToString(":")
}
