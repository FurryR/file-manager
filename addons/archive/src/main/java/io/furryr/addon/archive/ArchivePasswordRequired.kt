package io.furryr.addon.archive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.App
import io.furryr.file.addon.api.RendererContext
import io.furryr.file.addon.api.RendererErrorPresentation
import io.furryr.file.core.exception.PresentableException

internal class ArchivePasswordRequired(
    app: App,
    name: String,
    rejected: Boolean,
    accept: (String) -> Unit,
) : PresentableException(app.text(if (rejected) "archive_wrong_password" else "archive_locked", name)) {
    override val presentation = object : RendererErrorPresentation(message.orEmpty()) {
        @Composable
        override fun Content(ctx: RendererContext, retry: () -> Unit) {
            var attempt by remember(this) { mutableIntStateOf(0) }
            LaunchedEffect(this, attempt) {
                val value = ctx.popup<String> { resolve ->
                    var password by remember { mutableStateOf("") }
                    AlertDialog(
                        onDismissRequest = { resolve("") },
                        title = { Text(text.orEmpty()) },
                        text = { PasswordField(app.text("archive_password"), password) { password = it } },
                        confirmButton = {
                            TextButton(enabled = password.isNotEmpty(), onClick = { resolve(password) }) {
                                Text(app.text("archive_unlock"))
                            }
                        },
                        dismissButton = { TextButton(onClick = { resolve("") }) { Text(app.text("cancel")) } },
                    )
                }
                if (!value.isNullOrEmpty()) {
                    accept(value)
                    retry()
                }
            }
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(text.orEmpty())
                Button(onClick = { attempt++ }) { Text(app.text("archive_unlock")) }
            }
        }
    }
}
