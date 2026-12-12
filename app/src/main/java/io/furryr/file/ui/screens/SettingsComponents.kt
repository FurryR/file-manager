package io.furryr.file.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import io.furryr.file.addon.api.HostPicker
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.furryr.file.AddonHost
import io.furryr.file.R
import io.furryr.file.ui.util.errorText
import io.furryr.file.addon.ActionContext
import io.furryr.file.addon.AddonRegistry
import io.furryr.file.addon.ConfigEntry
import io.furryr.file.addon.ConfigType
import io.furryr.file.addon.DescribedAction
import io.furryr.file.addon.SettingsActionEntry
import kotlinx.coroutines.launch

@Composable
internal fun SettingsSection(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

/**
 * One settings row: a title, an optional summary and an optional trailing switch.
 * A row is clickable when it has an action or a switch.
 */
@Composable
internal fun SettingsRow(
    title: String,
    summary: String? = null,
    checked: Boolean? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    descriptionColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: (() -> Unit)? = null,
    onCheckedChange: ((Boolean) -> Unit)? = null,
) {
    val toggle = checked != null && onCheckedChange != null
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled && (onClick != null || toggle)) {
                if (toggle) onCheckedChange?.invoke(!checked!!) else onClick?.invoke()
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (destructive) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = descriptionColor,
                )
            }
        }
        if (toggle) {
            Switch(
                checked = checked!!,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
            )
        }
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
}

/** Config and action rows share one priority order, including host sections. */
@Composable
internal fun AddonSettingsSection(categoryId: String) {
    val registry = if (AddonHost.isInstalled) AddonHost.runtime.registry else null ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(categoryId) {
        revision++
        onPauseOrDispose { }
    }
    val registryRevision = AddonHost.registryRevision
    val entries = remember(revision, categoryId, context, registryRevision) {
        registry.settingsEntries(categoryId).filter {
            it !is SettingsActionEntry || it.action.state(ActionContext(context, scope)).visible
        }
    }
    if (entries.isEmpty()) return
    val category = remember(categoryId, registryRevision) {
        registry.categories().firstOrNull { it.id == categoryId }
    }
    SettingsSection(category?.label?.invoke() ?: categoryId)
    entries.forEachIndexed { index, entry ->
        when (entry) {
            is ConfigEntry -> key(entry.addonId, entry.field.key) {
                AddonConfigRow(registry, entry) { revision++ }
            }
            is SettingsActionEntry -> key(entry.action.id) {
                val action = entry.action
                SettingsRow(
                    title = action.label,
                    summary = (action as? DescribedAction)?.description,
                    onClick = {
                        scope.launch {
                            action.invoke(ActionContext(context, scope))
                            revision++
                        }
                    },
                )
            }
        }
        if (index < entries.lastIndex) SettingsDivider()
    }
}

@Composable
private fun AddonConfigRow(registry: AddonRegistry, entry: ConfigEntry, onChanged: () -> Unit) {
    val field = entry.field
    val label = field.label()
    val summary = field.summary?.invoke()
    val value = entry.value ?: ""
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showDialog by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(value) }
    var choice by remember { mutableStateOf(value) }
    var confirmMessage by remember { mutableStateOf<String?>(null) }
    var pendingValue by remember { mutableStateOf<Pair<Boolean, String?>?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun persist(next: String?) {
        scope.launch {
            saving = true
            try {
                registry.setConfigValue(entry.addonId, field.key, next).fold(
                    onSuccess = { onChanged() },
                    onFailure = { failure ->
                        Toast.makeText(
                            context,
                            context.getString(R.string.settings_config_failed) + ": " + context.errorText(failure),
                            Toast.LENGTH_LONG,
                        ).show()
                    },
                )
            } finally {
                saving = false
            }
        }
    }

    fun save(next: String?) {
        val normalized = if (field.type == ConfigType.INTEGER) {
            val number = next?.trim()?.toLongOrNull()
            if (number == null) next else number.coerceIn(
                field.min ?: Long.MIN_VALUE,
                field.max ?: Long.MAX_VALUE,
            ).toString()
        } else {
            next
        }
        scope.launch {
            val question = registry.confirmConfig(entry.addonId, field.key)
            if (question == null) {
                persist(normalized)
            } else {
                pendingValue = true to normalized
                confirmMessage = question
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        HostPicker.OpenDocument(),
    ) { uri -> uri?.let { save(it.toString()) } }

    val confirmed = pendingValue
    if (confirmMessage != null && confirmed != null) {
        AlertDialog(
            onDismissRequest = {
                confirmMessage = null
                pendingValue = null
            },
            title = { Text(label) },
            text = { Text(confirmMessage!!) },
            dismissButton = {
                TextButton(onClick = {
                    confirmMessage = null
                    pendingValue = null
                }) { Text(stringResource(R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    val next = confirmed.second
                    confirmMessage = null
                    pendingValue = null
                    persist(next)
                }) { Text(stringResource(R.string.confirm)) }
            },
        )
    }

    when (field.type) {
        ConfigType.TOGGLE -> SettingsRow(
            title = label,
            summary = summary,
            checked = value == "true",
            onCheckedChange = { save(it.toString()) },
        )

        ConfigType.CHOICE -> SettingsRow(
            title = label,
            summary = field.options.firstOrNull { it.id == value }?.label?.invoke() ?: summary,
            onClick = {
                choice = value
                showDialog = true
            },
        )

        ConfigType.TEXT, ConfigType.SECRET, ConfigType.INTEGER -> SettingsRow(
            title = label,
            summary = when {
                field.type == ConfigType.SECRET && value.isNotEmpty() -> "••••••"
                value.isEmpty() -> summary
                field.type == ConfigType.INTEGER && field.unit != null -> "$value ${field.unit}"
                else -> value
            },
            onClick = {
                text = value
                showDialog = true
            },
        )

        ConfigType.FILE -> SettingsRow(
            title = label,
            summary = value.takeUnless { it.startsWith("content:") }.orEmpty()
                .substringAfterLast('/').ifBlank { summary.orEmpty() },
            enabled = !saving,
            onClick = { filePicker.launch(field.mimeTypes.toTypedArray()) },
        )

        ConfigType.ACTION -> SettingsRow(
            title = label,
            summary = summary,
        )
    }

    if (!showDialog) return
    when (field.type) {
        ConfigType.CHOICE -> AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(label) },
            text = {
                Column {
                    field.options.forEach { option ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { choice = option.id },
                        ) {
                            RadioButton(selected = choice == option.id, onClick = { choice = option.id })
                            Text(option.label())
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showDialog = false
                    save(choice)
                }) { Text(stringResource(R.string.confirm)) }
            },
        )

        else -> AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(label) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text(summary.orEmpty()) },
                )
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showDialog = false
                    save(text)
                }) { Text(stringResource(R.string.confirm)) }
            },
        )
    }
}
