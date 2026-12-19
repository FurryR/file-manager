package io.furryr.addon.browser

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.furryr.file.addon.api.AddonDatabase

/**
 * The browser addon's own database: ad-block and user-script settings.
 *
 * Editable text stays where it is (script bodies under `filesDir/userscripts`,
 * filter-list bodies under `filesDir/adblock/lists`); only the records and
 * preferences move here from `SharedPreferences`.
 */
internal object BrowserDatabase {
    private const val ADDON_ID = "io.furryr.addon.browser"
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

    fun get(context: Context, key: String): String? = open(context).rawQuery(
        "SELECT value FROM settings WHERE id=?",
        arrayOf(key),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    fun put(context: Context, key: String, value: String) {
        open(context).execSQL(
            "INSERT OR REPLACE INTO settings (id, value) VALUES (?, ?)",
            arrayOf<Any?>(key, value),
        )
    }

    fun getBoolean(context: Context, key: String, fallback: Boolean): Boolean =
        when (get(context, key)) {
            "1" -> true
            "0" -> false
            else -> fallback
        }

    fun putBoolean(context: Context, key: String, value: Boolean) = put(context, key, if (value) "1" else "0")

    fun getLong(context: Context, key: String, fallback: Long): Long =
        get(context, key)?.toLongOrNull() ?: fallback

    fun putLong(context: Context, key: String, value: Long) = put(context, key, value.toString())

    /** All stored records, for addon backup export. */
    fun all(context: Context): Map<String, String> = open(context).rawQuery(
        "SELECT id, value FROM settings",
        null,
    ).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
        }
    }

    /** Merge restored records, for addon backup import. */
    fun restore(context: Context, values: Map<String, String>) {
        val db = open(context)
        db.beginTransaction()
        try {
            for ((key, value) in values) {
                db.execSQL(
                    "INSERT OR REPLACE INTO settings (id, value) VALUES (?, ?)",
                    arrayOf<Any?>(key, value),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun create(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS settings (id TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
    }
}
