package io.furryr.addon.remote

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.furryr.file.addon.AddonActivity
import io.furryr.file.addon.api.AddonThemed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SshTrustedHostsActivity : AddonActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark_theme", true)
        setContent {
            AddonThemed(dark) {
                Surface(Modifier.fillMaxSize()) { SshTrustedHostsPage { finish() } }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SshTrustedHostsPage(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var hosts by remember { mutableStateOf(emptyList<RemoteSecrets.TrustedHost>()) }
    var deleting by remember { mutableStateOf<RemoteSecrets.TrustedHost?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun refresh(remove: RemoteSecrets.TrustedHost? = null) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                hosts = withContext(Dispatchers.IO) {
                    remove?.let { RemoteSecrets.removeHost(it.host, it.port) }
                    RemoteSecrets.trustedHosts()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: failure.toString()
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(RemoteStrings.text("ssh_trusted_hosts")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(RemoteIcons.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Text(
                    RemoteStrings.text("ssh_trusted_hosts_desc"),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            items(hosts, key = { "${it.host}:${it.port}" }) { host ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("${host.host}:${host.port}", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            host.fingerprint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { deleting = host }, enabled = !busy) {
                        Text(RemoteStrings.text("delete"))
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }
    }

    deleting?.let { host ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(RemoteStrings.text("warning")) },
            text = {
                Text(RemoteStrings.text("ssh_host_delete_confirm", "${host.host}:${host.port}"))
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    refresh(host)
                }) { Text(RemoteStrings.text("delete")) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(RemoteStrings.text("cancel")) }
            },
        )
    }
    error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text(RemoteStrings.text("warning")) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { error = null }) { Text(RemoteStrings.text("ok")) }
            },
        )
    }
}
