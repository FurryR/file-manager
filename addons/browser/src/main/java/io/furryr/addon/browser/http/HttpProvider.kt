package io.furryr.addon.browser.http

import io.furryr.addon.browser.R
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon
import io.furryr.file.core.ContentTypes
import io.furryr.file.core.FileProvider
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.addon.api.location.LocationSupport
import io.furryr.file.addon.api.location.LocationWizard
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.furryr.file.core.Path
import io.furryr.file.core.ProviderFeature
import io.furryr.file.core.VFile
import io.furryr.file.core.VNode
import io.furryr.file.core.model.CopyProgress
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.model.ProviderStat
import io.furryr.file.core.source.FileSource
import io.furryr.file.core.source.OpenMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/**
 * `http://` and `https://` as ordinary provider addresses.
 *
 * A URL is a single read-only file, so the whole pipeline above this module
 * never learns that "web" is special: [Vfs][io.furryr.file.core.Vfs] routes the
 * address here, this provider mints an [HttpFile] node, and the shared
 * opener/renderer table decides what to do with it — an archive link opens as a
 * folder, a page link opens in the browser renderer, everything else goes to
 * an "open with" chooser.
 *
 * Nothing here is listable, writable or copyable: the provider answers with
 * `Failure` and the directory/capability paths already treat that as an
 * error instead of inventing an empty directory.
 */
