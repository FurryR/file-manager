package io.furryr.addon.browser

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import io.furryr.file.addon.AddonActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import io.furryr.file.addon.api.HostPicker
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.furryr.file.render.hostText
import io.furryr.file.userscript.UserScript
import io.furryr.file.userscript.UserScriptDraft
import io.furryr.file.userscript.UserScriptEngine
import io.furryr.file.userscript.UserScriptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Browse → User scripts: installs from a URL or file, enables/disables scripts
 * and opens a script's source in the editor. The addon owns the store, the
 * compiled snapshot and this screen.
 */
class UserScriptSettingsActivity : AddonActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(BrowserLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            BrowserTheme(darkTheme = prefs.getBoolean("dark_theme", true)) {
                UserScriptPage(onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UserScriptPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(runCatching { UserScriptStore.scripts(context) }) }
    val scripts = loaded.getOrDefault(emptyList())
    var busy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf<String?>(null) }
    var addMenuOpen by remember { mutableStateOf(false) }
    var urlOpen by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<UserScriptDraft?>(null) }
    var pendingReplace by remember { mutableStateOf<UserScript?>(null) }
    var deleteTarget by remember { mutableStateOf<UserScript?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        loaded = runCatching { UserScriptStore.scripts(context) }
    }

    fun fail(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun openEditor(script: UserScript) {
        val file = UserScriptStore.scriptPath(context, script.id)
        runCatching {
            io.furryr.file.addon.api.HostPages.open(context, file.absolutePath, newTab = true)
        }
            .onFailure { fail(it.message ?: "cannot open editor") }
    }

    fun createBlank() {
        if (busy) return
        busy = true
        busyText = context.hostText("userscripts_installing")
        val name = context.hostText("userscripts_new")
        val description = context.hostText("userscripts_new_desc")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { UserScriptStore.createBlank(context, name, description) }
            }
            busy = false
            busyText = null
            result.onSuccess {
                runCatching { UserScriptEngine.refresh(context) }
                    .onFailure {
                        Toast.makeText(context, context.browserErrorText(it), Toast.LENGTH_LONG).show()
                    }
                refresh()
            }.onFailure {
                fail(context.hostText("userscripts_install_failed"))
            }
        }
    }

    LifecycleResumeEffect(Unit) {
        runCatching { UserScriptEngine.refresh(context) }
            .onFailure {
                Toast.makeText(context, context.browserErrorText(it), Toast.LENGTH_LONG).show()
            }
        refresh()
        onPauseOrDispose { }
    }

    fun fetch(url: String) {
        if (busy) return
        busy = true
        busyText = context.hostText("userscripts_fetching")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { UserScriptStore.fetch(url) }
            }
            busy = false
            busyText = null
            result.onSuccess { draft ->
                runCatching { UserScriptStore.conflict(context, draft) }
                    .onSuccess {
                        pendingReplace = it
                        pending = draft
                    }
                    .onFailure {
                        Toast.makeText(context, context.browserErrorText(it), Toast.LENGTH_LONG).show()
                    }
            }.onFailure {
                fail(context.hostText("userscripts_install_failed"))
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        HostPicker.OpenDocument(),
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        if (busy) return@rememberLauncherForActivityResult
        busy = true
        busyText = context.hostText("userscripts_fetching")
        scope.launch {
            val parsed = withContext(Dispatchers.IO) {
                runCatching { UserScriptStore.read(context, uri) }
            }
            busy = false
            busyText = null
            parsed.onSuccess { draft ->
                runCatching { UserScriptStore.conflict(context, draft) }
                    .onSuccess {
                        pendingReplace = it
                        pending = draft
                    }
                    .onFailure {
                        Toast.makeText(context, context.browserErrorText(it), Toast.LENGTH_LONG).show()
                    }
            }.onFailure {
                fail(context.hostText("userscripts_install_failed"))
            }
        }
    }

    fun install(draft: UserScriptDraft, replace: UserScript?) {
        if (busy) return
        busy = true
        busyText = context.hostText("userscripts_installing")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { UserScriptEngine.install(context, draft, replace?.id) }
            }
            busy = false
            busyText = null
            pending = null
            pendingReplace = null
            result.onSuccess { script ->
                refresh()
                Toast.makeText(
                    context,
                    context.hostText("userscripts_install_done", script.name),
                    Toast.LENGTH_SHORT,
                ).show()
            }.onFailure {
                fail(context.hostText("userscripts_install_failed"))
            }
        }
    }

    fun update(script: UserScript) {
        if (busy) return
        busy = true
        busyText = context.hostText("userscripts_installing")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { UserScriptEngine.update(context, script.id) }
            }
            busy = false
            busyText = null
            result.onSuccess { updated ->
                refresh()
                Toast.makeText(
                    context,
                    context.hostText("userscripts_update_done", updated.name),
                    Toast.LENGTH_SHORT,
                ).show()
            }.onFailure {
                fail(context.hostText("userscripts_update_failed"))
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(hostText("userscripts_title")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    Box {
                        IconButton(
                            enabled = !busy,
                            onClick = { addMenuOpen = true },
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = hostText("userscripts_add"),
                            )
                        }
                        DropdownMenu(
                            expanded = addMenuOpen,
                            onDismissRequest = { addMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(hostText("userscripts_new")) },
                                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                                onClick = {
                                    addMenuOpen = false
                                    createBlank()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(hostText("userscripts_import_file")) },
                                leadingIcon = {
                                    Icon(
                                        Icons.AutoMirrored.Filled.InsertDriveFile,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    addMenuOpen = false
                                    importLauncher.launch(arrayOf("*/*"))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(hostText("userscripts_install_url")) },
                                leadingIcon = { Icon(Icons.Filled.Link, contentDescription = null) },
                                onClick = {
                                    addMenuOpen = false
                                    urlOpen = true
                                },
                            )
                        }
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
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            busyText?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            val loadError = loaded.exceptionOrNull()
            if (loadError != null) {
                Text(
                    context.browserErrorText(loadError),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp),
                )
            } else if (scripts.isEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                ) {
                    Icon(
                        Icons.Filled.Code,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(64.dp),
                    )
                    Text(
                        text = hostText("userscripts_empty"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            } else {
                BrowserSettingsSection(hostText("userscripts_installed"))
                for (script in scripts) {
                    UserScriptRow(
                        script = script,
                        enabled = !busy,
                        menuOpen = menuFor == script.id,
                        onMenuOpen = { menuFor = script.id },
                        onMenuDismiss = { menuFor = null },
                        onToggle = { checked ->
                            runCatching { UserScriptEngine.setScriptEnabled(context, script.id, checked) }
                                .onFailure {
                                    Toast.makeText(context, context.browserErrorText(it), Toast.LENGTH_LONG).show()
                                }
                            refresh()
                        },
                        onUpdate = {
                            menuFor = null
                            update(script)
                        },
                        onEdit = {
                            menuFor = null
                            openEditor(script)
                        },
                        onDelete = {
                            menuFor = null
                            deleteTarget = script
                        },
                    )
                    BrowserSettingsDivider()
                }
            }
        }
    }

    if (urlOpen) {
        InstallUrlDialog(
            onDismiss = { if (!busy) urlOpen = false },
            onInstall = { url ->
                urlOpen = false
                fetch(url)
            },
        )
    }

    val draft = pending
    if (draft != null) {
        InstallConfirmDialog(
            draft = draft,
            replace = pendingReplace,
            busy = busy,
            onDismiss = {
                if (!busy) {
                    pending = null
                    pendingReplace = null
                }
            },
            onConfirm = { install(draft, pendingReplace) },
        )
    }

    val target = deleteTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(hostText("userscripts_delete")) },
            text = {
                Text(hostText("userscripts_delete_confirm", target.name))
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    runCatching { UserScriptEngine.delete(context, target.id) }
                        .onFailure {
                            Toast.makeText(context, context.browserErrorText(it), Toast.LENGTH_LONG).show()
                        }
                    refresh()
                }) {
                    Text(hostText("delete"))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(hostText("cancel"))
                }
            },
        )
    }
}

