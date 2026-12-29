package io.furryr.addon.remote

import io.furryr.addon.remote.api.*

import io.furryr.file.core.model.FileEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap

/** AList v3 API: https://alistgo.com/guide/api/fs.html and /guide/api/auth.html. */
internal class AlistBackend(private val location: AlistLocation) {
    private val base = location.endpoint.trimEnd('/')
    private val authId = listOf(location.id, location.endpoint, location.username, location.password)
    fun list(path: String): List<FileEntry> {
        val entries = linkedMapOf<String, FileEntry>()
        var page = 1
        while (true) {
            interrupted()
            val data = listPage(path, page, 500)
            val content = data.optJSONArray("content") ?: JSONArray()
            var added = 0
            for (i in 0 until content.length()) {
                val entry = entry(content.getJSONObject(i))
                validName(entry.name)
                if (entries.put(entry.name, entry) == null) added++
            }
            val more = if (data.has("has_more")) data.getBoolean("has_more") else {
                content.length() > 0 && entries.size < data.optLong("total", Long.MAX_VALUE)
            }
            if ((content.length() == 0 && more) || (!more && entries.size < data.optLong("total", 0L))) {
                throw IOException("AList returned an incomplete directory listing")
            }
            if (!more) break
            if (added == 0) throw IOException("AList returned a repeated page; refresh the directory")
            page++
        }
        return entries.values.toList()
    }
    fun canWrite(path: String): Boolean = listPage(path, 1, 1).optBoolean("write", false)
    private fun listPage(path: String, page: Int, count: Int): JSONObject = api("/api/fs/list",
        JSONObject().put("path", path).put("password", directoryPassword(path))
            .put("page", page).put("per_page", count).put("refresh", page == 1),
        protectedDirectory = normalizeRemotePath(path)).getJSONObject("data")

    /**
     * The password entered for this exact directory, or for the nearest
     * protected ancestor. Nothing is read from the stored connection: a
     * directory password is a per-visit secret, so it lives only in
     * [AlistDirectoryPasswords] for the rest of the process.
     */
    private fun directoryPassword(path: String): String {
        var probe = normalizeRemotePath(path)
        while (true) {
            AlistDirectoryPasswords.get(location.id, probe)?.let { return it }
            if (probe == "/") return ""
            probe = parentPath(probe)
        }
    }

