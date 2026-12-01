package io.furryr.file.ui.screens
import io.furryr.file.ui.theme.*
import io.furryr.file.ui.screens.*
import io.furryr.file.ui.components.*
import io.furryr.file.ui.util.*
import io.furryr.file.model.*
import io.furryr.file.ui.screens.SettingsActivity

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import io.furryr.file.ui.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.furryr.file.R
import io.furryr.file.AppLocale
import io.furryr.file.adblock.AdBlockSettings
import io.furryr.file.userscript.UserScriptStore
import io.furryr.file.terminal.SessionManager
import io.furryr.file.daemon.DaemonManager
import io.furryr.file.editor.EditorPreferences
import io.furryr.file.picker.FilePickerActivity
import io.furryr.file.picker.PickerDocuments
import io.furryr.file.pulse.PulseManager
import io.furryr.file.settings.BiometricGate
import io.furryr.file.settings.PulseSettings
import io.furryr.file.settings.SettingsBackup
import io.furryr.file.ui.theme.FileManagerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File


private const val SHIZUKU_REQUEST_CODE = 100

class SettingsActivity : ComponentActivity() {
    private var shizukuPermissionGranted by mutableStateOf(false)
    private val shizukuListener =
        rikka.shizuku.Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_REQUEST_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
                shizukuPermissionGranted = true
            }
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuListener)

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            val darkTheme = remember { prefs.getBoolean("dark_theme", true) }
            FileManagerTheme(darkTheme = darkTheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SettingsMainPage(
                        onBack = { finish() },
                        onLicenses = { startActivity(Intent(this, LicensesActivity::class.java)) },
                        shizukuPermissionGranted = shizukuPermissionGranted,
                        onShizukuPermissionHandled = { shizukuPermissionGranted = false },
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuListener)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsMainPage(
    onBack: () -> Unit,
    onLicenses: () -> Unit,
    shizukuPermissionGranted: Boolean,
    onShizukuPermissionHandled: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var rootEnabled by remember { mutableStateOf(prefs.getBoolean("root_enabled", false)) }
    var shellEnabled by remember { mutableStateOf(prefs.getBoolean("shell_enabled", false)) }
    var showCustomSuDialog by remember { mutableStateOf(false) }
    var suPath by remember { mutableStateOf(prefs.getString("su_path", "") ?: "") }

    var showDockerHubUrlDialog by remember { mutableStateOf(false) }
    var dockerHubUrl by remember { mutableStateOf(prefs.getString("docker_hub_url", "https://registry-1.docker.io") ?: "https://registry-1.docker.io") }
    var showDockerHubKeyDialog by remember { mutableStateOf(false) }
    var dockerHubKey by remember { mutableStateOf(prefs.getString("docker_hub_key", "") ?: "") }
    var containerDisableSelinux by remember { mutableStateOf(prefs.getBoolean("container_disable_selinux", false)) }
    var pulseEnabled by remember { mutableStateOf(PulseSettings.isEnabled(context)) }
    var pulseMicEnabled by remember { mutableStateOf(PulseSettings.isMicEnabled(context)) }
    var pulseBufferMs by remember { mutableStateOf(PulseSettings.bufferMs(context)) }
    var showPulseBufferDialog by remember { mutableStateOf(false) }
    var terminalFont by remember { mutableStateOf(prefs.getString("terminal_font", "") ?: "") }
    var showTerminalFontSizeDialog by remember { mutableStateOf(false) }
    var terminalFontSize by remember { mutableStateOf(prefs.getInt("terminal_font_size", 9).toString()) }
    var showTerminalColorSchemeDialog by remember { mutableStateOf(false) }
    var editorFont by remember { mutableStateOf(EditorPreferences.fontPath(context)) }
    var editorFontSize by remember { mutableStateOf(EditorPreferences.fontSize(context).toString()) }
    var showEditorFontSizeDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showColorSchemeDialog by remember { mutableStateOf(false) }
    var searchEngine by remember { mutableStateOf(SearchEngines.current(context)) }
    var searchSuggestions by remember { mutableStateOf(SearchSettings.suggestionsEnabled(context)) }
    var adBlockEnabled by remember { mutableStateOf(AdBlockSettings.isEnabled(context)) }
    var userScriptCount by remember { mutableStateOf(UserScriptStore.count(context)) }
    var amoledBlack by remember { mutableStateOf(PaletteStore.amoled(context)) }
    var showAboutDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var applyingPermissions by remember { mutableStateOf(false) }
    var pendingPermissionChange by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun applyPermissionChange(change: () -> Unit) {
        applyingPermissions = true
        scope.launch {
            try {
                // Stop Termux sessions before their daemon connections disappear.
                SessionManager.destroyAll()
                change()
                withContext(NonCancellable + Dispatchers.IO) {
                    DaemonManager.reset()
                    DaemonManager.warmUp()
                        .onFailure { Log.w("SettingsActivity", "Daemon restart failed", it) }
                }
            } finally {
                applyingPermissions = false
            }
        }
    }

    fun requestPermissionChange(change: () -> Unit) {
        if (applyingPermissions) return
        if (SessionManager.getAllSessions().isNotEmpty()) {
            pendingPermissionChange = change
        } else {
            applyPermissionChange(change)
        }
    }

    LifecycleResumeEffect(Unit) {
        searchEngine = SearchEngines.current(context)
        adBlockEnabled = AdBlockSettings.isEnabled(context)
        userScriptCount = UserScriptStore.count(context)
        onPauseOrDispose { }
    }

    LaunchedEffect(shizukuPermissionGranted, applyingPermissions) {
        if (shizukuPermissionGranted && !applyingPermissions) {
            onShizukuPermissionHandled()
            if (shellEnabled && !DaemonManager.isRootAvailable()) {
                requestPermissionChange {}
            }
        }
    }

    fun updateRootEnabled(enabled: Boolean) {
        requestPermissionChange {
            rootEnabled = enabled
            prefs.edit().putBoolean("root_enabled", enabled).apply()
            DaemonManager.setRootEnabled(enabled)
        }
    }

    fun updateShellEnabled(enabled: Boolean) {
        requestPermissionChange {
            shellEnabled = enabled
            prefs.edit().putBoolean("shell_enabled", enabled).apply()
            DaemonManager.setShellEnabled(enabled)
            if (enabled && !DaemonManager.hasShizukuPermission()) {
                try {
                    rikka.shizuku.Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
                } catch (_: Exception) {
                    // Shizuku not installed — will fall through to direct mode
                }
            }
        }
    }

    val importGateTitle = stringResource(R.string.biometric_import_title)
    val exportGateTitle = stringResource(R.string.biometric_export_title)
    val gateSubtitle = stringResource(R.string.biometric_subtitle)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            SettingsSection(stringResource(R.string.settings_appearance))
            SettingsValueRow(
                title = stringResource(R.string.settings_color_scheme),
                value = stringResource(colorSchemeLabel(PaletteStore.current(context))),
                onClick = { showColorSchemeDialog = true },
            )
            SettingsDivider()
            SettingsToggleRow(
                title = stringResource(R.string.settings_amoled_black),
                description = stringResource(R.string.settings_amoled_black_desc),
                checked = amoledBlack,
                onCheckedChange = { enabled ->
                    amoledBlack = enabled
                    PaletteStore.setAmoled(context, enabled)
                },
            )
            SettingsDivider()

            SettingsSection(stringResource(R.string.settings_browse))
            SettingsValueRow(
                title = stringResource(R.string.settings_search_engine),
                value = searchEngine.label,
                onClick = {
                    context.startActivity(Intent(context, SearchEngineSettingsActivity::class.java))
                },
            )
            SettingsDivider()
            SettingsToggleRow(
                title = stringResource(R.string.settings_search_suggestions),
                description = stringResource(R.string.settings_search_suggestions_desc),
                checked = searchSuggestions,
                onCheckedChange = { enabled ->
                    searchSuggestions = enabled
                    SearchSettings.setSuggestionsEnabled(context, enabled)
                },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_adblock),
                value = stringResource(
                    if (adBlockEnabled) R.string.adblock_enabled else R.string.adblock_disabled,
                ),
                onClick = {
                    context.startActivity(Intent(context, AdBlockSettingsActivity::class.java))
                },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_userscripts),
                value = stringResource(R.string.userscripts_count, userScriptCount),
                onClick = {
                    context.startActivity(Intent(context, UserScriptSettingsActivity::class.java))
                },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_site_data),
                value = stringResource(R.string.settings_site_data_desc),
                onClick = {
                    context.startActivity(Intent(context, SiteDataActivity::class.java))
                },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_clear_data),
                value = stringResource(R.string.settings_clear_data_desc),
                onClick = {
                    context.startActivity(Intent(context, ClearSiteDataActivity::class.java))
                },
            )
            SettingsDivider()

            SettingsSection(stringResource(R.string.startup))
            SettingsToggleRow(
                title = stringResource(R.string.root_enabled),
                description = stringResource(R.string.root_enabled_desc),
                checked = rootEnabled,
                enabled = !applyingPermissions,
                onCheckedChange = ::updateRootEnabled,
            )
            SettingsDivider()
            SettingsToggleRow(
                title = stringResource(R.string.shell_enabled),
                description = stringResource(R.string.shell_enabled_desc),
                checked = shellEnabled,
                enabled = !applyingPermissions,
                onCheckedChange = ::updateShellEnabled,
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.custom_su),
                value = if (suPath.isNotBlank()) suPath
                else stringResource(R.string.custom_su_desc),
                enabled = !applyingPermissions,
                onClick = { showCustomSuDialog = true },
            )
            SettingsDivider()

            SettingsSection(stringResource(R.string.settings_container))
            SettingsToggleRow(
                title = stringResource(R.string.settings_pulse),
                description = stringResource(R.string.settings_pulse_desc),
                checked = pulseEnabled,
                onCheckedChange = { enabled ->
                    pulseEnabled = enabled
                    PulseSettings.setEnabled(context, enabled)
                },
            )
            SettingsDivider()
            SettingsToggleRow(
                title = stringResource(R.string.settings_pulse_mic),
                description = stringResource(R.string.settings_pulse_mic_desc),
                checked = pulseMicEnabled,
                enabled = pulseEnabled,
                onCheckedChange = { enabled ->
                    pulseMicEnabled = enabled
                    if (enabled && androidx.core.content.ContextCompat.checkSelfPermission(
                            context, android.Manifest.permission.RECORD_AUDIO
                        ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        (context as? android.app.Activity)?.requestPermissions(
                            arrayOf(android.Manifest.permission.RECORD_AUDIO), 200
                        )
                    }
                    PulseSettings.setMicEnabled(context, enabled)
                },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_pulse_buffer),
                value = "$pulseBufferMs ms",
                enabled = pulseEnabled,
                onClick = { showPulseBufferDialog = true },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_docker_hub_url),
                value = dockerHubUrl.ifBlank { stringResource(R.string.settings_docker_hub_url_desc) },
                onClick = { showDockerHubUrlDialog = true },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_docker_hub_key),
                value = if (dockerHubKey.isNotBlank()) "••••••••"
                else stringResource(R.string.settings_docker_hub_key_desc),
                onClick = { showDockerHubKeyDialog = true },
            )
            SettingsDivider()
            SettingsToggleRow(
                title = stringResource(R.string.settings_container_disable_selinux),
                description = stringResource(R.string.settings_container_disable_selinux_desc),
                checked = containerDisableSelinux,
                onCheckedChange = { disabled ->
                    containerDisableSelinux = disabled
                    prefs.edit().putBoolean("container_disable_selinux", disabled).apply()
                },
            )
            SettingsDivider()
            SettingsSection(stringResource(R.string.settings_remote))
            SettingsValueRow(
                title = stringResource(R.string.ssh_keys),
                value = stringResource(R.string.ssh_keys_desc),
                onClick = { context.startActivity(Intent(context, SshKeysActivity::class.java)) },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.ssh_trusted_hosts),
                value = stringResource(R.string.ssh_trusted_hosts_desc),
                onClick = { context.startActivity(Intent(context, SshTrustedHostsActivity::class.java)) },
            )
            SettingsDivider()
            SettingsSection(stringResource(R.string.settings_terminal))
            AgentSettingsItem()
            SettingsDivider()
            McpSettingsItem()
            SettingsDivider()
            SessionSettingsItem()
            SettingsDivider()

            fun pickerIntent(
                action: String,
                type: String,
                mimeTypes: Array<String>? = null,
                title: String? = null,
            ) = Intent(context, FilePickerActivity::class.java).apply {
                this.action = action
                this.type = type
                mimeTypes?.let { putExtra(Intent.EXTRA_MIME_TYPES, it) }
                title?.let { putExtra(Intent.EXTRA_TITLE, it) }
                addCategory(Intent.CATEGORY_OPENABLE)
            }

            fun storeFont(uri: Uri, editor: Boolean) {
                scope.launch {
                    val key = if (editor) EditorPreferences.FONT_KEY else "terminal_font"
                    val previous = prefs.getString(key, "").orEmpty()
                    val path = withContext(Dispatchers.IO) {
                        val displayName = PickerDocuments.pathOf(uri)?.substringAfterLast('/')
                            ?.takeIf { it.isNotBlank() } ?: "custom_font.ttf"
                        val root = File(context.filesDir, "fonts")
                        val dest = if (editor) File(root, "editor/$displayName")
                        else File(root, displayName)
                        dest.parentFile?.mkdirs()
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        }
                        // Drop the font this setting replaced. Older builds kept
                        // copies in cacheDir, which a cache clear silently lost.
                        if (previous.isNotEmpty() && previous != dest.absolutePath) {
                            val old = File(previous)
                            val owned = File(context.filesDir, "fonts").path + File.separator
                            val legacy = File(context.cacheDir, "fonts").path + File.separator
                            if (old.path.startsWith(owned) || old.path.startsWith(legacy)) old.delete()
                        }
                        dest.absolutePath
                    }
                    if (editor) editorFont = path else terminalFont = path
                    prefs.edit().putString(key, path).apply()
                }
            }

            val fontPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                result.data?.data?.let { storeFont(it, editor = false) }
            }
            val editorFontPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                result.data?.data?.let { storeFont(it, editor = true) }
            }
            val configImportLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                val uri = result.data?.data ?: return@rememberLauncherForActivityResult
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        runCatching {
                            val text = context.contentResolver.openInputStream(uri)
                                ?.bufferedReader()
                                ?.use { it.readText() }
                                ?: error("Cannot read configuration")
                            SettingsBackup.import(context, text).getOrThrow()
                        }.isSuccess
                    }
                    Toast.makeText(
                        context,
                        if (ok) R.string.settings_config_imported else R.string.settings_config_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (ok) (context as? android.app.Activity)?.recreate()
                }
            }
            val configExportLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                val uri = result.data?.data ?: return@rememberLauncherForActivityResult
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        runCatching {
                            val text = SettingsBackup.export(context)
                            context.contentResolver.openOutputStream(uri, "wt")?.use {
                                it.write(text.toByteArray())
                            } ?: error("Cannot write configuration")
                        }.isSuccess
                    }
                    Toast.makeText(
                        context,
                        if (ok) R.string.settings_config_exported else R.string.settings_config_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            SettingsValueRow(
                title = stringResource(R.string.settings_terminal_font),
                value = terminalFont.substringAfterLast('/').substringBeforeLast('.')
                    .ifBlank { stringResource(R.string.settings_terminal_font_desc) },
                onClick = {
                    fontPickerLauncher.launch(
                        pickerIntent(
                            Intent.ACTION_OPEN_DOCUMENT,
                            "font/*",
                            arrayOf("font/ttf", "font/otf", "font/collection"),
                        ),
                    )
                },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_terminal_font_size),
                value = terminalFontSize,
                onClick = { showTerminalFontSizeDialog = true },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_terminal_color_scheme),
                value = TerminalSchemeStore.current(context).displayName,
                onClick = { showTerminalColorSchemeDialog = true },
            )
            SettingsDivider()
            SettingsSection(stringResource(R.string.settings_editor))
            SettingsValueRow(
                title = stringResource(R.string.settings_editor_font),
                value = editorFont.substringAfterLast('/').substringBeforeLast('.')
                    .ifBlank { stringResource(R.string.settings_editor_font_desc) },
                onClick = {
                    editorFontPickerLauncher.launch(
                        pickerIntent(
                            Intent.ACTION_OPEN_DOCUMENT,
                            "font/*",
                            arrayOf("font/ttf", "font/otf", "font/collection"),
                        ),
                    )
                },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_editor_font_size),
                value = editorFontSize,
                onClick = { showEditorFontSizeDialog = true },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.editor_lsp_settings),
                value = stringResource(R.string.editor_lsp_settings_desc),
                onClick = {
                    context.startActivity(Intent(context, LspSettingsActivity::class.java))
                },
            )
            SettingsDivider()
            SettingsSection(stringResource(R.string.settings_config))
            SettingsValueRow(
                title = stringResource(R.string.settings_config_import),
                value = stringResource(R.string.settings_config_import_desc),
                onClick = {
                    BiometricGate.require(context, importGateTitle, gateSubtitle) {
                        configImportLauncher.launch(
                            pickerIntent(Intent.ACTION_OPEN_DOCUMENT, "application/json"),
                        )
                    }
                },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_config_export),
                value = stringResource(R.string.settings_config_export_desc),
                onClick = {
                    BiometricGate.require(context, exportGateTitle, gateSubtitle) {
                        configExportLauncher.launch(
                            pickerIntent(
                                Intent.ACTION_CREATE_DOCUMENT,
                                "application/json",
                                title = "file-manager-config.json",
                            ),
                        )
                    }
                },
            )
            SettingsDivider()
            SettingsSection(stringResource(R.string.settings_other))
            SettingsValueRow(
                title = stringResource(R.string.about),
                value = stringResource(R.string.about_desc),
                onClick = { showAboutDialog = true },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.open_source_licenses),
                value = stringResource(R.string.open_source_licenses_desc),
                onClick = onLicenses,
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.language),
                value = stringResource(
                    when (AppLocale.current(context)) {
                        AppLocale.ENGLISH -> R.string.language_english
                        AppLocale.CHINESE -> R.string.language_chinese
                        AppLocale.CHINESE_TRADITIONAL -> R.string.language_chinese_traditional
                        AppLocale.JAPANESE -> R.string.language_japanese
                        else -> R.string.language_system
                    },
                ),
                onClick = { showLanguageDialog = true },
            )
            SettingsDivider()
            SettingsValueRow(
                title = stringResource(R.string.settings_debug),
                value = stringResource(R.string.settings_debug_desc),
                onClick = {
                    throw RuntimeException("Debug exception triggered from settings")
                },
            )
        }
    }

    if (showAboutDialog) {
        AboutDialog(onDismiss = { showAboutDialog = false })
    }

    if (showLanguageDialog) {
        var selected by remember { mutableStateOf(AppLocale.current(context)) }
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text(stringResource(R.string.language)) },
            text = {
                Column {
                    listOf(
                        AppLocale.SYSTEM to R.string.language_system,
                        AppLocale.ENGLISH to R.string.language_english,
                        AppLocale.CHINESE to R.string.language_chinese,
                        AppLocale.CHINESE_TRADITIONAL to R.string.language_chinese_traditional,
                        AppLocale.JAPANESE to R.string.language_japanese,
                    ).forEach { (value, label) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { selected = value }
                        ) {
                            RadioButton(selected = selected == value, onClick = { selected = value })
                            Text(stringResource(label))
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showLanguageDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    showLanguageDialog = false
                    if (selected != AppLocale.current(context)) {
                        AppLocale.set(context, selected)
                        (context as? android.app.Activity)?.recreate()
                    }
                }) { Text(stringResource(R.string.confirm)) }
            },
        )
    }

    if (showColorSchemeDialog) {
        var selected by remember { mutableStateOf(PaletteStore.current(context)) }
        AlertDialog(
            onDismissRequest = { showColorSchemeDialog = false },
            title = { Text(stringResource(R.string.settings_color_scheme)) },
            text = {
                Column {
                    ColorPalette.entries.forEach { palette ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { selected = palette }
                        ) {
                            RadioButton(selected = selected == palette, onClick = { selected = palette })
                            Text(
                                stringResource(colorSchemeLabel(palette)),
                                modifier = Modifier.weight(1f)
                            )
                            PaletteSwatches(palette)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showColorSchemeDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    showColorSchemeDialog = false
                    PaletteStore.select(context, selected)
                }) { Text(stringResource(R.string.confirm)) }
            },
        )
    }

    if (showTerminalColorSchemeDialog) {
        var selected by remember { mutableStateOf(TerminalSchemeStore.current(context)) }
        AlertDialog(
            onDismissRequest = { showTerminalColorSchemeDialog = false },
            title = { Text(stringResource(R.string.settings_terminal_color_scheme)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TerminalScheme.entries.forEach { scheme ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { selected = scheme }
                        ) {
                            RadioButton(selected = selected == scheme, onClick = { selected = scheme })
                            Text(
                                scheme.displayName,
                                modifier = Modifier.weight(1f)
                            )
                            TerminalSchemeSwatches(scheme)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showTerminalColorSchemeDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    showTerminalColorSchemeDialog = false
                    TerminalSchemeStore.select(context, selected)
                }) { Text(stringResource(R.string.confirm)) }
            },
        )
    }

    if (pendingPermissionChange != null) {
        AlertDialog(
            onDismissRequest = { pendingPermissionChange = null },
            title = { Text(stringResource(R.string.permission_change_title)) },
            text = { Text(stringResource(R.string.permission_change_close_terminals)) },
            dismissButton = {
                TextButton(onClick = { pendingPermissionChange = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val change = pendingPermissionChange ?: return@TextButton
                    pendingPermissionChange = null
                    applyPermissionChange(change)
                }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }

    if (showCustomSuDialog) {
        SettingsInputDialog(
            title = stringResource(R.string.custom_su_dialog_title),
            label = stringResource(R.string.su_path),
            initialValue = suPath,
            onDismiss = { showCustomSuDialog = false },
            onConfirm = { path ->
                showCustomSuDialog = false
                if (path != suPath) {
                    requestPermissionChange {
                        suPath = path
                        prefs.edit().putString("su_path", path).apply()
                        DaemonManager.setSuPath(path)
                    }
                }
            },
        )
    }

    if (showDockerHubUrlDialog) {
        SettingsInputDialog(
            title = stringResource(R.string.settings_docker_hub_url),
            label = stringResource(R.string.settings_docker_hub_url_desc),
            initialValue = dockerHubUrl,
            onDismiss = { showDockerHubUrlDialog = false },
            onConfirm = { url ->
                dockerHubUrl = url
                prefs.edit().putString("docker_hub_url", url).apply()
                showDockerHubUrlDialog = false
            },
        )
    }

    if (showDockerHubKeyDialog) {
        SettingsInputDialog(
            title = stringResource(R.string.settings_docker_hub_key),
            label = stringResource(R.string.settings_docker_hub_url_desc),
            initialValue = dockerHubKey,
            onDismiss = { showDockerHubKeyDialog = false },
            onConfirm = { key ->
                dockerHubKey = key
                prefs.edit().putString("docker_hub_key", key).apply()
                showDockerHubKeyDialog = false
            },
        )
    }

    if (showPulseBufferDialog) {
        SettingsInputDialog(
            title = stringResource(R.string.settings_pulse_buffer),
            label = stringResource(R.string.settings_pulse_buffer_desc),
            initialValue = pulseBufferMs.toString(),
            onDismiss = { showPulseBufferDialog = false },
            onConfirm = { text ->
                pulseBufferMs = text.trim().toIntOrNull()
                    ?.coerceIn(PulseManager.MIN_BUFFER_MS, PulseManager.MAX_BUFFER_MS)
                    ?: pulseBufferMs
                PulseSettings.setBufferMs(context, pulseBufferMs)
                showPulseBufferDialog = false
            },
        )
    }

    if (showTerminalFontSizeDialog) {
        SettingsInputDialog(
            title = stringResource(R.string.settings_terminal_font_size),
            label = stringResource(R.string.settings_terminal_font_size_desc),
            initialValue = terminalFontSize,
            filter = { value -> value.filter { it.isDigit() } },
            onDismiss = { showTerminalFontSizeDialog = false },
            onConfirm = { value ->
                val size = value.toIntOrNull()?.coerceIn(8, 128) ?: 9
                terminalFontSize = size.toString()
                prefs.edit().putInt("terminal_font_size", size).apply()
                showTerminalFontSizeDialog = false
            },
        )
    }

    if (showEditorFontSizeDialog) {
        SettingsInputDialog(
            title = stringResource(R.string.settings_editor_font_size),
            label = stringResource(R.string.settings_editor_font_size_desc),
            initialValue = editorFontSize,
            filter = { value -> value.filter { it.isDigit() } },
            onDismiss = { showEditorFontSizeDialog = false },
            onConfirm = { value ->
                val size = value.toIntOrNull()
                    ?.coerceIn(EditorPreferences.MIN_FONT_SIZE, EditorPreferences.MAX_FONT_SIZE)
                    ?: EditorPreferences.DEFAULT_FONT_SIZE
                editorFontSize = size.toString()
                prefs.edit().putInt(EditorPreferences.FONT_SIZE_KEY, size).apply()
                showEditorFontSizeDialog = false
            },
        )
    }

}

private fun colorSchemeLabel(palette: ColorPalette): Int = when (palette) {
    ColorPalette.Indigo -> R.string.color_scheme_indigo
    ColorPalette.Sage -> R.string.color_scheme_sage
    ColorPalette.Rose -> R.string.color_scheme_rose
    ColorPalette.Amber -> R.string.color_scheme_amber
    ColorPalette.Graphite -> R.string.color_scheme_graphite
}

// Three accent dots preview a palette without needing a full card.
@Composable
private fun PaletteSwatches(palette: ColorPalette) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val scheme = if (dark) palette.darkColors() else palette.lightColors()
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(scheme.primary, scheme.tertiary, scheme.secondary).forEach { color ->
            Box(
                Modifier
                    .size(16.dp)
                    .background(color, CircleShape)
            )
        }
    }
}

// A miniature terminal cell: the scheme's background with its key ANSI colours.
@Composable
private fun TerminalSchemeSwatches(scheme: TerminalScheme) {
    val palette = scheme.palette()
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
            .background(Color(palette.background), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        listOf(
            palette.ansi[1], // red
            palette.ansi[2], // green
            palette.ansi[3], // yellow
            palette.ansi[4], // blue
            palette.foreground,
        ).forEach { color ->
            Box(
                Modifier
                    .size(8.dp)
                    .background(Color(color), CircleShape)
            )
        }
    }
}
