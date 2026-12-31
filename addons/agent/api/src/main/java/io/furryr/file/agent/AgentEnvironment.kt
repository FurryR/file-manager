package io.furryr.file.agent

import io.furryr.file.addon.api.AddonSlot

/**
 * App-owned services the agent needs. The app installs every callback at
 * startup; the agent never reads Android preferences directly.
 *
 * Each seam is a slot, so a module that installs one and leaves the generation
 * puts back whatever was there before without a second stop block.
 */
object AgentEnvironment {
    /** Read the current provider settings for each request; never cache credentials. */
    var aiConfigProvider: (() -> AgentAiConfig)? by AddonSlot(null)

    /** Persist the model and reasoning effort chosen by the agent. */
    var aiSelectionSaver: ((String, String) -> Unit)? by AddonSlot(null)

    /** Load durable message JSON for a session. */
    var sessionLoad: ((String) -> String?)? by AddonSlot(null)

    /** Store durable message JSON and return the effective title. */
    var sessionSave: ((String, String) -> String?)? by AddonSlot(null)

    /** Read a persisted session's display title. */
    var sessionTitle: ((String) -> String?)? by AddonSlot(null)

    /** User-level remote MCP servers configured in the app. */
    var globalMcpServers: (() -> List<AgentMcpServer>)? by AddonSlot(null)

    /** Whether trusted workspace `.agent/mcp.json` files may be loaded. */
    var workspaceMcpEnabled: (() -> Boolean)? by AddonSlot(null)

    /** List persisted conversation sessions. */
    var sessionList: (() -> List<AgentSessionInfo>)? by AddonSlot(null)

    /** Delete a persisted conversation session. */
    var sessionDelete: ((String) -> Unit)? by AddonSlot(null)

    /** Rename a persisted conversation session. */
    var sessionRename: ((String, String) -> Unit)? by AddonSlot(null)

    /** Apply an AI-generated title unless the session already has one. */
    var sessionAutoTitle: ((String, String) -> String?)? by AddonSlot(null)

    /** Active session id for a terminal. */
    var activeSession: ((String) -> String?)? by AddonSlot(null)

    /** Persist the active session id for a terminal. */
    var activeSessionSave: ((String, String) -> Unit)? by AddonSlot(null)

    /** Token accounting persisted alongside a session's messages. */
    var sessionUsageLoad: ((String) -> AgentUsageState?)? by AddonSlot(null)

    var sessionUsageSave: ((String, AgentUsageState) -> Unit)? by AddonSlot(null)

    /**
     * Configured context limit of a model, used to compact before a request
     * would overflow it. Null when the provider has no configured limit.
     */
    var modelContextWindow: ((String) -> Long?)? by AddonSlot(null)

    /**
     * Whether the model accepts image input, from the app's per-model
     * settings or provider metadata. Null when the model is unknown; the
     * `read` tool then reports image files as text instead of attaching them.
     */
    var modelVision: ((String) -> Boolean?)? by AddonSlot(null)

    /**
     * VFS root that addresses a named daemon target (`container://<name>`).
     * The container layer installs it, so the agent names a container scope
     * without spelling the scheme itself.
     */
    var namedTargetRoot: ((String) -> String?)? by AddonSlot(null)
}

data class AgentAiConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val effort: String,
    val provider: String,
    val titleModel: String = "",
    /** Every configured provider, so a qualified model chooses its own. */
    val providers: List<AgentAiProvider> = emptyList(),
    val kind: String = AGENT_PROVIDER_COMPATIBLE,
)

/** One provider endpoint. Names are unique and never contain '/'. */
data class AgentAiProvider(
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val kind: String = AGENT_PROVIDER_COMPATIBLE,
    /** User-configured or previously fetched model metadata. */
    val models: List<AgentModelConfig> = emptyList(),
    /** A fixed-endpoint preset, safe to price from the shared model database. */
    val wellKnown: Boolean = false,
    val newApi: Boolean = false,
    val pricingGroup: String = "",
)

/** Per-model limits, prices and capabilities shown in the app settings. */
data class AgentModelConfig(
    val id: String,
    val contextWindow: Long = 0,
    val maxOutput: Long = 0,
    val rates: AgentRates = AgentRates(),
    val manualPricing: Boolean = false,
    val thinking: Boolean = false,
    val toolCall: Boolean = true,
    val vision: Boolean = false,
    val efforts: List<String> = emptyList(),
)

/** USD. A missing rate differs from an explicitly free token or request. */
data class AgentRates(
    val input: Double? = null,
    val output: Double? = null,
    val cacheRead: Double? = null,
    val cacheWrite: Double? = null,
    val request: Double? = null,
)

data class AgentUsageState(
    val contextTokens: Long = 0,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val requests: Long = 0,
    val costUsd: Double = 0.0,
    val pricedRequests: Long = 0,
)

const val AGENT_PROVIDER_COMPATIBLE = "openai-compatible"
const val AGENT_PROVIDER_RESPONSES = "openai-responses"

data class AgentSessionInfo(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messageCount: Int,
)

/** One configured remote (Streamable HTTP) MCP server. */
data class AgentMcpServer(
    val name: String,
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    val source: String = "global",
)
