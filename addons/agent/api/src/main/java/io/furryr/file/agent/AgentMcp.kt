package io.furryr.file.agent

import io.furryr.file.core.FileWorld
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.file.proto.hub.RemoteMcpCall
import io.furryr.file.proto.hub.RemoteMcpCallEvent

/** MCP catalog and HTTP proxy facades used by the transport layer. */
object AgentMcp {
    suspend fun servers(target: DaemonTarget, cwd: String, world: FileWorld): List<AgentMcpServer> =
        AgentRuntime.backend?.mcpServers(target, cwd, world).orEmpty()

    suspend fun request(
        request: RemoteMcpCall,
        target: DaemonTarget,
        world: FileWorld,
        emit: suspend (RemoteMcpCallEvent) -> Unit,
    ) = AgentRuntime.backend?.mcpRequest(request, target, world, emit)
        ?: error("The agent addon is not active")
}
