package io.furryr.file.settings

import android.content.Context
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import io.furryr.file.adblock.AdBlockEngine
import io.furryr.file.adblock.AdBlockSettings
import io.furryr.file.home.HomeEntryKind
import io.furryr.file.home.HomeStore
import io.furryr.file.provider.model.FtpServer
import io.furryr.file.provider.model.SafLocation
import io.furryr.file.provider.model.SftpServer
import io.furryr.file.provider.remote.AlistLocation
import io.furryr.file.provider.remote.RemoteLocation
import io.furryr.file.provider.remote.RemoteSchemes
import io.furryr.file.provider.remote.SshLocation
import io.furryr.file.store.IdentityRepository
import io.furryr.file.store.LocationStores
import io.furryr.file.store.RemoteLocationStore
import io.furryr.file.store.WebLocationStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * App configuration backup. It flattens the preference files the settings
 * screens own into one JSON document; importing merges the stored keys back.
 *
 * Locations whose records live in SQLite or an encrypted file travel under
 * `locations`, and the agent's chat records (files, not preferences) under
 * `sessions` (one entry per `agent/sessions/<id>.json`).
 */
object SettingsBackup {
    private const val SESSIONS = "agent/sessions"

    /** Editable file trees the backup carries body-by-body. */
    private val DATA_DIRS = listOf("userscripts", "adblock/lists")

    private val PREF_FILES = listOf(
        "settings",
        "agent_settings",
        "lsp_settings",
        "search_settings",
        "adblock_settings",
        "local_locations",
        "web_locations",
        "home",
        "userscript_settings",
    )

    fun export(context: Context): String {
        // Ensure the default built-in lists and their toggles are persisted.
        AdBlockSettings.lists(context)
        val prefsJson = JSONObject()
        for (name in PREF_FILES) {
            val values = JSONObject()
            for ((key, value) in context.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                values.put(key, encode(value))
            }
            prefsJson.put(name, values)
        }
        val sessionsJson = JSONObject()
        for (file in File(context.filesDir, SESSIONS).listFiles().orEmpty()) {
            if (!file.isFile || !file.name.endsWith(".json")) continue
            val body = file.readText()
            sessionsJson.put(file.name, body)
        }
        return JSONObject()
            .put("version", versionCode(context))
            .put("prefs", prefsJson)
            .put("locations", exportLocations())
            .put("sessions", sessionsJson)
            .put("cookies", exportCookies())
            .put("files", exportFiles(context))
            .toString(2)
    }

    fun import(context: Context, text: String): Result<Unit> = runCatching {
        val root = JSONObject(text)
        // The document names the versionCode that exported it; anything from an
        // older release is merged with the same readers.
        require(root.getInt("version") in 1..versionCode(context)) { "Unsupported configuration version" }
        val prefsJson = root.getJSONObject("prefs")
        for (name in PREF_FILES) {
            val values = prefsJson.optJSONObject(name) ?: continue
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            for (key in values.keys()) {
                val entry = values.getJSONObject(key)
                when (entry.getString("type")) {
                    "boolean" -> editor.putBoolean(key, entry.getBoolean("value"))
                    "int" -> editor.putInt(key, entry.getInt("value"))
                    "long" -> editor.putLong(key, entry.getLong("value"))
                    "float" -> editor.putFloat(key, entry.getDouble("value").toFloat())
                    "string" -> editor.putString(key, entry.getString("value"))
                    "string_set" -> {
                        val array = entry.getJSONArray("value")
                        val set = buildSet {
                            for (index in 0 until array.length()) add(array.getString(index))
                        }
                        editor.putStringSet(key, set)
                    }
                }
            }
            editor.commit()
        }
        root.optJSONObject("locations")?.let(::importLocations)
        root.optJSONObject("sessions")?.let { sessionsJson ->
            val directory = File(context.filesDir, SESSIONS)
            directory.mkdirs()
            for (name in sessionsJson.keys()) {
                val safe = File(name).name
                if (!safe.endsWith(".json") || safe != name) continue
                val body = sessionsJson.optString(name)
                if (body.isBlank()) continue
                File(directory, safe).writeText(body)
            }
        }
        importCookies(root.optJSONArray("cookies"))
        val adBlockChanged = prefsJson.optJSONObject("adblock_settings") != null
        val filesChanged = importFiles(context, root.optJSONObject("files"))
        if (adBlockChanged || filesChanged) {
            AdBlockSettings.engineCache(context).delete()
            AdBlockEngine.resetAttempt()
            if (AdBlockSettings.isEnabled(context)) AdBlockEngine.rebuildNow(context)
        }
        HomeStore.reload()
    }

    private fun versionCode(context: Context): Int =
        io.furryr.file.store.migrations.AppDataMigrations.versionCode(context)

    // ── Browser history, bookmarks, cookies and editable data files ───

