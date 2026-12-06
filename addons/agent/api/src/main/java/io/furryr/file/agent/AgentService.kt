package io.furryr.file.agent

/**
 * Transport-facing agent facade. :hub owns the socket; every AI operation ends
 * in the agent addon, so the hub never implements provider or tool semantics.
 */
object AgentService {
    suspend fun catalog(): String = AgentAi.catalogJson()
}
