package io.furryr.file.ui.components

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.furryr.file.AppRuntime
import io.furryr.file.R
import io.furryr.file.ftp.FtpServerManager
import io.furryr.file.picker.FilePickerActivity
import io.furryr.file.picker.PickerDocuments
import io.furryr.file.ui.icons.Icons
import kotlinx.coroutines.launch

/**
 * Tools → FTP server. Pick a folder, then start the server that shares it over
 * the local network. The server keeps running from
 * [io.furryr.file.ftp.FtpServerService] after this dialog closes, so the state
 * lives in [FtpServerManager].
 */
@Composable
internal fun FtpServerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val world = remember { AppRuntime.appWorld(context) }
    val clipboard = LocalClipboardManager.current
    var path by remember { mutableStateOf(FtpServerManager.status.path) }
    var status by remember { mutableStateOf(FtpServerManager.status) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val listener: () -> Unit = { status = FtpServerManager.status }
        FtpServerManager.addListener(listener)
        onDispose { FtpServerManager.removeListener(listener) }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK }
        val picked = uri?.let(PickerDocuments::pathOf)
        if (picked != null) {
            path = picked
            error = null
        }
    }

    fun start() {
        if (busy) return
        val candidate = path.trim()
        if (candidate.isEmpty()) {
            error = context.getString(R.string.ftp_server_no_folder)
            return
        }
        busy = true
        error = null
        scope.launch {
            val result = FtpServerManager.start(
                context,
                world.vfs,
                candidate,
                status.port.takeIf { it > 0 } ?: FtpServerManager.DEFAULT_PORT,
            )
            result.onSuccess { status = it }.onFailure { error = it.message ?: it.toString() }
            busy = false
        }
    }

    fun stop() {
        FtpServerManager.stop()
        status = FtpServerManager.status
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ftp_server_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable {
                            folderPicker.launch(Intent(context, FilePickerActivity::class.java).apply {
                                action = Intent.ACTION_OPEN_DOCUMENT_TREE
                                addCategory(Intent.CATEGORY_DEFAULT)
                            })
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.ftp_server_folder),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            path.ifBlank { stringResource(R.string.ftp_server_no_folder) },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (status.running) {
                    Spacer(Modifier.height(8.dp))
                    val address = stringResource(
                        R.string.ftp_server_address,
                        status.address ?: "0.0.0.0",
                        status.port,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable {
                                clipboard.setText(AnnotatedString(address))
                                android.widget.Toast.makeText(
                                    context,
                                    context.getString(R.string.toast_copied, address),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Link,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            address,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.ftp_server_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = !busy, onClick = ::start) {
                    Text(
                        stringResource(
                            if (status.running) R.string.ftp_server_restart else R.string.ftp_server_start,
                        ),
                    )
                }
                if (status.running) {
                    TextButton(onClick = ::stop) {
                        Text(
                            stringResource(R.string.ftp_server_stop),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
