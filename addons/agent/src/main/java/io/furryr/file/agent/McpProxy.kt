package io.furryr.file.agent

import io.furryr.file.core.FileWorld
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.file.proto.hub.RemoteMcpCall
import io.furryr.file.proto.hub.RemoteMcpCallEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Forward one HTTP request for a configured online MCP server. The hub does not
 * speak MCP: it only resolves the server, injects configured headers, and
 * streams the raw response back to the agent.
 */
object McpProxy {
    private const val MAX_RESPONSE = 16 * 1024 * 1024

    suspend fun request(
        request: RemoteMcpCall,
        target: DaemonTarget,
        world: FileWorld,
        emit: suspend (RemoteMcpCallEvent) -> Unit,
    ) {
        val server = McpConfig.servers(target, request.cwd, world)
            .firstOrNull { it.name == request.server }
            ?: error("MCP server '${request.server}' is not configured")
        require(server.enabled) { "MCP server '${request.server}' is disabled" }
        require(server.url.isNotBlank()) { "MCP server '${request.server}' is not an online server" }
        val url = resolve(server.url, request.path)
        withContext(Dispatchers.IO) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = request.method.ifBlank { "POST" }.uppercase()
                doInput = true
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 120_000
                for ((name, value) in request.headersMap + server.headers) {
                    setRequestProperty(name, value)
                }
                if (request.body.size() > 0 || requestMethod in setOf("POST", "PUT", "PATCH")) {
                    doOutput = true
                }
            }
            currentCoroutineContext()[Job]?.invokeOnCompletion {
                runCatching { connection.disconnect() }
            }
            try {
                if (connection.doOutput) {
                    connection.outputStream.use { it.write(request.body.toByteArray()) }
                }
                val status = connection.responseCode
                // MCP calls may have side effects. Report the failure without replaying them.
                if (status !in 200..299) throw AgentNetwork.http(connection, status)
                emit(
                    RemoteMcpCallEvent.newBuilder()
                        .setStatus(status)
                        .putAllHeaders(responseHeaders(connection))
                        .build(),
                )
                val stream = connection.inputStream
                if (stream != null) {
                    stream.use { input ->
                        val buffer = ByteArray(32 * 1024)
                        var total = 0
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_RESPONSE) error("MCP response is too large")
                            emit(
                                RemoteMcpCallEvent.newBuilder()
                                    .setData(com.google.protobuf.ByteString.copyFrom(buffer, 0, read))
                                    .build(),
                            )
                        }
                    }
                }
                emit(RemoteMcpCallEvent.newBuilder().setDone(true).build())
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val failure = if (e is java.io.IOException) AgentNetwork.describe(e) else e
                val secrets = server.headers.values + server.headers.values.map { it.removePrefix("Bearer ") }
                val reason = AgentNetwork.sanitize(failure.message ?: e.javaClass.simpleName, secrets)
                emit(RemoteMcpCallEvent.newBuilder().setError("MCP ${server.name}: $reason").build())
                emit(RemoteMcpCallEvent.newBuilder().setDone(true).build())
            } finally {
                runCatching { connection.disconnect() }
            }
        }
    }

    private fun resolve(base: String, path: String): String {
        val uri = URI(base)
        require(uri.scheme == "http" || uri.scheme == "https") { "MCP URL must be HTTP(S)" }
        require(!uri.host.isNullOrBlank()) { "MCP URL has no host" }
        if (path.isBlank()) return uri.toString()
        return uri.resolve(path).toString()
    }

    private fun responseHeaders(connection: HttpURLConnection): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        for ((name, values) in connection.headerFields) {
            if (name == null) continue
            headers[name] = values.joinToString(", ")
        }
        return headers
    }
}
