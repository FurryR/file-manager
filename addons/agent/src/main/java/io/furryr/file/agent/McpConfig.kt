package io.furryr.file.agent

import io.furryr.file.core.FileWorld
import io.furryr.file.core.Path
import io.furryr.file.core.exception.NodeNotFoundException
import io.furryr.file.core.runCatchingCancellable
import io.furryr.file.core.source.OpenMode
import io.furryr.addon.daemon.api.DaemonTarget
import org.json.JSONObject
import java.io.IOException

/**
 * Resolve the remote MCP server catalog for one caller. Global servers come
 * from app settings; workspace servers are read from `.agent/mcp.json` in the
 * caller cwd and its ancestors when workspace loading is trusted. Closer
 * workspace entries override ancestors, which override global entries with the
 * same name. Local stdio entries in workspace files are not resolved here: the
 * agent reads and spawns them itself.
 */
object McpConfig {
    private const val MAX_CONFIG_BYTES = 1024 * 1024
    private const val CHUNK = 64 * 1024

    suspend fun servers(target: DaemonTarget, cwd: String, world: FileWorld): List<AgentMcpServer> {
        val merged = LinkedHashMap<String, AgentMcpServer>()
        AgentEnvironment.globalMcpServers?.invoke().orEmpty()
            .forEach { merged[it.name] = it }
        if (AgentEnvironment.workspaceMcpEnabled?.invoke() == true) {
            val chain = ancestorChain(target, cwd)
            for (directory in chain.asReversed()) {
                for (server in readWorkspace(directory, merged, world)) {
                    merged[server.name] = server
                }
            }
        }
        return merged.values.toList()
    }

    private fun ancestorChain(target: DaemonTarget, cwd: String): List<Path> {
        val chain = ArrayList<Path>()
        var current = Path.parse(callerPath(target, cwd.ifBlank { "/" }, "workspace"))
        while (true) {
            chain.add(current)
            if (current.isRoot) break
            current = current.parent() ?: break
        }
        return chain
    }

    private suspend fun readWorkspace(
        directory: Path,
        known: Map<String, AgentMcpServer>,
        world: FileWorld,
    ): List<AgentMcpServer> {
        val path = directory.child(".agent").child("mcp.json").toString()
        val text = runCatchingCancellable { readText(path, world) }.getOrElse { error ->
            if (error is NodeNotFoundException) return emptyList()
            throw IOException("Could not read MCP configuration: $path", error)
        }
        val root = try {
            JSONObject(text)
        } catch (error: org.json.JSONException) {
            throw IOException("Invalid MCP configuration: $path", error)
        }
        if (!root.has("mcpServers")) return emptyList()
        val servers = root.getJSONObject("mcpServers")
        val result = ArrayList<AgentMcpServer>()
        for (name in servers.keys()) {
            val entry = servers.optJSONObject(name) ?: continue
            val base = known[name]
            val url = entry.optString("url")
            if (url.isBlank()) {
                // No URL: either a pure enable/disable override of a known
                // server, or a local stdio entry the agent handles itself.
                if (base != null) {
                    result.add(
                        base.copy(
                            enabled = if (entry.has("enabled")) entry.optBoolean("enabled") else base.enabled,
                            source = "workspace",
                        ),
                    )
                }
                continue
            }
            val headers = entry.optJSONObject("headers")?.let { objectValue ->
                objectValue.keys().asSequence().associateWith { objectValue.optString(it) }
            }.orEmpty()
            result.add(
                AgentMcpServer(
                    name = name,
                    url = url,
                    headers = headers,
                    enabled = entry.optBoolean("enabled", true),
                    source = "workspace",
                ),
            )
        }
        return result
    }

    private suspend fun readText(path: String, world: FileWorld): String {
        val source = world.vfs.file(path).getOrThrow().open(OpenMode.READ).getOrThrow()
        return source.use {
            val output = StringBuilder()
            var offset = 0L
            while (output.length < MAX_CONFIG_BYTES) {
                val data = source.readChunk(offset, CHUNK)
                if (data.isEmpty()) break
                output.append(String(data, Charsets.UTF_8))
                offset += data.size
            }
            output.toString()
        }
    }
}
