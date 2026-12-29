package io.furryr.file.agent

import io.furryr.file.core.FileWorld
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.file.proto.agent.AgentApprovalMode
import io.furryr.file.proto.agent.AgentEvent
import io.furryr.file.proto.agent.AgentTaskControl
import kotlinx.coroutines.Job

/** One live agent conversation attached to a hub connection. */
interface AgentSessionHandle {
    val sessionId: String
    val targetName: String
    val cwd: String
    val defaultApprovalMode: AgentApprovalMode
    fun usage(): AgentUsageState
    /** A null prompt requests manual compaction. The sink belongs to this run only. */
    fun start(prompt: String?, model: String, effort: String, resume: Boolean, sink: suspend (AgentEvent) -> Unit): Job
    fun steer(text: String): Boolean
    fun cancel()
    suspend fun controlTask(request: AgentTaskControl)
    fun completeMcp(requestId: Long, ok: Boolean, content: String)
    fun resolveApproval(approvalId: Long, allow: Boolean, remember: Boolean)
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
    val notifyTask: suspend (AgentEvent) -> Unit,
)
