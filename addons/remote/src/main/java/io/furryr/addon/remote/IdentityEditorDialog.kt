package io.furryr.addon.remote

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import io.furryr.file.addon.api.HostPicker
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream

private const val MAX_KEY_BYTES = 512 * 1024

/**
 * Add or edit one identity. `allowKey` is false for protocols that only accept
 * password authentication; a private-key identity cannot be created there.
 */
@Composable
internal fun IdentityEditorDialog(
    initial: RemoteSecrets.Identity,
    allowKey: Boolean,
    onDismiss: () -> Unit,
    onSave: (RemoteSecrets.Identity) -> Unit,
) {
    val context = LocalContext.current
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var useKey by remember(initial.id) { mutableStateOf(allowKey && initial.usesPrivateKey) }
    var password by remember(initial.id) { mutableStateOf(initial.password) }
    var body by remember(initial.id) { mutableStateOf(initial.privateKey) }
    var passphrase by remember(initial.id) { mutableStateOf(initial.passphrase) }
    var error by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(HostPicker.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { readText(context, uri) }
            .onSuccess { text ->
                body = text
                if (name.isBlank()) {
                    name = displayName(context, uri)?.substringAfterLast('/')
                        ?.substringBeforeLast('.')
                        .orEmpty()
                }
            }
            .onFailure { error = it.message ?: RemoteStrings.text("identity_key_unreadable") }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(RemoteStrings.text(if (initial.name.isBlank()) "identity_add" else "remote_edit_identity"))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(RemoteStrings.text("identity_type"), style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = !useKey, onClick = { useKey = false })
                    Text(RemoteStrings.text("identity_password"))
                }
                if (allowKey) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = useKey, onClick = { useKey = true })
                        Text(RemoteStrings.text("identity_private_key"))
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(RemoteStrings.text("identity_name")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (useKey) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = { Text(RemoteStrings.text("identity_private_key")) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text(RemoteStrings.text("identity_passphrase")) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = { picker.launch(arrayOf("*/*")) }) {
                        Text(RemoteStrings.text("identity_import_key"))
                    }
                } else {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(RemoteStrings.text("identity_password")) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(RemoteStrings.text("cancel")) }
        },
        confirmButton = {
            TextButton(onClick = {
                val value = RemoteSecrets.Identity(
                    id = initial.id,
                    name = name.trim(),
                    password = if (useKey) "" else password,
                    privateKey = if (useKey) body else "",
                    passphrase = if (useKey) passphrase else "",
                )
                when {
                    value.name.isBlank() -> error = RemoteStrings.text("remote_identity_name_required")
                    value.password.isBlank() && !value.usesPrivateKey ->
                        error = RemoteStrings.text("remote_identity_secret_required")
                    else -> onSave(value)
                }
            }) { Text(RemoteStrings.text("confirm")) }
        },
    )
}

private fun displayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

private fun readText(context: Context, uri: Uri): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    context.contentResolver.openInputStream(uri)?.use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (output.size() + read > MAX_KEY_BYTES) {
                throw IllegalArgumentException(RemoteStrings.text("identity_key_too_large"))
            }
            output.write(buffer, 0, read)
        }
    } ?: throw java.io.IOException(RemoteStrings.text("identity_key_unreadable"))
    return output.toString(Charsets.UTF_8.name())
}
