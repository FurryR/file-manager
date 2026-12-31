package io.furryr.file.agent

import io.furryr.file.proto.agent.AgentRetry
import io.furryr.file.proto.hub.ChatEvent
import io.furryr.file.proto.hub.TokenUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * OpenAI-compatible chat gateway. Provider credentials stay in the app; the
 * agent only sees normalized Chat events. Future provider adapters implement
 * the same normalized provider-event contract behind this service.
 */
object AiService {
    private const val MAX_METADATA = 4 * 1024 * 1024

    // models.dev is the open model database the OpenCode clients use. It maps a
    // provider's API base URL to per-model limits, prices and capabilities, so
    // well-known providers get billing data without scraping their doc pages.
    private const val MODELS_DEV_URL = "https://models.dev/api.json"
    private const val MODELS_DEV_TTL = 6 * 60 * 60 * 1000L
    private const val MAX_MODELS_DEV = 16 * 1024 * 1024

    // OpenCode Go rejects a request without a routing session ID with HTTP 400
    // (`MissingSessionID`), so every conversation must send a stable one.
    private const val OPENCODE_HOST = "opencode.ai"
    private const val USER_AGENT = "file-manager-agent/1.0"

    // Follows a tool result whose `images` carry pictures: providers only
    // accept image parts on user content, never inside a tool message.
    private const val IMAGE_FOLLOW_UP = "Images returned by the tool call above:"

    // New API's /api/pricing has no limit or capability fields; its `tags`
    // carry the official basellm/llm-metadata labels (buildModelTags and
    // i18n/api/{en,zh,ja}.json) plus the context window as "<number>K|M".
    // Only those official labels are read; any other tag text is ignored.
    private val CONTEXT_TAG = Regex("""^(\d+(?:\.\d+)?)([KM])$""")
    private val TAG_REASONING = arrayOf("Reasoning", "推理", "推論")
    private val TAG_TOOLS = arrayOf("Tools", "工具", "ツール")
    private val TAG_VISION = arrayOf("Vision", "多模态", "ビジョン")

    @Volatile
    private var modelsDevCache: Pair<Long, JSONObject>? = null

    private data class CatalogKey(val name: String, val base: String, val group: String, val newApi: Boolean)
    private fun AgentAiProvider.key() = CatalogKey(name, baseUrl, pricingGroup, newApi)
    private data class Metadata(val rates: AgentRates, val responsesOnly: Boolean, val gateway: Boolean)
    private val metadata = java.util.concurrent.ConcurrentHashMap<CatalogKey, Map<String, Metadata>>()

    private class Resolved(
        val provider: AgentAiProvider,
        val model: String,
    ) {
        private val config = provider.models.firstOrNull { it.id == model }
        private val live get() = metadata[provider.key()]?.get(model)
        val rates get() = config?.takeIf { it.manualPricing }?.rates ?: live?.rates ?: config?.rates ?: AgentRates()
        val responses get() = provider.kind == AGENT_PROVIDER_RESPONSES ||
            provider.baseUrl.trimEnd('/').endsWith("/responses") || live?.responsesOnly == true
        // A gateway prices requests itself; an upstream's reported cost is not its charge.
        val trustCost get() = !(live?.gateway ?: provider.newApi)
        fun url(responses: Boolean) = apiBase(provider) + if (responses) "/responses" else "/chat/completions"
    }

    /** A qualified model is `Provider/model`; the longest provider name wins. */
    private fun resolve(config: AgentAiConfig, model: String): Resolved {
        val providers = config.providers.ifEmpty {
            listOf(
                AgentAiProvider(
                    name = config.provider.ifBlank { "Default" },
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey,
                    kind = config.kind,
                ),
            )
        }
        val matched = providers
            .filter { model.startsWith("${it.name}/") }
            .maxByOrNull { it.name.length }
        if (matched != null) {
            return Resolved(matched, model.removePrefix("${matched.name}/"))
        }
        val preferred = providers.firstOrNull { it.name == config.provider }
            ?: providers.first()
        return Resolved(preferred, model)
    }

    suspend fun complete(
        model: String,
        effort: String,
        system: String,
        history: JSONArray,
        toolsJson: String,
        session: String = "",
        emit: suspend (ChatEvent) -> Unit,
    ): ChatResult? {
        val config = requireNotNull(AgentEnvironment.aiConfigProvider) {
            "AI configuration is unavailable"
        }.invoke()
        return perform(config, model, effort, system, history, toolsJson, session, emit)
    }

    private suspend fun perform(
        config: AgentAiConfig,
        model: String,
        effort: String,
        system: String,
        history: JSONArray,
        toolsJson: String,
        session: String,
        emit: suspend (ChatEvent) -> Unit,
    ): ChatResult? {
        val resolved = resolve(config, model)
        val provider = resolved.provider
        // The terminal fetches the catalogue asynchronously. The first turn can
        // arrive earlier, including a model that only has a Responses route.
        if (provider.newApi && !metadata.containsKey(provider.key())) withContext(Dispatchers.IO) {
            metadata.computeIfAbsent(provider.key()) { loadProvider(Catalog(), provider, null) }
        }
        val responses = resolved.responses
        val body = if (responses) {
            responsesBody(resolved.model, effort, system, history, toolsJson)
        } else {
            JSONObject().apply {
                put("model", resolved.model)
                put("stream", true)
                put("stream_options", JSONObject().put("include_usage", true))
                put("messages", providerMessages(system, history))
                if (effort.isNotBlank() && effort != "auto") {
                    put("reasoning_effort", effort)
                }
                val tools = JSONArray(toolsJson)
                if (tools.length() > 0) {
                    put("tools", tools)
                    put("tool_choice", "auto")
                }
            }
        }
        // Rebuild every parser and accumulator per attempt. Only a complete response
        // can publish usage or supply executable tool calls to the session loop.
        val (result, usage) = try {
            post(resolved, responses, body, session, stream = true, onRetry = {
                emit(ChatEvent.newBuilder().setRetry(it).build())
            }) { input -> readCompletion(input, responses, resolved, emit) }
        } catch (error: ProviderFailure) {
            emitError(emit, error.message.orEmpty())
            return null
        }
        emit(ChatEvent.newBuilder().setUsage(usage).build())
        if (result.toolCalls.length() > 0) {
            emit(ChatEvent.newBuilder().setToolCallsJson(result.toolCalls.toString()).build())
        }
        emit(ChatEvent.newBuilder().setDone(true).build())
        return result
    }

