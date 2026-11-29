package io.furryr.file.store

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.furryr.file.provider.SafLocationSource
import io.furryr.file.provider.model.SafLocation
import io.furryr.file.store.migrations.AppDataMigrations

class SafDatabase(context: Context) : SafLocationSource {

    private class Helper(context: Context) : SQLiteOpenHelper(
        context.applicationContext,
        "saf_locations.db",
        null,
        AppDataMigrations.versionCode(context),
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS locations (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    hex_id TEXT NOT NULL UNIQUE,
                    name TEXT NOT NULL,
                    tree_uri TEXT NOT NULL UNIQUE,
                    sort_order INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Release versions carry unrelated changes, so every upgrade aligns
            // the columns this schema expects instead of keying off a number.
            val columns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(locations)", null).use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIndex >= 0) columns.add(cursor.getString(nameIndex))
                }
            }
            if ("sort_order" !in columns) db.execSQL("ALTER TABLE locations ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0")
        }
    }

    private val helper = Helper(context)
    private val writableDatabase: SQLiteDatabase get() = helper.writableDatabase
    private val readableDatabase: SQLiteDatabase get() = helper.readableDatabase

    private fun generateHexId(): String {
        val chars = "0123456789ABCDEF"
        while (true) {
            val id = (1..4).map { chars.random() }.joinToString("") + "-" +
                     (1..4).map { chars.random() }.joinToString("")
            if (!hexIdExists(id)) return id
        }
    }

    private fun hexIdExists(hexId: String): Boolean {
        val c = readableDatabase.rawQuery("SELECT 1 FROM locations WHERE hex_id=?", arrayOf(hexId))
        val exists = c.moveToFirst()
        c.close()
        return exists
    }

    fun insert(treeUri: String): String {
        val name = guessName(treeUri)
        val uniqueName = uniqueName(name)
        val hexId = generateHexId()
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO locations (hex_id, name, tree_uri, sort_order) VALUES (?, ?, ?, (SELECT COALESCE(MAX(sort_order),0)+1 FROM locations))",
            arrayOf(hexId, uniqueName, treeUri)
        )
        return hexId
    }

    fun delete(hexId: String) =
        writableDatabase.execSQL("DELETE FROM locations WHERE hex_id=?", arrayOf(hexId))

    fun rename(hexId: String, name: String) =
        writableDatabase.execSQL("UPDATE locations SET name=? WHERE hex_id=?", arrayOf(name, hexId))

    fun reorder(hexIds: List<String>) {
        writableDatabase.execSQL("UPDATE locations SET sort_order=-1")
        hexIds.forEachIndexed { i, id ->
            writableDatabase.execSQL("UPDATE locations SET sort_order=? WHERE hex_id=?", arrayOf(i, id))
        }
        writableDatabase.execSQL("DELETE FROM locations WHERE sort_order=-1")
    }

    fun getAll(): List<SafLocation> {
        val list = mutableListOf<SafLocation>()
        readableDatabase.rawQuery("SELECT hex_id, name, tree_uri, sort_order FROM locations ORDER BY sort_order", null).use { c ->
            while (c.moveToNext()) list.add(SafLocation(c.getString(0), c.getString(1), c.getString(2), c.getInt(3)))
        }
        return list
    }

    fun findByHexId(hexId: String): SafLocation? {
        readableDatabase.rawQuery("SELECT hex_id, name, tree_uri, sort_order FROM locations WHERE hex_id=?", arrayOf(hexId)).use { c ->
            if (c.moveToFirst()) return SafLocation(c.getString(0), c.getString(1), c.getString(2), c.getInt(3))
        }
        return null
    }

    override fun safLocations(): List<SafLocation> = getAll()

    override fun safLocation(hexId: String): SafLocation? = findByHexId(hexId)

    /** Merge backup rows with their original hex id, so `saf://hex` addresses survive. */
    fun restore(locations: List<SafLocation>) {
        for (location in locations) {
            writableDatabase.execSQL(
                "DELETE FROM locations WHERE tree_uri=? AND hex_id<>?",
                arrayOf(location.treeUri, location.hexId),
            )
            writableDatabase.execSQL(
                "INSERT OR REPLACE INTO locations (hex_id, name, tree_uri, sort_order) VALUES (?, ?, ?, ?)",
                arrayOf(location.hexId, location.name, location.treeUri, location.sortOrder),
            )
        }
    }

    private fun guessName(treeUri: String): String {
        val decoded = java.net.URLDecoder.decode(treeUri, "UTF-8")
        val lastSegment = decoded.substringAfterLast("primary:").substringAfterLast('%')
            .let { it.substringAfterLast('/') }.takeIf { it.isNotEmpty() }
        return lastSegment ?: "Location"
    }

    private fun uniqueName(base: String): String {
        val names = getAll().map { it.name }.toSet()
        if (base !in names) return base
        var i = 1
        while ("$base ($i)" in names) i++
        return "$base ($i)"
    }
}
