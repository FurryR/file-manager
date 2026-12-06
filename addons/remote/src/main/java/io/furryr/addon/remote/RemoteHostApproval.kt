package io.furryr.addon.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.api.RendererContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** First-connect approval belongs to the page that displays the SSH failure. */
internal object RemoteHostApproval {
    @Composable
    fun Content(ctx: RendererContext, approval: SshHostKeyApprovalRequired, retry: () -> Unit) {
        var attempt by remember(approval) { mutableIntStateOf(0) }
        LaunchedEffect(approval, attempt) {
            if (!confirm(ctx, approval.host, approval.port, approval.fingerprint)) return@LaunchedEffect
            try {
                withContext(Dispatchers.IO) {
                    RemoteSecrets.trustHost(
                        RemoteSecrets.TrustedHost(approval.host, approval.port, approval.keyBase64),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ctx.reportError(failure)
                return@LaunchedEffect
            }
            retry()
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
        ) {
            Icon(
                imageVector = RemoteIcons.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(72.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = RemoteStrings.text("ssh_host_confirm_title"),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = RemoteStrings.text("remote_host_required"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = { attempt++ }) {
                Text(RemoteStrings.text("ssh_host_trust"))
            }
        }
    }

    private suspend fun confirm(ctx: RendererContext, host: String, port: Int, fingerprint: String): Boolean =
        withTimeoutOrNull(120_000) {
            ctx.popup<Boolean> { resolve ->
                AlertDialog(
                    onDismissRequest = { resolve(false) },
                    title = { Text(RemoteStrings.text("ssh_host_confirm_title")) },
                    text = {
                        Text(RemoteStrings.text("ssh_host_confirm_message", host, port, fingerprint))
                    },
                    confirmButton = {
                        TextButton(onClick = { resolve(true) }) {
                            Text(RemoteStrings.text("ssh_host_trust"))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { resolve(false) }) {
                            Text(RemoteStrings.text("cancel"))
                        }
                    },
                )
            } == true
        } ?: false
}
