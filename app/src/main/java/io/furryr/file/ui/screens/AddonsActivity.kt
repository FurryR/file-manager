package io.furryr.file.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.furryr.file.AddonHost
import io.furryr.file.AppLocale
import io.furryr.file.R
import io.furryr.file.addon.api.HostPicker
import io.furryr.file.addon.runtime.AddonDescriptorParser
import io.furryr.file.addon.runtime.AddonResourceFactory
import io.furryr.file.addon.runtime.AddonRow
import io.furryr.file.apkformat.BinaryXmlAttribute
import io.furryr.file.ui.icons.Icons
import io.furryr.file.ui.theme.FileManagerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Installs, enables and removes addon APKs; activation happens on next start. */
class AddonsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            FileManagerTheme(darkTheme = remember { prefs.getBoolean("dark_theme", true) }) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AddonsPage(onBack = { finish() })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddonsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val runtime = if (AddonHost.isInstalled) AddonHost.runtime else null
    var rows by remember { mutableStateOf<List<AddonRow>>(emptyList()) }
    var builtinIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val infoCache = remember(context) { mutableStateMapOf<AddonInfoKey, AddonInfo>() }
    var builtinsExpanded by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<AddonInfoKey?>(null) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    fun report(message: Int, failure: Throwable) {
        Log.w("AddonsActivity", context.getString(message, failure.message.orEmpty()), failure)
        toast(context.getString(message, failure.message ?: context.getString(R.string.addon_not_provided)))
    }

    LaunchedEffect(runtime, revision, context) {
        val catalog = withContext(Dispatchers.IO) {
            runCatching { runtime?.catalog().orEmpty() to runtime?.builtinIds().orEmpty() }
        }
        catalog.onFailure { report(R.string.addon_load_failed, it) }
        val (loadedRows, loadedBuiltins) = catalog.getOrNull() ?: return@LaunchedEffect
        builtinIds = loadedBuiltins
        rows = loadedRows.sortedWith(compareBy<AddonRow> { it.id !in loadedBuiltins }.thenBy { it.id })
    }

    val infoKeys = remember(rows) { rows.mapTo(mutableSetOf()) { it.infoKey() } }
    LaunchedEffect(infoKeys, context) {
        infoCache.keys.retainAll(infoKeys)
        for (row in rows) {
            val infoKey = row.infoKey()
            if (infoKey !in infoCache) {
                infoCache[infoKey] = withContext(Dispatchers.IO) { loadAddonInfo(context, row) }
            }
        }
    }

    fun setEnabled(row: AddonRow, enabled: Boolean) {
        val target = runtime ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { target.setEnabled(row.id, enabled) } }
                .onSuccess {
                    toast(context.getString(R.string.addon_restart))
                    revision++
                }
                .onFailure { report(R.string.addon_update_failed, it) }
        }
    }

    fun remove(row: AddonRow) {
        val target = runtime ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { target.uninstall(row.id) } }
                .onSuccess {
                    toast(context.getString(R.string.addon_removed, row.id))
                    revision++
                }
                .onFailure { report(R.string.addon_remove_failed, it) }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(HostPicker.OpenDocument()) { uri ->
        val target = runtime ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val descriptor = withContext(Dispatchers.IO) {
                runCatching {
                    val copy = File(context.cacheDir, "addon-import.apk")
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            copy.outputStream().use(input::copyTo)
                        } ?: error("Cannot read addon")
                        val imported = target.importApk(copy)
                        target.select(imported.id, imported.sha256)
                        target.setEnabled(imported.id, true)
                        imported
                    } finally {
                        copy.delete()
                    }
                }
            }
            descriptor.onSuccess { addon ->
                toast(context.getString(R.string.addon_imported, addon.id))
                revision++
            }.onFailure { report(R.string.addon_import_failed, it) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.addons)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.addon_back))
                    }
                },
                actions = {
                    TextButton(
                        enabled = runtime != null,
                        onClick = {
                            runCatching { importLauncher.launch(arrayOf("*/*")) }
                                .onFailure { report(R.string.addon_import_failed, it) }
                        },
                    ) {
                        Text(stringResource(R.string.addon_import))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = stringResource(R.string.addons_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            if (rows.any { it.id in builtinIds }) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            role = Role.Button,
                            onClickLabel = stringResource(
                                if (builtinsExpanded) R.string.addon_collapse_built_in else R.string.addon_expand_built_in,
                            ),
                        ) { builtinsExpanded = !builtinsExpanded }
                        .padding(16.dp),
                ) {
                    Text(
                        stringResource(R.string.addon_built_in),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (builtinsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                    )
                }
            }
            var externalHeadingShown = false
            for (row in rows) {
                val builtin = row.id in builtinIds
                if (builtin && !builtinsExpanded) continue
                if (!builtin && !externalHeadingShown) {
                    Text(
                        stringResource(R.string.addon_imported_section),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(16.dp),
                    )
                    externalHeadingShown = true
                }
                key(row.id) {
                    AddonRowView(
                        row = row,
                        info = infoCache[row.infoKey()] ?: AddonInfo(row.id),
                        builtin = builtin,
                        onDetails = { selected = row.infoKey() },
                        onEnabled = { setEnabled(row, it) },
                        onRemove = { remove(row) },
                    )
                }
            }
        }
    }

    rows.firstOrNull { it.infoKey() == selected }?.let { row ->
        AddonDetailsDialog(
            row = row,
            info = infoCache[row.infoKey()] ?: AddonInfo(row.id),
            onDismiss = { selected = null },
            onOpenLink = { url ->
                val uri = Uri.parse(url)
                if (uri.scheme != "https" || uri.host.isNullOrBlank()) {
                    toast(context.getString(R.string.addon_link_invalid))
                } else {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                        .onFailure { report(R.string.addon_link_failed, it) }
                }
            },
        )
    }
}

