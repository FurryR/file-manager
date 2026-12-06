package io.furryr.addon.remote

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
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

class SshKeysActivity : AddonActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("dark_theme", true)
        setContent {
            AddonThemed(dark) {
                Surface(Modifier.fillMaxSize()) { SshKeysPage { finish() } }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SshKeysPage(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var identities by remember { mutableStateOf(emptyList<RemoteSecrets.Identity>()) }
    var editing by remember { mutableStateOf<RemoteSecrets.Identity?>(null) }
    var deleting by remember { mutableStateOf<RemoteSecrets.Identity?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun change(action: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                identities = withContext(Dispatchers.IO) {
                    action()
                    RemoteSecrets.identities()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: RemoteStrings.text("identity_store_failed")
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { change {} }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(RemoteStrings.text("ssh_keys")) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(RemoteIcons.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(
                        onClick = { editing = RemoteSecrets.Identity(name = "") },
                        enabled = !busy,
                    ) {
                        Icon(RemoteIcons.Add, contentDescription = null)
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            items(identities, key = { it.id }) { identity ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) { editing = identity }
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(identity.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            RemoteStrings.text(
                                if (identity.usesPrivateKey) "identity_private_key" else "identity_password",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { deleting = identity }, enabled = !busy) {
                        Text(RemoteStrings.text("delete"))
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }
    }

    editing?.let { identity ->
        IdentityEditorDialog(
            initial = identity,
            allowKey = true,
            onDismiss = { editing = null },
            onSave = { value ->
                editing = null
                change { RemoteSecrets.putIdentity(value) }
            },
        )
    }
    deleting?.let { identity ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(RemoteStrings.text("warning")) },
            text = { Text(RemoteStrings.text("ssh_key_delete_confirm", identity.name)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    change { RemoteSecrets.deleteIdentity(identity.id) }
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
