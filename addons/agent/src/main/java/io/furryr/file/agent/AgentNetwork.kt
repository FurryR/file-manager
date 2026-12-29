package io.furryr.file.agent

import io.furryr.file.proto.agent.AgentRetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Only transport failures and explicit temporary provider errors can repeat a model request. */
internal class ProviderFailure(
    message: String,
    val retryable: Boolean = false,
    val retryAfter: Long = 0,
) : IOException(message)

internal object AgentNetwork {
    private const val RETRIES = 4
    private const val MAX_WAIT_SECONDS = 120L
    private const val MAX_ERROR_CHARS = 16 * 1024

    suspend fun <T> request(
        provider: AgentAiProvider,
        model: String,
        onRetry: suspend (AgentRetry) -> Unit,
        attempt: suspend CoroutineScope.() -> T,
    ): T {
        var retries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val failure = try {
                return withContext(Dispatchers.IO, attempt)
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                describe(error)
            }
            val reason = sanitize("${provider.name}/$model: ${failure.message.orEmpty()}", listOf(provider.apiKey))
            if (!failure.retryable || retries == RETRIES || failure.retryAfter > MAX_WAIT_SECONDS) {
                val count = if (retries == 0) "" else " (after $retries ${if (retries == 1) "retry" else "retries"})"
                val wait = if (failure.retryAfter > MAX_WAIT_SECONDS) " · Retry-After: ${failure.retryAfter}s" else ""
                throw ProviderFailure("$reason$count$wait")
            }
            val seconds = maxOf(1L shl retries, failure.retryAfter)
            retries++
            onRetry(AgentRetry.newBuilder().setAttempt(retries).setLimit(RETRIES)
                .setDelaySeconds(seconds.toInt()).setReason(reason).build())
            delay(seconds * 1000)
        }
    }

    fun describe(error: IOException): ProviderFailure {
        if (error is ProviderFailure) return error
        val label = when (error) {
            is UnknownHostException -> "DNS lookup failed"
            is SocketTimeoutException -> "Connection timed out"
            is NoRouteToHostException -> "Network unreachable"
            is ConnectException -> "Could not connect"
            is SSLHandshakeException, is SSLPeerUnverifiedException -> "TLS verification failed"
            is SSLException -> "TLS connection failed"
            is EOFException -> "Connection closed early"
            is SocketException -> "Connection interrupted"
            else -> error.javaClass.simpleName
        }
        val transient = when {
            error is SSLHandshakeException || error is SSLPeerUnverifiedException -> false
            error is ProtocolException -> error.message.orEmpty().contains("unexpected end", ignoreCase = true)
            error.message.orEmpty().contains("not permitted", ignoreCase = true) -> false
            else -> true
        }
        val detail = listOfNotNull(error.message, error.cause?.message).distinct().joinToString(" · ")
        return ProviderFailure(if (detail.isBlank()) label else "$label: $detail", transient)
    }

    // The terminal and background reports may both display a gateway's echoed credentials.
    fun sanitize(message: String, secrets: Collection<String>): String {
        var text = message
        for (secret in secrets) if (secret.isNotBlank()) text = text.replace(secret, "[redacted]")
        return text.replace(Regex("(?i)\\bBearer\\s+[^\\s,;]+|\\bsk-[a-zA-Z0-9_-]{8,}"), "[redacted]")
            .replace(Regex("[\\p{Cc}\\s]+"), " ").trim().take(1024)
    }

    fun http(connection: HttpURLConnection, status: Int): ProviderFailure {
        if (status < 0) return ProviderFailure("Connection closed without an HTTP response", true)
        val after = connection.getHeaderField("Retry-After")?.trim()
        val seconds = after?.toLongOrNull() ?: after?.let {
            runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }
                .getOrNull()?.minus(System.currentTimeMillis() / 1000)
        } ?: 0L
        val id = connection.getHeaderField("x-request-id") ?: connection.getHeaderField("request-id")
            ?: connection.getHeaderField("x-new-api-request-id")
        val body = try {
            // A gateway may send an error status and then stall without finishing the body.
            connection.readTimeout = 5_000
            connection.errorStream?.use { input ->
                val stream = if (connection.contentEncoding.equals("gzip", true)) GZIPInputStream(input) else input
                stream.bufferedReader().use { reader ->
                    val buffer = CharArray(MAX_ERROR_CHARS)
                    var size = 0
                    while (size < buffer.size) {
                        val n = reader.read(buffer, size, buffer.size - size)
                        if (n <= 0) break
                        size += n
                    }
                    String(buffer, 0, size).trim()
                }
            }.orEmpty()
        } catch (_: IOException) {
            "" // Keep the original status and headers when the error body itself is broken.
        }
        val json = runCatching { JSONObject(body) }.getOrNull()
        val plain = when (body.firstOrNull()) {
            '<' -> Regex("(?is)<title[^>]*>([^<]+)</title>").find(body)?.groupValues?.get(1).orEmpty()
            '{', '[' -> "" // Never dump a raw JSON envelope or request back to the terminal.
            else -> body
        }
        val label = connection.responseMessage.orEmpty().ifBlank {
            when (status) {
                400 -> "Invalid request"
                401 -> "Authentication failed"
                403 -> "Access denied"
                404 -> "Model or endpoint not found"
                408, 504 -> "Request timed out"
                429 -> "Rate limit exceeded"
                in 500..599 -> "Provider unavailable"
                else -> "Request failed"
            }
        }
        return failure(json ?: JSONObject(), "HTTP $status $label", status, plain, id, seconds)
    }

    /** Chat Completions, Responses and New API also send error envelopes inside HTTP 200. */
    fun failure(
        event: JSONObject,
        label: String,
        status: Int? = null,
        plain: String = "",
        requestId: String? = null,
        retryAfter: Long = 0,
    ): ProviderFailure {
        val response = event.optJSONObject("response") ?: event
        val error = response.optJSONObject("error") ?: event.optJSONObject("error") ?: response
        fun field(name: String): String? = when (val value = error.opt(name)) {
            is String -> value.trim().takeIf { it.isNotEmpty() }
            is Number -> value.toString()
            else -> null
        }
        val code = field("code")
        val type = field("type")?.takeUnless { it == "error" || it == label }
        val message = field("message") ?: field("detail") ?: field("error_description") ?: field("error")
            ?: response.optJSONObject("incomplete_details")?.optString("reason")
            ?: event.opt("message") as? String ?: plain
        val id = requestId ?: field("request_id") ?: event.opt("request_id") as? String
        val detail = buildString {
            append(label)
            if (message.isNotBlank()) append(": ").append(message)
            for (value in listOfNotNull(type, code).distinct()) append(" · ").append(value)
            field("param")?.let { append(" · param: ").append(it) }
            if (!id.isNullOrBlank() && !message.contains(id)) append(" · request: ").append(id)
        }
        val http = status ?: field("status")?.toIntOrNull() ?: code?.toIntOrNull()?.takeIf { it in 400..599 }
        val tags = listOfNotNull(code, type).map { it.lowercase() }
        val temporary = when {
            tags.any { it in permanent } -> false
            http != null -> http in setOf(408, 425, 429) || (http in 500..599 && http != 501 && http != 505)
            else -> tags.any { it in transient }
        }
        return ProviderFailure(detail, temporary, retryAfter)
    }

    private val permanent = setOf("insufficient_quota", "billing_hard_limit_reached", "invalid_api_key",
        "invalid_request_error", "authentication_error", "context_length_exceeded", "model_not_found",
        "insufficient_user_quota", "insufficient_token_quota")
    private val transient = setOf("server_error", "internal_server_error", "overloaded_error", "overloaded",
        "rate_limit_error", "rate_limit_exceeded", "rate_limit", "timeout", "request_timeout", "service_unavailable")
}