    private suspend fun <T> post(
        resolved: Resolved,
        responses: Boolean,
        body: JSONObject,
        session: String,
        stream: Boolean,
        onRetry: suspend (AgentRetry) -> Unit,
        read: suspend (BufferedReader) -> T,
    ): T {
        val url = resolved.url(responses)
        val provider = resolved.provider
        val payload = body.toString().toByteArray()
        return AgentNetwork.request(provider, resolved.model, onRetry) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = if (stream) 20_000 else 15_000
                readTimeout = if (stream) 600_000 else 20_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", if (stream) "text/event-stream" else "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
                if (provider.apiKey.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer ${provider.apiKey}")
                }
                opencodeSession(provider.baseUrl, session)?.let {
                    setRequestProperty("x-opencode-session", it)
                }
            }
            val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    // Cancellation must close the socket immediately: readLine()
                    // on a silent stream would otherwise ignore the cancel until
                    // the read timeout, hanging Esc/cancel in the agent terminal.
                    runCatching { connection.disconnect() }
                }
            }
            try {
                connection.outputStream.use { it.write(payload) }
                val status = connection.responseCode
                if (status !in 200..299) throw AgentNetwork.http(connection, status)
                connection.inputStream.bufferedReader().use { read(it) }
            } finally {
                cancelWatcher.cancel()
                runCatching { connection.disconnect() }
            }
        }
    }

    private suspend fun readCompletion(
        input: BufferedReader,
        responses: Boolean,
        resolved: Resolved,
        emit: suspend (ChatEvent) -> Unit,
    ): Pair<ChatResult, TokenUsage> {
        val calls = ArrayList<CallBuilder>()
        val usage = RequestUsage(resolved.rates, resolved.trustCost)
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val emitEvent: suspend (ChatEvent) -> Unit = { event ->
            if (event.hasContentDelta()) content.append(event.contentDelta)
            if (event.hasReasoningDelta()) reasoning.append(event.reasoningDelta)
            emit(event)
        }
        var toolCalling = false
        var finished = false
        var received = 0
        var eventName = ""
        val limit = 8 * 1024 * 1024
        while (true) {
            currentCoroutineContext().ensureActive()
            var line = input.readLine() ?: break
            if (received == 0 && line.trimStart().startsWith('{') && !line.trimEnd().endsWith('}')) {
                // Some gateways ignore stream=true and send an indented JSON document.
                val document = StringBuilder(line)
                while (document.length <= limit) {
                    val next = input.readLine() ?: break
                    document.append('\n').append(next)
                }
                line = document.toString()
            }
            received += line.length
            if (received > limit) throw ProviderFailure("API response exceeds 8 MiB.")
            if (line.startsWith("event:")) {
                eventName = line.substringAfter(':').trim()
                continue
            }
            if (line.isBlank()) { eventName = ""; continue }
            // A chat finish_reason may be followed by a usage-only event before [DONE].
            val done = applyLine(line, eventName, calls, content, usage, emitEvent, { finished = true }) {
                val first = !toolCalling
                toolCalling = true
                first
            }
            if (done) {
                finished = true
                break
            }
        }
        if (!finished) {
            val api = if (responses) "Responses" else "Chat Completions"
            throw ProviderFailure("$api stream ended before completion ($received characters received)", true)
        }
        return ChatResult(content.toString(), reasoning.toString(), buildToolCalls(calls)) to usage.finish()
    }

    suspend fun titleFor(model: String, firstUser: String, session: String, account: suspend (TokenUsage) -> Unit): String? {
        val config = runCatching { AgentEnvironment.aiConfigProvider?.invoke() }.getOrNull()
            ?: return null
        val selected = config.titleModel.ifBlank { model.ifBlank { config.model } }
        val resolved = resolve(config, selected)
        val responses = resolved.responses
        val prompt = "Create a short title (at most 8 words) for the conversation that starts " +
            "with the user message below. Reply with only the title, without quotes."
        val body = JSONObject().apply {
            put("model", resolved.model)
            put("stream", false)
            if (responses) {
                put("store", false)
                put("instructions", prompt)
                put("input", JSONArray().put(JSONObject().put("role", "user").put("content", firstUser.take(2000))))
                put("max_output_tokens", 256)
            } else {
                put("max_tokens", 256)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", prompt))
                    put(JSONObject().put("role", "user").put("content", firstUser.take(2000)))
                })
            }
        }
        return try {
            val root = post(resolved, responses, body, session, stream = false, onRetry = {}) { input ->
                JSONObject(input.readText()).also {
                    if (!it.isNull("error")) throw AgentNetwork.failure(it, "Title request failed")
                }
            }
            val usage = RequestUsage(resolved.rates, resolved.trustCost)
            root.optJSONObject("usage")?.let(usage::observe)
            account(usage.finish())
            val content = if (responses) {
                responseText(root)
            } else {
                root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
            }
            content
                .replace(Regex("\\s+"), " ")
                .trim()
                .trim('"', '\'', '`', '“', '”')
                .trim()
                .take(60)
                .takeIf { it.isNotEmpty() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // Generating a title is optional and must not interrupt the conversation.
        }
    }

    suspend fun catalog(): String {
        val config = requireNotNull(AgentEnvironment.aiConfigProvider) {
            "AI configuration is unavailable"
        }.invoke()
        val providers = config.providers.ifEmpty {
            listOf(
                AgentAiProvider(
                    name = config.provider.ifBlank { "Default" },
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey,
                    kind = config.kind,
                ),
            )
        }
        val catalog = Catalog()
        // Generic providers are deliberately excluded: an editable endpoint can
        // be a gateway whose prices differ from the upstream provider's list.
        val modelsDev = if (providers.any { it.usesReference() }) modelsDevProviders() else emptyMap()
        metadata.keys.retainAll(providers.map { it.key() }.toSet())
        for (provider in providers) {
            val reference = if (provider.usesReference()) {
                normalizedApi(provider.baseUrl)?.let(modelsDev::get)
            } else {
                null
            }
            metadata.compute(provider.key()) { _, _ -> loadProvider(catalog, provider, reference) }
        }
        if (catalog.models.isEmpty()) {
            catalog.models.addAll(catalog.info.keys.sorted())
        }
        return catalog.toJson()
    }

    private fun loadProvider(catalog: Catalog, provider: AgentAiProvider, reference: JSONObject?): Map<String, Metadata> {
        val base = runCatching { apiBase(provider) }.getOrNull()
        val live = base?.let { getJson("$it/models", provider.apiKey) }?.let(::modelEntries).orEmpty()
        // The public price list can be wider than the models allowed by a token.
        // Never send the token to a guessed path outside its API base.
        val gateway = provider.newApi || live.any { it.has("supported_endpoint_types") }
        val root = base?.removeSuffix("/v1")
        val pricing = if (root != null && gateway) {
            getJson("$root/api/pricing", "")?.takeIf { it.optBoolean("success", true) }
        } else null
        // New API settles ratio prices in quota units; /api/status publishes the
        // deployment's QuotaPerUnit, which turns a model ratio into dollars.
        val quotaPerUnit = if (root != null && pricing != null) {
            getJson("$root/api/status", "")?.let(::newApiQuotaPerUnit) ?: NEW_API_QUOTA_PER_UNIT
        } else NEW_API_QUOTA_PER_UNIT
        return catalog.applyProvider(provider, live, reference, pricing, quotaPerUnit, gateway)
    }

    /** `/api/status` from New API and One API: `data.quota_per_unit`. */
    private fun newApiQuotaPerUnit(json: JSONObject): Double? =
        (json.optJSONObject("data") ?: json).rate("quota_per_unit")?.takeIf { it > 0.0 }

    /** Model objects from either `{"data":[...]}` or a bare array. */
    private fun modelEntries(json: JSONObject): List<JSONObject> {
        val array = json.optJSONArray("data")
            ?: json.optJSONArray("models")
            ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    private fun providerMessages(system: String, history: JSONArray): JSONArray {
        val array = JSONArray()
        if (system.isNotBlank()) {
            array.put(JSONObject().put("role", "system").put("content", system))
        }
        val images = ArrayList<String>()
        // Images a tool returned ride in one user message right after that
        // assistant call's tool results, which must stay adjacent.
        fun flushImages() {
            if (images.isEmpty()) return
            val parts = JSONArray()
            parts.put(JSONObject().put("type", "text").put("text", IMAGE_FOLLOW_UP))
            for (url in images) {
                parts.put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", url)),
                )
            }
            array.put(JSONObject().put("role", "user").put("content", parts))
            images.clear()
        }
        for (index in 0 until history.length()) {
            val message = history.optJSONObject(index) ?: continue
            val role = message.text("role")
            if (role != "tool") flushImages()
            // `compaction_summary` and `images` are transcript metadata, not wire format.
            val clean = JSONObject()
            message.keys().forEach { key ->
                if (key != "compaction_summary" && key != "images") clean.put(key, message.opt(key))
            }
            array.put(clean)
            if (role == "tool") message.optJSONArray("images")?.let { list ->
                for (position in 0 until list.length()) {
                    list.optString(position).takeIf { it.isNotBlank() }?.let(images::add)
                }
            }
        }
        flushImages()
        return array
    }

    /** Responses API request: `instructions` + typed input items. */
    private fun responsesBody(
        model: String,
        effort: String,
        system: String,
        history: JSONArray,
        toolsJson: String,
    ): JSONObject = JSONObject().apply {
        put("model", model)
        put("stream", true)
        put("store", false)
        if (system.isNotBlank()) put("instructions", system)
        val input = JSONArray()
        val images = ArrayList<String>()
        // Tool output is text-only on the wire; images it returned follow as a
        // user item with input_image parts after the function_call_outputs.
        fun flushImages() {
            if (images.isEmpty()) return
            val content = JSONArray()
            content.put(JSONObject().put("type", "input_text").put("text", IMAGE_FOLLOW_UP))
            for (url in images) {
                content.put(JSONObject().put("type", "input_image").put("image_url", url))
            }
            input.put(JSONObject().put("role", "user").put("content", content))
            images.clear()
        }
        for (index in 0 until history.length()) {
            val message = history.optJSONObject(index) ?: continue
            val role = message.optString("role")
            if (role != "tool") flushImages()
            when (role) {
                "assistant" -> {
                    val content = message.text("content")
                    if (content.isNotBlank()) {
                        input.put(JSONObject().put("role", "assistant").put("content", content))
                    }
                    val calls = message.optJSONArray("tool_calls")
                    if (calls != null) {
                        for (callIndex in 0 until calls.length()) {
                            val call = calls.optJSONObject(callIndex) ?: continue
                            val function = call.optJSONObject("function") ?: continue
                            input.put(
                                JSONObject()
                                    .put("type", "function_call")
                                    .put("call_id", call.optString("id"))
                                    .put("name", function.optString("name"))
                                    .put("arguments", function.optString("arguments")),
                            )
                        }
                    }
                }
                "tool" -> {
                    input.put(
                        JSONObject()
                            .put("type", "function_call_output")
                            .put("call_id", message.optString("tool_call_id"))
                            .put("output", message.optString("content")),
                    )
                    message.optJSONArray("images")?.let { list ->
                        for (position in 0 until list.length()) {
                            list.optString(position).takeIf { it.isNotBlank() }?.let(images::add)
                        }
                    }
                }
                else -> input.put(
                    JSONObject()
                        .put("role", message.optString("role").ifBlank { "user" })
                        .put("content", message.optString("content")),
                )
            }
        }
        flushImages()
        put("input", input)
        if (effort.isNotBlank() && effort != "auto") {
            put("reasoning", JSONObject().put("effort", effort))
        }
        val tools = JSONArray(toolsJson)
        if (tools.length() > 0) {
            val converted = JSONArray()
            for (index in 0 until tools.length()) {
                val tool = tools.optJSONObject(index)?.optJSONObject("function") ?: continue
                converted.put(
                    JSONObject()
                        .put("type", "function")
                        .put("strict", false)
                        .put("name", tool.optString("name"))
                        .put("description", tool.optString("description"))
                        .put("parameters", tool.optJSONObject("parameters") ?: JSONObject()),
                )
            }
            put("tools", converted)
            put("tool_choice", "auto")
        }
    }

    private suspend fun emitError(emit: suspend (ChatEvent) -> Unit, message: String) {
        emit(ChatEvent.newBuilder().setError(message).build())
        emit(ChatEvent.newBuilder().setDone(true).build())
    }

    /**
     * One SSE payload, in either wire format providers use: Chat Completions
     * chunks (`choices[0].delta`) or the typed events of the OpenAI Responses
     * API. Both normalize into the same reasoning/content/tool-call
     * accumulators.
     */
    private suspend fun applyLine(
        line: String,
        eventName: String,
        calls: MutableList<CallBuilder>,
        content: StringBuilder,
        usage: RequestUsage,
        emit: suspend (ChatEvent) -> Unit,
        onFinish: () -> Unit,
        toolCalling: () -> Boolean,
    ): Boolean {
        val trimmed = line.trim()
        if (trimmed.startsWith('<')) throw ProviderFailure("Expected a model response, received HTML. Check the API base URL.")
        if (!trimmed.startsWith("data:") && !trimmed.startsWith('{')) return false
        val data = trimmed.removePrefix("data:").trim()
        if (data.isEmpty()) return false
        if (data == "[DONE]") return true
        val chunk = try {
            JSONObject(data)
        } catch (_: org.json.JSONException) {
            if (eventName == "error") throw ProviderFailure("API error: $data")
            val truncated = data.startsWith('{') && !data.endsWith('}')
            throw ProviderFailure(if (truncated) "Truncated JSON stream event" else "Invalid JSON stream event", truncated)
        }
        if (eventName == "error" || !chunk.isNull("error") || !chunk.optBoolean("success", true) ||
            (chunk.has("message") && chunk.has("code") && !chunk.has("choices"))) {
            throw AgentNetwork.failure(chunk, "API error")
        }
        chunk.optJSONObject("usage")?.let(usage::observe)
        val type = chunk.text("type").ifBlank { eventName }
        return if (type.startsWith("response.") || type == "error" || chunk.has("output")) {
            applyResponsesEvent(chunk, type.ifBlank { "response.completed" }, calls, content, usage, emit, toolCalling)
        } else {
            if (chunk.optJSONArray("choices")?.optJSONObject(0)?.text("finish_reason").orEmpty().isNotBlank()) onFinish()
            applyChatChunk(chunk, calls, emit, toolCalling)
        }
    }

    /** Chat Completions chunk: `choices[0].delta` carries the fragments. */
    private suspend fun applyChatChunk(
        chunk: JSONObject,
        calls: MutableList<CallBuilder>,
        emit: suspend (ChatEvent) -> Unit,
        toolCalling: () -> Boolean,
    ): Boolean {
        val choice = chunk.optJSONArray("choices")?.optJSONObject(0) ?: return false
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return false
        val reasoning = delta.text("reasoning_content").ifBlank { delta.text("reasoning") }
        if (reasoning.isNotEmpty()) {
            emit(ChatEvent.newBuilder().setReasoningDelta(reasoning).build())
        }
        val content = delta.text("content")
        if (content.isNotEmpty()) {
            emit(ChatEvent.newBuilder().setContentDelta(content).build())
        }
        val toolCalls = delta.optJSONArray("tool_calls")
        if (toolCalls != null && toolCalls.length() > 0) {
            if (toolCalling()) {
                emit(ChatEvent.newBuilder().setToolCalling(true).build())
            }
            for (index in 0 until toolCalls.length()) {
                val call = toolCalls.optJSONObject(index) ?: continue
                val builder = builderFor(calls, call)
                call.optString("id").takeIf { it.isNotEmpty() }?.let { builder.id = it }
                call.optString("type").takeIf { it.isNotEmpty() }?.let { builder.type = it }
                call.optJSONObject("function")?.let { function ->
                    val name = function.optString("name").takeIf { it.isNotEmpty() }
                    val arguments =
                        function.optString("arguments").takeIf { it.isNotEmpty() }
                    if (name != null && builder.name.endsWith(name)) {
                        // A repeated name means this chunk carries the call as
                        // built so far, not a fragment: keep the longer form
                        // instead of appending a second copy.
                        if (arguments != null && arguments.length > builder.arguments.length) {
                            builder.arguments = arguments
                        }
                    } else {
                        name?.let { builder.name += it }
                        arguments?.let { builder.arguments += it }
                    }
                }
            }
        }
        return choice.optJSONObject("message") != null && !choice.has("delta")
    }

    // Android's optString turns JSON null into the literal string "null".
    private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)

    private fun responseText(response: JSONObject): String = buildString {
        val output = response.optJSONArray("output") ?: JSONArray()
        for (index in 0 until output.length()) {
            val parts = output.optJSONObject(index)?.optJSONArray("content") ?: continue
            for (part in 0 until parts.length()) {
                val item = parts.optJSONObject(part) ?: continue
                if (item.text("type") == "output_text") append(item.text("text"))
            }
        }
        if (isEmpty()) append(response.text("output_text"))
    }

    /** One typed event of the OpenAI Responses API. */
    private suspend fun applyResponsesEvent(
        event: JSONObject,
        type: String,
        calls: MutableList<CallBuilder>,
        content: StringBuilder,
        usage: RequestUsage,
        emit: suspend (ChatEvent) -> Unit,
        toolCalling: () -> Boolean,
    ): Boolean {
        val position = event.optInt("output_index", -1)
        when (type) {
            "response.output_item.added" -> functionItem(event.optJSONObject("item"))?.let { item ->
                if (toolCalling()) {
                    emit(ChatEvent.newBuilder().setToolCalling(true).build())
                }
                finalizeItem(calls, item, position)
            }

            "response.function_call_arguments.delta" ->
                itemBuilder(calls, event.text("item_id"), position).arguments += event.text("delta")

            "response.function_call_arguments.done" ->
                event.text("arguments").takeIf { it.isNotEmpty() }?.let {
                    itemBuilder(calls, event.text("item_id"), position).arguments = it
                }

            "response.output_item.done" ->
                functionItem(event.optJSONObject("item"))?.let { finalizeItem(calls, it, position) }

            "response.output_text.done" -> {
                val full = event.text("text")
                if (full.length > content.length && full.startsWith(content)) {
                    emit(ChatEvent.newBuilder().setContentDelta(full.substring(content.length)).build())
                }
            }
            "response.output_text.delta" -> {
                val delta = event.text("delta")
                if (delta.isNotEmpty()) {
                    emit(ChatEvent.newBuilder().setContentDelta(delta).build())
                }
            }

            "response.reasoning_text.delta",
            "response.reasoning_summary_text.delta" -> {
                val delta = event.text("delta")
                if (delta.isNotEmpty()) {
                    emit(ChatEvent.newBuilder().setReasoningDelta(delta).build())
                }
            }

            "response.completed", "response.done" -> {
                val response = event.optJSONObject("response") ?: event
                if (!response.isNull("error") || response.text("status") in setOf("failed", "incomplete", "cancelled")) {
                    throw AgentNetwork.failure(event, "Responses: ${response.text("status").ifBlank { "failed" }}")
                }
                response.optJSONObject("usage")?.let(usage::observe)
                val full = responseText(response)
                if (full.length > content.length && full.startsWith(content)) {
                    emit(ChatEvent.newBuilder().setContentDelta(full.substring(content.length)).build())
                }
                response.optJSONArray("output")?.let { output ->
                    for (index in 0 until output.length()) {
                        functionItem(output.optJSONObject(index))?.let { finalizeItem(calls, it, index) }
                    }
                }
                return true
            }

            "response.failed", "response.incomplete", "response.cancelled", "error" ->
                throw AgentNetwork.failure(event, type)
        }
        return false
    }

    private fun apiBase(provider: AgentAiProvider): String {
        val trimmed = provider.baseUrl.trim().trimEnd('/')
        val base = trimmed.removeSuffix("/chat/completions").removeSuffix("/responses").removeSuffix("/models")
        val url = URL(base)
        require(url.protocol in setOf("http", "https") && url.host.isNotBlank() &&
            url.userInfo == null && url.query == null && url.ref == null) { "Invalid AI base URL" }
        return if (!base.endsWith("/v1") && (provider.newApi || (url.path.isEmpty() && trimmed == base))) "$base/v1" else base
    }

    private fun AgentAiProvider.usesReference() = wellKnown ||
        (!newApi && baseUrl.startsWith("https://") && normalizedApi(baseUrl) == "api.openai.com")

    /**
     * The routing session header OpenCode Go requires. The native agent session
     * id is reused as-is when possible, so every request of one conversation
     * shares a routing key and prompt cache. Null means the provider is not
     * OpenCode and gets no such header.
     */
    private fun opencodeSession(baseUrl: String, session: String): String? {
        val host = runCatching { URL(baseUrl.trim()).host }.getOrNull() ?: return null
        if (!host.equals(OPENCODE_HOST, ignoreCase = true)) return null
        val cleaned = session.trim().map { ch ->
            if (ch.isLetterOrDigit() || ch == '_' || ch == '-') ch else '-'
        }.joinToString("").trim('-', '_').ifEmpty { "agent" }
        return if (cleaned.startsWith("ses_")) cleaned else "ses_$cleaned"
    }

    /**
     * Provider catalogue keyed by normalized API base URL. One process-wide
     * fetch serves every provider; a stale copy is kept when refresh fails.
     */
    private fun modelsDevProviders(): Map<String, JSONObject> {
        val root = modelsDevCatalog() ?: return emptyMap()
        val providers = HashMap<String, JSONObject>()
        for (key in root.keys()) {
            val provider = root.optJSONObject(key) ?: continue
            val api = normalizedApi(provider.optString("api")) ?: continue
            providers.putIfAbsent(api, provider)
        }
        return providers
    }

    @Synchronized
    private fun modelsDevCatalog(): JSONObject? {
        val now = System.currentTimeMillis()
        modelsDevCache?.let { (cachedAt, cached) ->
            if (now - cachedAt < MODELS_DEV_TTL) return cached
        }
        val fetched = getJson(MODELS_DEV_URL, "", MAX_MODELS_DEV)
        if (fetched != null) modelsDevCache = now to fetched
        return fetched ?: modelsDevCache?.second
    }

    /** `https://api.deepseek.com` and `.../v1` name the same provider. */
    private fun normalizedApi(value: String): String? = runCatching {
        val url = URL(value.trim())
        var path = url.path.trimEnd('/')
        path = path.removeSuffix("/chat/completions")
            .removeSuffix("/responses")
            .trimEnd('/')
        if (path.endsWith("/v1")) path = path.removeSuffix("/v1")
        val port = if (url.port > 0 && url.port != url.defaultPort) ":${url.port}" else ""
        "${url.host.lowercase()}$port${path.lowercase()}"
    }.getOrNull()

    private fun getJson(address: String, key: String, maxBytes: Int = MAX_METADATA): JSONObject? {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("User-Agent", USER_AGENT)
            if (key.isNotEmpty()) setRequestProperty("Authorization", "Bearer $key")
        }
        return try {
            if (connection.responseCode !in 200..299) return null
            val length = connection.contentLengthLong
            if (length > maxBytes) return null
            val stream = if (connection.contentEncoding.equals("gzip", ignoreCase = true)) {
                GZIPInputStream(connection.inputStream)
            } else {
                connection.inputStream
            }
            val text = stream.bufferedReader().use { it.readText() }
            if (text.toByteArray().size > maxBytes) null
            else if (text.trimStart().startsWith('[')) JSONObject().put("data", JSONArray(text))
            else JSONObject(text)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private class CallBuilder {
        var id: String = ""

        // Responses API item id (`fc_...`) used to route argument deltas; the
        // id above is the `call_id` the caller must answer.
        var itemId: String = ""
        var outputIndex: Int = -1
        var type: String = ""
        var name: String = ""
        var arguments: String = ""

        fun build(): JSONObject = JSONObject().apply {
            put("id", id)
            put("type", type.ifBlank { "function" })
            put(
                "function",
                JSONObject().put("name", name).put("arguments", arguments),
            )
        }
    }

    private class FunctionItem(
        val itemId: String,
        val callId: String,
        val name: String,
        val arguments: String,
    )

    private fun functionItem(item: JSONObject?): FunctionItem? {
        if (item == null || item.optString("type") != "function_call") return null
        val itemId = item.text("id")
        return FunctionItem(
            itemId = itemId,
            callId = item.text("call_id"),
            name = item.text("name"),
            arguments = item.text("arguments"),
        )
    }

    /**
     * Chat Completions streams tag every fragment with the call's index;
     * some compatible providers omit it, or resend the full call per chunk.
     * Match by index, then id, then the newest call, so one logical call is
     * never split into duplicates.
     */
    private fun builderFor(calls: MutableList<CallBuilder>, call: JSONObject): CallBuilder {
        if (call.has("index")) {
            val position = call.optInt("index").coerceAtLeast(0)
            while (calls.size <= position) calls.add(CallBuilder())
            return calls[position]
        }
        val id = call.optString("id")
        if (id.isNotEmpty()) {
            return calls.lastOrNull { it.id == id } ?: CallBuilder().also(calls::add)
        }
        return calls.lastOrNull() ?: CallBuilder().also(calls::add)
    }

    /** Find (or start) the builder of one Responses API function-call item. */
    private fun itemBuilder(calls: MutableList<CallBuilder>, itemId: String, position: Int, callId: String = ""): CallBuilder {
        val known = calls.lastOrNull {
            (itemId.isNotEmpty() && (it.itemId == itemId || it.id == itemId)) || (callId.isNotEmpty() && it.id == callId)
        } ?: calls.lastOrNull {
            position >= 0 && it.outputIndex == position && (it.id.isEmpty() || callId.isEmpty() || it.id == callId)
        } ?: calls.lastOrNull()?.takeIf { position < 0 && itemId.isEmpty() && callId.isEmpty() }
        return (known ?: CallBuilder().also(calls::add)).apply {
            if (itemId.isNotEmpty()) this.itemId = itemId
            if (position >= 0) outputIndex = position
        }
    }

    /** Apply the authoritative complete form of a function-call item. */
    private fun finalizeItem(calls: MutableList<CallBuilder>, item: FunctionItem, position: Int) {
        val builder = itemBuilder(calls, item.itemId, position, item.callId)
        if (item.callId.isNotEmpty()) builder.id = item.callId
        if (item.name.isNotEmpty()) builder.name = item.name
        if (item.arguments.isNotEmpty()) builder.arguments = item.arguments
    }

    /**
     * One logical call per id: providers that resend a complete call after
     * its fragments must not produce duplicate ids, which the API rejects on
     * the next request. The last (most complete) copy wins.
     */
    private fun buildToolCalls(calls: List<CallBuilder>): JSONArray {
        val merged = ArrayList<CallBuilder>()
        val positions = HashMap<String, Int>()
        for (builder in calls) {
            if (builder.name.isBlank()) continue
            if (builder.id.isBlank()) builder.id = builder.itemId.ifBlank { "call_${java.util.UUID.randomUUID()}" }
            if (builder.id.isNotEmpty()) {
                val existing = positions[builder.id]
                if (existing != null) {
                    merged[existing] = builder
                    continue
                }
                positions[builder.id] = merged.size
            }
            merged.add(builder)
        }
        val array = JSONArray()
        merged.forEach { array.put(it.build()) }
        return array
    }

    private class Catalog {
        val models = ArrayList<String>()
        val info = LinkedHashMap<String, JSONObject>()

        /**
         * Merge live `/models` entries with the models configured in the app.
         * Configured limits and prices win; capabilities and efforts are filled
         * in when the API or the shared model database exposes them.
         */
        fun applyProvider(
            provider: AgentAiProvider,
            live: List<JSONObject>,
            reference: JSONObject?,
            pricing: JSONObject?,
            quotaPerUnit: Double,
            gateway: Boolean,
        ): Map<String, Metadata> {
            val configured = provider.models.associateBy { it.id }
            val referenceModels = reference?.optJSONObject("models")
            val available = live.mapNotNull { entry -> idOf(entry)?.let { it to entry } }.toMap()
            val prices = pricing?.let(::modelEntries).orEmpty().associateBy { it.text("model_name") }
            val groups = pricing?.optJSONObject("group_ratio")
            // /api/pricing can include models unavailable to this key. Only use it as
            // a model list if /models itself was unavailable.
            val ids = configured.keys + available.keys.ifEmpty { prices.keys }
            return ids.filter { it.isNotBlank() }.associateWith { id ->
                val entry = available[id]
                val price = prices[id]
                val config = configured[id]
                add(provider, id, config, entry, referenceModels?.optJSONObject(id), price)
                val row = info.getValue("${provider.name}/$id")
                val rates = when {
                    config?.manualPricing == true -> config.rates
                    price != null -> newApiRates(price, groups, provider.pricingGroup, quotaPerUnit)
                    row.rates() != AgentRates() -> row.rates()
                    else -> config?.rates ?: AgentRates()
                }
                row.putRates(rates)
                val endpoints = entry?.optJSONArray("supported_endpoint_types") ?: price?.optJSONArray("supported_endpoint_types")
                val types = endpoints?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
                Metadata(rates, types.any { it in setOf("openai-response", "openai-responses", "responses") } && "openai" !in types, gateway)
            }
        }

        private fun add(
            provider: AgentAiProvider,
            id: String,
            configured: AgentModelConfig?,
            live: JSONObject?,
            reference: JSONObject?,
            price: JSONObject?,
        ) {
            val qualified = "${provider.name}/$id"
            if (qualified !in models) models.add(qualified)
            val info = info.getOrPut(qualified) { baseInfo(provider.name) }
            val limit = reference?.optJSONObject("limit")
            val tags = if (price == null || price.isNull("tags")) "" else price.optString("tags")
            val context = configured?.contextWindow?.takeIf { it > 0 }
                ?: live?.let(::contextOf)
                ?: price?.let(::contextOf)
                ?: positiveLong(limit?.opt("context"))
                ?: tagContext(tags)
            if (context != null && !info.has("context_window")) {
                info.put("context_window", context)
            }
            val maxOutput = configured?.maxOutput?.takeIf { it > 0 }
                ?: live?.let(::maxOutputOf)
                ?: price?.let(::maxOutputOf)
                ?: positiveLong(limit?.opt("output"))
            if (maxOutput != null && !info.has("max_output")) info.put("max_output", maxOutput)
            // OpenRouter-style per-token pricing and modalities.
            live?.optJSONObject("pricing")?.let { pricing ->
                fun perMillion(key: String) = pricing.rate(key)?.times(1_000_000.0)
                info.putRates(AgentRates(perMillion("prompt"), perMillion("completion"),
                    perMillion("input_cache_read"), perMillion("input_cache_write")))
            }
            // OpenCode-style cost tables and the shared catalogue's flat costs.
            live?.optJSONObject("cost")?.let { putPrices(info, pricesOf(it)) }
            reference?.optJSONObject("cost")?.let { putPrices(info, pricesOf(it)) }
            // Capabilities come from the configured model or the provider's
            // own metadata. Never infer them from a model-name table.
            val thinking = configured?.thinking
                ?: live?.let { capability(it, "thinking", "reasoning") }
                ?: price?.let { capability(it, "thinking", "reasoning") }
                ?: tagFlag(tags, *TAG_REASONING)
                ?: flagOf(reference, "reasoning")
                ?: false
            val vision = configured?.vision
                ?: live?.let { capability(it, "vision") }
                ?: price?.let { capability(it, "vision") }
                ?: tagFlag(tags, *TAG_VISION)
                ?: reference?.let(::referenceVision)
                ?: false
            val toolCall = configured?.toolCall
                ?: live?.let { capability(it, "tool_call", "tools", "function_calling") }
                ?: price?.let { capability(it, "tool_call", "tools", "function_calling") }
                ?: tagFlag(tags, *TAG_TOOLS)
                ?: flagOf(reference, "tool_call")
                ?: true
            info.put("thinking", thinking)
            info.put("vision", vision)
            info.put("tool_call", toolCall)
            if (!info.has("efforts")) {
                // TODO(effort discovery): most providers do not report their
                // accepted reasoning-effort values yet. Parse the generic keys
                // below when present; otherwise only configured values (or
                // `auto`) are offered. No model-name table, no fixed scale.
                val efforts = configured?.efforts?.filter { it.isNotBlank() }
                    ?.takeIf { it.isNotEmpty() }
                    ?: live?.let(::effortsOf)
                    ?: reference?.let(::effortsOf)
                    ?: emptyList()
                info.put("efforts", JSONArray().apply { efforts.forEach(::put) })
            }
        }

        private fun putPrices(info: JSONObject, prices: AgentRates) {
            val current = info.rates()
            info.putRates(AgentRates(current.input ?: prices.input, current.output ?: prices.output,
                current.cacheRead ?: prices.cacheRead, current.cacheWrite ?: prices.cacheWrite))
        }

        /**
         * Both shapes are dollars per million tokens: flat `input`/`output`
         * keys (models.dev) and `text.input.price` tables (OpenCode).
         */
        private fun pricesOf(cost: JSONObject): AgentRates {
            val flat = AgentRates(
                input = priceOf(cost.opt("input")),
                output = priceOf(cost.opt("output")),
                cacheRead = priceOf(cost.opt("cache_read")),
                cacheWrite = priceOf(cost.opt("cache_write")),
            )
            if (flat != AgentRates()) return flat
            val text = cost.optJSONObject("text") ?: return flat
            val input = text.optJSONObject("input") ?: return flat
            val cache = input.optJSONObject("cache")
            return AgentRates(
                input = priceOf(input.opt("price")),
                output = priceOf(text.optJSONObject("output")?.opt("price")),
                cacheRead = priceOf(cache?.opt("read")),
                cacheWrite = priceOf(cache?.opt("write")),
            )
        }

        private fun priceOf(value: Any?): Double? = when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            is JSONObject -> value.keys().asSequence()
                .mapNotNull { priceOf(value.opt(it)) }.firstOrNull()
            else -> null
        }?.takeIf { it.isFinite() && it >= 0.0 }

        private fun referenceVision(value: JSONObject): Boolean {
            if (value.optBoolean("attachment", false)) return true
            val input = value.optJSONObject("modalities")?.optJSONArray("input") ?: return false
            return (0 until input.length()).any {
                input.optString(it).startsWith("image", ignoreCase = true)
            }
        }

        private fun baseInfo(provider: String) = JSONObject().put("provider", provider)

        private fun idOf(entry: JSONObject): String? =
            entry.optString("id").ifBlank { entry.optString("model") }
                .takeIf { it.isNotEmpty() }

        fun toJson(): String {
            val modelArray = JSONArray()
            models.forEach { modelArray.put(it) }
            val infoObject = JSONObject()
            info.forEach { (name, value) -> infoObject.put(name, value) }
            return JSONObject()
                .put("models", modelArray)
                .put("info", infoObject)
                .toString()
        }

        private fun contextOf(value: JSONObject): Long? {
            val keys = listOf(
                "context", "context_length", "max_prompt_tokens", "max_model_len",
                "context_window", "max_context_length", "max_input_tokens",
                "input_token_limit", "context_size",
            )
            for (key in keys) {
                positiveLong(value.opt(key))?.let { return it }
            }
            for (key in listOf("meta", "metadata", "top_provider", "limits", "limit", "capabilities")) {
                value.optJSONObject(key)?.let { nested ->
                    contextOf(nested)?.let { return it }
                }
            }
            return null
        }

        private fun maxOutputOf(value: JSONObject): Long? {
            val keys = listOf(
                "output", "max_output_tokens", "max_completion_tokens", "output_token_limit",
                "max_tokens",
            )
            for (key in keys) {
                positiveLong(value.opt(key))?.let { return it }
            }
            for (key in listOf("top_provider", "limits", "limit")) {
                value.optJSONObject(key)?.let { nested ->
                    maxOutputOf(nested)?.let { return it }
                }
            }
            return null
        }

        /** Context window from New API's official `<number>K|M` model tag. */
        private fun tagContext(tags: String): Long? {
            for (tag in tags.split(',')) {
                val match = CONTEXT_TAG.find(tag.trim()) ?: continue
                val number = match.groupValues[1].toDoubleOrNull() ?: continue
                val scale = if (match.groupValues[2] == "M") 1_000_000.0 else 1_000.0
                return (number * scale).toLong().takeIf { it > 0 }
            }
            return null
        }

        /** True when one of the model's tags is an official capability label. */
        private fun tagFlag(tags: String, vararg labels: String): Boolean? {
            if (tags.isBlank()) return null
            val values = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            return if (values.any { value -> labels.any { value.equals(it, ignoreCase = true) } }) true else null
        }

        private fun positiveLong(value: Any?): Long? {
            val number = when (value) {
                is Number -> value.toDouble()
                is String -> value.toDoubleOrNull()
                else -> null
            } ?: return null
            return number.toLong().takeIf { number > 0.0 }
        }
    }

    private fun effortsOf(entry: JSONObject): List<String> {
        // models.dev lists `reasoning_options` as typed option objects.
        entry.optJSONArray("reasoning_options")?.let { options ->
            val values = (0 until options.length()).flatMap { index ->
                val option = options.optJSONObject(index) ?: return@flatMap emptyList()
                if (option.optString("type") != "effort") return@flatMap emptyList()
                val effortValues = option.optJSONArray("values") ?: return@flatMap emptyList()
                (0 until effortValues.length()).mapNotNull {
                    effortValues.optString(it).trim().takeIf(String::isNotEmpty)
                }
            }
            if (values.isNotEmpty()) return values
        }
        val keys = listOf(
            "reasoning_efforts", "reasoning_effort", "supported_efforts",
            "effort_levels", "efforts",
        )
        for (key in keys) {
            entry.optJSONArray(key)?.let { values ->
                val list = (0 until values.length()).mapNotNull {
                    values.optString(it).trim().takeIf(String::isNotEmpty)
                }
                if (list.isNotEmpty()) return list
            }
            for (container in listOf("capabilities", "metadata", "meta", "reasoning")) {
                val nested = entry.optJSONObject(container) ?: continue
                effortsOf(nested).takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        return emptyList()
    }

    private fun flagOf(entry: JSONObject?, key: String): Boolean? =
        if (entry != null && entry.has(key)) entry.optBoolean(key) else null

    /**
     * Read a capability flag from flat fields or a nested capabilities object.
     * Null means the endpoint said nothing, so another source may still fill it.
     */
    private fun capability(entry: JSONObject, vararg names: String): Boolean? {
        for (name in names) {
            if (entry.has(name)) return entry.optBoolean(name)
            for (container in listOf("capabilities", "metadata", "meta")) {
                val nested = entry.optJSONObject(container) ?: continue
                if (nested.has(name)) {
                    // OpenCode nests a `{ supported: true }` object per feature.
                    val feature = nested.optJSONObject(name)
                    return feature?.optBoolean("supported", true)
                        ?: nested.optBoolean(name)
                }
            }
        }
        // New API reserves array-valued catalog fields (capabilities and
        // input_modalities) for its model square.
        entry.optJSONArray("capabilities")?.let { values ->
            for (index in 0 until values.length()) {
                val value = values.optString(index)
                if (names.any { value.equals(it, ignoreCase = true) }) return true
            }
            return false
        }
        entry.optJSONArray("input_modalities")?.let { values ->
            for (index in 0 until values.length()) {
                val value = values.optString(index)
                if (names.any { value.equals(it, ignoreCase = true) } ||
                    (names.any { it == "vision" } && value.equals("image", ignoreCase = true))
                ) {
                    return true
                }
            }
            if (names.any { it == "vision" }) return false
        }
        // OpenRouter and OpenCode describe modalities as input lists.
        var modalitiesDeclared = false
        for (container in listOf("architecture", "modalities")) {
            val description = entry.optJSONObject(container) ?: continue
            val values = description.optJSONArray("input_modalities")
                ?: description.optJSONArray("input")
                ?: continue
            modalitiesDeclared = true
            for (index in 0 until values.length()) {
                val value = values.optString(index)
                if (names.any { value.contains(it, ignoreCase = true) } ||
                    (names.any { it == "vision" } && value.equals("image", true))
                ) {
                    return true
                }
            }
        }
        if (modalitiesDeclared && names.any { it == "vision" }) return false
        entry.optJSONArray("supported_parameters")?.let { values ->
            for (index in 0 until values.length()) {
                val value = values.optString(index)
                if (names.any { value.contains(it, ignoreCase = true) }) return true
            }
            return false
        }
        return null
    }
    data class ChatResult(
        val content: String,
        val reasoning: String,
        val toolCalls: JSONArray,
    )
}
