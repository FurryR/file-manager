package io.furryr.file.addon.runtime

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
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
        val stagingDir = File(root, "staging")
        require(stagingDir.mkdirs() || stagingDir.isDirectory) { "Cannot create addon staging directory" }
        val staging = File.createTempFile("addon-", ".apk", stagingDir)
        try {
            FileInputStream(input).use { source ->
                FileOutputStream(staging).use { destination ->
                    source.copyTo(destination)
                    destination.fd.sync()
                }
            }
            validateZip(staging)
            val parsed = AddonDescriptorParser.parse(staging)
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
            } else {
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
    1,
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
                schema_version INTEGER NOT NULL,
                generation INTEGER,
                startup_state TEXT,
                error TEXT,
                PRIMARY KEY (id, sha256)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX addons_selected ON addons(id, selected)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun record(descriptor: AddonDescriptor) {
        writableDatabase.execSQL(
            """INSERT OR REPLACE INTO addons
                (id, sha256, version_code, apk_path, enabled, selected, schema_version, startup_state, error)
                VALUES (?, ?, ?, ?, COALESCE((SELECT enabled FROM addons WHERE id=? AND sha256=?), 1),
                COALESCE((SELECT selected FROM addons WHERE id=? AND sha256=?), 0), ?, 'imported', NULL)""",
            arrayOf(
                descriptor.id, descriptor.sha256, descriptor.versionCode, descriptor.apkPath.path,
                descriptor.id, descriptor.sha256, descriptor.id, descriptor.sha256,
                descriptor.metadata.dataSchemaVersion,
            ),
        )
    }

    fun setSelected(id: String, sha256: String) {
        writableDatabase.transaction {
            execSQL("UPDATE addons SET selected=0 WHERE id=?", arrayOf(id))
            execSQL("UPDATE addons SET selected=1 WHERE id=? AND sha256=?", arrayOf(id, sha256))
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        writableDatabase.execSQL("UPDATE addons SET enabled=? WHERE id=?", arrayOf<Any?>(if (enabled) 1 else 0, id))
    }

    fun selected(): List<AddonRow> = readableDatabase.rawQuery(
        "SELECT id, sha256, version_code, apk_path, enabled, schema_version FROM addons WHERE selected=1",
        null,
    ).use { cursor -> buildList {
        while (cursor.moveToNext()) add(AddonRow(
            cursor.getString(0), cursor.getString(1), cursor.getLong(2), File(cursor.getString(3)),
            cursor.getInt(4) != 0, cursor.getInt(5),
        ))
    } }

    fun remove(id: String) {
        writableDatabase.execSQL("DELETE FROM addons WHERE id=?", arrayOf(id))
    }

    fun markState(id: String, state: String, error: String? = null, generation: Long? = null) {
        writableDatabase.execSQL(
            "UPDATE addons SET startup_state=?, error=?, generation=? WHERE id=? AND selected=1",
            arrayOf<Any?>(state, error, generation, id),
        )
    }
}

data class AddonRow(
    val id: String,
    val sha256: String,
    val versionCode: Long,
    val apkPath: File,
    val enabled: Boolean,
    val schemaVersion: Int,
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
