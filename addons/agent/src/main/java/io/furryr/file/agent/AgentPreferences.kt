package io.furryr.file.agent

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.furryr.file.addon.api.AddonDatabase

/**
 * The agent addon's own database: provider/MCP/session preferences.
 *
 * Chat transcript files stay under `filesDir/agent/sessions` so the editor can
 * open them; only the settings records move here from `SharedPreferences`.
 */
internal object AgentDatabase {
    private const val ADDON_ID = "io.furryr.file.agent"
    private const val VERSION = 1

    @Volatile
    private var helper: AddonDatabase? = null

    fun open(context: Context): SQLiteDatabase = synchronized(this) {
        (helper ?: AddonDatabase(
            context.applicationContext,
            ADDON_ID,
            VERSION,
            ::create,
            // Version 1 has no predecessor; a later schema change adds a branch here.
            upgrade = { _, _, _ -> },
        ).also { helper = it }).writableDatabase
    }

    /** Drop the handle so a deleted database file is reopened, not written unseen. */
    fun reset() = synchronized(this) {
        runCatching { helper?.close() }
        helper = null
    }

    private fun create(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS settings (id TEXT NOT NULL PRIMARY KEY, type TEXT NOT NULL, value TEXT NOT NULL)",
        )
    }
}

/**
 * SharedPreferences-shaped view over [AgentDatabase], so the agent's settings
 * code keeps its call shape while the bytes live in the addon database.
 *
 * `type` is one of `s` (string), `b`, `i`, `l`, `ss` (string set, `\n` joined).
 */
internal class AgentPreferences(private val context: Context) {
    fun getString(key: String, fallback: String?): String? =
        value(key)?.takeIf { it.first == "s" }?.second ?: fallback

    fun getBoolean(key: String, fallback: Boolean): Boolean =
        value(key)?.takeIf { it.first == "b" }?.second?.let { it == "1" } ?: fallback

    fun getInt(key: String, fallback: Int): Int =
        value(key)?.takeIf { it.first == "i" }?.second?.toIntOrNull() ?: fallback

    fun getLong(key: String, fallback: Long): Long =
        value(key)?.takeIf { it.first == "l" }?.second?.toLongOrNull() ?: fallback

    fun all(): Map<String, Any> = AgentDatabase.open(context).rawQuery(
        "SELECT id, type, value FROM settings",
        null,
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) {
                val key = cursor.getString(0)
                decode(cursor.getString(1), cursor.getString(2))?.let { put(key, it) }
            }
        }
    }

    fun edit(): Editor = Editor(this)

    internal fun value(key: String): Pair<String, String>? =
        AgentDatabase.open(context).rawQuery(
            "SELECT type, value FROM settings WHERE id=?",
            arrayOf(key),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) to cursor.getString(1) else null }

    internal fun put(key: String, type: String, value: String) {
        AgentDatabase.open(context).execSQL(
            "INSERT OR REPLACE INTO settings (id, type, value) VALUES (?, ?, ?)",
            arrayOf<Any?>(key, type, value),
        )
    }

    internal fun remove(key: String) {
        AgentDatabase.open(context).execSQL("DELETE FROM settings WHERE id=?", arrayOf(key))
    }

    private fun decode(type: String, value: String): Any? = when (type) {
        "s" -> value
        "b" -> value == "1"
        "i" -> value.toIntOrNull()
        "l" -> value.toLongOrNull()
        "f" -> value.toFloatOrNull()
        "ss" -> if (value.isEmpty()) emptySet<String>() else value.split('\n').toSet()
        else -> null
    }

    /** Writes apply immediately; the addon settings are small and read back at once. */
    class Editor(private val preferences: AgentPreferences) {
        fun putString(key: String, value: String): Editor {
            preferences.put(key, "s", value)
            return this
        }

        fun putBoolean(key: String, value: Boolean): Editor {
            preferences.put(key, "b", if (value) "1" else "0")
            return this
        }

        fun putInt(key: String, value: Int): Editor {
            preferences.put(key, "i", value.toString())
            return this
        }

        fun putLong(key: String, value: Long): Editor {
            preferences.put(key, "l", value.toString())
            return this
        }

        fun putStringSet(key: String, value: Set<String>): Editor {
            preferences.put(key, "ss", value.joinToString("\n"))
            return this
        }

        fun putFloat(key: String, value: Float): Editor {
            preferences.put(key, "f", value.toString())
            return this
        }

        fun remove(key: String): Editor {
            preferences.remove(key)
            return this
        }

        fun clear(): Editor {
            preferences.clearAll()
            return this
        }

        fun apply() = Unit

        fun commit(): Boolean = true
    }

    internal fun clearAll() {
        AgentDatabase.open(context).execSQL("DELETE FROM settings")
    }
}