internal class HttpProvider(
    private val webSchemes: Set<String>,
    private val store: LocationStore,
    private val text: (String) -> String,
    private val cacheDir: java.io.File,
) : FileProvider, LocationSupport, io.furryr.file.addon.api.location.LocationEditing {
    override val schemes: Set<String> get() = webSchemes

    override val label: String get() = text("web_provider_label")

    override val writable: Boolean get() = false

    override val features: Set<ProviderFeature>
        get() = setOf(ProviderFeature.STAT, ProviderFeature.OPEN)

    private fun webLocations(): List<io.furryr.file.provider.model.WebLocation> =
        store.records("web").mapNotNull { record ->
            runCatching {
                val value = org.json.JSONObject(String(record.payload, Charsets.UTF_8))
                io.furryr.file.provider.model.WebLocation(
                    id = value.getString("id"), name = value.optString("name"),
                    url = value.getString("url"), sortOrder = value.optInt("sortOrder"),
                )
            }.getOrNull()
        }

    override fun locationWizard(): LocationWizard = object : LocationWizard {
        override val kind = "web"
        override val provider = "web"
        override val title: String get() = WebLabels.get(R.string.web_wizard_title)
        override val description: String get() = WebLabels.get(R.string.web_wizard_desc)

        override fun fromAddress(address: String): Map<String, String?>? {
            val value = address.trim()
            val uri = runCatching { android.net.Uri.parse(value) }.getOrNull() ?: return null
            if (uri.scheme?.lowercase() !in webSchemes) return null
            val host = uri.host.orEmpty()
            return mapOf("name" to host, "url" to value)
        }

        override fun toAddress(values: Map<String, String?>): String? =
            values["url"]?.takeIf { it.isNotBlank() }

        @Composable
        override fun Form(values: MutableMap<String, String?>) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = values["name"].orEmpty(),
                onValueChange = { values["name"] = it },
                label = { Text(WebLabels.get(R.string.web_wizard_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = values["url"].orEmpty(),
                onValueChange = { values["url"] = it },
                label = { Text(WebLabels.get(R.string.web_wizard_url)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        override fun commit(values: Map<String, String?>): Result<Any> = runCatching {
            val raw = values["url"].orEmpty().trim()
            val uri = android.net.Uri.parse(raw)
            require(uri.scheme?.lowercase() in webSchemes && !uri.host.isNullOrBlank()) {
                WebLabels.get(R.string.web_wizard_url_required)
            }
            io.furryr.file.provider.model.WebLocation(
                id = java.util.UUID.randomUUID().toString(),
                name = values["name"].orEmpty().ifBlank { uri.host.orEmpty() },
                url = raw,
                sortOrder = 0,
            )
        }
    }
    override fun encodeLocation(location: Any): ByteArray? =
        (location as? io.furryr.file.provider.model.WebLocation)?.let {
            org.json.JSONObject().apply {
                put("id", it.id); put("name", it.name); put("url", it.url); put("sortOrder", it.sortOrder)
            }.toString().toByteArray()
        }
    override fun decodeLocation(payload: ByteArray): Any? = runCatching {
        val value = org.json.JSONObject(String(payload, Charsets.UTF_8))
        io.furryr.file.provider.model.WebLocation(
            id = value.getString("id"), name = value.optString("name"),
            url = value.getString("url"), sortOrder = value.optInt("sortOrder"),
        )
    }.getOrNull()
    override fun locationId(location: Any): String? =
        (location as? io.furryr.file.provider.model.WebLocation)?.id

    override fun presentTitle(location: Any): String? =
        (location as? io.furryr.file.provider.model.WebLocation)?.name

    override val locationSection: String get() = "network"
    override val locationIcon: PageIcon = PageIcon.Vector(FolderIcons.Cloud)

    override fun entries(context: android.content.Context): List<io.furryr.file.core.LocationEntry> =
        webLocations().map { location ->
            io.furryr.file.core.LocationEntry(
                id = location.id,
                title = location.name.ifBlank { location.url },
                subtitle = location.url,
                root = location.url,
                provider = this,
                actions = object : io.furryr.file.core.LocationActions {
                    override suspend fun rename(name: String): Result<Unit> = runCatching {
                        val stored = store.record("web", location.id) ?: error("No location")
                        store.save(
                            stored.copy(title = name, payload = encodeLocation(location.copy(name = name))!!),
                        ).getOrThrow()
                    }

                    override suspend fun delete(): Result<Unit> = store.delete("web", location.id)
                },
            )
        }


    // ── LocationEditing ──────────────────────────────────────────────
    override suspend fun editForm(locationId: String): io.furryr.file.addon.api.location.LocationEdit? {
        val stored = store.record("web", locationId) ?: return null
        val location = decodeLocation(stored.payload) as? io.furryr.file.provider.model.WebLocation
            ?: return null
        return io.furryr.file.addon.api.location.LocationEdit(
            form = object : io.furryr.file.addon.api.location.LocationForm {
                override val title: String get() = WebLabels.get(R.string.web_wizard_title)
                override val description: String get() = WebLabels.get(R.string.web_wizard_desc)

                @Composable
                override fun Form(values: MutableMap<String, String?>) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = values["name"].orEmpty(),
                        onValueChange = { values["name"] = it },
                        label = { Text(WebLabels.get(R.string.web_wizard_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = values["url"].orEmpty(),
                        onValueChange = { values["url"] = it },
                        label = { Text(WebLabels.get(R.string.web_wizard_url)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            values = mapOf("name" to location.name, "url" to location.url),
        )
    }

    override suspend fun saveEdit(locationId: String, values: Map<String, String?>): Result<Unit> =
        runCatching {
            val stored = store.record("web", locationId) ?: error("No location")
            val raw = values["url"].orEmpty().trim()
            val uri = android.net.Uri.parse(raw)
            require(uri.scheme?.lowercase() in webSchemes && !uri.host.isNullOrBlank()) {
                WebLabels.get(R.string.web_wizard_url_required)
            }
            val updated = io.furryr.file.provider.model.WebLocation(
                id = locationId,
                name = values["name"].orEmpty().ifBlank { uri.host.orEmpty() },
                url = raw,
                sortOrder = 0,
            )
            store.save(stored.copy(title = updated.name, payload = encodeLocation(updated)!!)).getOrThrow()
        }

    override fun isAvailable(): Boolean = true

    override suspend fun connect(): Result<Unit> = Result.success(Unit)

    override suspend fun disconnect() {}

    /** A URL has no children; the address is one resource. */
    override suspend fun list(path: String): Result<List<FileEntry>> =
        Result.failure(UnsupportedOperationException("$path is not a directory"))

    override suspend fun stat(path: String): Result<ProviderStat> = stat(path, null)

    suspend fun stat(path: String, referer: String?): Result<ProviderStat> =
        withContext(Dispatchers.IO) {
            runCatching {
                val facts = HttpFacts.head(path, WebRequest.headers(path, referer))
                ProviderStat(
                    exists = true,
                    isDirectory = false,
                    size = facts?.size?.coerceAtLeast(0L) ?: 0L,
                    mime = facts?.mime,
                )
            }
        }

    override suspend fun open(path: String, mode: OpenMode): Result<FileSource> =
        source(path, null, mode)

    /**
     * The bytes at [path]. [referer] is the page the resource was reached from
     * and rides along with the range probe and every block request, so a
     * hotlink-protected or session-bound server still answers.
     */
    suspend fun source(path: String, referer: String?, mode: OpenMode): Result<FileSource> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(mode == OpenMode.READ) { "web resources are read-only" }
                val headers = WebRequest.headers(path, referer)
                val meta = HttpFacts.probe(path, headers)
                val displayName = meta.fileName ?: WebRequest.displayName(path)
                if (meta.seekable && meta.size > 0L) {
                    val blocks = HttpBlockCache(
                        root = java.io.File(cacheDir, "http-blocks"),
                        url = path,
                        size = meta.size,
                        etag = meta.etag,
                        lastModified = meta.lastModified,
                    ).also {
                        it.prepare()
                        HttpBlockCache.trim(java.io.File(cacheDir, "http-blocks"))
                    }
                    HttpRangeSource(
                        url = path,
                        size = meta.size,
                        headers = headers,
                        name = displayName,
                        cache = blocks,
                        validator = meta.etag ?: meta.lastModified,
                    )
                } else {
                    HttpStreamSource(
                        stream = HttpFacts.openStream(path, headers),
                        size = meta.size.coerceAtLeast(0L),
                        url = path,
                        name = displayName,
                    )
                }
            }
        }

    override suspend fun createFile(path: String): Result<Unit> = readOnly(path)

    override suspend fun createDirectory(path: String): Result<Unit> = readOnly(path)

    override suspend fun delete(path: String): Result<Unit> = readOnly(path)

    override suspend fun rename(path: String, newName: String): Result<Unit> = readOnly(path)

    override fun copy(from: String, to: String, isCopy: Boolean): Flow<CopyProgress> = flow {
        throw UnsupportedOperationException("web resources are read-only")
    }

    override fun copy(src: FileSource, destPath: String, isCopy: Boolean): Flow<CopyProgress> =
        flow { throw UnsupportedOperationException("web resources are read-only") }

    /** `http` and `https` are different origins: the address arrives intact. */
    override val fullUriPaths: Boolean get() = true

    /**
     * The address is one live resource: the node carries the URL the renderer
     * must load and the referer its requests need.
     */
    override suspend fun node(path: Path, innerPath: String): Result<VNode> =
        runCatching { HttpFile(this, innerPath) }

    override fun liveFile(address: String, referer: String?): VFile = HttpFile(this, address, referer)

    private fun readOnly(path: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("$path is read-only"))
}
