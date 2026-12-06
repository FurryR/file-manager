package io.furryr.addon.ftp

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.ComponentDialog
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.furryr.addon.ftp.api.FtpServerStatus
import io.furryr.file.addon.App
import io.furryr.file.addon.api.AddonThemed
import io.furryr.file.addon.api.HostPicker
import kotlinx.coroutines.launch

/** FTP server dialog, created and shown entirely by this addon. */
internal object FtpServerDialog {
    fun show(app: App, context: Context) {
        val host = activityContext(context)
        val dialog = ComponentDialog(host)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        // The Material dialog is drawn by the Composable itself.
        dialog.window?.setDimAmount(0f)
        val view = ComposeView(dialog.context)
        view.setContent {
            val registry = LocalContext.current as? ActivityResultRegistryOwner
            if (registry != null) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                    DialogBody(app, dialog)
                }
            } else {
                DialogBody(app, dialog)
            }
        }
        dialog.setContentView(view)
        dialog.show()
    }

    @Composable
    private fun DialogBody(app: App, dialog: ComponentDialog) {
        val prefs = app.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        AddonThemed(prefs.getBoolean("dark_theme", true)) {
            Content(app) { dialog.dismiss() }
        }
    }

    private fun activityContext(context: Context): Context {
        var current: Context = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return context
    }

    @Composable
    private fun Content(app: App, close: () -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val clipboard = LocalClipboardManager.current
        val api = FtpServerAddon.ServerApi
        fun status() = api.status()

        var path by remember { mutableStateOf(status().path) }
        var current by remember { mutableStateOf(status()) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }

        DisposableEffect(Unit) {
            val listener: () -> Unit = { current = status() }
            api.addListener(listener)
            onDispose { api.removeListener(listener) }
        }

        val folderPicker = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val picked = result.data
                ?.takeIf { result.resultCode == Activity.RESULT_OK }
                ?.getStringExtra(HostPicker.EXTRA_PATH)
            if (picked != null) {
                path = picked
                error = null
            }
        }

        fun start() {
            if (busy) return
            val candidate = path.trim()
            if (candidate.isEmpty()) {
                error = app.text("ftp_server_no_folder")
                return
            }
            val files = FtpWorld.vfs
            if (files == null) {
                error = "The file world is not ready"
                return
            }
            busy = true
            error = null
            scope.launch {
                val result = api.start(
                    files,
                    candidate,
                    current.port.takeIf { it > 0 } ?: api.defaultPort,
                )
                result.onSuccess { current = it }.onFailure { error = it.message ?: it.toString() }
                busy = false
            }
        }

        fun stop() {
            api.stop()
            current = status()
        }

        AlertDialog(
            onDismissRequest = close,
            title = { Text(app.text("ftp_server_title")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        app.text("ftp_server_folder"),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                        path.ifBlank { app.text("ftp_server_no_folder") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                folderPicker.launch(
                                    HostPicker.intent(app.context.packageName, Intent.ACTION_OPEN_DOCUMENT_TREE)
                                        .apply { addCategory(Intent.CATEGORY_DEFAULT) },
                                )
                            }
                            .padding(vertical = 8.dp),
                    )
                    if (current.running) {
                        val address = app.text(
                            "ftp_server_address",
                            current.address ?: "0.0.0.0",
                            current.port,
                        )
                        Text(
                            address,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    clipboard.setText(AnnotatedString(address))
                                }
                                .padding(vertical = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        app.text("ftp_server_help"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !busy, onClick = ::start) {
                        Text(
                            app.text(
                                if (current.running) "ftp_server_restart" else "ftp_server_start",
                            ),
                        )
                    }
                    if (current.running) {
                        TextButton(onClick = ::stop) {
                            Text(
                                app.text("ftp_server_stop"),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = close) { Text(app.text("cancel")) }
            },
        )
    }
}
