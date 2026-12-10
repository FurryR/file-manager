package io.furryr.file.addon.api

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/**
 * One SQLite database per addon at `filesDir/databases/addons/<id>.db`.
 *
 * The addon owns the schema; the host only removes the file when the user
 * deletes that addon's data, so an addon never shares a table with another.
 */
class AddonDatabase(
    context: Context,
    addonId: String,
    version: Int,
    private val create: (SQLiteDatabase) -> Unit,
    private val upgrade: (SQLiteDatabase, oldVersion: Int, newVersion: Int) -> Unit,
) : SQLiteOpenHelper(
    context,
    File(context.filesDir, "databases/addons/$addonId.db").also { it.parentFile?.mkdirs() }.absolutePath,
    null,
    version,
) {
    override fun onCreate(db: SQLiteDatabase) = create(db)

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        upgrade(db, oldVersion, newVersion)
}
