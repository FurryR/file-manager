package io.furryr.file.agent

import io.furryr.file.core.FileWorld
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.file.proto.agent.AgentEvent
import kotlinx.coroutines.Job

/** One live agent conversation attached to a hub connection. */
interface AgentSessionHandle {
    val sessionId: String
    val targetName: String
    val cwd: String
    var model: String
    var effort: String

    fun usage(): AgentUsageState
    fun startPrompt(text: String): Job
    suspend fun compact(model: String, effort: String)
    fun steer(text: String): Boolean
    fun cancel()
    fun completeMcp(requestId: Long, ok: Boolean, content: String)
    fun resolveApproval(approvalId: Long, allow: Boolean)
    fun setEmitter(sink: suspend (AgentEvent) -> Unit)
    fun setMcpTools(definitionsJson: String)
    fun dispose()
}

/** Everything the agent addon needs to open one conversation. */
data class AgentSessionSpec(
    val sessionId: String,
    val terminalId: String,
    val target: DaemonTarget,
    val targetName: String,
    val cwd: String,
    val model: String,
    val effort: String,
    val world: FileWorld,
    val emit: suspend (AgentEvent) -> Unit,
)