@Composable
private fun UserScriptRow(
    script: UserScript,
    enabled: Boolean,
    menuOpen: Boolean,
    onMenuOpen: () -> Unit,
    onMenuDismiss: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onUpdate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onEdit() }
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Icon(
            Icons.Filled.Code,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(script.name, style = MaterialTheme.typography.bodyLarge)
            val subtitle = buildString {
                if (script.version.isNotBlank()) append(script.version)
                val pattern = (script.matches + script.includes).firstOrNull()
                if (!pattern.isNullOrBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(pattern)
                }
            }
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = script.enabled,
            enabled = enabled,
            onCheckedChange = onToggle,
        )
        Box {
            IconButton(enabled = enabled, onClick = onMenuOpen) {
                Icon(Icons.Filled.MoreVert, contentDescription = null)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
                if (script.sourceUrl.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text(hostText("userscripts_update")) },
                        onClick = onUpdate,
                    )
                }
                DropdownMenuItem(
                    text = { Text(hostText("userscripts_delete")) },
                    onClick = onDelete,
                )
            }
        }
    }
}

@Composable
private fun InstallUrlDialog(onDismiss: () -> Unit, onInstall: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(hostText("userscripts_install_url")) },
        text = {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                singleLine = true,
                label = { Text(hostText("userscripts_url_hint")) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = url.trim().startsWith("http://", true) ||
                    url.trim().startsWith("https://", true),
                onClick = { onInstall(url.trim()) },
            ) {
                Text(hostText("userscripts_install"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(hostText("cancel")) }
        },
    )
}

@Composable
private fun InstallConfirmDialog(
    draft: UserScriptDraft,
    replace: UserScript?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val metadata = draft.metadata
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(metadata.name) },
        text = {
            Column {
                if (metadata.version.isNotBlank()) {
                    Text(hostText("userscripts_version", metadata.version))
                }
                if (metadata.description.isNotBlank()) {
                    Text(metadata.description)
                }
                if (replace != null) {
                    Text(
                        text = hostText("userscripts_replace"),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                val patterns = metadata.matches + metadata.includes
                if (patterns.isNotEmpty()) {
                    Text(
                        text = hostText("userscripts_matches") + ": " +
                            patterns.take(6).joinToString(", ") +
                            if (patterns.size > 6) "…" else "",
                    )
                }
                if (metadata.grants.isNotEmpty()) {
                    Text(
                        text = hostText("userscripts_grants") + ": " +
                            metadata.grants.joinToString(", "),
                    )
                }
                if (metadata.connects.isNotEmpty()) {
                    Text(
                        text = hostText("userscripts_connects") + ": " +
                            metadata.connects.joinToString(", "),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onConfirm) {
                Text(hostText("userscripts_install"))
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text(hostText("cancel"))
            }
        },
    )
}
