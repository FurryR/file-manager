package io.furryr.addon.container

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.furryr.addon.container.api.ContainerBackend
import io.furryr.file.addon.App
import io.furryr.file.addon.api.AddonThemed
import io.furryr.file.container.ContainerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * New-container dialog, created and shown entirely by this addon.
 *
 * The shell entry is just the action that calls [show]; no host dialog registry
 * or activity is involved.
 */
internal object ContainerCreateDialog {
    fun show(app: App, context: Context) {
        val host = activityContext(context)
        val dialog = ComponentDialog(host)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        // The Material dialog is drawn by the Composable itself.
        dialog.window?.setDimAmount(0f)
        val view = ComposeView(dialog.context)
        view.setContent {
            val prefs = app.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            AddonThemed(prefs.getBoolean("dark_theme", true)) {
                Content(app) { dialog.dismiss() }
            }
        }
        dialog.setContentView(view)
        dialog.show()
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
        val scope = rememberCoroutineScope()
        var name by remember { mutableStateOf("") }
        var image by remember { mutableStateOf("library/alpine:latest") }
        val rootAvailable = ContainerServices.daemon.isRootAvailable()
        var chroot by remember { mutableStateOf(rootAvailable) }
        var busy by remember { mutableStateOf(false) }
        var progress by remember { mutableStateOf(0f) }
        var error by remember { mutableStateOf<String?>(null) }

        fun create() {
            if (busy || name.isBlank() || image.isBlank()) return
            busy = true
            error = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    ContainerManager.createContainer(
                        context = app.context,
                        name = name.trim(),
                        imageRef = image.trim(),
                        backend = if (chroot) ContainerBackend.CHROOT else ContainerBackend.PROOT,
                        progress = { current, total ->
                            progress = if (total > 0) {
                                (current.toFloat() / total).coerceIn(0f, 1f)
                            } else 0f
                        },
                    )
                }
                busy = false
                result.onSuccess { close() }
                    .onFailure { error = it.message ?: it.javaClass.simpleName }
            }
        }

        AlertDialog(
            onDismissRequest = { if (!busy) close() },
            title = { Text(app.text("wizard_create")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(app.text("wizard_pull_desc"))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(app.text("wizard_name_label")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = image,
                        onValueChange = { image = it },
                        label = { Text(app.text("wizard_image_label")) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        app.text("wizard_backend_label"),
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = chroot,
                            enabled = rootAvailable,
                            onClick = { chroot = true },
                        )
                        Column {
                            Text(
                                app.text("wizard_backend_chroot"),
                                color = if (rootAvailable) {
                                    androidx.compose.material3.MaterialTheme.colorScheme.onSurface
                                } else {
                                    androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Text(
                                app.text("wizard_backend_chroot_desc"),
                                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = !chroot,
                            enabled = !busy,
                            onClick = { chroot = false },
                        )
                        Column {
                            Text(app.text("wizard_backend_proot"))
                            Text(
                                app.text("wizard_backend_proot_desc"),
                                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (!rootAvailable) {
                        Text(
                            app.text("wizard_backend_no_root"),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 48.dp, top = 4.dp),
                        )
                    }
                    if (busy) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(app.text("wizard_creating"))
                    }
                    error?.let {
                        Text(
                            it,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = close) {
                    Text(app.text("cancel"))
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && name.isNotBlank() && image.isNotBlank(),
                    onClick = ::create,
                ) {
                    Text(app.text("wizard_create_button"))
                }
            },
        )
    }
}
