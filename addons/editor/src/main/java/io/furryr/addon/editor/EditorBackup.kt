package io.furryr.addon.editor

import android.content.Context
import io.furryr.file.addon.App
import io.furryr.file.addon.Backup
import io.furryr.file.addon.BackupBlock
import io.furryr.file.lsp.LspConfigStore
import org.json.JSONArray
import org.json.JSONObject

/** Editor-owned backup: the language-server preferences. */
internal object EditorBackup : Backup {
    private const val SCHEMA = 1

    override suspend fun export(app: App): BackupBlock {
        val prefs = JSONObject().put(LspConfigStore.PREFS, exportPrefs(app.context))
        return BackupBlock(app.addonId, SCHEMA, prefs.toString().toByteArray(Charsets.UTF_8))
    }

    override suspend fun validate(block: BackupBlock): Result<Unit> = runCatching {
        require(block.schemaVersion == SCHEMA) { "Unsupported editor backup schema" }
        JSONObject(String(block.payload, Charsets.UTF_8))
    }

    override suspend fun restore(app: App, block: BackupBlock): Result<Unit> = runCatching {
        require(block.schemaVersion == SCHEMA) { "Unsupported editor backup schema" }
        val root = JSONObject(String(block.payload, Charsets.UTF_8))
        val values = root.optJSONObject(LspConfigStore.PREFS) ?: return@runCatching
        val editor = app.context
            .getSharedPreferences(LspConfigStore.PREFS, Context.MODE_PRIVATE)
            .edit()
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

    private fun exportPrefs(context: Context): JSONObject = JSONObject().apply {
        for ((key, value) in context.getSharedPreferences(LspConfigStore.PREFS, Context.MODE_PRIVATE).all) {
            put(key, encode(value))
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