    fun stat(path: String): FileEntry? {
        if (path == "/") { listPage(path, 1, 1); return FileEntry("/", "/", true, 0) }
        // v3 storage drivers often use code 500 for not-found. Listing the
        // parent distinguishes absence from permission/network/driver errors.
        return list(parentPath(path)).firstOrNull { it.name == path.substringAfterLast('/') }
    }
    fun download(path: String, listedSize: Long, sink: (ByteArray, Int) -> Unit) {
        val parent = parentPath(path)
        val data = api("/api/fs/get", JSONObject().put("path", path).put("password", directoryPassword(parent)),
            protectedDirectory = parent).getJSONObject("data")
        require(!data.getBoolean("is_dir")) { "Cannot download a directory" }
        val size = data.optLong("size", listedSize)
        var url = URL(URL("$base/"), data.getString("raw_url").also { require(it.isNotBlank()) })
        var redirects = 0
        while (true) {
            require(url.protocol in setOf("https", "http") && url.userInfo == null) { "AList returned an unsupported download URL" }
            val connection = connection(url, "GET")
            try {
                val code = connection.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    if (++redirects > 10) throw IOException("Too many download redirects")
                    val next = URL(url, connection.getHeaderField("Location") ?: throw IOException("Missing download redirect"))
                    if (url.protocol == "https" && next.protocol != "https") throw IOException("Refusing an insecure download redirect")
                    url = next
                    continue
                }
                if (code != 200) throw IOException("AList download returned HTTP $code")
                val bytes = connection.inputStream.use { input ->
                    var total = 0L
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        interrupted()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        sink(buffer, read)
                        total += read
                    }
                    total
                }
                val expected = connection.getHeaderFieldLong("Content-Length", -1)
                if ((expected >= 0 && bytes != expected) || (size >= 0 && bytes != size)) {
                    throw IOException("AList download was incomplete")
                }
                return
            } finally { connection.disconnect() }
        }
    }
    fun upload(path: String, source: InputStream, length: Long) {
        put(mutablePath(path), source, length, overwrite = true)
    }
    fun createFile(path: String) {
        if (stat(path) != null) throw IOException("An entry with this name already exists")
        put(mutablePath(path), null, 0, overwrite = false)
    }
    fun createDirectory(path: String) {
        if (stat(path) != null) throw IOException("An entry with this name already exists")
        api("/api/fs/mkdir", JSONObject().put("path", mutablePath(path)))
    }
    fun delete(path: String) {
        mutablePath(path)
        api("/api/fs/remove", JSONObject().put("dir", parentPath(path)).put("names", JSONArray().put(path.substringAfterLast('/'))))
    }
    fun rename(path: String, newName: String) {
        mutablePath(path); validName(newName)
        if (stat(parentPath(path).trimEnd('/') + "/" + newName) != null) throw IOException("The destination already exists")
        api("/api/fs/rename", JSONObject().put("path", path).put("name", newName))
    }
    private fun put(path: String, source: InputStream?, length: Long, overwrite: Boolean) {
        val connection = authenticated("/api/fs/put", "PUT")
        try {
            // AList decodes a URL path. Form-style '+' would turn spaces into literal plus signs.
            val encoded = URLEncoder.encode(path, "UTF-8").replace("+", "%20").replace("%2F", "/")
            connection.setRequestProperty("File-Path", encoded)
            connection.setRequestProperty("As-Task", "false")
            connection.setRequestProperty("Overwrite", overwrite.toString())
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(length)
            connection.outputStream.use { output ->
                if (source != null && copy(source, output) != length) throw IOException("Incomplete AList upload")
            }
            // Mutations are authorized by the login token, not a directory
            // password, so they carry no `protectedDirectory`.
            val response = response(connection)
            // As-Task=false is synchronous in AList's FsStream/PutDirectly.
            // Never mistake an unexpected queued task for a completed save.
            if (response.optJSONObject("data")?.optJSONObject("task") != null) {
                throw IOException("AList queued the upload instead of confirming it; check the server task before retrying")
            }
        } finally { connection.disconnect() }
    }
    private fun api(
        path: String,
        body: JSONObject,
        protectedDirectory: String? = null,
    ): JSONObject {
        val readOnly = path == "/api/fs/list" || path == "/api/fs/get"
        val cached = tokens[authId]
        try {
            return post(path, body, protectedDirectory)
        } catch (error: Unauthorized) {
            if (!readOnly || cached == null || location.token.isNotBlank()) throw error
            return post(path, body, protectedDirectory)
        }
    }

    private fun post(path: String, body: JSONObject, protectedDirectory: String?): JSONObject {
        val connection = authenticated(path, "POST")
        try {
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            return response(connection, protectedDirectory)
        } finally { connection.disconnect() }
    }
    private fun authenticated(path: String, method: String): HttpURLConnection {
        val token = token()
        return connection(URL(base + path), method).apply {
            setRequestProperty("Client-Id", "file-manager-${location.id}")
            if (token.isNotEmpty()) setRequestProperty("Authorization", token)
        }
    }
    private fun token(): String {
        if (location.token.isNotBlank()) return location.token
        if (location.username.isBlank()) return ""
        synchronized(tokens) {
            tokens[authId]?.takeIf { it.second > System.currentTimeMillis() }?.let { return it.first }
            val connection = connection(URL(base + "/api/auth/login"), "POST")
            try {
                val body = JSONObject().put("username", location.username).put("password", location.password).toString().toByteArray(Charsets.UTF_8)
                connection.setRequestProperty("Client-Id", "file-manager-${location.id}")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
                val token = response(connection).getJSONObject("data").getString("token")
                tokens[authId] = token to (System.currentTimeMillis() + 24 * 60 * 60 * 1000L)
                return token
            } finally { connection.disconnect() }
        }
    }
    private fun response(connection: HttpURLConnection, protectedDirectory: String? = null): JSONObject {
        val status = connection.responseCode
        if (status !in 200..299) {
            // A directory password failure is a 403, not a login failure: do not
            // evict the auth token or the next request would re-login needlessly.
            if (protectedDirectory != null && status == 403) {
                throw AlistDirectoryPasswordRequired(location.id, protectedDirectory)
            }
            if (status == 401) unauthorized()
            throw IOException("AList returned HTTP $status")
        }
        val json = connection.inputStream.use { JSONObject(readJson(it)) }
        val code = json.getInt("code")
        if (code != 200) {
            if (code == 401) unauthorized()
            var message = json.optString("message").take(512).filter { !it.isISOControl() }
            listOf(location.password, location.token).filter { it.isNotEmpty() }
                .forEach { message = message.replace(it, "[redacted]") }
            if (protectedDirectory != null &&
                (code == 403 || message.contains("password", ignoreCase = true))
            ) {
                throw AlistDirectoryPasswordRequired(location.id, protectedDirectory)
            }
            throw IOException("AList $code: $message")
        }
        return json
    }
    private fun entry(value: JSONObject) = FileEntry(
        name = value.getString("name"),
        path = value.getString("name"),
        isDirectory = value.getBoolean("is_dir"),
        modifiedAt = value.optString("modified").takeIf { it.isNotEmpty() }?.let {
            try { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
            catch (error: java.time.format.DateTimeParseException) { android.util.Log.d("AList", "Unrecognized remote timestamp", error); 0L }
        } ?: 0,
        size = value.optLong("size", -1),
    )
    private fun connection(url: URL, method: String) = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = method; connectTimeout = 30_000; readTimeout = 60_000
        instanceFollowRedirects = false
        setRequestProperty("Accept-Encoding", "identity")
    }
    private fun readJson(input: InputStream): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            interrupted(); val n = input.read(buffer); if (n < 0) break
            if (output.size() + n > 16 * 1024 * 1024) throw IOException("AList metadata response is too large")
            output.write(buffer, 0, n)
        }
        return output.toString("UTF-8")
    }
    private fun copy(input: InputStream, output: java.io.OutputStream): Long {
        val buffer = ByteArray(256 * 1024); var total = 0L
        while (true) { interrupted(); val n = input.read(buffer); if (n < 0) break; output.write(buffer, 0, n); total += n }
        return total
    }
    private class Unauthorized : IOException("AList authentication failed (401)")

    private fun unauthorized(): Nothing {
        tokens.remove(authId)
        throw Unauthorized()
    }

    companion object {
        private val tokens = ConcurrentHashMap<List<String>, Pair<String, Long>>()

        fun forget(id: String) {
            synchronized(tokens) { tokens.keys.filter { it.first() == id }.forEach(tokens::remove) }
        }
    }
}
