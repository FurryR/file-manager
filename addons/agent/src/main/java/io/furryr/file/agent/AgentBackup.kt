package io.furryr.file.agent

import android.content.Context
import io.furryr.file.addon.App
import io.furryr.file.addon.Backup
import io.furryr.file.addon.BackupBlock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Agent-owned backup: conversation files and provider/MCP preferences. */
internal object AgentBackup : Backup {
    private const val SCHEMA = 2
    private const val SESSIONS = "agent/sessions"

    override suspend fun export(app: App): BackupBlock {
        val sessions = JSONObject()
        for (file in directory(app).listFiles().orEmpty()) {
            if (!file.isFile || !file.name.endsWith(".json")) continue
            sessions.put(file.name, file.readText())
        }
        val root = JSONObject()
            .put("sessions", sessions)
            .put("prefs", exportPrefs(app.context))
        return BackupBlock(app.addonId, SCHEMA, root.toString().toByteArray(Charsets.UTF_8))
    }

    override suspend fun validate(block: BackupBlock): Result<Unit> = runCatching {
        require(block.schemaVersion == SCHEMA) { "Unsupported agent backup schema" }
        JSONObject(String(block.payload, Charsets.UTF_8))
    }

    override suspend fun restore(app: App, block: BackupBlock): Result<Unit> = runCatching {
        require(block.schemaVersion == SCHEMA) { "Unsupported agent backup schema" }
        val root = JSONObject(String(block.payload, Charsets.UTF_8))
        restorePrefs(app.context, root.optJSONObject("prefs"))
        val sessions = root.optJSONObject("sessions") ?: JSONObject()
        val directory = directory(app).apply { mkdirs() }
        for (name in sessions.keys()) {
            val safe = File(name).name
            if (!safe.endsWith(".json") || safe != name) continue
            val body = sessions.optString(name)
            if (body.isBlank()) continue
            File(directory, safe).writeText(body)
        }
    }

    private fun directory(app: App): File = File(app.context.filesDir, SESSIONS)

    private fun exportPrefs(context: Context): JSONObject = JSONObject().apply {
        for ((key, value) in context.getSharedPreferences(AgentSettings.PREFS, Context.MODE_PRIVATE).all) {
            put(key, encode(value))
        }
    }

    private fun restorePrefs(context: Context, prefs: JSONObject?) {
        if (prefs == null) return
        val editor = context.getSharedPreferences(AgentSettings.PREFS, Context.MODE_PRIVATE).edit()
        for (key in prefs.keys()) {
            val entry = prefs.getJSONObject(key)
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
