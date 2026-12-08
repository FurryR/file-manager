package io.furryr.file.addon.runtime

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

/**
 * One installed package per addon id, at `filesDir/addons/<id>.apk`.
 *
 * Builtin addons have no package file at all: they are resolved from the host
 * APK's assets in [AddonPackages]. Nothing the runtime derives from a package is
 * stored beside it, so a cache clear only costs a re-extraction, never an addon.
 */
class AddonPackageStore(private val context: Context) {
    private val root = File(context.filesDir, "addons")

    init {
        require(root.mkdirs() || root.isDirectory) { "Cannot create addon root ${root.path}" }
    }

    fun packageFile(id: String): File = File(root, "$id.apk")

    fun remove(id: String) {
        packageFile(id).delete()
        File(root, id).deleteRecursively()
    }

    /**
     * Drops every installed package that is no longer in the catalog. A
     * directory under this root is a legacy extracted-dex tree (dex now lives
     * in the cache), so it is removed as well.
     */
    fun prune(installed: Set<String>) {
        root.listFiles()?.forEach { entry ->
            when {
                entry.isFile && entry.extension == "apk" && entry.nameWithoutExtension !in installed -> entry.delete()
                entry.isDirectory -> entry.deleteRecursively()
            }
        }
    }

    /**
     * Copies one APK into the addon's single package slot.
     *
     * The stream is written once: the temporary file used to learn the addon id
     * is renamed over the slot, never copied a second time.
     */
    fun importApk(open: () -> InputStream): AddonDescriptor {
        require(root.isDirectory)
        val staging = File.createTempFile(".import-", ".tmp", root)
        try {
            open().use { source ->
                FileOutputStream(staging).use { destination ->
                    source.copyTo(destination)
                    destination.fd.sync()
                }
            }
            validateZip(staging)
            val parsed = AddonDescriptorParser.parse(staging)
            val destination = packageFile(parsed.id)
            require(staging.setReadOnly()) { "Cannot make addon package read-only" }
            try {
                Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            // The slot is replaced in place; a payload extracted from the old
            // bytes is stale, so its cache home goes with it. A directory here
            // is a legacy extracted-dex tree from an earlier build.
            AddonArtifacts.root(context, parsed.id).deleteRecursively()
            File(root, parsed.id).deleteRecursively()
            return parsed.copy(apkPath = destination, packageRef = destination.absolutePath)
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    private fun validateZip(file: File) {
        val names = HashSet<String>()
        ZipFile(file).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                val name = entry.name
                require(!name.startsWith('/') && !name.startsWith('\\')) {
                    "Addon ZIP contains an absolute path"
                }
                require(name.split('/').none { it == ".." }) {
                    "Addon ZIP contains an escaping path: $name"
                }
                require(names.add(name)) { "Addon ZIP contains duplicate entry: $name" }
            }
        }
    }
}

class AddonCatalogDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    File(context.filesDir, "databases/addons.db").also { it.parentFile?.mkdirs() }.absolutePath,
    null,
    8,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE addons (
                id TEXT NOT NULL PRIMARY KEY,
                version_code INTEGER NOT NULL,
                package_ref TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                verified_size INTEGER NOT NULL DEFAULT 0,
                verified_mtime INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == 7) {
            // v8 moved the dex completion stamp into the addon's cache
            // (`.meta.json`). Keep installed rows; only the column goes.
            db.execSQL("""
                CREATE TABLE addons_v8 (
                    id TEXT NOT NULL PRIMARY KEY,
                    version_code INTEGER NOT NULL,
                    package_ref TEXT NOT NULL,
                    enabled INTEGER NOT NULL DEFAULT 1,
                    verified_size INTEGER NOT NULL DEFAULT 0,
                    verified_mtime INTEGER NOT NULL DEFAULT 0
                )
            """.trimIndent())
            db.execSQL("""
                INSERT INTO addons_v8 (id, version_code, package_ref, enabled, verified_size, verified_mtime)
                SELECT id, version_code, package_ref, enabled, verified_size, verified_mtime FROM addons
            """.trimIndent())
            db.execSQL("DROP TABLE addons")
            db.execSQL("ALTER TABLE addons_v8 RENAME TO addons")
            return
        }
        // Older versions stored a package path, which a builtin addon no longer
        // has; the catalog is rebuilt from the host assets and the package slots.
        db.execSQL("DROP TABLE IF EXISTS addons")
        onCreate(db)
    }

    /** The catalog is process-wide: the parser verifies packages outside the runtime. */
    companion object {
        @Volatile
        private var shared: AddonCatalogDatabase? = null

        fun shared(context: Context): AddonCatalogDatabase = shared ?: synchronized(this) {
            shared ?: AddonCatalogDatabase(context.applicationContext).also { shared = it }
        }
    }

    /**
     * True when [apk] is the exact file a full signature pass already accepted.
     * The record lives in this table, so verifying an imported package costs no
     * extra file and survives a cache clear.
     */
    fun isVerified(id: String, apk: File): Boolean = readableDatabase.rawQuery(
        "SELECT verified_size, verified_mtime FROM addons WHERE id=?",
        arrayOf(id),
    ).use { cursor ->
        cursor.moveToFirst() && cursor.getLong(0) == apk.length() && cursor.getLong(1) == apk.lastModified()
    }

    fun markVerified(id: String, apk: File) {
        writableDatabase.execSQL(
            "UPDATE addons SET verified_size=?, verified_mtime=? WHERE id=?",
            arrayOf<Any?>(apk.length(), apk.lastModified(), id),
        )
    }

    /** One installed package per id; installing a new build replaces the row. */
    fun record(descriptor: AddonDescriptor, enabled: Boolean) {
        writableDatabase.execSQL(
            """INSERT OR REPLACE INTO addons (id, version_code, package_ref, enabled)
                VALUES (?, ?, ?, COALESCE((SELECT enabled FROM addons WHERE id=?), ?))""",
            arrayOf<Any?>(
                descriptor.id, descriptor.versionCode, descriptor.packageRef,
                descriptor.id, if (enabled) 1 else 0,
            ),
        )
    }

    /** Registers a builtin package without touching its enabled state. */
    fun ensure(id: String, packageRef: String) {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO addons (id, version_code, package_ref, enabled) VALUES (?, 0, ?, 1)",
            arrayOf<Any?>(id, packageRef),
        )
    }

    fun setEnabled(change: AddonEnablementChange) {
        writableDatabase.transaction {
            require(selected() == change.catalog) { "Addon catalog changed; review the operation again" }
            change.changedIds.forEach { id ->
                execSQL("UPDATE addons SET enabled=? WHERE id=?", arrayOf<Any?>(if (change.enabled) 1 else 0, id))
            }
            change.removedId?.let { execSQL("DELETE FROM addons WHERE id=?", arrayOf(it)) }
        }
    }

    /** Roll back a publication failure without losing installed packages. */
    fun restore(rows: List<AddonRow>) {
        writableDatabase.transaction {
            rows.forEach { row ->
                execSQL("UPDATE addons SET enabled=? WHERE id=?",
                    arrayOf<Any?>(if (row.enabled) 1 else 0, row.id))
            }
        }
    }

    fun selected(): List<AddonRow> = readableDatabase.rawQuery(
        "SELECT id, version_code, package_ref, enabled FROM addons",
        null,
    ).use { cursor -> buildList {
        while (cursor.moveToNext()) add(AddonRow(
            cursor.getString(0), cursor.getLong(1), cursor.getString(2),
            cursor.getInt(3) != 0,
        ))
    } }

    fun remove(id: String) {
        writableDatabase.execSQL("DELETE FROM addons WHERE id=?", arrayOf(id))
    }
}

data class AddonRow(
    val id: String,
    val versionCode: Long,
    /** `builtin:<id>` for a host package, or the path of the imported APK. */
    val packageRef: String,
    val enabled: Boolean,
)

/** A preview is valid only for the exact catalog from which it was calculated. */
class AddonEnablementChange internal constructor(
    val enabled: Boolean,
    val changedIds: Set<String>,
    val restartRequired: Set<String>,
    val activeReload: Boolean,
    val removedId: String?,
    /** Additions that can extend the live generation without stopping anything. */
    val hotAddIds: Set<String>,
    /** Removals that can leave the live generation without stopping anything else. */
    val hotRemoveIds: Set<String>,
    internal val catalog: List<AddonRow>,
    internal val target: List<AddonRow>,
    internal val baseGeneration: Long?,
)

private fun SQLiteDatabase.transaction(block: SQLiteDatabase.() -> Unit) {
    beginTransaction()
    try {
        block()
        setTransactionSuccessful()
    } finally {
        endTransaction()
    }
}
