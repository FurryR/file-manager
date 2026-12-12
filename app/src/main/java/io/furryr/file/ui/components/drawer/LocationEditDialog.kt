package io.furryr.file.ui.components.drawer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.ui.util.errorText
import io.furryr.file.core.LocationEntry
import io.furryr.file.addon.api.location.LocationEditing
import io.furryr.file.addon.api.location.LocationForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one edit dialog for a provider-owned location row: renaming and every
 * other field live here, so the drawer never offers two separate actions.
 *
 * The shell owns the frame, the save button and the failure text; every field,
 * identity picker and secret is drawn by the provider through
 * [LocationEditing]. A row whose provider ships no form (a live container)
 * falls back to editing its name through [LocationEntry.actions].
 */
@Composable
internal fun LocationEditDialog(
    entry: LocationEntry,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val editing = entry.provider as? LocationEditing
    if (editing == null) {
        RenameOnlyDialog(entry, onDismiss, onSaved)
        return
    }
    var form by remember(entry.provider, entry.id) { mutableStateOf<LocationForm?>(null) }
    val values = remember(entry.provider, entry.id) { mutableStateMapOf<String, String?>() }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(entry.provider, entry.id) {
        val loaded = runCatching {
            withContext(Dispatchers.IO) { editing.editForm(entry.id) }
        }.getOrNull()
        if (loaded == null) {
            onDismiss()
            return@LaunchedEffect
        }
        form = loaded.form
        values.putAll(loaded.values)
    }

    val currentForm = form ?: return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(currentForm.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (currentForm.description.isNotBlank()) {
                    Text(
                        currentForm.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                currentForm.Form(values)
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    saving = true
                    error = null
                    val submitted = values.toMap()
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            editing.saveEdit(entry.id, submitted)
                        }
                        saving = false
                        result.onSuccess { onSaved() }.onFailure {
                            error = context.errorText(it, R.string.location_invalid)
                        }
                    }
                },
                enabled = !saving,
            ) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** Name-only edit for a row whose provider ships no form. */
@Composable
private fun RenameOnlyDialog(
    entry: LocationEntry,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val actions = entry.actions
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var name by remember(entry.id) { mutableStateOf(entry.title) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_location_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.name_label)) },
                )
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    saving = true
                    error = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            actions?.rename(name.ifBlank { entry.title })
                                ?: Result.failure(UnsupportedOperationException())
                        }
                        saving = false
                        result.onSuccess { onSaved() }.onFailure {
                            error = context.errorText(it)
                        }
                    }
                },
                enabled = !saving,
            ) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
