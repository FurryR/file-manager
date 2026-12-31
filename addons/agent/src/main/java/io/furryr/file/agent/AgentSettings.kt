package io.furryr.file.agent

import android.content.Context
import android.content.res.Resources
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.furryr.addon.agent.R
import java.net.URI
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.NoSuchFileException

/** User configuration is read on each hub request; credentials never enter shell environments. */
object AgentSettings {
    private const val KEY_ALIAS = "io.furryr.file.agent.api_key"
    private const val PROVIDERS = "providers"
    private const val ACTIVE_PROVIDER = "active_provider"
    private const val LAST_MODEL = "last_model"
    private const val LAST_EFFORT = "last_effort"
    private const val TITLE_MODEL = "title_model"
    private const val DEFAULT_EFFORT = "high"
    private const val MCP_SERVERS = "mcp_servers"
    private const val WORKSPACE_MCP = "workspace_mcp_enabled"
    private const val ACTIVE_SESSIONS = "active_sessions"

    data class Provider(
        val id: String,
        val name: String,
        val baseUrl: String,
        val apiKey: String,
        val kind: String = AGENT_PROVIDER_COMPATIBLE,
        val models: List<AgentModelConfig> = emptyList(),
        val type: String = "",
        val pricingGroup: String = "",
    )

    /** A remote (Streamable HTTP) MCP server. Local stdio servers are configured
     * in the workspace `.agent/mcp.json` and started by the agent itself. */
    data class McpServer(
        val id: String,
        val name: String,
        val url: String,
        val headers: Map<String, String>,
        val enabled: Boolean,
    )

    data class SessionInfo(
        val id: String,
        val title: String,
        val createdAt: Long,
        val updatedAt: Long,
        val messageCount: Int,
    )

    data class SessionMessage(val role: String, val content: String)

    fun install(context: Context, resources: Resources) {
        val appContext = context.applicationContext
        AgentEnvironment.aiConfigProvider = {
            val provider = activeProvider(appContext)
            check(provider != null && validEndpoint(provider.baseUrl)) {
                resources.getString(R.string.agent_config_required)
            }
            val configured = providers(appContext)
            AgentAiConfig(
                baseUrl = provider.baseUrl,
                apiKey = provider.apiKey,
                model = lastModel(appContext),
                effort = lastEffort(appContext),
                provider = provider.name,
                titleModel = titleModel(appContext),
                kind = provider.kind,
                providers = configured.map { item ->
                    AgentAiProvider(
                        name = item.name,
                        baseUrl = item.baseUrl,
                        apiKey = item.apiKey,
                        kind = item.kind,
                        models = item.models,
                        wellKnown = catalogPricing(item),
                        newApi = item.type == "new_api",
                        pricingGroup = item.pricingGroup,
                    )
                },
            )
        }
        AgentEnvironment.aiSelectionSaver = { model, effort ->
            saveSelection(appContext, model, effort)
        }
        AgentEnvironment.sessionLoad = { sessionId -> loadSession(appContext, sessionId) }
        AgentEnvironment.sessionSave = { sessionId, messages ->
            saveSession(appContext, sessionId, messages)
        }
        // Move the short-lived database store back into session files.
        AgentEnvironment.sessionTitle = { sessionId -> sessionTitle(appContext, sessionId) }
        AgentEnvironment.globalMcpServers = {
            mcpServers(appContext).map { server ->
                AgentMcpServer(
                    name = server.name,
                    url = server.url,
                    headers = server.headers,
                    enabled = server.enabled,
                    source = "global",
                )
            }
        }
        AgentEnvironment.workspaceMcpEnabled = { workspaceMcpEnabled(appContext) }
        AgentEnvironment.sessionList = {
            sessions(appContext).map { session ->
                AgentSessionInfo(
                    id = session.id,
                    title = session.title,
                    createdAt = session.createdAt,
                    updatedAt = session.updatedAt,
                    messageCount = session.messageCount,
                )
            }
        }
        AgentEnvironment.sessionUsageLoad = { sessionId ->
            sessionUsage(appContext, sessionId)
        }
        AgentEnvironment.sessionUsageSave = { sessionId, usage ->
            saveSessionUsage(appContext, sessionId, usage)
        }
        AgentEnvironment.modelContextWindow = { model ->
            modelContextWindow(appContext, model)
        }
        AgentEnvironment.modelVision = { model ->
            modelVision(appContext, model)
        }
        AgentEnvironment.sessionDelete = { sessionId -> deleteSession(appContext, sessionId) }
        AgentEnvironment.sessionRename = { sessionId, title ->
            renameSession(appContext, sessionId, title)
        }
        AgentEnvironment.sessionAutoTitle = { sessionId, title ->
            autoTitleSession(appContext, sessionId, title)
        }
        AgentEnvironment.activeSession = { terminal -> activeSession(appContext, terminal) }
        AgentEnvironment.activeSessionSave = { terminal, sessionId ->
            setActiveSession(appContext, terminal, sessionId)
        }
    }

