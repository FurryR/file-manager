package io.furryr.file.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.furryr.file.R
import io.furryr.file.provider.remote.AlistDirectoryPasswordRequired
import io.furryr.file.provider.remote.AlistDirectoryPasswords

/**
 * Ask for the AList directory password a failed operation reported.
 *
 * The answer is remembered in [AlistDirectoryPasswords] for this process only,
 * so a retry reaches the directory without writing the secret to the connection
 * record. A second failure is reported to the caller unchanged.
 */
suspend fun askAlistDirectoryPassword(
    failure: Throwable,
    capture: (suspend (AlistDirectoryPasswordRequired) -> String?)?,
): String? {
    val required = failure as? AlistDirectoryPasswordRequired ?: return null
    val entered = capture?.invoke(required) ?: return null
    if (entered.isBlank()) return null
    AlistDirectoryPasswords.put(required.locationId, required.directory, entered)
    return entered
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DirectoryPasswordDialog(
    directory: String,
    onResult: (String?) -> Unit,
) {
    var value by remember(directory) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { onResult(null) },
        title = { Text(stringResource(R.string.remote_directory_password_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.remote_directory_password_message, directory),
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = value.isNotEmpty(),
                onClick = { onResult(value) },
            ) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = { onResult(null) }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
