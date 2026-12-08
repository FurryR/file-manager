package io.furryr.addon.saf

import io.furryr.file.addon.api.location.*
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.core.*
import io.furryr.file.addon.api.ProviderUnavailableException
import io.furryr.file.addon.api.location.LocationStore
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import io.furryr.file.core.source.SeekableCacheFileSource
import io.furryr.file.core.source.StreamFileSource
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import kotlin.random.Random

/**
 * FileProvider for SAF document tree locations.
 * Maps `saf://<hexId>/<path>` URIs — `<hexId>` has the form `FFFF-FFFF`.
 * `saf:///` lists all registered locations under their hex IDs.
 */
class SAFProvider(
    private val appContext: Context,
    private val store: LocationStore,
    private val text: (String) -> String,
) : FileProvider, LocationSupport, LocationAdding, io.furryr.file.addon.api.location.LocationEditing {
    private data class SafLocation(
        val hexId: String,
        val name: String,
        val treeUri: String,
        val sortOrder: Int,
    )

    override val schemes: Set<String> get() = setOf("saf")
    override val label: String get() = text("saf_provider_label")
    override val locationIcon: PageIcon = PageIcon.Vector(FolderIcons.Folder)
    override val writable: Boolean get() = true
    override val features: Set<ProviderFeature> get() = setOf(
        ProviderFeature.LIST, ProviderFeature.STAT,
        ProviderFeature.CREATE_FILE, ProviderFeature.CREATE_DIR, ProviderFeature.DELETE,
        ProviderFeature.OPEN,
        ProviderFeature.RENAME, ProviderFeature.STREAM_COPY,
    )

    private fun safLocations(): List<SafLocation> =
        store.records("saf").mapNotNull { decodeSaf(it.payload) }

    private fun safLocation(hex: String): SafLocation? =
        safLocations().firstOrNull { it.hexId == hex }

    private fun decodeSaf(payload: ByteArray): SafLocation? = runCatching {
        val value = org.json.JSONObject(String(payload, Charsets.UTF_8))
        SafLocation(
            hexId = value.getString("hexId"),
            name = value.optString("name"),
            treeUri = value.getString("treeUri"),
            sortOrder = value.optInt("sortOrder"),
        )
    }.getOrNull()

    private fun encodeSaf(location: SafLocation): ByteArray = org.json.JSONObject().apply {
        put("hexId", location.hexId)
        put("name", location.name)
        put("treeUri", location.treeUri)
        put("sortOrder", location.sortOrder)
    }.toString().toByteArray()

    private fun generateHexId(): String {
        while (true) {
            val id = "%04X-%04X".format(
                Locale.ROOT, Random.nextInt(0x10000), Random.nextInt(0x10000),
            )
            if (store.record("saf", id) == null) return id
        }
    }

    @Composable
    override fun AddActions(enabled: Boolean, onResult: (Result<Unit>) -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var saving by remember { mutableStateOf(false) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && uri != null) {
                saving = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            context.contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                            )
                            val treeUri = uri.toString()
                            val location = safLocations().firstOrNull { it.treeUri == treeUri } ?: SafLocation(
                                hexId = generateHexId(),
                                name = DocumentFile.fromTreeUri(context, uri)?.name
                                    ?: DocumentsContract.getTreeDocumentId(uri),
                                treeUri = treeUri,
                                sortOrder = 0,
                            )
                            store.save(
                                LocationRecord(
                                    id = location.hexId,
                                    provider = "saf",
                                    title = location.name,
                                    sortOrder = -1,
                                    payload = encodeSaf(location),
                                ),
                            ).getOrThrow()
                        }
                    }
                    saving = false
                    onResult(result)
                }
            }
        }
        TextButton(
            onClick = {
                // Do not route this grant request back into our own tree picker.
                picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).setPackage("com.android.documentsui"))
            },
            enabled = enabled && !saving,
        ) {
            Text(text("saf_use_system_location"))
        }
    }
    override fun encodeLocation(location: Any): ByteArray? =
        (location as? SafLocation)?.let(::encodeSaf)
    override fun decodeLocation(payload: ByteArray): Any? = decodeSaf(payload)
    override fun locationId(location: Any): String? = (location as? SafLocation)?.hexId

    override fun presentTitle(location: Any): String? = (location as? SafLocation)?.name

    override val locationSection: String get() = "local"

    override fun entries(context: Context): List<io.furryr.file.core.LocationEntry> =
        safLocations().map { location ->
            io.furryr.file.core.LocationEntry(
                id = location.hexId,
                title = location.name.ifBlank { location.hexId },
                subtitle = Path.of("saf", host = location.hexId).toString(),
                root = "saf://${location.hexId}",
                provider = this,
                local = true,
                actions = object : io.furryr.file.core.LocationActions {
                    override suspend fun rename(name: String): Result<Unit> = runCatching {
                        val stored = store.record("saf", location.hexId) ?: error("No location")
                        store.save(
                            stored.copy(title = name, payload = encodeSaf(location.copy(name = name))),
                        ).getOrThrow()
                    }

                    override suspend fun delete(): Result<Unit> = store.delete("saf", location.hexId)
                },
            )
        }


    // ── LocationEditing ──────────────────────────────────────────────
    override suspend fun editForm(locationId: String): io.furryr.file.addon.api.location.LocationEdit? {
        val stored = store.record("saf", locationId) ?: return null
        val location = decodeSaf(stored.payload) ?: return null
        return io.furryr.file.addon.api.location.LocationEdit(
            form = object : io.furryr.file.addon.api.location.LocationForm {
                override val title: String get() = text("saf_location_title")
                override val description: String get() = text("saf_location_desc")

                @Composable
                override fun Form(values: MutableMap<String, String?>) {
                    Spacer(Modifier.height(8.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = values["name"].orEmpty(),
                        onValueChange = { values["name"] = it },
                        label = { Text(text("saf_location_name")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            values = mapOf("name" to location.name, "treeUri" to location.treeUri),
        )
    }

    override suspend fun saveEdit(locationId: String, values: Map<String, String?>): Result<Unit> =
        runCatching {
            val stored = store.record("saf", locationId) ?: error("No location")
            val location = decodeSaf(stored.payload) ?: error("Cannot decode location")
            val updated = location.copy(name = values["name"].orEmpty())
            store.save(stored.copy(title = updated.name, payload = encodeSaf(updated))).getOrThrow()
        }

            override fun isAvailable(): Boolean = true
            override suspend fun connect(): Result<Unit> = Result.success(Unit)
            override suspend fun disconnect() {}

            override suspend fun list(path: String): Result<List<FileEntry>> = runCatching {
                // saf:/// root → list all locations by their hex ID
                if (path == "/") {
                    return@runCatching safLocations().map { loc ->
                        FileEntry(
                            name = loc.hexId,
                            path = Path.of("saf", host = loc.hexId).toString(),
                            isDirectory = true,
                            modifiedAt = 0,
                            size = 0,
                            mode = 0x41ED.toInt(), // drwxrwxr-x
                        )
                    }
                }
                val (loc, relPath) = resolveLocation(path)
                val treeUri = Uri.parse(loc.treeUri)

                // 用 DocumentsContract 查询目录下所有子项，一次 IPC
                val parentDocUri = resolveDocUri(treeUri, relPath)
                ?: throw FileNotFoundException("Not found: saf://${loc.hexId}/$relPath")
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                    treeUri,
                    DocumentsContract.getDocumentId(parentDocUri)
                )

                val entries = mutableListOf<FileEntry>()
                val parentSegments = relPath.split('/').filter { it.isNotEmpty() }
                queryOrThrow(
                    treeUri,
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                        DocumentsContract.Document.COLUMN_SIZE,
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    ),
                ).use { cursor ->
                    val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val modIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    val sizeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameIdx) ?: "unknown"
                        val mime = cursor.getString(mimeIdx) ?: ""
                        val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                        entries.add(
                            FileEntry(
                                name = name,
                                path = Path.of(
                                    "saf",
                                    host = loc.hexId,
                                    segments = parentSegments + name,
                                ).toString(),
                                isDirectory = isDir,
                                modifiedAt = cursor.getLong(modIdx),
                                      size = if (isDir) 0L else cursor.getLong(sizeIdx),
                            )
                        )
                    }
                }
                entries
            }

            override suspend fun stat(path: String): Result<ProviderStat> = runCatching {
                if (path == "/") return@runCatching ProviderStat(exists = true, isDirectory = true)
                    val (loc, relPath) = resolveLocation(path)
                    val treeUri = Uri.parse(loc.treeUri)
                    // A tree root is a directory by definition. Asking a provider
                    // that has not started for its MIME type is what used to turn
                    // the location into a file and surface "not a folder".
                    if (relPath.isEmpty()) {
                        return@runCatching ProviderStat(exists = true, isDirectory = true)
                    }
                    val docUri = resolveDocUri(treeUri, relPath)
                    if (docUri == null) {
                        ProviderStat(exists = false, isDirectory = false)
                    } else {
                        val mime = queryMimeType(treeUri, docUri)
                            ?: throw ProviderUnavailableException(endpoint(treeUri))
                        ProviderStat(
                            exists = true,
                            isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                            mime = mime.takeUnless { it == DocumentsContract.Document.MIME_TYPE_DIR },
                        )
                    }
            }

            override suspend fun createFile(path: String): Result<Unit> = runCatching {
                val (loc, relPath) = resolveLocation(path)
                val name = relPath.substringAfterLast('/')
                val parentPath = relPath.substringBeforeLast('/', "")
                val treeUri = Uri.parse(loc.treeUri)
                val parentDoc = resolveDoc(treeUri, parentPath)
                ?: throw FileNotFoundException("Parent not found: $path")
                parentDoc.createFile("*/*", name) ?: throw IllegalStateException("Failed to create file")
            }

            override suspend fun createDirectory(path: String): Result<Unit> = runCatching {
                val (loc, relPath) = resolveLocation(path)
                val name = relPath.substringAfterLast('/')
                val parentPath = relPath.substringBeforeLast('/', "")
                val treeUri = Uri.parse(loc.treeUri)
                val parentDoc = resolveDoc(treeUri, parentPath)
                ?: throw FileNotFoundException("Parent not found: $path")
                parentDoc.createDirectory(name) ?: throw IllegalStateException("Failed to create dir")
            }

            override suspend fun delete(path: String): Result<Unit> = runCatching {
                if (path == "/") throw IllegalArgumentException("Cannot delete saf:/// root")
                    val (loc, relPath) = resolveLocation(path)
                    if (relPath.isEmpty()) throw IllegalArgumentException("Cannot delete a SAF location root")
                    val treeUri = Uri.parse(loc.treeUri)
                    val docUri = resolveDocUri(treeUri, relPath)
                    ?: throw FileNotFoundException("Not found: $path")
                    if (!DocumentsContract.deleteDocument(appContext.contentResolver, docUri))
                        throw IllegalStateException("Failed to delete")
            }

            override suspend fun rename(path: String, newName: String): Result<Unit> = runCatching {
                val (loc, relPath) = resolveLocation(path)
                if (relPath.isEmpty()) throw IllegalArgumentException("Cannot rename a SAF location root")
                val treeUri = Uri.parse(loc.treeUri)
                val docUri = resolveDocUri(treeUri, relPath)
                ?: throw FileNotFoundException("Not found: $path")
                val newUri = DocumentsContract.renameDocument(appContext.contentResolver, docUri, newName)
                if (newUri == null) throw IllegalStateException("Failed to rename")
            }

            override suspend fun open(path: String, mode: OpenMode): Result<FileSource> = runCatching {
                val (loc, relPath) = resolveLocation(path)
                val treeUri = Uri.parse(loc.treeUri)
                val docUri = resolveDocUri(treeUri, relPath)
                    ?: throw FileNotFoundException("Not found: $path")
                if (mode == OpenMode.READ) {
                    val stream = appContext.contentResolver.openInputStream(docUri)
                        ?: throw FileNotFoundException("Cannot open: $path")
                    val size = querySize(treeUri, docUri)
                    return@runCatching StreamFileSource(inputStream = stream, size = size, absolutePath = null)
                }
                val staged = File.createTempFile("saf-", ".stage", appContext.cacheDir)
                try {
                    SeekableCacheFileSource(
                        staged,
                        mode,
                        Path.of(
                            "saf",
                            host = loc.hexId,
                            segments = relPath.split('/').filter { it.isNotEmpty() },
                        ).toString(),
                        commit = { input, _ ->
                            // "wt" truncates first; a plain "w" may append in
                            // providers that ignore ContentResolver's mode.
                            val output = appContext.contentResolver.openOutputStream(docUri, "wt")
                                ?: throw IllegalStateException("Cannot open for writing: $path")
                            output.use { sink -> input.copyTo(sink) }
                        },
                        preload = if (mode == OpenMode.READ_WRITE) { cache ->
                            val input = appContext.contentResolver.openInputStream(docUri)
                                ?: throw FileNotFoundException("Cannot open: $path")
                            input.use { source ->
                                var offset = 0L
                                val buffer = ByteArray(256 * 1024)
                                while (true) {
                                    val read = source.read(buffer)
                                    if (read < 0) break
                                    if (read == 0) continue
                                    cache.writeAt(offset, buffer.copyOf(read))
                                    offset += read
                                }
                            }
                        } else null,
                    )
                } catch (failure: Throwable) {
                    staged.delete()
                    throw failure
                }
            }

            override fun copy(from: String, to: String, isCopy: Boolean): Flow<CopyProgress> = flow {
                val (fromLoc, fromRelPath) = resolveLocation(from)
                val (toLoc, toRelPath) = resolveLocation(to)
                val srcTreeUri = Uri.parse(fromLoc.treeUri)
                val srcUri = resolveDocUri(srcTreeUri, fromRelPath)
                    ?: throw FileNotFoundException("Not found: $from")
                val dstTreeUri = Uri.parse(toLoc.treeUri)
                val dstParentRelPath = toRelPath.substringBeforeLast('/', "")
                val dstName = toRelPath.substringAfterLast('/')
                val srcSize = querySize(srcTreeUri, srcUri)

                if (fromLoc.hexId == toLoc.hexId) {
                    val dstParentDocId = resolveDocId(dstTreeUri, dstParentRelPath)
                    val dstParentDocUri = DocumentsContract.buildDocumentUriUsingTree(dstTreeUri, dstParentDocId)
                    val newUri = DocumentsContract.copyDocument(
                        appContext.contentResolver, srcUri, dstParentDocUri
                    )
                    if (newUri == null) throw IllegalStateException("Failed to copy")
                    emit(CopyProgress(srcSize, srcSize, from, true, isCopy))
                } else {
                    val dstParentDoc = resolveDoc(dstTreeUri, dstParentRelPath)
                        ?: throw FileNotFoundException("Destination parent not found: $to")
                    val dstDoc = dstParentDoc.createFile("*/*", dstName)
                        ?: throw IllegalStateException("Failed to create destination")
                    copyWithProgress(srcUri, dstDoc.uri, srcSize, from, isCopy)
                        .collect { emit(it) }
                }
            }.flowOn(Dispatchers.IO)

            override fun copy(src: FileSource, destPath: String, isCopy: Boolean): Flow<CopyProgress> = flow {
                val (loc, relPath) = resolveLocation(destPath)
                val treeUri = Uri.parse(loc.treeUri)
                val parentRelPath = relPath.substringBeforeLast('/', "")
                val name = relPath.substringAfterLast('/')
                val parentDoc = resolveDoc(treeUri, parentRelPath)
                    ?: throw FileNotFoundException("Destination parent not found: $destPath")
                parentDoc.findFile(name)?.delete()
                val dstDoc = parentDoc.createFile("*/*", name)
                    ?: throw IllegalStateException("Failed to create destination")
                val output = appContext.contentResolver.openOutputStream(dstDoc.uri)
                    ?: throw IllegalStateException("Cannot open output stream")
                output.use { outputStream ->
                    val buf = ByteArray(256 * 1024)
                    var offset = 0L
                    var copied = 0L
                    while (true) {
                        val data = src.readChunk(offset, buf.size)
                        if (data.isEmpty()) break
                        outputStream.write(data)
                        offset += data.size
                        copied += data.size
                        emit(CopyProgress(src.size, copied, destPath, false, isCopy))
                    }
                    emit(CopyProgress(src.size, copied, destPath, true, isCopy))
                }
            }.flowOn(Dispatchers.IO)

            // ── Internal ───────────────────────────────────────────────────

            private fun resolveDocId(treeUri: Uri, relPath: String): String {
                if (relPath.isEmpty()) return DocumentsContract.getTreeDocumentId(treeUri)
                val segments = relPath.split('/').filter { it.isNotEmpty() }
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                return segments.fold(rootDocId) { acc, seg -> "$acc/$seg" }
            }

            private fun copyWithProgress(
                srcUri: Uri, dstUri: Uri, totalSize: Long, name: String, isCopy: Boolean,
            ): Flow<CopyProgress> = flow {
                val input = appContext.contentResolver.openInputStream(srcUri)
                    ?: throw FileNotFoundException("Cannot open source")
                val output = appContext.contentResolver.openOutputStream(dstUri)
                    ?: throw IllegalStateException("Cannot open output stream")
                input.use { inputStream ->
                    output.use { outputStream ->
                        val buf = ByteArray(256 * 1024)
                        var copied = 0L
                        while (true) {
                            val bytesRead = inputStream.read(buf)
                            if (bytesRead <= 0) break
                            outputStream.write(buf, 0, bytesRead)
                            copied += bytesRead
                            emit(CopyProgress(totalSize, copied, name, copied >= totalSize, isCopy))
                        }
                        if (totalSize == 0L) {
                            emit(CopyProgress(0, 0, name, true, isCopy))
                        }
                    }
                }
            }.flowOn(Dispatchers.IO)

            private data class ResolvedLoc(val loc: SafLocation, val relPath: String)

                private fun resolveLocation(innerPath: String): ResolvedLoc {
                    if (innerPath == "/") throw IllegalArgumentException("the saf:// root has no location")
                        val trimmed = innerPath.trimStart('/')
                        val slashIdx = trimmed.indexOf('/')
                        val hexId = if (slashIdx >= 0) trimmed.substring(0, slashIdx) else trimmed
                        val relPath = if (slashIdx >= 0) trimmed.substring(slashIdx + 1) else ""
                        val loc = safLocation(hexId)
                        ?: throw IllegalStateException("SAF location $hexId not found")
                        return ResolvedLoc(loc, relPath)
                }

                /**
                 * 通过 documentId 拼接直接定位文档 Uri，避免逐层 findFile() 的多次 IPC。
                 * 原理：SAF tree 下，子文档的 documentId = parentDocumentId + "/" + 子名称。
                 */
                private fun resolveDocUri(treeUri: Uri, relPath: String): Uri? {
                    if (relPath.isEmpty()) {
                        // 根目录直接用 treeUri 构建 documentUri
                        return DocumentsContract.buildDocumentUriUsingTree(
                            treeUri,
                            DocumentsContract.getTreeDocumentId(treeUri)
                        )
                    }
                    // 获取根 documentId，逐段拼接
                    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                    // 注意：某些 provider 使用不同的 id 格式，这里保守地回退到逐层查询
                    // 先尝试直接拼接
                    val segments = relPath.split('/').filter { it.isNotEmpty() }
                    // 多数 SAF provider 支持这种拼接
                    val docId = segments.fold(rootDocId) { acc, seg -> "$acc/$seg" }
                    val candidate = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    // 验证是否存在（一次快速 query）
                    return if (queryExists(treeUri, candidate)) candidate else null
                }

                /**
                 * 用于写操作的 DocumentFile 获取（仍需 DocumentFile 对象以调用 createFile/delete 等）。
                 * 但 delete/rename 已改用 DocumentsContract，create 仍需要 DocumentFile。
                 */
                private fun resolveDoc(treeUri: Uri, relPath: String): DocumentFile? {
                    var doc = DocumentFile.fromTreeUri(appContext, treeUri) ?: return null
                    for (segment in relPath.split('/').filter { it.isNotEmpty() }) {
                        doc = doc.findFile(segment) ?: return null
                    }
                    return doc
                }

                private fun endpoint(treeUri: Uri): String =
                    treeUri.authority ?: treeUri.toString()

                /**
                 * ContentResolver answers an unreachable provider with a null
                 * cursor. That is the only "service not started" signal the
                 * platform exposes, so it becomes the typed failure the renderer
                 * can present.
                 */
                private fun queryOrThrow(
                    treeUri: Uri,
                    uri: Uri,
                    projection: Array<String>,
                ): Cursor {
                    // FIXME: a provider that returns null for a racing deletion
                    // is misreported as an unavailable service. If that shows up,
                    // re-check the tree grant before widening this heuristic.
                    return appContext.contentResolver.query(uri, projection, null, null, null)
                        ?: throw ProviderUnavailableException(endpoint(treeUri))
                }

                private fun queryExists(treeUri: Uri, uri: Uri): Boolean {
                    queryOrThrow(
                        treeUri,
                        uri,
                        arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                    ).use { cursor ->
                        return cursor.moveToFirst()
                    }
                }

                private fun queryMimeType(treeUri: Uri, uri: Uri): String? {
                    queryOrThrow(
                        treeUri,
                        uri,
                        arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE),
                    ).use { cursor ->
                        if (cursor.moveToFirst()) {
                            return cursor.getString(0)
                        }
                    }
                    return null
                }

                private fun querySize(treeUri: Uri, uri: Uri): Long {
                    queryOrThrow(
                        treeUri,
                        uri,
                        arrayOf(DocumentsContract.Document.COLUMN_SIZE),
                    ).use { cursor ->
                        if (cursor.moveToFirst()) {
                            return cursor.getLong(0)
                        }
                    }
                    return 0L
                }
}
