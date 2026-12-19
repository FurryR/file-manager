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

    /**
     * One typed address for this scheme: `scheme://user:pass@host:port/path`.
     * Providers parse their own URL so the shell keeps the single-address form.
     */
    private fun parseRemote(kind: String, address: String): Map<String, String?>? {
        val value = address.trim()
        if (!value.startsWith("$kind://", ignoreCase = true)) return null
        val parsed = runCatching { Path.parse(value) }.getOrNull() ?: return null
        val host = parsed.host.orEmpty()
        val userInfo = parsed.userInfo.orEmpty()
        val separator = userInfo.indexOf(':')
        val username = if (separator >= 0) userInfo.substring(0, separator) else userInfo
        val password = if (separator >= 0) userInfo.substring(separator + 1) else ""
        val path = "/" + parsed.segmentList.joinToString("/")
        return buildMap {
            put("name", host)
            put("host", host)
            parsed.port?.let { put("port", it.toString()) }
            put("username", username)
            if (password.isNotEmpty()) put("password", password)
            when (kind) {
                "ssh" -> put("basePath", path)
                "alist" -> {
                    put("endpoint", value)
                    put("basePath", path)
                }
            }
        }
    }

    fun ftpWizard() = SimpleWizard(
        kind = "ftp",
        provider = "ftp",
        title = "FTP",
        descriptionText = { RemoteStrings.text("remote_ftp_desc") },
        protocol = RemoteProtocol.FTP,
        from = { parseRemote("ftp", it) },
    ) { values ->
        val host = values["host"].orEmpty().trim()
        require(host.isNotBlank()) { RemoteStrings.text("remote_error_host") }
        FtpServer(
            host = host,
            name = values["name"].orEmpty().ifBlank { host },
            port = values["port"]?.toIntOrNull() ?: 21,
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
        val host = values["host"].orEmpty().trim()
        require(host.isNotBlank()) { RemoteStrings.text("remote_error_host") }
        val username = values["username"].orEmpty()
        require(username.isNotBlank()) { RemoteStrings.text("remote_error_username") }
        SftpServer(
            host = host,
            name = values["name"].orEmpty().ifBlank { host },
            port = values["port"]?.toIntOrNull() ?: 22,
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
        val host = values["host"].orEmpty().trim()
        val username = values["username"].orEmpty()
        val port = values["port"]?.toIntOrNull() ?: 22
        val basePath = values["basePath"].orEmpty().ifBlank { "/" }
        // The api's own invariant messages are developer text; the form owns
        // the wording the user sees, like the FTP and SFTP wizards above.
        require(
            host.isNotBlank() &&
                host.none { it.isWhitespace() || it == '/' || it == '\u0000' } &&
                username.isNotBlank() &&
                port in 1..65535,
        ) {
            RemoteStrings.text("remote_error_ssh_target")
        }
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

    override fun fromAddress(address: String): Map<String, String?>? = from?.invoke(address)

    /** The same fields written back as one address, so the shared field follows. */
    override fun toAddress(values: Map<String, String?>): String? {
        val host = values[if (protocol.endpoint) "endpoint" else "host"].orEmpty().trim()
        if (host.isBlank()) return null
        if (protocol.endpoint) return host
        val username = values["username"].orEmpty()
        val port = values["port"]?.toIntOrNull()
        val path = values["basePath"].orEmpty().trim('/')
        val authority = buildString {
            if (username.isNotEmpty()) append(username).append('@')
            append(host)
            if (port != null && port != protocol.defaultPort) append(':').append(port)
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
    private val rebuild: (Any, Map<String, String?>) -> Any?,
) : io.furryr.file.addon.api.location.LocationForm {
    private var initialValues: Map<String, String?> = emptyMap()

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
        wizard.valuesOf(current)?.also { initialValues = it }
    }.getOrNull()

    /** This editor as the shell-facing edit, or null when the row is gone. */
    fun asEdit(): io.furryr.file.addon.api.location.LocationEdit? =
        load()?.let { io.furryr.file.addon.api.location.LocationEdit(this, it) }

    suspend fun save(values: Map<String, String?>): Result<Unit> = runCatching {
        val stored = store.record(providerId, locationId) ?: error("No location")
        val current = decode(stored.payload) ?: error("Cannot decode location")
        val updated = rebuild(current, values) ?: error("Invalid values")
        store.save(stored.copy(payload = encode(updated))).getOrThrow()
        RemoteProviders.forget(locationId)
    }
}

/** Apply the edited fields to a decoded connection of one protocol. */
internal fun rebuildRemote(current: Any, values: Map<String, String?>): Any? {
    val name = values["name"].orEmpty()
    return when (current) {
        is FtpServer -> current.copy(
            name = name,
            host = values["host"].orEmpty().trim(),
            port = values["port"]?.toIntOrNull() ?: current.port,
            username = values["username"].orEmpty(),
            identityId = values["identityId"].orEmpty(),
        )
        is SftpServer -> current.copy(
            name = name,
            host = values["host"].orEmpty().trim(),
            port = values["port"]?.toIntOrNull() ?: current.port,
            username = values["username"].orEmpty(),
            identityId = values["identityId"].orEmpty(),
        )
        is SshLocation -> current.copy(
            name = name,
            host = values["host"].orEmpty().trim(),
            port = values["port"]?.toIntOrNull() ?: current.port,
            username = values["username"].orEmpty(),
            identityId = values["identityId"].orEmpty(),
            basePath = values["basePath"].orEmpty().ifBlank { current.basePath },
        ).also { it.validate() }
        is AlistLocation -> current.copy(
            name = name,
            endpoint = values["endpoint"].orEmpty().trim(),
            username = values["username"].orEmpty(),
            token = values["token"].orEmpty(),
            identityId = values["identityId"].orEmpty(),
            basePath = values["basePath"].orEmpty().ifBlank { current.basePath },
        ).also { it.validate() }
        else -> null
    }
}