    fun providers(context: Context): List<Provider> {
        val prefs = prefs(context)
        val raw = prefs.getString(PROVIDERS, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").ifBlank { UUID.randomUUID().toString() }
            Provider(
                id = id,
                name = item.optString("name"),
                baseUrl = item.optString("base_url"),
                apiKey = item.optString("api_key").takeIf { it.isNotEmpty() }
                    ?.let { runCatching { decrypt(it) }.getOrDefault("") }.orEmpty(),
                kind = item.optString("kind").ifBlank { AGENT_PROVIDER_COMPATIBLE },
                models = readModels(item.optJSONArray("models")),
                type = item.optString("type"),
                pricingGroup = item.optString("pricing_group"),
            )
        }
    }

    fun activeProvider(context: Context): Provider? {
        val providers = providers(context)
        if (providers.isEmpty()) return null
        val active = prefs(context).getString(ACTIVE_PROVIDER, null)
        return providers.firstOrNull { it.id == active && validEndpoint(it.baseUrl) }
            ?: providers.firstOrNull { validEndpoint(it.baseUrl) }
            ?: providers.first()
    }

    fun saveProvider(context: Context, provider: Provider) {
        require(provider.name.isNotBlank()) { "provider name is required" }
        require(validEndpoint(provider.baseUrl)) { "invalid provider endpoint" }
        val id = provider.id.ifBlank { UUID.randomUUID().toString() }
        val providers = providers(context).toMutableList()
        val index = providers.indexOfFirst { it.id == id }
        // Qualified model ids are `Provider/model`, so names must be unique and
        // cannot contain the separator.
        val baseName = provider.name.trim().replace('/', '-')
        var name = baseName
        var suffix = 2
        while (providers.any { it.id != id && it.name.equals(name, ignoreCase = true) }) {
            name = "$baseName ($suffix)"
            suffix++
        }
        val saved = provider.copy(
            id = id,
            name = name,
            baseUrl = provider.baseUrl.trim().trimEnd('/'),
        )
        if (index >= 0) providers[index] = saved else providers.add(saved)
        writeProviders(context, providers)
        if (prefs(context).getString(ACTIVE_PROVIDER, null).isNullOrBlank()) {
            setActiveProvider(context, id)
        }
    }

    fun deleteProvider(context: Context, id: String) {
        val providers = providers(context).filterNot { it.id == id }
        writeProviders(context, providers)
        if (prefs(context).getString(ACTIVE_PROVIDER, null) == id) {
            val next = providers.firstOrNull()?.id
            prefs(context).edit().apply {
                if (next == null) remove(ACTIVE_PROVIDER) else putString(ACTIVE_PROVIDER, next)
            }.apply()
        }
    }

    fun setActiveProvider(context: Context, id: String) {
        if (providers(context).none { it.id == id }) return
        prefs(context).edit().putString(ACTIVE_PROVIDER, id).apply()
    }

    fun saveSelection(context: Context, model: String, effort: String) {
        prefs(context).edit().apply {
            if (model.isNotBlank()) putString(LAST_MODEL, model.trim())
            if (effort.isNotBlank()) putString(LAST_EFFORT, effort.trim())
        }.apply()
    }

