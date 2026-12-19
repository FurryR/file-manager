package io.furryr.addon.browser

import android.content.Context
import android.util.Base64
import io.furryr.file.addon.App
import io.furryr.file.addon.Backup
import io.furryr.file.addon.BackupBlock
import io.furryr.file.adblock.AdBlockEngine
import io.furryr.file.adblock.AdBlockSettings
import io.furryr.file.userscript.UserScriptEngine
import io.furryr.file.userscript.UserScriptStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Browser-owned backup: search engines, ad-block and userscript preferences plus
 * the editable list and script bodies they point at. Compiled caches are dropped
 * and rebuilt, never exported.
 */
internal object BrowserBackup : Backup {
    private const val SCHEMA = 1
    private val PREFS = listOf("search_settings")
    private val DATA_DIRS = listOf("userscripts", "adblock/lists")

    override suspend fun export(app: App): BackupBlock {
        val context = app.context
        // Persist built-in filter entries before their settings travel.
        AdBlockSettings.lists(context)
        val root = JSONObject()
            .put("prefs", exportPrefs(context))
            .put("database", JSONObject(BrowserDatabase.all(context)))
            .put("files", exportFiles(context))
        return BackupBlock(app.addonId, SCHEMA, root.toString().toByteArray(Charsets.UTF_8))
    }

    override suspend fun validate(block: BackupBlock): Result<Unit> = runCatching {
        require(block.schemaVersion == SCHEMA) { "Unsupported browser backup schema" }
        JSONObject(String(block.payload, Charsets.UTF_8))
    }

    override suspend fun restore(app: App, block: BackupBlock): Result<Unit> = runCatching {
        require(block.schemaVersion == SCHEMA) { "Unsupported browser backup schema" }
        val root = JSONObject(String(block.payload, Charsets.UTF_8))
        restorePrefs(app.context, root.optJSONObject("prefs"))
        root.optJSONObject("database")?.let { database ->
            val values = buildMap {
                for (key in database.keys()) put(key, database.optString(key))
            }
            BrowserDatabase.restore(app.context, values)
        }
        restoreFiles(app.context, root.optJSONObject("files"))
        AdBlockSettings.engineCache(app.context).delete()
        AdBlockEngine.clear()
        AdBlockEngine.resetAttempt()
        if (AdBlockSettings.isEnabled(app.context)) AdBlockEngine.rebuildNow(app.context)
        UserScriptEngine.refresh(app.context)
    }

    private fun exportPrefs(context: Context): JSONObject = JSONObject().apply {
        for (name in PREFS) {
            val values = JSONObject()
            for ((key, value) in context.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                values.put(key, encode(value))
            }
            put(name, values)
        }
    }

    private fun restorePrefs(context: Context, prefs: JSONObject?) {
        if (prefs == null) return
        for (name in PREFS) {
            val values = prefs.optJSONObject(name) ?: continue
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
    }

    private fun exportFiles(context: Context): JSONObject {
        val files = JSONObject()
        for (relative in DATA_DIRS) {
            val base = File(context.filesDir, relative)
            if (!base.isDirectory) continue
            for (file in base.walkTopDown()) {
                if (!file.isFile) continue
                val name = file.relativeTo(context.filesDir).path.replace(File.separatorChar, '/')
                files.put(name, Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
            }
        }
        return files
    }

    private fun restoreFiles(context: Context, files: JSONObject?) {
        if (files == null) return
        val base = context.filesDir.canonicalFile
        val allowed = DATA_DIRS.map { File(base, it).path + File.separator }
        for (name in files.keys()) {
            val target = File(base, name).canonicalFile
            require(allowed.any { target.path.startsWith(it) }) { "Invalid backup file path: $name" }
            target.parentFile?.mkdirs()
            target.writeBytes(Base64.decode(files.getString(name), Base64.DEFAULT))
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