private data class AddonInfoKey(val id: String, val apkPath: File, val sha256: String)

private fun AddonRow.infoKey() = AddonInfoKey(id, apkPath, sha256)

private data class AddonInfo(
    val label: String,
    val description: String? = null,
    val icon: ImageBitmap? = null,
    val versionName: String? = null,
    val author: String? = null,
    val maintenance: String? = null,
    val license: String? = null,
)

/** Only the addon's asset table may resolve its resource IDs, including its icon. */
private fun loadAddonInfo(context: Context, row: AddonRow): AddonInfo = runCatching {
    val descriptor = AddonDescriptorParser.parse(row.apkPath, row.sha256)
    AddonResourceFactory.assets(context, descriptor).use { assets ->
        val resources = AddonResourceFactory.resources(context, assets)
        val manifest = descriptor.manifest
        fun manifestText(attribute: BinaryXmlAttribute?): String? = runCatching {
            attribute?.value?.referenceId?.let(resources::getString) ?: attribute?.text
        }.onFailure {
            Log.w("AddonsActivity", "Cannot read ${attribute?.name} for ${row.id}", it)
        }.getOrNull()?.takeIf { it.isNotBlank() }

        fun metadata(name: String): String? = manifestText(
            manifest.application?.elements?.firstOrNull {
                it.name == "meta-data" &&
                    it.androidAttribute("name")?.text == "io.furryr.file.addon.$name"
            }?.androidAttribute("value"),
        )

        val icon = manifest.iconRes?.let { resourceId ->
            runCatching {
                val drawable = resources.getDrawable(resourceId, null)
                val size = (48 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                drawable.setBounds(0, 0, size, size)
                drawable.draw(Canvas(bitmap))
                bitmap.asImageBitmap()
            }.onFailure { Log.w("AddonsActivity", "Cannot read icon for ${row.id}", it) }.getOrNull()
        }
        AddonInfo(
            label = manifestText(manifest.application?.androidAttribute("label")) ?: row.id,
            description = manifestText(manifest.application?.androidAttribute("description")),
            icon = icon,
            versionName = manifestText(manifest.root.androidAttribute("versionName")),
            author = metadata("author"),
            maintenance = metadata("maintenance"),
            license = metadata("license"),
        )
    }
}.onFailure { Log.w("AddonsActivity", "Cannot parse addon metadata for ${row.id}", it) }
    .getOrElse { AddonInfo(row.id) }

@Composable
private fun AddonIcon(info: AddonInfo, modifier: Modifier = Modifier) {
    val icon = info.icon
    if (icon != null) {
        Icon(bitmap = icon, contentDescription = null, modifier = modifier.size(24.dp))
    } else {
        Icon(Icons.Filled.Android, contentDescription = null, modifier = modifier.size(24.dp))
    }
}

@Composable
private fun AddonRowView(
    row: AddonRow,
    info: AddonInfo,
    builtin: Boolean,
    onDetails: () -> Unit,
    onEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val enableDescription = stringResource(R.string.addon_enable_named, info.label)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onDetails)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        AddonIcon(info)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = info.label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = "${row.id} · ${info.versionName ?: stringResource(R.string.addon_not_provided)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Switch(
            checked = row.enabled,
            onCheckedChange = onEnabled,
            modifier = Modifier.semantics { contentDescription = enableDescription },
        )
        if (!builtin) {
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.addon_remove_named, info.label))
            }
        }
    }
}

@Composable
private fun AddonDetailsDialog(
    row: AddonRow,
    info: AddonInfo,
    onDismiss: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val notProvided = stringResource(R.string.addon_not_provided)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { AddonIcon(info) },
        title = { Text(info.label) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(row.id, style = MaterialTheme.typography.bodySmall)
                AddonDetailField(stringResource(R.string.addon_description), info.description ?: notProvided)
                AddonDetailField(
                    stringResource(R.string.addon_detail_version),
                    "${info.versionName ?: notProvided} (${row.versionCode})",
                )
                AddonDetailField(stringResource(R.string.addon_author), info.author ?: notProvided)
                Column {
                    Text(stringResource(R.string.addon_maintenance), style = MaterialTheme.typography.labelLarge)
                    val maintenance = info.maintenance
                    if (maintenance == null) {
                        Text(notProvided, style = MaterialTheme.typography.bodyMedium)
                    } else {
                        TextButton(onClick = { onOpenLink(maintenance) }) {
                            Text(maintenance)
                        }
                    }
                }
                AddonDetailField(stringResource(R.string.addon_license), info.license ?: notProvided)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.addon_close)) }
        },
    )
}

@Composable
private fun AddonDetailField(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
