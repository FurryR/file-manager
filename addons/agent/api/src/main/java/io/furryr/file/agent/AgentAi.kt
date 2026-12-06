package io.furryr.file.agent

/** App-facing AI facade; the agent addon supplies the catalog. */
object AgentAi {
    /** Fetch the normalized model catalog JSON for the active provider. */
    suspend fun catalogJson(): String =
        AgentRuntime.backend?.catalogJson() ?: error("The agent addon is not active")
}