    /**
     * Android exposes no API that lists every stored cookie, so the backup
     * covers the http(s) addresses the app itself knows: recent visits,
     * bookmarks and pinned web locations.
     */
    private fun exportCookies(): JSONArray {
        val urls = linkedSetOf<String>()
        for (entry in HomeStore.recent() + HomeStore.bookmarks()) {
            if (entry.kind == HomeEntryKind.WEB) urls.add(entry.location)
        }
        for (location in WebLocationStore.all()) urls.add(location.url)
        val manager = CookieManager.getInstance()
        val rows = JSONArray()
        for (url in urls) {
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
            val value = manager.getCookie(url).orEmpty()
            if (value.isBlank()) continue
            rows.put(JSONObject().put("url", url).put("value", value))
        }
        return rows
    }

    private fun importCookies(rows: JSONArray?) {
        if (rows == null) return
        val manager = CookieManager.getInstance()
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val url = row.optString("url")
            if (url.isBlank()) continue
            for (part in row.optString("value").split(';')) {
                val cookie = part.trim()
                if (cookie.isNotEmpty()) manager.setCookie(url, cookie)
            }
        }
        manager.flush()
    }

    /** User-script bodies, extra files and filter-list bodies as Base64. */
    private fun exportFiles(context: Context): JSONObject {
        val filesJson = JSONObject()
        for (relative in DATA_DIRS) {
            val base = File(context.filesDir, relative)
            if (!base.isDirectory) continue
            for (file in base.walkTopDown()) {
                if (!file.isFile) continue
                val name = file.relativeTo(context.filesDir).path.replace(File.separatorChar, '/')
                val bytes = file.readBytes()
                filesJson.put(name, Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
        }
        return filesJson
    }

    /** Write the exported files back; returns true when any file was written. */
    private fun importFiles(context: Context, filesJson: JSONObject?): Boolean {
        if (filesJson == null) return false
        val base = context.filesDir.canonicalFile
        val allowed = DATA_DIRS.map { File(base, it).path + File.separator }
        var written = false
        for (name in filesJson.keys()) {
            val target = File(base, name).canonicalFile
            require(allowed.any { target.path.startsWith(it) }) { "Invalid backup file path: $name" }
            val bytes = Base64.decode(filesJson.getString(name), Base64.DEFAULT)
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
            written = true
        }
        return written
    }

    // ── Locations stored outside preferences ─────────────────────────

    private fun exportLocations(): JSONObject = JSONObject()
        .put("saf", JSONArray().apply {
            for (item in LocationStores.saf.getAll()) {
                put(
                    JSONObject()
                        .put("hex_id", item.hexId)
                        .put("name", item.name)
                        .put("tree_uri", item.treeUri)
                        .put("sort_order", item.sortOrder),
                )
            }
        })
        .put("ftp", JSONArray().apply {
            for (item in LocationStores.ftp.getAll()) put(serverJson(item))
        })
        .put("sftp", JSONArray().apply {
            for (item in LocationStores.sftp.getAll()) put(serverJson(item))
        })
        .put("remote", JSONArray().apply {
            for (item in RemoteLocationStore.all()) put(remoteJson(item))
        })
        .put("identities", JSONArray().apply {
            for (identity in IdentityRepository.identities()) put(JSONObject()
                .put("id", identity.id).put("name", identity.name)
                .put("password", identity.password)
                .put("private_key", identity.privateKey).put("passphrase", identity.passphrase))
        })
        .put("ssh_hosts", JSONArray().apply {
            for (host in RemoteLocationStore.trustedHosts()) put(JSONObject()
                .put("host", host.host).put("port", host.port).put("key", host.key))
        })

    private fun importLocations(locations: JSONObject) {
        // An older backup calls identities "ssh_keys"; accept both names.
        val identities = locations.optJSONArray("identities") ?: locations.optJSONArray("ssh_keys")
        identities?.let { rows ->
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                RemoteLocationStore.putIdentity(RemoteLocationStore.Identity(
                    id = row.getString("id"), name = row.getString("name"),
                    password = row.optString("password"),
                    privateKey = row.optString("private_key"), passphrase = row.optString("passphrase"),
                ))
            }
        }
        locations.optJSONArray("ssh_hosts")?.let { rows ->
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val host = RemoteLocationStore.TrustedHost(row.getString("host"), row.getInt("port"), row.getString("key"))
                val saved = RemoteLocationStore.trustedHosts().firstOrNull {
                    it.host.equals(host.host, true) && it.port == host.port
                }
                require(saved == null || saved.key == host.key) { "Conflicting SSH host keys for ${host.host}:${host.port}" }
                RemoteLocationStore.trustHost(host)
            }
        }
        locations.optJSONArray("saf")?.let { rows ->
            val restored = mutableListOf<SafLocation>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val treeUri = row.optString("tree_uri")
                val hexId = row.optString("hex_id")
                if (treeUri.isBlank() || hexId.isBlank()) continue
                restored.add(
                    SafLocation(
                        hexId = hexId,
                        name = row.optString("name").ifBlank { hexId },
                        treeUri = treeUri,
                        sortOrder = row.optInt("sort_order", index),
                    ),
                )
            }
            if (restored.isNotEmpty()) LocationStores.saf.restore(restored)
        }
        locations.optJSONArray("ftp")?.let { rows ->
            val restored = mutableListOf<FtpServer>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val host = row.optString("host")
                if (host.isBlank()) continue
                restored.add(
                    FtpServer(
                        host = host,
                        name = row.optString("name").ifBlank { host },
                        port = row.optInt("port", 21),
                        username = row.optString("username"),
                        password = row.optString("password"),
                        sortOrder = row.optInt("sort_order", index),
                        identityId = row.optString("identity_id"),
                    ),
                )
            }
            if (restored.isNotEmpty()) LocationStores.ftp.restore(restored)
        }
        locations.optJSONArray("sftp")?.let { rows ->
            val restored = mutableListOf<SftpServer>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val host = row.optString("host")
                if (host.isBlank()) continue
                restored.add(
                    SftpServer(
                        host = host,
                        name = row.optString("name").ifBlank { host },
                        port = row.optInt("port", 22),
                        username = row.optString("username"),
                        password = row.optString("password"),
                        sortOrder = row.optInt("sort_order", index),
                        identityId = row.optString("identity_id"),
                    ),
                )
            }
            if (restored.isNotEmpty()) LocationStores.sftp.restore(restored)
        }
        locations.optJSONArray("remote")?.let { rows ->
            val ids = mutableListOf<String>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                // Old records without a scheme are intentionally unsupported.
                if (!row.has("scheme")) {
                    Log.w("SettingsBackup", "Skipping legacy remote connection without a scheme")
                    continue
                }
                val location = remote(row, index)
                RemoteLocationStore.put(location)
                ids.add(location.id)
            }
            if (ids.isNotEmpty()) RemoteLocationStore.reorder(ids)
        }
    }

    private fun serverJson(item: FtpServer): JSONObject = JSONObject()
        .put("host", item.host)
        .put("name", item.name)
        .put("port", item.port)
        .put("username", item.username)
        .put("password", item.password)
        .put("identity_id", item.identityId)
        .put("sort_order", item.sortOrder)

    private fun serverJson(item: SftpServer): JSONObject = JSONObject()
        .put("host", item.host)
        .put("name", item.name)
        .put("port", item.port)
        .put("username", item.username)
        .put("password", item.password)
        .put("identity_id", item.identityId)
        .put("sort_order", item.sortOrder)

    private fun remoteJson(item: RemoteLocation): JSONObject = JSONObject().apply {
        put("id", item.id)
        put("name", item.name)
        put("scheme", item.scheme)
        put("base_path", item.basePath)
        put("sort_order", item.sortOrder)
        when (item) {
            is AlistLocation -> {
                put("endpoint", item.endpoint)
                put("username", item.username)
                put("token", item.token)
                put("directory_password", item.directoryPassword)
                put("identity_id", item.identityId)
            }
            is SshLocation -> {
                put("host", item.host)
                put("port", item.port)
                put("username", item.username)
                put("identity_id", item.identityId)
            }
        }
    }

    private fun remote(row: JSONObject, index: Int): RemoteLocation {
        val id = row.getString("id")
        val name = row.getString("name")
        val basePath = row.optString("base_path", "/")
        val sortOrder = row.optInt("sort_order", index)
        return when (row.getString("scheme")) {
            RemoteSchemes.ALIST -> AlistLocation(
                id = id, name = name, basePath = basePath, sortOrder = sortOrder,
                endpoint = row.optString("endpoint"), username = row.optString("username"),
                password = row.optString("password"), token = row.optString("token"),
                directoryPassword = row.optString("directory_password"),
                identityId = row.optString("identity_id"),
            )
            RemoteSchemes.SSH -> SshLocation(
                id = id, name = name, basePath = basePath, sortOrder = sortOrder,
                host = row.optString("host"), port = row.optInt("port", 22),
                username = row.optString("username"), password = row.optString("password"),
                privateKey = row.optString("private_key"), passphrase = row.optString("passphrase"),
                hostKey = row.optString("host_key"),
                identityId = row.optString("identity_id")
                    .ifBlank { row.optString("private_key_id") },
            )
            else -> error("Unknown remote scheme")
        }
    }

    private fun encode(value: Any?): JSONObject = when (value) {
        is Boolean -> JSONObject().put("type", "boolean").put("value", value)
        is Int -> JSONObject().put("type", "int").put("value", value)
        is Long -> JSONObject().put("type", "long").put("value", value)
        is Float -> JSONObject().put("type", "float").put("value", value.toDouble())
        is String -> JSONObject().put("type", "string").put("value", value)
        is Set<*> -> JSONObject()
            .put("type", "string_set")
            .put("value", JSONArray(value.map { it.toString() }))
        else -> JSONObject().put("type", "string").put("value", value.toString())
    }
}
