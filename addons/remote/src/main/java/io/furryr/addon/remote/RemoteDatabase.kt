package io.furryr.addon.remote

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.furryr.file.addon.api.AddonDatabase

/**
 * The remote addon's own database: the AES/GCM envelope with its identities and
 * trusted SSH host keys.
 *
 * It replaces `noBackupFilesDir/remote-secrets.enc`; the envelope bytes are
 * unchanged, so the Keystore key and every stored secret keep working.
 */
internal object RemoteDatabase {
    private const val ADDON_ID = "io.furryr.addon.remote"
    private const val VERSION = 1
    private const val ROW = "remote"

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

    fun envelope(context: Context): ByteArray? = open(context).rawQuery(
        "SELECT envelope FROM secrets WHERE id=?",
        arrayOf(ROW),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else null }

    fun writeEnvelope(context: Context, bytes: ByteArray) {
        open(context).execSQL(
            "INSERT OR REPLACE INTO secrets (id, envelope) VALUES (?, ?)",
            arrayOf<Any?>(ROW, bytes),
        )
    }

    private fun create(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS secrets (id TEXT NOT NULL PRIMARY KEY, envelope BLOB NOT NULL)",
        )
    }
}
