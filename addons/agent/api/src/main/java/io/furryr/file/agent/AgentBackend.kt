package io.furryr.file.agent

import io.furryr.file.addon.api.AddonSlot
import io.furryr.file.core.FileWorld
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.file.proto.hub.RemoteMcpCall
import io.furryr.file.proto.hub.RemoteMcpCallEvent

/** The agent addon's implementation behind the app/hub facades. */
interface AgentBackend {
    fun openSession(spec: AgentSessionSpec): AgentSessionHandle
    suspend fun catalogJson(): String
    suspend fun mcpServers(target: DaemonTarget, cwd: String, world: FileWorld): List<AgentMcpServer>
    suspend fun mcpRequest(
        request: RemoteMcpCall,
        target: DaemonTarget,
        world: FileWorld,
        emit: suspend (RemoteMcpCallEvent) -> Unit,
    )
}

/** Process-wide handle published by the agent addon. */
object AgentRuntime {
    var backend: AgentBackend? by AddonSlot(null)
}
