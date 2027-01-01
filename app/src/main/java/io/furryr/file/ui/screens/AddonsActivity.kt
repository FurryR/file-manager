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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import io.furryr.file.AddonHostReloadRefused
import io.furryr.file.AppLocale
import io.furryr.file.R
import io.furryr.file.ensureProcessServices
import io.furryr.file.addon.api.HostPicker
import io.furryr.file.addon.runtime.AddonEnablementChange
import io.furryr.file.addon.runtime.AddonDescriptorParser
import io.furryr.file.addon.runtime.AddonResourceFactory
import io.furryr.file.addon.runtime.AddonRow
import io.furryr.file.addon.runtime.AddonRuntime
import io.furryr.file.addon.runtime.AddonUnavailable
import io.furryr.file.apkformat.BinaryXmlAttribute
import io.furryr.file.ui.icons.Icons
import io.furryr.file.ui.theme.FileManagerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manages addon packages and confirms generation changes before applying them. */
class AddonsActivity : ComponentActivity() {
    companion object {
        const val EXTRA_CATALOG_ONLY = "io.furryr.file.extra.CATALOG_ONLY"
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val catalogOnly = intent?.getBooleanExtra(EXTRA_CATALOG_ONLY, false) == true
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            FileManagerTheme(darkTheme = remember { prefs.getBoolean("dark_theme", true) }) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AddonsPage(catalogOnly = catalogOnly, onBack = { finish() })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddonsPage(catalogOnly: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var runtime by remember { mutableStateOf<AddonRuntime?>(null) }
    var detached by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<AddonRow>>(emptyList()) }
    var builtinIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val infoCache = remember(context) { mutableStateMapOf<AddonInfoKey, AddonInfo>() }
    var builtinsExpanded by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<AddonInfoKey?>(null) }
    var dataConfirm by remember { mutableStateOf<AddonInfoKey?>(null) }
    var clearingData by remember { mutableStateOf(false) }
    var pendingChange by remember { mutableStateOf<AddonEnablementChange?>(null) }
    var pendingCascade by remember { mutableStateOf(false) }
    var pendingRefusal by remember { mutableStateOf<String?>(null) }
    var changing by remember { mutableStateOf(false) }
    var restartRequested by remember { mutableStateOf(false) }
    var appliedEnabled by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var baselineReady by remember { mutableStateOf(false) }
    var startupFailures by remember { mutableStateOf<List<AddonUnavailable>>(emptyList()) }
    var startupFailure by remember { mutableStateOf<Throwable?>(null) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    fun report(message: Int, failure: Throwable) {
        Log.w("AddonsActivity", context.getString(message, failure.message.orEmpty()), failure)
        toast(context.getString(message, failure.message ?: context.getString(R.string.addon_not_provided)))
    }

    LaunchedEffect(context, catalogOnly) {
        withContext(Dispatchers.IO) {
            runCatching {
                if (catalogOnly) AddonHost.installCatalog(context) else ensureProcessServices(context)
            }
        }.onFailure {
            startupFailure = it
            report(R.string.addon_load_failed, it)
        }
        startupFailure = AddonHost.startupFailure ?: startupFailure
        detached = catalogOnly && !AddonHost.isLoaded
        runtime = if (AddonHost.isInstalled) AddonHost.runtime else null
    }

    LaunchedEffect(runtime, revision, context, detached) {
        val target = runtime ?: return@LaunchedEffect
        val catalog = withContext(Dispatchers.IO) {
            runCatching { target.catalog() to target.builtinIds() }
        }
        catalog.onFailure { report(R.string.addon_load_failed, it) }
        val (loadedRows, loadedBuiltins) = catalog.getOrNull() ?: return@LaunchedEffect
        builtinIds = loadedBuiltins
        rows = loadedRows.sortedWith(compareBy<AddonRow> { it.id !in loadedBuiltins }.thenBy { it.id })
        if (!baselineReady) {
            // Compare the persisted catalog with what this process actually
            // loaded, so a staged restart survives leaving and reopening this
            // activity while startup failures never look like pending changes.
            // A catalog-only entrance runs no addons at all, so persisted state
            // is the baseline and there is nothing to restart.
            if (detached) {
                appliedEnabled = loadedRows.associate { row -> row.id to row.enabled }
            } else {
                val live = target.generation().active.mapTo(mutableSetOf()) { it.id }
                val failed = target.startupFailures.mapTo(mutableSetOf()) { it.addonId }
                appliedEnabled = loadedRows.associate { row ->
                    row.id to if (row.id in failed) row.enabled else row.id in live
                }
            }
            baselineReady = true
        }
        startupFailures = target.startupFailures
        startupFailure = AddonHost.startupFailure ?: startupFailure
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

    fun applyRows(change: AddonEnablementChange) {
        rows = rows.mapNotNull { row ->
            when {
                row.id == change.removedId -> null
                row.id in change.changedIds -> row.copy(enabled = change.enabled)
                else -> row
            }
        }
    }

    fun updateApplied(change: AddonEnablementChange) {
        val next = appliedEnabled.toMutableMap()
        change.changedIds.forEach { next[it] = change.enabled }
        change.removedId?.let { next.remove(it) }
        appliedEnabled = next
        // Keep the visible rows in step with the baseline in the same snapshot;
        // otherwise the delayed catalog reload briefly makes a hot change look
        // like a restart-required one.
        applyRows(change)
    }

    suspend fun stageRestart(change: AddonEnablementChange) {
        val target = runtime ?: return
        runCatching {
            withContext(Dispatchers.IO) { target.applyEnabledChange(change) }
        }.onFailure { report(R.string.addon_update_failed, it) }
            .onSuccess {
                applyRows(change)
                revision++
            }
    }

    suspend fun applyChange(change: AddonEnablementChange, forceRestart: Boolean = false) {
        val target = runtime ?: return
        if (detached) {
            runCatching {
                withContext(Dispatchers.IO) { target.applyEnabledChange(change) }
            }.onFailure {
                report(R.string.addon_update_failed, it)
            }.onSuccess {
                updateApplied(change)
                toast(context.getString(R.string.addon_changes_saved))
            }
            revision++
            return
        }
        runCatching {
            if (forceRestart || change.restartRequired.isNotEmpty()) {
                withContext(Dispatchers.IO) { target.applyEnabledChange(change) }
                AddonHost.restart(context)
            } else {
                AddonHost.applyChange(change)
                updateApplied(change)
                if (!change.activeReload) {
                    toast(context.getString(R.string.addon_changes_saved))
                }
            }
        }.onFailure { failure ->
            if (!forceRestart && failure is AddonHostReloadRefused) {
                if (change.hotAddIds.isNotEmpty() || change.hotRemoveIds.isNotEmpty()) {
                    // In-place changes only need the user to retry after the
                    // transient refusal; never turn this into a restart.
                    report(R.string.addon_update_failed, failure)
                } else {
                    pendingRefusal = failure.message ?: context.getString(R.string.addon_reload_busy)
                    pendingCascade = false
                    pendingChange = change
                }
            } else {
                report(R.string.addon_update_failed, failure)
            }
        }
        revision++
    }

    suspend fun prepareChange(
        allowRestartBar: Boolean = false,
        plan: () -> AddonEnablementChange,
    ) {
        val result = withContext(Dispatchers.IO) {
            runCatching(plan)
        }
        result.onSuccess { change ->
            if (change.removedId == null && change.changedIds.size > 1) {
                // Cascading a toggle into other addons always asks first; the
                // confirmation applies the related toggles without restarting.
                pendingCascade = true
                pendingChange = change
            } else if (detached) {
                // Catalog-only entrance has no running generation; persist the
                // change without loading any addon.
                applyChange(change)
            } else if (change.hotAddIds.isNotEmpty() || change.hotRemoveIds.isNotEmpty()) {
                // In-place start/stop touches no other running addon.
                applyChange(change)
            } else if (allowRestartBar && change.removedId == null &&
                change.restartRequired.isNotEmpty()
            ) {
                // Persist the toggle immediately and let the bottom bar collect
                // any number of restart-required changes before one restart.
                stageRestart(change)
            } else if (change.restartRequired.isNotEmpty() || change.activeReload ||
                change.removedId != null
            ) {
                pendingCascade = false
                pendingChange = change
            } else if (change.changedIds.isNotEmpty()) {
                applyChange(change)
            }
        }.onFailure { report(R.string.addon_update_failed, it) }
    }

    fun setEnabled(row: AddonRow, enabled: Boolean) {
        val target = runtime ?: return
        if (changing || pendingChange != null || restartRequested) return
        changing = true
        scope.launch {
            try {
                prepareChange(allowRestartBar = true) { target.planEnabledChange(row.id, enabled) }
            } finally {
                changing = false
            }
        }
    }

    fun remove(row: AddonRow) {
        val target = runtime ?: return
        if (changing || pendingChange != null || restartRequested) return
        changing = true
        scope.launch {
            try {
                prepareChange { target.planUninstall(row.id) }
            } finally {
                changing = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(HostPicker.OpenDocument()) { uri ->
        val target = runtime ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        if (changing || pendingChange != null || restartRequested) return@rememberLauncherForActivityResult
        changing = true
        scope.launch {
            try {
                val descriptor = withContext(Dispatchers.IO) {
                    runCatching {
                        target.importApk {
                            context.contentResolver.openInputStream(uri)
                                ?: error("Cannot read addon")
                        }
                    }
                }
                descriptor.onSuccess { addon ->
                    toast(context.getString(R.string.addon_imported, addon.id))
                    revision++
                    prepareChange { target.planImportChange(addon) }
                }.onFailure { report(R.string.addon_import_failed, it) }
            } finally {
                changing = false
            }
        }
    }

    val restartPending = baselineReady && rows.any { row ->
        val before = appliedEnabled[row.id]
        if (before == null) row.enabled else before != row.enabled
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { SelectionContainer { Text(stringResource(R.string.addons)) } },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.addon_back))
                    }
                },
                actions = {
                    IconButton(
                        enabled = runtime != null && !changing && pendingChange == null && !restartRequested,
                        onClick = {
                            runCatching { importLauncher.launch(arrayOf("*/*")) }
                                .onFailure { report(R.string.addon_import_failed, it) }
                        },
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.addon_import))
                    }
                },
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = restartPending,
                enter = expandVertically(
                    animationSpec = tween(220),
                    expandFrom = Alignment.Bottom,
                ) + fadeIn(tween(220)),
                exit = shrinkVertically(
                    animationSpec = tween(220),
                    shrinkTowards = Alignment.Bottom,
                ) + fadeOut(tween(180)),
            ) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    ) {
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.addon_restart_required),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        TextButton(
                            enabled = !changing && !restartRequested,
                            onClick = {
                                changing = true
                                scope.launch {
                                    try {
                                        runCatching { AddonHost.restart(context) }
                                            .onFailure { report(R.string.addon_update_failed, it) }
                                    } finally {
                                        changing = false
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.addon_recovery_restart))
                        }
                    }
                }
            }
        },
    ) { padding ->
        SelectionContainer {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = stringResource(R.string.addons_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
                if (startupFailures.isNotEmpty() || startupFailure != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Text(stringResource(R.string.addon_recovery_title), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.addon_recovery_failed))
                            startupFailures.forEach { failure ->
                                Text("${failure.addonId}\n${failure.reason}", style = MaterialTheme.typography.bodySmall)
                            }
                            startupFailure?.let { failure ->
                                Text(
                                    failure.message ?: stringResource(R.string.addon_not_provided),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            DisableSelection {
                                TextButton(
                                    enabled = !changing && pendingChange == null && !restartRequested,
                                    onClick = { restartRequested = true },
                                ) {
                                    Text(stringResource(R.string.addon_recovery_restart))
                                }
                            }
                        }
                    }
                }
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
                            controlsEnabled = runtime != null && !changing && pendingChange == null && !restartRequested,
                            onDetails = { selected = row.infoKey() },
                            onEnabled = { setEnabled(row, it) },
                            onRemove = { remove(row) },
                        )
                    }
                }
            }
        }
    }

    pendingChange?.let { change ->
        val cascade = pendingCascade
        val requiresRestart = pendingRefusal != null || (!cascade && change.restartRequired.isNotEmpty())
        AlertDialog(
            onDismissRequest = {
                pendingChange = null
                pendingCascade = false
                pendingRefusal = null
            },
            title = {
                SelectionContainer {
                    Text(stringResource(when {
                        cascade -> if (change.enabled) R.string.addon_enable_confirm else R.string.addon_disable_confirm
                        requiresRestart -> R.string.addon_restart_confirm
                        change.removedId != null -> R.string.addon_remove_confirm
                        change.enabled -> R.string.addon_enable_confirm
                        else -> R.string.addon_disable_confirm
                    }))
                }
            },
            text = {
                SelectionContainer {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    ) {
                        change.removedId?.let { Text(stringResource(R.string.addon_remove_named, it)) }
                        if (change.changedIds.size > 1) {
                            Text(stringResource(if (change.enabled) R.string.addon_enable_dependencies else R.string.addon_disable_dependents))
                        }
                        change.changedIds.sorted().forEach { id ->
                            val row = rows.firstOrNull { it.id == id }
                            val info = row?.let { infoCache[it.infoKey()] } ?: AddonInfo(id)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                AddonIcon(info, size = 48)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = info.label,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta = listOfNotNull(
                                        info.versionName,
                                        id.takeIf { it != info.label },
                                    ).joinToString(" · ")
                                    if (meta.isNotEmpty()) {
                                        Text(
                                            text = meta,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        if (requiresRestart) {
                            pendingRefusal?.let { Text(it) }
                            Text(stringResource(R.string.addon_restart_warning))
                        } else if (!cascade && change.activeReload &&
                            change.hotAddIds.isEmpty() && change.hotRemoveIds.isEmpty()
                        ) {
                            Text(stringResource(R.string.addon_reload_warning))
                            Text(stringResource(R.string.addon_reload_busy))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingChange = null
                    val wasCascade = pendingCascade
                    pendingCascade = false
                    val forceRestart = pendingRefusal != null
                    pendingRefusal = null
                    changing = true
                    scope.launch {
                        try {
                            when {
                                wasCascade && !detached && change.restartRequired.isNotEmpty() -> stageRestart(change)
                                else -> applyChange(change, forceRestart)
                            }
                        } finally {
                            changing = false
                        }
                    }
                }) {
                    Text(stringResource(
                        if (requiresRestart) R.string.addon_recovery_restart else R.string.confirm,
                    ))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingChange = null
                    pendingCascade = false
                    pendingRefusal = null
                }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (restartRequested) {
        AlertDialog(
            onDismissRequest = { restartRequested = false },
            title = {
                SelectionContainer {
                    Text(stringResource(R.string.addon_recovery_restart))
                }
            },
            text = {
                SelectionContainer {
                    Text(stringResource(R.string.addon_recovery_restart_confirm))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    restartRequested = false
                    changing = true
                    scope.launch {
                        try {
                            runCatching {
                                AddonHost.restart(context)
                            }.onFailure { report(R.string.addon_update_failed, it) }
                        } finally {
                            changing = false
                        }
                    }
                }) { Text(stringResource(R.string.addon_recovery_restart)) }
            },
            dismissButton = {
                TextButton(onClick = { restartRequested = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    rows.firstOrNull { it.infoKey() == selected }?.let { row ->
        AddonDetailsDialog(
            row = row,
            info = infoCache[row.infoKey()] ?: AddonInfo(row.id),
            onDismiss = { selected = null },
            onDeleteData = { dataConfirm = row.infoKey() },
            deleteEnabled = runtime != null && !changing && !clearingData,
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

    dataConfirm?.let { key ->
        rows.firstOrNull { it.infoKey() == key }?.let { row ->
            AlertDialog(
                onDismissRequest = { if (!clearingData) dataConfirm = null },
                title = { SelectionContainer { Text(stringResource(R.string.addon_delete_data_confirm)) } },
                text = { SelectionContainer { Text(stringResource(R.string.addon_delete_data_warning)) } },
                confirmButton = {
                    TextButton(
                        enabled = !clearingData,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            clearingData = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { AddonHost.runtime.clearData(row.id) }
                                    val label = infoCache[row.infoKey()]?.label ?: row.id
                                    toast(context.getString(R.string.addon_delete_data_done, label))
                                    dataConfirm = null
                                    selected = null
                                } catch (failure: Throwable) {
                                    report(R.string.addon_delete_data_failed, failure)
                                } finally {
                                    clearingData = false
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.delete)) }
                },
                dismissButton = {
                    TextButton(enabled = !clearingData, onClick = { dataConfirm = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }
    }
}

private data class AddonInfoKey(val id: String, val packageRef: String)

private fun AddonRow.infoKey() = AddonInfoKey(id, packageRef)

private data class AddonInfo(
    val label: String,
    val description: String? = null,
    val icon: ImageBitmap? = null,
    val versionName: String? = null,
    /** Parsed package version; the catalog row only knows imported builds. */
    val versionCode: Long? = null,
    val author: String? = null,
    val maintenance: String? = null,
    val license: String? = null,
)

/** Only the addon's asset table may resolve its resource IDs, including its icon. */
private fun loadAddonInfo(context: Context, row: AddonRow): AddonInfo = runCatching {
    val descriptor = AddonDescriptorParser.parse(context, row.packageRef)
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
            versionCode = descriptor.versionCode,
            author = metadata("author"),
            maintenance = metadata("maintenance"),
            license = metadata("license"),
        )
    }
}.onFailure { Log.w("AddonsActivity", "Cannot parse addon metadata for ${row.id}", it) }
    .getOrElse { AddonInfo(row.id) }

@Composable
private fun AddonIcon(info: AddonInfo, modifier: Modifier = Modifier, size: Int = 24) {
    val icon = info.icon
    if (icon != null) {
        Icon(bitmap = icon, contentDescription = null, modifier = modifier.size(size.dp))
    } else {
        Icon(Icons.Filled.Android, contentDescription = null, modifier = modifier.size(size.dp))
    }
}

@Composable
private fun AddonRowView(
    row: AddonRow,
    info: AddonInfo,
    builtin: Boolean,
    controlsEnabled: Boolean,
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
        DisableSelection {
            Switch(
                checked = row.enabled,
                enabled = controlsEnabled,
                onCheckedChange = onEnabled,
                modifier = Modifier.semantics { contentDescription = enableDescription },
            )
            if (!builtin) {
                IconButton(onClick = onRemove, enabled = controlsEnabled) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.addon_remove_named, info.label))
                }
            }
        }
    }
}

@Composable
private fun AddonDetailsDialog(
    row: AddonRow,
    info: AddonInfo,
    onDismiss: () -> Unit,
    onDeleteData: () -> Unit,
    deleteEnabled: Boolean,
    onOpenLink: (String) -> Unit,
) {
    val notProvided = stringResource(R.string.addon_not_provided)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { AddonIcon(info) },
        title = { SelectionContainer { Text(info.label) } },
        text = {
            SelectionContainer {
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    Text(row.id, style = MaterialTheme.typography.bodySmall)
                    AddonDetailField(stringResource(R.string.addon_description), info.description ?: notProvided)
                    AddonDetailField(
                        stringResource(R.string.addon_detail_version),
                        "${info.versionName ?: notProvided} (${info.versionCode ?: row.versionCode})",
                    )
                    AddonDetailField(stringResource(R.string.addon_author), info.author ?: notProvided)
                    Column {
                        Text(stringResource(R.string.addon_maintenance), style = MaterialTheme.typography.labelLarge)
                        val maintenance = info.maintenance
                        if (maintenance == null) {
                            Text(notProvided, style = MaterialTheme.typography.bodyMedium)
                        } else {
                            Text(
                                text = maintenance,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.clickable { onOpenLink(maintenance) },
                            )
                        }
                    }
                    AddonDetailField(stringResource(R.string.addon_license), info.license ?: notProvided)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.addon_close)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDeleteData,
                enabled = deleteEnabled,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.addon_delete_data)) }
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