    fun lastModel(context: Context): String =
        prefs(context).getString(LAST_MODEL, "").orEmpty()

    fun lastEffort(context: Context): String =
        prefs(context).getString(LAST_EFFORT, "").orEmpty().ifBlank { DEFAULT_EFFORT }

    fun titleModel(context: Context): String =
        prefs(context).getString(TITLE_MODEL, "").orEmpty()

    fun setTitleModel(context: Context, model: String) {
        prefs(context).edit().putString(TITLE_MODEL, model.trim()).apply()
    }

    fun mcpServers(context: Context): List<McpServer> {
        val raw = prefs(context).getString(MCP_SERVERS, null) ?: return emptyList()
        val decrypted = runCatching { decrypt(raw) }.getOrNull() ?: return emptyList()
        val array = runCatching { JSONArray(decrypted) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val url = item.optString("url")
            // Legacy stdio entries (command only) are dropped: local MCP is
            // configured in the workspace .agent/mcp.json now.
            if (url.isBlank()) return@mapNotNull null
            McpServer(
                id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = item.optString("name"),
                url = url,
                headers = item.optJSONObject("headers")?.let { headers ->
                    headers.keys().asSequence().associateWith { headers.optString(it) }
                }.orEmpty(),
                enabled = item.optBoolean("enabled", true),
            )
        }
    }

    fun saveMcpServer(context: Context, server: McpServer) {
        require(server.name.isNotBlank()) { "MCP server name is required" }
        require(validEndpoint(server.url)) { "MCP server URL is required" }
        val id = server.id.ifBlank { UUID.randomUUID().toString() }
        val servers = mcpServers(context).toMutableList()
        val index = servers.indexOfFirst { it.id == id }
        val saved = server.copy(id = id, name = server.name.trim(), url = server.url.trim())
        if (index >= 0) servers[index] = saved else servers.add(saved)
        writeMcpServers(context, servers)
    }

    fun deleteMcpServer(context: Context, id: String) {
        writeMcpServers(context, mcpServers(context).filterNot { it.id == id })
    }

    fun setMcpServerEnabled(context: Context, id: String, enabled: Boolean) {
        val servers = mcpServers(context).map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
        writeMcpServers(context, servers)
    }

    fun workspaceMcpEnabled(context: Context): Boolean =
        prefs(context).getBoolean(WORKSPACE_MCP, false)

