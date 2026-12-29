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
import io.furryr.file.addon.api.HostPicker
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
import io.furryr.file.R
import io.furryr.file.AppLocale
import io.furryr.file.AddonHost
import io.furryr.file.picker.PickerDocuments
import io.furryr.file.settings.BiometricGate
import io.furryr.file.settings.SettingsBackup
import io.furryr.file.settings.ShellSettings
import io.furryr.file.ui.theme.FileManagerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File


class SettingsActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            val darkTheme = remember { prefs.getBoolean("dark_theme", true) }
            FileManagerTheme(darkTheme = darkTheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SettingsMainPage(
                        onBack = { finish() },
                        onLicenses = { startActivity(Intent(this, LicensesActivity::class.java)) },
                    )
                }
            }
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsMainPage(
    onBack: () -> Unit,
    onLicenses: () -> Unit,
) {
    val context = LocalContext.current
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showColorSchemeDialog by remember { mutableStateOf(false) }
    var amoledBlack by remember { mutableStateOf(PaletteStore.amoled(context)) }
    var autoHideAddressBar by remember { mutableStateOf(ShellSettings.autoHideAddressBar(context)) }
    var showAboutDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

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
            SettingsRow(
                title = stringResource(R.string.settings_color_scheme),
                summary = stringResource(colorSchemeLabel(PaletteStore.current(context))),
                onClick = { showColorSchemeDialog = true },
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_amoled_black),
                summary = stringResource(R.string.settings_amoled_black_desc),
                checked = amoledBlack,
                onCheckedChange = { enabled ->
                    amoledBlack = enabled
                    PaletteStore.setAmoled(context, enabled)
                },
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_auto_hide_address_bar),
                summary = stringResource(R.string.settings_auto_hide_address_bar_desc),
                checked = autoHideAddressBar,
                onCheckedChange = { enabled ->
                    autoHideAddressBar = enabled
                    ShellSettings.setAutoHideAddressBar(context, enabled)
                },
            )
            SettingsDivider()

            val addonRegistry = if (AddonHost.isInstalled) AddonHost.runtime.registry else null
            addonRegistry?.categories()?.forEachIndexed { index, category ->
                if (index > 0) SettingsDivider()
                AddonSettingsSection(category.id)
            }

            val configImportLauncher = rememberLauncherForActivityResult(
                HostPicker.OpenDocument()
            ) { uri ->
                uri ?: return@rememberLauncherForActivityResult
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
                HostPicker.CreateDocument("application/json")
            ) { uri ->
                uri ?: return@rememberLauncherForActivityResult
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
            SettingsDivider()
            SettingsSection(stringResource(R.string.settings_config))
            SettingsRow(
                title = stringResource(R.string.settings_config_import),
                summary = stringResource(R.string.settings_config_import_desc),
                onClick = {
                    BiometricGate.require(context, importGateTitle, gateSubtitle) {
                        configImportLauncher.launch(arrayOf("application/json"))
                    }
                },
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_config_export),
                summary = stringResource(R.string.settings_config_export_desc),
                onClick = {
                    BiometricGate.require(context, exportGateTitle, gateSubtitle) {
                        configExportLauncher.launch("file-manager-config.json")
                    }
                },
            )
            SettingsDivider()
            SettingsSection(stringResource(R.string.settings_other))
            SettingsRow(
                title = stringResource(R.string.about),
                summary = stringResource(R.string.about_desc),
                onClick = { showAboutDialog = true },
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.open_source_licenses),
                summary = stringResource(R.string.open_source_licenses_desc),
                onClick = onLicenses,
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.language),
                summary = stringResource(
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
            SettingsRow(
                title = stringResource(R.string.addons),
                summary = stringResource(R.string.addons_desc),
                onClick = { context.startActivity(Intent(context, AddonsActivity::class.java)) },
            )
            SettingsDivider()
            SettingsRow(
                title = stringResource(R.string.settings_debug),
                summary = stringResource(R.string.settings_debug_desc),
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
