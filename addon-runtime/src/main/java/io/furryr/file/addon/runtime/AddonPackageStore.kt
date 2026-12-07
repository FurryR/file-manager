package io.furryr.file.addon.runtime

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

class AddonPackageStore(context: Context) {
    private val root = File(context.filesDir, "addons")
    private val packages = File(root, "packages")

    init {
        require(root.mkdirs() || root.isDirectory) { "Cannot create addon root ${root.path}" }
        require(packages.mkdirs() || packages.isDirectory) { "Cannot create addon package directory" }
    }

    fun packageFile(id: String, sha256: String): File = File(File(packages, id), "$sha256/addon.apk")

    fun remove(id: String) {
        File(packages, id).deleteRecursively()
    }

    /** Copies and validates one APK before publishing it under its immutable digest. */
    fun importApk(input: File): AddonDescriptor {
        require(input.isFile) { "Addon source is not a file: ${input.path}" }
        return importPackage({ FileInputStream(input) }, "", null)
    }

    /** Host-generated asset digests identify builtins already published in immutable storage. */
    fun importBuiltin(id: String, sha256: String, open: () -> InputStream): AddonDescriptor? {
        if (packageFile(id, sha256).isFile) return null
        return importPackage(open, sha256, id)
    }

    private fun importPackage(open: () -> InputStream, sha256: String, expectedId: String?): AddonDescriptor {
        val stagingDir = File(root, "staging")
        require(stagingDir.mkdirs() || stagingDir.isDirectory) { "Cannot create addon staging directory" }
        val staging = File.createTempFile("addon-", ".apk", stagingDir)
        try {
            open().use { source ->
                FileOutputStream(staging).use { destination ->
                    source.copyTo(destination)
                    destination.fd.sync()
                }
            }
            validateZip(staging)
            val parsed = AddonDescriptorParser.parse(staging, sha256)
            require(expectedId == null || parsed.id == expectedId) { "Builtin addon ID does not match $expectedId" }
            val destination = packageFile(parsed.id, parsed.sha256)
            if (!destination.exists()) {
                require(destination.parentFile!!.mkdirs() || destination.parentFile!!.isDirectory) {
                    "Cannot create immutable addon directory"
                }
                require(staging.setReadOnly()) { "Cannot make addon staging file read-only" }
                try {
                    Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(staging.toPath(), destination.toPath())
                }
            } else if (expectedId == null) {
                AddonSignatureVerifier.verify(destination, parsed.sha256)
            }
            return parsed.copy(apkPath = destination)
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
    3,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE addons (
                id TEXT NOT NULL,
                sha256 TEXT NOT NULL,
                version_code INTEGER NOT NULL,
                apk_path TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                selected INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (id, sha256)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX addons_selected ON addons(id, selected)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("ALTER TABLE addons RENAME TO addons_previous")
        db.execSQL("DROP INDEX addons_selected")
        onCreate(db)
        db.execSQL("""
            INSERT INTO addons
                (id, sha256, version_code, apk_path, enabled, selected)
            SELECT id, sha256, version_code, apk_path, enabled, selected
            FROM addons_previous
        """.trimIndent())
        db.execSQL("DROP TABLE addons_previous")
    }

    fun record(descriptor: AddonDescriptor, enabled: Boolean) {
        writableDatabase.transaction {
            execSQL(
                """INSERT OR IGNORE INTO addons
                    (id, sha256, version_code, apk_path, enabled, selected)
                    VALUES (?, ?, ?, ?, COALESCE((SELECT enabled FROM addons WHERE id=? AND selected=1), ?), 0)""",
                arrayOf(
                    descriptor.id, descriptor.sha256, descriptor.versionCode, descriptor.apkPath.path,
                    descriptor.id, if (enabled) 1 else 0,
                ),
            )
            execSQL(
                "UPDATE addons SET apk_path=?, version_code=? WHERE id=? AND sha256=?",
                arrayOf(descriptor.apkPath.path, descriptor.versionCode,
                    descriptor.id, descriptor.sha256),
            )
        }
    }

    fun setSelected(id: String, sha256: String) {
        writableDatabase.transaction {
            // A version switch keeps the user's enablement, even for an APK seen before.
            execSQL(
                """UPDATE addons SET enabled=COALESCE(
                    (SELECT enabled FROM addons WHERE id=? AND selected=1), enabled)
                    WHERE id=? AND sha256=?""",
                arrayOf(id, id, sha256),
            )
            execSQL("UPDATE addons SET selected=0 WHERE id=?", arrayOf(id))
            execSQL("UPDATE addons SET selected=1 WHERE id=? AND sha256=?", arrayOf(id, sha256))
        }
    }

    fun setEnabled(change: AddonEnablementChange) {
        writableDatabase.transaction {
            require(selected() == change.catalog) { "Addon catalog changed; review the operation again" }
            change.selection?.let { row ->
                execSQL("UPDATE addons SET selected=0 WHERE id=?", arrayOf(row.id))
                execSQL("UPDATE addons SET selected=1 WHERE id=? AND sha256=?", arrayOf(row.id, row.sha256))
            }
            change.changedIds.forEach { id ->
                execSQL("UPDATE addons SET enabled=? WHERE id=?", arrayOf<Any?>(if (change.enabled) 1 else 0, id))
            }
            change.removedId?.let {
                execSQL("UPDATE addons SET selected=0, enabled=0 WHERE id=?", arrayOf(it))
            }
        }
    }

    /** Roll back a publication failure without losing installed package versions. */
    fun restore(rows: List<AddonRow>) {
        writableDatabase.transaction {
            execSQL("UPDATE addons SET selected=0")
            rows.forEach { row ->
                execSQL("UPDATE addons SET selected=1, enabled=? WHERE id=? AND sha256=?",
                    arrayOf<Any?>(if (row.enabled) 1 else 0, row.id, row.sha256))
            }
        }
    }

    fun collectRemoved(): List<String> {
        val removed = "id NOT IN (SELECT id FROM addons WHERE selected=1)"
        val ids = readableDatabase.rawQuery("SELECT DISTINCT id FROM addons WHERE $removed", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        if (ids.isEmpty()) return ids
        return writableDatabase.transactionResult {
            ids.filter { id -> delete("addons", "id=? AND $removed", arrayOf(id)) > 0 }
        }
    }

    fun selected(): List<AddonRow> = readableDatabase.rawQuery(
        "SELECT id, sha256, version_code, apk_path, enabled FROM addons WHERE selected=1",
        null,
    ).use { cursor -> buildList {
        while (cursor.moveToNext()) add(AddonRow(
            cursor.getString(0), cursor.getString(1), cursor.getLong(2), File(cursor.getString(3)),
            cursor.getInt(4) != 0,
        ))
    } }

    fun remove(id: String) {
        writableDatabase.execSQL("DELETE FROM addons WHERE id=?", arrayOf(id))
    }
}

data class AddonRow(
    val id: String,
    val sha256: String,
    val versionCode: Long,
    val apkPath: File,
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
    internal val selection: AddonRow?,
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

private fun <T> SQLiteDatabase.transactionResult(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally {
        endTransaction()
    }
}
