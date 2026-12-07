package io.furryr.file.settings

import android.content.Context
import android.os.Build
import android.util.Base64
import android.webkit.CookieManager
import io.furryr.file.home.HomeEntryKind
import io.furryr.file.home.HomeStore
import io.furryr.file.store.LocationDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * App configuration backup. It flattens the preference files the shell owns
 * into one JSON document; importing merges the stored keys back.
 *
 * Locations whose records live in SQLite travel under `locations`, the cookie
 * jar under `cookies`, and every addon reads and writes its own slice under
 * `addons` through [AddonBackup].
 */
object SettingsBackup {
    private val PREF_FILES = listOf(
        "settings",
        "home",
    )

    suspend fun export(context: Context): String {
        val prefsJson = JSONObject()
        for (name in PREF_FILES) {
            val values = JSONObject()
            for ((key, value) in context.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                values.put(key, encode(value))
            }
            prefsJson.put(name, values)
        }
        return JSONObject()
            .put("version", versionCode(context))
            .put("prefs", prefsJson)
            .put("locations", exportLocations())
            .put("cookies", exportCookies())
            .put("addons", AddonBackup.export().optJSONArray("addons"))
            .toString(2)
    }

    suspend fun import(context: Context, text: String): Result<Unit> = runCatching {
        val root = JSONObject(text)
        // The document names the versionCode that exported it; anything from an
        // older release is merged with the same readers.
        require(root.getLong("version") in 1L..versionCode(context)) { "Unsupported configuration version" }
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
        // Addon blocks are applied after the shell readers, so an addon that
        // owns a migrated store sees the restored files/prefs first. A block for
        // an absent addon is dropped here only because it also stays in the
        // source document; re-exporting merges it back.
        root.optJSONArray("addons")?.let { blocks ->
            val addonRoot = JSONObject()
                .put("format", AddonBackup.FORMAT)
                .put("formatVersion", AddonBackup.FORMAT_VERSION)
                .put("addons", blocks)
            val result = AddonBackup.restore(addonRoot).getOrThrow()
            require(result.failures.isEmpty()) { result.failures.joinToString("; ") }
        }
        importCookies(root.optJSONArray("cookies"))
        HomeStore.reload()
    }

    @Suppress("DEPRECATION")
    private fun versionCode(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
    }

    // ── Browsing cookies ──────────────────────────────────────────────

    /**
     * Android exposes no API that lists every stored cookie, so the backup
     * covers the http(s) addresses the shell itself knows: recent visits,
     * bookmarks and pinned web locations.
     */
    private fun exportCookies(): JSONArray {
        val urls = linkedSetOf<String>()
        for (entry in HomeStore.recent() + HomeStore.bookmarks()) {
            if (entry.kind == HomeEntryKind.WEB) urls.add(entry.location)
        }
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

    // ── Locations stored outside preferences ─────────────────────────

    private fun exportLocations(): JSONObject = JSONObject()
        .put("records", JSONArray().apply {
            for (record in LocationDatabase.allRecords()) {
                put(JSONObject()
                    .put("id", record.id)
                    .put("provider", record.provider)
                    .put("title", record.title)
                    .put("sort_order", record.sortOrder)
                    .put("payload", Base64.encodeToString(record.payload, Base64.NO_WRAP)))
            }
        })

    private fun importLocations(locations: JSONObject) {
        locations.optJSONArray("records")?.let { rows ->
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val provider = row.optString("provider")
                val id = row.optString("id")
                if (provider.isBlank() || id.isBlank()) continue
                LocationDatabase.save(
                    io.furryr.file.addon.api.location.LocationRecord(
                        id = id,
                        provider = provider,
                        title = row.optString("title"),
                        sortOrder = row.optInt("sort_order", i),
                        payload = Base64.decode(row.getString("payload"), Base64.DEFAULT),
                    ),
                ).getOrThrow()
            }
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
