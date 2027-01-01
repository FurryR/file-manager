package io.furryr.addon.remote

import androidx.compose.runtime.Composable
import io.furryr.addon.remote.api.AlistLocation
import io.furryr.addon.remote.api.RemoteSchemes
import io.furryr.addon.remote.api.SshLocation
import io.furryr.file.addon.api.location.LocationWizard
import io.furryr.file.core.Path
import io.furryr.file.provider.model.FtpServer
import io.furryr.file.provider.model.SftpServer
import org.json.JSONObject

/**
 * Provider-owned serialization and add forms for the four remote schemes.
 *
 * Payloads carry only an identity reference; the secret itself and SSH host
 * keys live in [RemoteSecrets]. The app only sees opaque bytes.
 */
internal object RemoteLocations {
    fun encodeFtp(server: FtpServer): ByteArray = JSONObject().apply {
        put("host", server.host)
        put("name", server.name)
        put("port", server.port)
        put("username", server.username)
        put("sortOrder", server.sortOrder)
        put("identityId", server.identityId)
    }.toString().toByteArray()

    fun decodeFtp(bytes: ByteArray): FtpServer? = runCatching {
        val value = JSONObject(String(bytes))
        RemoteSecrets.resolveFtp(
            FtpServer(
                host = value.getString("host"),
                name = value.optString("name"),
                port = value.optInt("port", 21),
                username = value.optString("username"),
                password = "",
                sortOrder = value.optInt("sortOrder"),
                identityId = value.optString("identityId"),
            ),
        )
    }.getOrNull()

    fun encodeSftp(server: SftpServer): ByteArray = JSONObject().apply {
        put("host", server.host)
        put("name", server.name)
        put("port", server.port)
        put("username", server.username)
        put("sortOrder", server.sortOrder)
        put("identityId", server.identityId)
    }.toString().toByteArray()

    fun decodeSftp(bytes: ByteArray): SftpServer? = runCatching {
        val value = JSONObject(String(bytes))
        RemoteSecrets.resolveSftp(
            SftpServer(
                host = value.getString("host"),
                name = value.optString("name"),
                port = value.optInt("port", 22),
                username = value.optString("username"),
                password = "",
                sortOrder = value.optInt("sortOrder"),
                identityId = value.optString("identityId"),
            ),
        )
    }.getOrNull()

    fun encodeSsh(location: SshLocation): ByteArray = JSONObject().apply {
        put("id", location.id)
        put("name", location.name)
        put("basePath", location.basePath)
        put("sortOrder", location.sortOrder)
        put("host", location.host)
        put("port", location.port)
        put("username", location.username)
        put("identityId", location.identityId)
    }.toString().toByteArray()

    fun decodeSsh(bytes: ByteArray): SshLocation? = runCatching {
        val value = JSONObject(String(bytes))
        RemoteSecrets.resolveSsh(
            SshLocation(
                id = value.getString("id"),
                name = value.optString("name"),
                basePath = value.optString("basePath", "/"),
                sortOrder = value.optInt("sortOrder"),
                host = value.optString("host"),
                port = value.optInt("port", 22),
                username = value.optString("username"),
                identityId = value.optString("identityId"),
            ),
        )
    }.getOrNull()

    fun encodeAlist(location: AlistLocation): ByteArray = JSONObject().apply {
        put("id", location.id)
        put("name", location.name)
        put("basePath", location.basePath)
        put("sortOrder", location.sortOrder)
        put("endpoint", location.endpoint)
        put("username", location.username)
        put("token", location.token)
        put("identityId", location.identityId)
    }.toString().toByteArray()

    fun decodeAlist(bytes: ByteArray): AlistLocation? = runCatching {
        val value = JSONObject(String(bytes))
        RemoteSecrets.resolveAlist(
            AlistLocation(
                id = value.getString("id"),
                name = value.optString("name"),
                basePath = value.optString("basePath", "/"),
                sortOrder = value.optInt("sortOrder"),
                endpoint = value.optString("endpoint"),
                username = value.optString("username"),
                token = value.optString("token"),
                identityId = value.optString("identityId"),
            ),
        )
    }.getOrNull()

    /** Secrets are selected by identity; never copy URL credentials into a stored endpoint. */
    private fun parseRemote(kind: String, address: String): Map<String, String?>? {
        val value = address.trim()
        if (!value.startsWith("$kind://", ignoreCase = true)) return null
        val parsed = runCatching { Path.parse(value) }.getOrNull() ?: return null
        val host = parsed.host.orEmpty().removeSurrounding("[", "]")
        val username = parsed.userInfo.orEmpty().substringBefore(':')
        val authority = value.substringAfter("://").substringBefore('/').substringAfterLast('@')
        val port = authority.substringAfterLast(']').substringAfter(':', "")
        val path = "/" + value.substringAfter("://").substringAfter('/', "").replace("!!", "!")
        return buildMap {
            put("name", host)
            put("host", host)
            if (kind != "alist") put("port", port.ifEmpty { if (kind == "ftp") "21" else "22" })
            put("username", username)
            when (kind) {
                "ssh" -> put("basePath", path)
                "alist" -> {
                    put("endpoint", "https://$authority")
                    put("basePath", path)
                }
            }
        }
    }