    fun setWorkspaceMcpEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(WORKSPACE_MCP, enabled).apply()
    }

    @Synchronized
    fun loadSession(context: Context, sessionId: String): String? =
        readSessionFile(sessionFile(context, sessionId))?.messages?.toString()

    @Synchronized
    fun saveSession(context: Context, sessionId: String, messages: String): String? =
        runCatching {
            val id = sessionId.ifBlank { "default" }
            val file = sessionFile(context, id)
            val existing = readSessionFile(file)
            val parsed = JSONArray(messages)
            val title = if (existing?.titleGenerated == true) {
                existing.title
            } else {
                existing?.title?.takeIf { it.isNotBlank() && it != "New conversation" }
                    ?: titleOf(parsed)
            }
            val now = System.currentTimeMillis()
            val wrapper = JSONObject()
                .put("id", id)
                .put("title", title)
                .put("title_generated", existing?.titleGenerated == true)
                .put("created_at", existing?.createdAt ?: now)
                .put("updated_at", now)
                .put("messages", parsed)
                .apply {
                    existing?.usage?.let { put("usage", it) }
                }
            file.parentFile?.mkdirs()
            file.writeText(wrapper.toString())
            if (existing == null) {
                AgentEvents.publishTitle(id, title)
            }
            title
        }.getOrThrow()

    @Synchronized
    fun sessions(context: Context): List<SessionInfo> {
        val directory = File(context.filesDir, "agent/sessions")
        return directory.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") }
            .mapNotNull { file ->
                readSessionFile(file)?.let { session ->
                    SessionInfo(
                        id = session.id,
                        title = session.title,
                        createdAt = session.createdAt,
                        updatedAt = session.updatedAt,
                        messageCount = session.messages.length(),
                    )
                }
            }
            .sortedByDescending { it.updatedAt }
    }

    @Synchronized
    fun deleteSession(context: Context, sessionId: String) {
        runCatching { sessionFile(context, sessionId).delete() }
    }

    @Synchronized
    fun sessionTitle(context: Context, sessionId: String): String? =
        readSessionFile(sessionFile(context, sessionId))?.title

    @Synchronized
    fun autoTitleSession(context: Context, sessionId: String, title: String): String? =
        runCatching {
            val file = sessionFile(context, sessionId)
            val session = readSessionFile(file) ?: return@runCatching null
            if (session.titleGenerated) {
                AgentEvents.publishTitle(sessionId, session.title)
                return@runCatching session.title
            }
            val trimmed = title.trim().take(60).ifBlank {
                AgentEvents.publishTitle(sessionId, session.title)
                return@runCatching session.title
            }
            file.writeText(
                JSONObject()
                    .put("id", session.id)
                    .put("title", trimmed)
                    .put("title_generated", true)
                    .put("created_at", session.createdAt)
                    .put("updated_at", session.updatedAt)
                    .put("messages", session.messages)
                    .apply { session.usage?.let { put("usage", it) } }
                    .toString(),
            )
            AgentEvents.publishTitle(sessionId, trimmed)
            trimmed
        }.getOrThrow()

    @Synchronized
    fun renameSession(context: Context, sessionId: String, title: String) {
        runCatching {
            val file = sessionFile(context, sessionId)
            val session = readSessionFile(file) ?: return@runCatching
            val trimmed = title.trim().ifBlank { session.title }
            file.writeText(
                JSONObject()
                    .put("id", session.id)
                    .put("title", trimmed)
                    .put("title_generated", true)
                    .put("created_at", session.createdAt)
                    .put("updated_at", session.updatedAt)
                    .put("messages", session.messages)
                    .apply { session.usage?.let { put("usage", it) } }
                    .toString(),
            )
            AgentEvents.publishTitle(sessionId, trimmed)
        }.getOrThrow()
    }

    @Synchronized
    fun sessionMessages(context: Context, sessionId: String): List<SessionMessage> {
        val session = readSessionFile(sessionFile(context, sessionId)) ?: return emptyList()
        return (0 until session.messages.length()).mapNotNull { index ->
            val message = session.messages.optJSONObject(index) ?: return@mapNotNull null
            val content = message.optString("content")
            if (content.isBlank()) return@mapNotNull null
            SessionMessage(message.optString("role").ifBlank { "message" }, content)
        }
    }

    fun activeSession(context: Context, terminal: String): String? =
        activeSessions(context)
            .optString(terminal.ifBlank { "default" })
            .takeIf { it.isNotBlank() }

    fun setActiveSession(context: Context, terminal: String, sessionId: String) {
        val sessions = activeSessions(context)
        val key = terminal.ifBlank { "default" }
        if (sessionId.isBlank()) sessions.remove(key) else sessions.put(key, sessionId)
        prefs(context).edit().putString(ACTIVE_SESSIONS, sessions.toString()).apply()
    }

    private data class SessionData(
        val id: String,
        val title: String,
        val titleGenerated: Boolean,
        val createdAt: Long,
        val updatedAt: Long,
        val messages: JSONArray,
        val usage: JSONObject?,
    )

    private fun activeSessions(context: Context): JSONObject =
        prefs(context).getString(ACTIVE_SESSIONS, null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: JSONObject()

    private fun readSessionFile(file: File): SessionData? {
        val text = try {
            String(Files.readAllBytes(file.toPath()), Charsets.UTF_8).trim()
        } catch (_: NoSuchFileException) {
            return null
        }
        require(text.isNotEmpty()) { "Session file is empty: ${file.name}" }
        val objectRoot = if (text.startsWith("[")) null else JSONObject(text)
        val messages = objectRoot?.getJSONArray("messages") ?: JSONArray(text)
        val id = objectRoot?.optString("id")?.takeIf { it.isNotBlank() }
            ?: file.nameWithoutExtension
        val title = objectRoot?.optString("title")?.takeIf { it.isNotBlank() }
            ?: titleOf(messages)
        val titleGenerated = objectRoot?.optBoolean("title_generated", false) ?: false
        val createdAt = objectRoot?.optLong("created_at")?.takeIf { it > 0 }
            ?: objectRoot?.optLong("updated_at")?.takeIf { it > 0 }
            ?: file.lastModified()
        val updatedAt = objectRoot?.optLong("updated_at")?.takeIf { it > 0 }
            ?: file.lastModified()
        return SessionData(
            id,
            title,
            titleGenerated,
            createdAt,
            updatedAt,
            messages,
            objectRoot?.optJSONObject("usage"),
        )
    }

    private fun titleOf(messages: JSONArray): String {
        for (index in 0 until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            if (message.optString("role") != "user") continue
            val line = message.optString("content")
                .lineSequence()
                .map(String::trim)
                .firstOrNull { it.isNotEmpty() }
                ?: continue
            return line.take(60)
        }
        return "New conversation"
    }

    fun validEndpoint(value: String): Boolean = runCatching {
        val uri = URI(value.trim())
        uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null
    }.getOrDefault(false)

    /**
     * Only fixed-endpoint presets may take billing data from the shared model
     * catalogue: a generic provider can point at a gateway with its own rates.
     * Blank types are pre-preset entries, matched by their original endpoint.
     */
    private fun catalogPricing(provider: Provider): Boolean = when (provider.type) {
        "opencode_go", "opencode_zen", "openrouter", "glm", "deepseek" -> true
        "" -> provider.baseUrl in LEGACY_CATALOG_ENDPOINTS
        else -> false
    }

    private val LEGACY_CATALOG_ENDPOINTS = setOf(
        "https://opencode.ai/inference/go/openai/v1",
        "https://opencode.ai/inference/openai/v1",
        "https://opencode.ai/zen/v1",
        "https://openrouter.ai/api/v1",
        "https://open.bigmodel.cn/api/paas/v4",
        "https://api.deepseek.com/v1",
        "https://api.deepseek.com",
    )

    private fun prefs(context: Context): AgentPreferences = AgentPreferences(context)

    /** All stored settings, for backup export. */
    internal fun values(context: Context): Map<String, Any> = prefs(context).all()

    internal fun editor(context: Context): AgentPreferences.Editor = prefs(context).edit()

    private fun writeProviders(context: Context, providers: List<Provider>) {
        val array = JSONArray()
        for (provider in providers) {
            array.put(
                JSONObject()
                    .put("id", provider.id)
                    .put("name", provider.name)
                    .put("base_url", provider.baseUrl)
                    .put("kind", provider.kind)
                    .put("type", provider.type)
                    .put("pricing_group", provider.pricingGroup)
                    .put("models", writeModels(provider.models))
                    .put(
                        "api_key",
                        provider.apiKey.takeIf { it.isNotEmpty() }?.let(::encrypt).orEmpty(),
                    ),
            )
        }
        prefs(context).edit().putString(PROVIDERS, array.toString()).apply()
    }

    private fun readModels(array: JSONArray?): List<AgentModelConfig> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            AgentModelConfig(
                id = id,
                contextWindow = item.optLong("context_window", 0L),
                maxOutput = item.optLong("max_output", 0L),
                rates = item.rates(),
                manualPricing = item.optBoolean("manual_pricing"),
                thinking = item.optBoolean("thinking", false),
                toolCall = item.optBoolean("tool_call", true),
                vision = item.optBoolean("vision", false),
                efforts = item.optJSONArray("efforts")?.let { values ->
                    (0 until values.length()).mapNotNull {
                        values.optString(it).takeIf(String::isNotBlank)
                    }
                }.orEmpty(),
            )
        }
    }

    private fun writeModels(models: List<AgentModelConfig>): JSONArray = JSONArray().apply {
        for (model in models) {
            put(
                JSONObject()
                    .put("id", model.id)
                    .put("context_window", model.contextWindow)
                    .put("max_output", model.maxOutput)
                    .putRates(model.rates)
                    .put("manual_pricing", model.manualPricing)
                    .put("thinking", model.thinking)
                    .put("tool_call", model.toolCall)
                    .put("vision", model.vision)
                    .put("efforts", JSONArray(model.efforts)),
            )
        }
    }

    /**
     * Context limit for a qualified model (`Provider/model`), or the active
     * provider's model when unqualified.
     */
    fun modelContextWindow(context: Context, model: String): Long? {
        if (model.isBlank()) return null
        for (provider in providers(context)) {
            val prefix = "${provider.name}/"
            val id = model.removePrefix(prefix)
            if (id == model && provider.id != activeProvider(context)?.id) continue
            provider.models.firstOrNull { it.id == id }?.contextWindow
                ?.takeIf { it > 0 }?.let { return it }
        }
        return null
    }

    /**
     * Whether the model accepts image input (`Provider/model`, or the active
     * provider's model when unqualified). Null when the model has no entry.
     */
    fun modelVision(context: Context, model: String): Boolean? {
        if (model.isBlank()) return null
        for (provider in providers(context)) {
            val prefix = "${provider.name}/"
            val id = model.removePrefix(prefix)
            if (id == model && provider.id != activeProvider(context)?.id) continue
            provider.models.firstOrNull { it.id == id }?.let { return it.vision }
        }
        return null
    }

    @Synchronized
    fun sessionUsage(context: Context, sessionId: String): AgentUsageState? {
        val usage = readSessionFile(sessionFile(context, sessionId))?.usage ?: return null
        return AgentUsageState(
            contextTokens = usage.optLong("context_tokens", 0L),
            promptTokens = usage.optLong("prompt_tokens", 0L),
            completionTokens = usage.optLong("completion_tokens", 0L),
            requests = usage.optLong("requests", 0L),
            costUsd = usage.optDouble("cost_usd", 0.0),
            pricedRequests = usage.optLong("priced_requests"),
        )
    }

    @Synchronized
    fun saveSessionUsage(context: Context, sessionId: String, usage: AgentUsageState) {
        runCatching {
            val file = sessionFile(context, sessionId)
            val session = readSessionFile(file) ?: return@runCatching
            file.writeText(
                JSONObject()
                    .put("id", session.id)
                    .put("title", session.title)
                    .put("title_generated", session.titleGenerated)
                    .put("created_at", session.createdAt)
                    .put("updated_at", session.updatedAt)
                    .put(
                        "usage",
                        JSONObject()
                            .put("context_tokens", usage.contextTokens)
                            .put("prompt_tokens", usage.promptTokens)
                            .put("completion_tokens", usage.completionTokens)
                            .put("requests", usage.requests)
                            .put("cost_usd", usage.costUsd)
                            .put("priced_requests", usage.pricedRequests),
                    )
                    .put("messages", session.messages)
                    .toString(),
            )
        }.getOrThrow()
    }

    private fun writeMcpServers(context: Context, servers: List<McpServer>) {
        val array = JSONArray()
        for (server in servers) {
            array.put(
                JSONObject()
                    .put("id", server.id)
                    .put("name", server.name)
                    .put("url", server.url)
                    .put("headers", JSONObject(server.headers))
                    .put("enabled", server.enabled),
            )
        }
        prefs(context).edit()
            .putString(MCP_SERVERS, if (array.length() == 0) "" else encrypt(array.toString()))
            .apply()
    }

    private fun sessionFile(context: Context, sessionId: String): File {
        val safe = sessionId.ifBlank { "default" }.map { char ->
            if (char.isLetterOrDigit() || char == '-' || char == '_') char else '_'
        }.joinToString("")
        return File(context.filesDir, "agent/sessions/$safe.json")
    }

    @Synchronized
    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val encrypted = Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$iv:$encrypted"
    }

    private fun decrypt(value: String): String {
        val (iv, encrypted) = value.split(':', limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
    }
}
