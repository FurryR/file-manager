package io.furryr.addon.daemon

import io.furryr.file.addon.api.execution.ExecutionIdentity
import io.furryr.file.addon.api.execution.ExecutableDeployer
import java.io.File

/** Publishes immutable plugin payloads where the selected credential can execute them. */
class DaemonExecutableDeployer(
    private val shizukuProcess: (Array<String>, Array<String>, String) -> Process =
        { cmd, env, dir -> shizukuNewProcess(cmd, env, dir) },
) : ExecutableDeployer {
    private val deployed = mutableMapOf<String, File>()

    override suspend fun deploy(
        ownerId: String,
        nativeDir: File,
        identity: ExecutionIdentity,
    ): Result<File> = runCatching {
        when (identity) {
            ExecutionIdentity.APP, ExecutionIdentity.ROOT -> nativeDir
            ExecutionIdentity.SHELL -> synchronized(deployed) {
                val key = "$ownerId:${nativeDir.absolutePath}"
                deployed.getOrPut(key) { deployToShell(ownerId, nativeDir) }
            }
        }
    }

    private fun shell(script: String): Process = shizukuProcess(
        arrayOf("/system/bin/sh", "-c", script),
        arrayOf("PATH=/system/bin:/system/xbin:/vendor/bin"),
        "/data/local/tmp",
    )

    private fun deployToShell(ownerId: String, nativeDir: File): File {
        // The source directory includes the plugin APK digest and ABI. Never
        // overwrite a payload that a running process may still be executing.
        val version = java.security.MessageDigest.getInstance("SHA-256")
            .digest(nativeDir.absolutePath.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val target = File("/data/local/tmp/io.furryr.file-addons/$ownerId/$version")
        val ready = File(target, ".ready")
        val probe = shell("test -f ${shellQuote(ready.absolutePath)}")
        when (val exit = probe.waitFor()) {
            0 -> return target
            1 -> Unit
            else -> error("Cannot inspect shell payload for $ownerId (exit $exit)")
        }
        for (file in nativeDir.walkTopDown().filter { it.isFile }) {
            val relative = file.relativeTo(nativeDir).path
            val destination = File(target, relative)
            val parent = requireNotNull(destination.parentFile)
            val temporary = File(parent, "${destination.name}.tmp")
            val process = shell(
                "mkdir -p ${shellQuote(parent.absolutePath)} && " +
                    "cat > ${shellQuote(temporary.absolutePath)} && " +
                    "chmod 700 ${shellQuote(temporary.absolutePath)} && " +
                    "mv ${shellQuote(temporary.absolutePath)} ${shellQuote(destination.absolutePath)}",
            )
            process.outputStream.use { output -> file.inputStream().use { it.copyTo(output) } }
            val exit = process.waitFor()
            check(exit == 0) { "Cannot deploy $relative for $ownerId (exit $exit)" }
        }
        val finish = shell("touch ${shellQuote(ready.absolutePath)}")
        check(finish.waitFor() == 0) { "Cannot complete shell payload for $ownerId" }
        return target
    }
}