    private fun host(values: Map<String, String?>): String {
        val host = values["host"].orEmpty().trim().removeSurrounding("[", "]")
        require(host.isNotBlank() && host.none { it.isWhitespace() || it.isISOControl() || it in "/@![]?#" } &&
            (':' !in host || runCatching { java.net.URI("ssh://[$host]/").host }.getOrNull() != null)) {
            RemoteStrings.text("remote_error_host")
        }
        require(values["username"].orEmpty().none { it.isISOControl() || it in "/!:" }) {
            RemoteStrings.text("remote_error_username")
        }
        return host
    }

    private fun port(values: Map<String, String?>, default: Int): Int {
        val port = values["port"]?.toIntOrNull() ?: if (values["port"].isNullOrBlank()) default else 0
        require(port in 1..65535) { RemoteStrings.text("remote_error_port") }
        return port
    }

    fun ftpWizard() = SimpleWizard(
        kind = "ftp",
        provider = "ftp",
        title = "FTP",
        descriptionText = { RemoteStrings.text("remote_ftp_desc") },
        protocol = RemoteProtocol.FTP,
        from = { parseRemote("ftp", it) },
    ) { values ->
        val host = host(values)
        FtpServer(
            host = host,
            name = values["name"].orEmpty().ifBlank { host },
            port = port(values, 21),
            username = values["username"].orEmpty(),
            password = "",
            sortOrder = 0,
            identityId = values["identityId"].orEmpty(),
        )
    }

    fun sftpWizard() = SimpleWizard(
        kind = "sftp",
        provider = "sftp",
        title = "SFTP",
        descriptionText = { RemoteStrings.text("remote_sftp_desc") },
        protocol = RemoteProtocol.SFTP,
        from = { parseRemote("sftp", it) },
    ) { values ->
        val host = host(values)
        val username = values["username"].orEmpty()
        require(username.isNotBlank()) { RemoteStrings.text("remote_error_username") }
        SftpServer(
            host = host,
            name = values["name"].orEmpty().ifBlank { host },
            port = port(values, 22),
            username = username,
            password = "",
            sortOrder = 0,
            identityId = values["identityId"].orEmpty(),
        )
    }

    fun sshWizard() = SimpleWizard(
        kind = "ssh",
        provider = RemoteSchemes.SSH,
        title = "SSH",
        descriptionText = { RemoteStrings.text("remote_ssh_desc") },
        protocol = RemoteProtocol.SSH,
        from = { parseRemote("ssh", it) },
    ) { values ->
        val host = host(values)
        val username = values["username"].orEmpty()
        val port = port(values, 22)
        val basePath = values["basePath"].orEmpty().ifBlank { "/" }
        require(username.isNotBlank()) { RemoteStrings.text("remote_error_ssh_target") }
        require(basePath.startsWith('/') && '\u0000' !in basePath) {
            RemoteStrings.text("remote_error_base_path")
        }
        SshLocation(
            name = values["name"].orEmpty().ifBlank { host },
            basePath = basePath,
            host = host,
            port = port,
            username = username,
            identityId = values["identityId"].orEmpty(),
        ).also { it.validate() }
    }

    fun alistWizard() = SimpleWizard(
        kind = "alist",
        provider = RemoteSchemes.ALIST,
        title = "AList",
        descriptionText = { RemoteStrings.text("remote_alist_desc") },
        protocol = RemoteProtocol.ALIST,
        from = { parseRemote("alist", it) },
    ) { values ->
        val endpoint = values["endpoint"].orEmpty().trim()
        val basePath = values["basePath"].orEmpty().ifBlank { "/" }
        require(basePath.startsWith('/') && '\u0000' !in basePath) {
            RemoteStrings.text("remote_error_base_path")
        }
        AlistLocation(
            name = values["name"].orEmpty().ifBlank { endpoint },
            basePath = basePath,
            endpoint = endpoint,
            username = values["username"].orEmpty(),
            token = values["token"].orEmpty(),
            identityId = values["identityId"].orEmpty(),
        ).also { location ->
            runCatching { location.validate() }.onFailure {
                throw IllegalArgumentException(RemoteStrings.text("remote_error_alist_endpoint"))
            }
        }
    }
}

/** Which inputs one remote protocol shows. */
internal enum class RemoteProtocol(
    val allowPrivateKey: Boolean,
    val endpoint: Boolean,
    val token: Boolean,
    val startDirectory: Boolean,
    val defaultPort: Int?,
) {
    FTP(allowPrivateKey = false, endpoint = false, token = false, startDirectory = false, defaultPort = 21),
    SFTP(allowPrivateKey = false, endpoint = false, token = false, startDirectory = false, defaultPort = 22),
    SSH(allowPrivateKey = true, endpoint = false, token = false, startDirectory = true, defaultPort = 22),
    ALIST(allowPrivateKey = false, endpoint = true, token = true, startDirectory = true, defaultPort = null),
}

