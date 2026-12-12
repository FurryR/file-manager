package io.furryr.file.lsp

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.furryr.file.addon.api.AddonDatabase

/**
 * The editor addon's own database: the language-server user configuration and
 * its change counter. It replaces `SharedPreferences("lsp_settings")`.
 */
internal object LspDatabase {
    private const val ADDON_ID = "io.furryr.addon.editor"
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
            "CREATE TABLE IF NOT EXISTS config (id TEXT NOT NULL PRIMARY KEY, json TEXT NOT NULL, generation INTEGER NOT NULL DEFAULT 0)",
        )
    }
}
