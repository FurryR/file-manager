package io.furryr.addon.remote

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Protocol inputs drawn by the remote addon for its own add wizard. */
@Composable
internal fun RemoteForm(protocol: RemoteProtocol, values: MutableMap<String, String?>) {
    LaunchedEffect(protocol) {
        if (protocol.defaultPort != null && values["port"].isNullOrBlank()) {
            values["port"] = protocol.defaultPort.toString()
        }
        if (protocol.startDirectory && values["basePath"].isNullOrBlank()) values["basePath"] = "/"
        if (values["identityId"] == null) values["identityId"] = ""
        if (protocol.token && values["token"] == null) values["token"] = ""
    }
    RemoteField(values, "name", RemoteStrings.text("remote_name"))
    if (protocol.endpoint) {
        RemoteField(values, "endpoint", RemoteStrings.text("remote_endpoint"))
    } else {
        RemoteField(values, "host", RemoteStrings.text("remote_host"))
    }
    if (protocol.defaultPort != null) {
        RemoteField(values, "port", RemoteStrings.text("remote_port"), numeric = true)
    }
    RemoteField(values, "username", RemoteStrings.text("remote_username"))
    IdentityPicker(
        allowKey = protocol.allowPrivateKey,
        selectedId = values["identityId"].orEmpty(),
        onSelected = { values["identityId"] = it },
    )
    if (protocol.token) {
        RemoteField(values, "token", RemoteStrings.text("remote_token_label"), secret = true)
    }
    if (protocol.startDirectory) {
        RemoteField(values, "basePath", RemoteStrings.text("remote_start_directory"))
    }
}

@Composable
private fun RemoteField(
    values: MutableMap<String, String?>,
    key: String,
    label: String,
    numeric: Boolean = false,
    secret: Boolean = false,
) {
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = values[key].orEmpty(),
        onValueChange = { input -> values[key] = if (numeric) input.filter(Char::isDigit) else input },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IdentityPicker(allowKey: Boolean, selectedId: String, onSelected: (String) -> Unit) {
    var identities by remember { mutableStateOf(emptyList<RemoteSecrets.Identity>()) }
    var revision by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<RemoteSecrets.Identity?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(allowKey, revision) {
        identities = withContext(Dispatchers.IO) {
            RemoteSecrets.identities().filter { allowKey || !it.usesPrivateKey }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(8.dp))
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
            OutlinedTextField(
                value = identities.firstOrNull { it.id == selectedId }?.name
                    ?: RemoteStrings.text(
                        if (selectedId.isBlank()) "ssh_key_none" else "ssh_key_missing",
                    ),
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                label = { Text(RemoteStrings.text("remote_identity")) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable),
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(RemoteStrings.text("ssh_key_none")) },
                    onClick = {
                        onSelected("")
                        expanded = false
                    },
                )
                identities.forEach { identity ->
                    DropdownMenuItem(
                        text = { Text(identity.name) },
                        onClick = {
                            onSelected(identity.id)
                            expanded = false
                        },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(RemoteStrings.text("identity_add")) },
                    onClick = {
                        expanded = false
                        editing = RemoteSecrets.Identity(name = "")
                    },
                )
            }
        }
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }

    editing?.let { initial ->
        IdentityEditorDialog(
            initial = initial,
            allowKey = allowKey,
            onDismiss = { editing = null },
            onSave = { identity ->
                editing = null
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { RemoteSecrets.putIdentity(identity) } }
                        .onSuccess {
                            revision++
                            onSelected(identity.id)
                        }
                        .onFailure { error = it.message ?: RemoteStrings.text("identity_store_failed") }
                }
            },
        )
    }
}