internal class SimpleWizard(
    override val kind: String,
    override val provider: String,
    override val title: String,
    private val descriptionText: () -> String,
    val protocol: RemoteProtocol,
    private val from: ((String) -> Map<String, String?>?)? = null,
    private val build: (Map<String, String?>) -> Any,
) : LocationWizard {
    override val description: String get() = descriptionText()
    override val addressPrefix: String get() = "$kind://"

    override fun fromAddress(address: String): Map<String, String?>? = from?.invoke(address)

    /** The same fields written back as one address, so the shared field follows. */
    override fun toAddress(values: Map<String, String?>): String? {
        val host = values[if (protocol.endpoint) "endpoint" else "host"].orEmpty().trim()
        if (host.isBlank()) return null
        val username = values["username"].orEmpty()
        val port = values["port"]?.toIntOrNull()
        val path = values["basePath"].orEmpty().trim('/').replace("!", "!!")
        if (protocol.endpoint && (!host.startsWith("https://") || '/' in host.removePrefix("https://").trimEnd('/'))) {
            return host
        }
        val authority = buildString {
            if (username.isNotEmpty()) append(username).append('@')
            if (protocol.endpoint) append(host.removePrefix("https://").trimEnd('/'))
            else append(uriHost(host))
            if (!protocol.endpoint && port != null && port != protocol.defaultPort) append(':').append(port)
            if (path.isNotEmpty()) append('/').append(path)
        }
        return "${kind}://$authority"
    }

    @Composable
    override fun Form(values: MutableMap<String, String?>) = RemoteForm(protocol, values)

    override fun commit(values: Map<String, String?>): Result<Any> = runCatching { build(values) }

    /** Values for editing one row this wizard already produced. */
    fun valuesOf(location: Any): Map<String, String?>? = when (location) {
        is FtpServer -> mapOf(
            "name" to location.name,
            "host" to location.host,
            "port" to location.port.toString(),
            "username" to location.username,
            "identityId" to location.identityId,
        )
        is SftpServer -> mapOf(
            "name" to location.name,
            "host" to location.host,
            "port" to location.port.toString(),
            "username" to location.username,
            "identityId" to location.identityId,
        )
        is SshLocation -> mapOf(
            "name" to location.name,
            "host" to location.host,
            "port" to location.port.toString(),
            "username" to location.username,
            "identityId" to location.identityId,
            "basePath" to location.basePath,
        )
        is AlistLocation -> mapOf(
            "name" to location.name,
            "endpoint" to location.endpoint,
            "username" to location.username,
            "token" to location.token,
            "identityId" to location.identityId,
            "basePath" to location.basePath,
        )
        else -> null
    }
}


/**
 * Provider-owned edit form for the four remote schemes.
 *
 * The row is decoded, shown through the same [RemoteForm] the add wizard uses,
 * and saved back as a re-encoded payload: identity and secret material never
 * leave this addon.
 */
internal class RemoteEditor(
    private val wizard: SimpleWizard,
    private val store: io.furryr.file.addon.api.location.LocationStore,
    private val providerId: String,
    private val locationId: String,
    private val decode: (ByteArray) -> Any?,
    private val encode: (Any) -> ByteArray,
) : io.furryr.file.addon.api.location.LocationForm {

    override val title: String get() = wizard.title
    override val description: String get() = wizard.description

    @Composable
    override fun Form(values: MutableMap<String, String?>) {
        wizard.Form(values)
    }

    /** Seed the form from the stored row; null when the row cannot be read. */
    fun load(): Map<String, String?>? = runCatching {
        val stored = store.record(providerId, locationId) ?: return null
        val current = decode(stored.payload) ?: return null
        wizard.valuesOf(current)
    }.getOrNull()

    /** This editor as the shell-facing edit, or null when the row is gone. */
    fun asEdit(): io.furryr.file.addon.api.location.LocationEdit? =
        load()?.let { io.furryr.file.addon.api.location.LocationEdit(this, it) }

    suspend fun save(values: Map<String, String?>): Result<Unit> = runCatching {
        val stored = store.record(providerId, locationId) ?: error("No location")
        val current = decode(stored.payload) ?: error("Cannot decode location")
        val merged = wizard.valuesOf(current).orEmpty() + values
        val updated = when (val built = wizard.commit(merged).getOrThrow()) {
            is FtpServer -> built.copy(sortOrder = stored.sortOrder)
            is SftpServer -> built.copy(sortOrder = stored.sortOrder)
            is SshLocation -> built.copy(id = stored.id, sortOrder = stored.sortOrder)
            is AlistLocation -> built.copy(id = stored.id, sortOrder = stored.sortOrder)
            else -> error("Invalid location")
        }
        val title = wizard.valuesOf(updated)?.get("name") ?: error("No location name")
        store.save(stored.copy(title = title, payload = encode(updated))).getOrThrow()
        RemoteProviders.forget(locationId)
    }
}

internal fun uriHost(host: String) = if (':' in host) "[${host.removeSurrounding("[", "]")}]" else host
