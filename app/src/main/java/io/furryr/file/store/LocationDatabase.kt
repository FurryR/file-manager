package io.furryr.file.store

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.furryr.file.addon.api.location.LocationRecord
import io.furryr.file.addon.api.location.LocationStore
import java.io.File

/**
 * The one app-owned location table. Rows are opaque: [LocationRecord.payload]
 * belongs to the provider named in `provider`, and this store never decodes it.
 */
object LocationDatabase : LocationStore {
    private const val FILE = "addons-locations.db"
    private var helper: Helper? = null
    private var appContext: Context? = null

    @Synchronized
    fun init(context: Context) {
        appContext = context.applicationContext
        if (helper == null) helper = Helper(context.applicationContext)
    }

    private fun db(): SQLiteDatabase =
        requireNotNull(helper) { "LocationDatabase has not been initialized" }.writableDatabase

    private fun context(): Context =
        requireNotNull(appContext) { "LocationDatabase has not been initialized" }

    /** Rows carry an encrypted payload; the provider sees its plain bytes. */
    private fun payload(cursor: android.database.Cursor, index: Int): ByteArray =
        LocationCipher.decrypt(context(), cursor.getBlob(index))

    override fun records(provider: String): List<LocationRecord> =
        db().query(
            "locations", arrayOf("id", "provider", "title", "sort_order", "payload"),
            "provider=?", arrayOf(provider), null, null, "sort_order, id",
        ).use { cursor -> buildList {
            while (cursor.moveToNext()) add(
                LocationRecord(
                    id = cursor.getString(0),
                    provider = cursor.getString(1),
                    title = cursor.getString(2),
                    sortOrder = cursor.getInt(3),
                    payload = payload(cursor, 4),
                ),
            )
        } }

    override fun record(provider: String, id: String): LocationRecord? =
        db().query(
            "locations", arrayOf("id", "provider", "title", "sort_order", "payload"),
            "provider=? AND id=?", arrayOf(provider, id), null, null, null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            LocationRecord(
                id = cursor.getString(0),
                provider = cursor.getString(1),
                title = cursor.getString(2),
                sortOrder = cursor.getInt(3),
                payload = payload(cursor, 4),
            )
        }

    override fun allRecords(): List<LocationRecord> =
        db().query(
            "locations", arrayOf("id", "provider", "title", "sort_order", "payload"),
            null, null, null, null, "provider, sort_order, id",
        ).use { cursor -> buildList {
            while (cursor.moveToNext()) add(
                LocationRecord(
                    id = cursor.getString(0),
                    provider = cursor.getString(1),
                    title = cursor.getString(2),
                    sortOrder = cursor.getInt(3),
                    payload = payload(cursor, 4),
                ),
            )
        } }

    override fun save(record: LocationRecord): Result<Unit> = runCatching {
        val order = record.sortOrder.takeIf { it >= 0 } ?: nextOrder(record.provider)
        db().insertWithOnConflict(
            "locations", null,
            ContentValues().apply {
                put("id", record.id)
                put("provider", record.provider)
                put("title", record.title)
                put("sort_order", order)
                put("payload", LocationCipher.encrypt(context(), record.payload))
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        Unit
    }

    override fun delete(provider: String, id: String): Result<Unit> = runCatching {
        db().delete("locations", "provider=? AND id=?", arrayOf(provider, id))
        Unit
    }

    override fun reorder(provider: String, ids: List<String>): Result<Unit> = runCatching {
        db().beginTransaction()
        try {
            ids.forEachIndexed { index, id ->
                db().execSQL(
                    "UPDATE locations SET sort_order=? WHERE provider=? AND id=?",
                    arrayOf<Any?>(index, provider, id),
                )
            }
            db().setTransactionSuccessful()
        } finally {
            db().endTransaction()
        }
        Unit
    }

    private fun nextOrder(provider: String): Int =
        db().rawQuery(
            "SELECT COALESCE(MAX(sort_order), -1) + 1 FROM locations WHERE provider=?",
            arrayOf(provider),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    private class Helper(context: Context) : SQLiteOpenHelper(
        context,
        File(context.filesDir, "databases/$FILE").also { it.parentFile?.mkdirs() }.absolutePath,
        null,
        1,
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE locations (
                    id TEXT NOT NULL,
                    provider TEXT NOT NULL,
                    title TEXT NOT NULL,
                    sort_order INTEGER NOT NULL,
                    payload BLOB NOT NULL,
                    PRIMARY KEY (provider, id)
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX locations_provider ON locations(provider, sort_order)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }
}
